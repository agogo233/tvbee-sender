package app.tvbee.install

import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import app.tvbee.R
import app.tvbee.TVBeeApp
import app.tvbee.s
import app.tvbee.analytics.Umeng
import app.tvbee.net.Api
import app.tvbee.net.ApiError
import app.tvbee.net.AppInfo
import app.tvbee.net.Async
import app.tvbee.net.Pm
import app.tvbee.net.Prefs
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue

enum class Stage(val labelRes: Int) {
    QUEUED(R.string.stage_queued), DOWNLOADING(R.string.stage_downloading), VERIFYING(R.string.stage_verifying),
    INSTALLING(R.string.stage_installing), CLEANING(R.string.stage_cleaning),
    DONE(R.string.stage_done), FAILED(R.string.stage_failed), CANCELLED(R.string.stage_cancelled), SKIPPED(R.string.stage_skipped);
    val label: String get() = s(labelRes)
}

enum class Channel(val labelRes: Int) {
    ADB(R.string.channel_adb), SHIZUKU(R.string.channel_shizuku), SYSTEM(R.string.channel_system);
    val label: String get() = s(labelRes)
}

class Task(
    val app: AppInfo?,              // null for a local apk file
    val localFile: File?,
    val title: String,
    val source: String,             // shown under the name, e.g. "来自合集 K7Q2"
    val pushId: String? = null,
    val code: String? = null,
) {
    @Volatile var stage = Stage.QUEUED
    @Volatile var done = 0L
    @Volatile var total = app?.size ?: localFile?.length() ?: 0L
    @Volatile var speed = 0.0       // bytes per second
    @Volatile var channel: Channel? = null
    @Volatile var error: String? = null
    @Volatile var errorCode: String? = null
    @Volatile var notice: String? = null
    @Volatile var cancelled = false
    @Volatile var awaitingApproval = false
    val pkg: String get() = app?.pkg ?: localPkg ?: ""
    var localPkg: String? = null
    val progress: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    val finished get() = stage == Stage.DONE || stage == Stage.FAILED || stage == Stage.CANCELLED || stage == Stage.SKIPPED
}

/**
 * Sequential install queue. Each task: compatibility check -> resumable download ->
 * sha256 + signature verification -> silent local ADB install (or system fallback) -> auto-clean.
 */
object InstallManager {
    val tasks = mutableListOf<Task>()
    private val queue = LinkedBlockingQueue<Task>()
    private val listeners = mutableSetOf<() -> Unit>()
    @Volatile var adbState = AdbState.UNKNOWN
        private set
    @Volatile private var adbSkipUntil = 0L
    private val reportedCodes = java.util.concurrent.ConcurrentHashMap<String, Long>()

    enum class AdbState(val labelRes: Int) {
        UNKNOWN(R.string.adb_unknown), READY(R.string.adb_ready), NEEDS_APPROVAL(R.string.adb_needs_approval), UNAVAILABLE(R.string.adb_unavailable);
        val label: String get() = s(labelRes)
    }

    init {
        Thread({ while (true) { val t = queue.take(); runCatching { process(t) }; notifyChanged() } }, "tvbee-install").start()
    }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun notifyChanged() = Async.ui { listeners.toList().forEach { it() } }

    fun enqueue(list: List<Task>) {
        synchronized(tasks) {
            tasks.removeAll { it.finished }
            list.forEach { t -> if (tasks.none { !it.finished && it.pkg == t.pkg && t.pkg.isNotEmpty() }) { tasks += t; queue.put(t) } }
        }
        notifyChanged()
    }

    fun active(): List<Task> = synchronized(tasks) { tasks.toList() }
    fun running(): Task? = active().firstOrNull { !it.finished && it.stage != Stage.QUEUED }
    fun busy(): Boolean = active().any { !it.finished }

    fun cancelPending() {
        synchronized(tasks) { tasks.filter { it.stage == Stage.QUEUED }.forEach { it.cancelled = true; it.stage = Stage.CANCELLED } }
        notifyChanged()
    }

    /** Cancels both queued tasks and any currently downloading task. */
    fun cancelActiveOrPending() {
        synchronized(tasks) {
            tasks.forEach { t ->
                if (t.stage == Stage.QUEUED) { t.cancelled = true; t.stage = Stage.CANCELLED }
                else if (t.stage == Stage.DOWNLOADING) { t.cancelled = true }
            }
        }
        notifyChanged()
    }

    fun clearFinished() { synchronized(tasks) { tasks.removeAll { it.finished } }; notifyChanged() }

    /** Checks whether we can install silently. Safe to call often; runs off the main thread. */
    fun probeAdb(done: (AdbState) -> Unit = {}) {
        Async.run({
            if (!AdbClient.reachable()) AdbState.UNAVAILABLE
            else if (File(TVBeeApp.instance.filesDir, "adbkey/approved").exists()) AdbState.READY
            else AdbState.NEEDS_APPROVAL
        }) { r -> adbState = r.getOrDefault(AdbState.UNAVAILABLE); notifyChanged(); done(adbState) }
    }

    /** Asks the TV to approve TVBee's ADB key now (from Settings), instead of during the first install. */
    fun authorizeAdb(onDialog: () -> Unit, done: (Boolean, String?) -> Unit) {
        Async.run({
            AdbClient.connect(onNeedsApproval = { Async.ui(onDialog) }).use { it.run("echo ok") }
            File(TVBeeApp.instance.filesDir, "adbkey/approved").writeText("1")
        }) { r -> probeAdb(); done(r.isSuccess, r.exceptionOrNull()?.let { s(R.string.adb_not_approved) }) }
    }

    fun systemInstallerAllowed(): Boolean = when {
        Build.VERSION.SDK_INT >= 26 -> {
            val ctx = TVBeeApp.instance
            val allowed = try {
                ctx.packageManager.canRequestPackageInstalls()
            } catch (e: SecurityException) {
                android.util.Log.w("TVBee", "canRequestPackageInstalls threw SecurityException", e)
                false
            }
            // Some Android 8+ TV firmwares (e.g. Dangbei) omit the per-app unknown-sources settings page
            // and enforce their own TV-wide switch inside the install screen; don't trap the user in PermissionGate.
            allowed || !InstallerCompat.hasUnknownSourcesPage(ctx)
        }
        else -> LegacyInstaller.unknownSourcesAllowed(TVBeeApp.instance)
    }

    /** True when an install can go through now: silent ADB is (or can be) used, or TVBee may call the system installer. */
    fun canInstallNow(): Boolean =
        adbState == AdbState.READY || adbState == AdbState.NEEDS_APPROVAL || systemInstallerAllowed()

    /**
     * Tasks that failed only because the TV did not allow installs yet are queued again as soon as it does
     * (the person flipped the switch in system settings and came back). Returns how many were requeued.
     */
    fun resumeBlocked(): Int {
        if (!systemInstallerAllowed() && adbState != AdbState.READY) return 0
        val again = synchronized(tasks) {
            tasks.filter { it.stage == Stage.FAILED && it.errorCode == "E-UNKNOWN-SOURCES" }.also { tasks.removeAll(it) }
        }
        if (again.isEmpty()) return 0
        enqueue(again.map { Task(it.app, it.localFile, it.title, it.source, it.pushId, it.code) })
        return again.size
    }

    private fun report(t: Task, status: String, detail: String? = null, progress: Int? = null) {
        val id = t.pushId ?: return
        Api.postQuietly("/api/push/$id/progress", JSONObject().put("status", status).put("detail", detail).apply { if (progress != null) put("progress", progress) })
    }

    private fun fail(t: Task, msg: String, code: String) {
        t.stage = Stage.FAILED; t.error = msg; t.errorCode = code
        report(t, "failed", msg)
        Umeng.event("install_fail", mapOf("error_code" to code, "channel" to (t.channel?.name ?: "NONE"), "pkg" to t.pkg.ifEmpty { "unknown" }))
        notifyChanged()
    }

    private fun process(t: Task) {
        if (t.cancelled) return
        val ctx = TVBeeApp.instance
        val app = t.app
        // 1. compatibility and space
        if (app != null) {
            Pm.compatible(app)?.let { return fail(t, it, "E-COMPAT") }
            val free = StatFs(ctx.filesDir.path).availableBytes
            if (free < app.size * 2 + 20L * 1024 * 1024) return fail(t, s(R.string.err_space_need, app.size * 2 / 1048576 + 20), "E-SPACE")
        }
        // Fail before downloading when nothing could install it anyway.
        if (!systemInstallerAllowed() && !AdbClient.reachable()) return fail(t,
            if (Build.VERSION.SDK_INT >= 26) s(R.string.err_unknown_sources_api26)
            else s(R.string.err_unknown_sources_legacy), "E-UNKNOWN-SOURCES")
        // 2. download
        var file: File
        if (app != null) {
            t.stage = Stage.DOWNLOADING; report(t, "downloading", null, 0); notifyChanged()
            val dest = File(ctx.filesDir, "apks/" + (if (app.sha256.isNotEmpty()) app.sha256.take(16) else "${app.pkg}-${app.versionCode}") + ".apk")
            var lastT = System.currentTimeMillis(); var lastB = 0L; var lastReport = 0L
            file = try {
                Api.download(app.download, dest, app.size, { t.cancelled }) { done, total ->
                    t.done = done; t.total = total
                    val now = System.currentTimeMillis()
                    if (now - lastT >= 500) { t.speed = (done - lastB) * 1000.0 / (now - lastT); lastT = now; lastB = done }
                    if (now - lastReport > 1000) { lastReport = now; report(t, "downloading", null, (done * 100 / maxOf(total, 1)).toInt()) }
                    notifyChanged()
                }
            } catch (e: ApiError) { return if (t.cancelled) { t.stage = Stage.CANCELLED; notifyChanged() } else fail(t, e.message ?: s(R.string.err_download_failed), "E-NET") }
        } else {
            file = t.localFile ?: return fail(t, s(R.string.err_apk_missing), "E-FILE")
            t.done = file.length(); t.total = file.length()
        }
        if (t.cancelled) { t.stage = Stage.CANCELLED; notifyChanged(); return }

        // 3. verify
        t.stage = Stage.VERIFYING; report(t, "verifying"); notifyChanged()
        if (app != null && app.sha256.isNotEmpty() && sha256(file) != app.sha256) { file.delete(); return fail(t, s(R.string.err_hash_mismatch), "E-HASH") }
        val archiveFlags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val archive = ctx.packageManager.getPackageArchiveInfo(file.path, archiveFlags)
            ?: run { file.delete(); return fail(t, s(R.string.err_apk_invalid), "E-PARSE") }
        // Official-channel downloads: the package must be the one we listed, signed by the key we recorded.
        if (app != null && app.pkg.isNotEmpty() && archive.packageName != app.pkg) {
            file.delete(); return fail(t, s(R.string.err_pkg_mismatch, archive.packageName, app.name), "E-PKG")
        }
        val archiveSigners = extractSignerDigests(archive)
        if (app != null && app.signer.isNotEmpty()) {
            if (archiveSigners.isNotEmpty() && archiveSigners.none { it.equals(app.signer, ignoreCase = true) }) {
                file.delete(); return fail(t, s(R.string.err_signer_mismatch, app.origin), "E-SIGNER")
            }
        }
        t.localPkg = archive.packageName
        val installed = Pm.info(archive.packageName)
        if (installed != null && !sameSigner(archive.packageName, archiveSigners)) {
            return fail(t, s(R.string.err_sign_conflict), "E-SIGN")
        }
        if (installed != null && Pm.versionOf(installed) > Pm.versionOf(archive)) return fail(t, s(R.string.err_downgrade), "E-DOWNGRADE")

        // 4. install: ADB first, then system installer
        t.stage = Stage.INSTALLING; report(t, "installing"); notifyChanged()
        var adbError: String? = null
        var adbFatalCode: String? = null
        if (System.currentTimeMillis() < adbSkipUntil) {
            adbError = s(R.string.adb_skip_recent)
        } else if (AdbClient.reachable()) {
            t.channel = Channel.ADB; notifyChanged()
            try {
                AdbClient.connect(onNeedsApproval = {
                    t.awaitingApproval = true
                    t.notice = s(R.string.adb_prompt_notice)
                    notifyChanged()
                }, approvalWaitMs = 45000).use { adb ->
                    File(ctx.filesDir, "adbkey/approved").writeText("1"); adbState = AdbState.READY
                    t.awaitingApproval = false; t.notice = null; notifyChanged()
                    fun pushInstall(): String {
                        val remote = "/data/local/tmp/tvbee-${file.nameWithoutExtension}.apk"
                        adb.push(file, remote)
                        val r = adb.run("pm install -r $remote")
                        runCatching { adb.run("rm -f $remote") }
                        return r
                    }
                    val out = if (Build.VERSION.SDK_INT >= 24) {
                        // Android 7+: stream straight into cmd package install (-r for 7.x upgrades; --bypass-low-target-sdk-block for Android 14+ legacy TV apps)
                        var r = if (Build.VERSION.SDK_INT >= 34) {
                            file.inputStream().use { adb.exec("cmd package install -r --bypass-low-target-sdk-block -S ${file.length()}", it, file.length()) }
                        } else {
                            file.inputStream().use { adb.exec("cmd package install -r -S ${file.length()}", it, file.length()) }
                        }
                        if (Build.VERSION.SDK_INT >= 34 && !r.contains("Success") && (r.contains("Unknown option", true) || r.contains("IllegalArgumentException", true))) {
                            r = file.inputStream().use { adb.exec("cmd package install -r -S ${file.length()}", it, file.length()) }
                        }
                        if (!r.contains("Success") && (r.contains("Unknown command", true) || r.contains("not found", true))) {
                            r = pushInstall()
                        }
                        r
                    } else {
                        // Android 4.4–6: copy to /data/local/tmp first, then pm install from there
                        pushInstall()
                    }
                    android.util.Log.i("TVBee", "adb install output: $out")
                    if (!out.contains("Success")) {
                        val (msg, code) = parsePmError(out)
                        adbError = msg
                        adbFatalCode = code
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("TVBee", "adb install failed", e)
                t.awaitingApproval = false
                if (e is java.net.SocketTimeoutException || e is java.io.EOFException) adbSkipUntil = System.currentTimeMillis() + 10 * 60 * 1000
                adbError = if (e is java.net.SocketTimeoutException) s(R.string.adb_timeout) else s(R.string.adb_conn_failed)
            }
            if (adbError == null) return finish(t, file)
            if (adbFatalCode != null) return fail(t, adbError!!, adbFatalCode!!)
        } else {
            adbError = s(R.string.adb_off)
        }

        val useCompat = InstallerCompat.shouldUseLegacyInstaller()
        t.channel = Channel.SYSTEM
        t.notice = if (useCompat && Build.VERSION.SDK_INT >= 21) {
            s(R.string.notice_switch_compat, adbError ?: "")
        } else {
            s(R.string.notice_switch_system, adbError ?: "")
        }
        notifyChanged()
        if (!systemInstallerAllowed()) return fail(t,
            if (Build.VERSION.SDK_INT >= 26) s(R.string.err_unknown_sources_retry_api26)
            else s(R.string.err_unknown_sources_retry_legacy), "E-UNKNOWN-SOURCES")
        try {
            if (!useCompat) {
                try {
                    SystemInstaller.install(ctx, file, archive.packageName) { notifyChanged() }
                } catch (e: SystemInstallerException) {
                    if (e.retryWithLegacy) {
                        if (e.isVendorBlocked) {
                            InstallerCompat.markVendorBlocked()
                            t.notice = s(R.string.notice_vendor_blocked)
                            notifyChanged()
                        }
                        android.util.Log.w("TVBee", "PackageInstaller failed (${e.message}), falling back to ACTION_VIEW")
                        LegacyInstaller.install(ctx, file, archive.packageName, Pm.versionOf(archive))
                    } else throw e
                }
            } else {
                LegacyInstaller.install(ctx, file, archive.packageName, Pm.versionOf(archive))
            }
        } catch (e: Exception) {
            val m = e.message ?: s(R.string.err_install_failed)
            val isSign = (e is SystemInstallerException && e.isSignConflict) || m.contains("签名") || m.contains("Signature", true)
            return fail(t, m, if (isSign) "E-SIGN" else "E-SYSTEM")
        }
        finish(t, file)
    }

    private fun finish(t: Task, file: File) {
        t.stage = Stage.CLEANING; t.notice = null; notifyChanged()
        if (Prefs.autoDelete && t.app != null) file.delete()
        t.stage = Stage.DONE; t.done = t.total
        if (t.pkg.isNotEmpty()) app.tvbee.net.Icons.invalidatePackage(t.pkg)
        report(t, "installed")
        Umeng.event("install_done", mapOf("channel" to (t.channel?.name ?: "SYSTEM"), "pkg" to t.pkg.ifEmpty { "local" }))
        t.code?.let { c ->
            val now = System.currentTimeMillis()
            if (now - (reportedCodes[c] ?: 0L) > 2 * 60 * 1000) { reportedCodes[c] = now; Api.postQuietly("/api/code/$c/use", JSONObject()) }
        }
        notifyChanged()
    }

    internal fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(64 * 1024); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Returns lowercase SHA-256 digests of signing certificates (API 28+ supports v3 key rotation history). */
    internal fun extractSignerDigests(info: android.content.pm.PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = info.signingInfo
            if (si != null) {
                if (si.hasMultipleSigners()) si.apkContentsSigners else (si.signingCertificateHistory ?: si.apkContentsSigners)
            } else null
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        if (sigs.isNullOrEmpty()) return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.mapNotNull { s ->
            runCatching { md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.getOrNull()
        }.toSet()
    }

    internal fun sameSigner(pkg: String, archiveDigests: Set<String>): Boolean {
        if (archiveDigests.isEmpty()) return true
        val pm = TVBeeApp.instance.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val installedInfo = runCatching { pm.getPackageInfo(pkg, flags) }.getOrNull() ?: return true
        val installedDigests = extractSignerDigests(installedInfo)
        if (installedDigests.isEmpty()) return true
        return installedDigests.any { it in archiveDigests }
    }

    private fun parsePmError(out: String): Pair<String, String?> = when {
        out.contains("UPDATE_INCOMPATIBLE") -> s(R.string.pm_err_sign) to "E-SIGN"
        out.contains("INSUFFICIENT_STORAGE") -> s(R.string.pm_err_space) to "E-ADB"
        out.contains("VERSION_DOWNGRADE") -> s(R.string.pm_err_downgrade) to "E-ADB"
        out.contains("ALREADY_EXISTS") -> s(R.string.pm_err_exists) to null
        out.contains("NO_MATCHING_ABIS") -> s(R.string.pm_err_abi) to null
        out.contains("DEPRECATED_SDK_VERSION") -> s(R.string.pm_err_deprecated_sdk) to null
        out.contains("Unknown command") || out.contains("not found") -> s(R.string.pm_err_no_stream) to null
        else -> s(R.string.pm_err_adb_generic) to null
    }

    /** Uninstall silently through ADB when we have it; returns false if the caller should use the system dialog. */
    fun uninstallSilently(pkg: String, done: (Boolean) -> Unit) {
        if (adbState != AdbState.READY) { done(false); return }
        Async.run({ AdbClient.connect(approvalWaitMs = 3000).use { it.run("pm uninstall $pkg") } }) { r ->
            done(r.getOrNull()?.contains("Success") == true)
        }
    }

    /** One-click signature-conflict recovery: silently uninstalls old version via ADB and immediately re-enqueues! */
    fun reinstallAfterUninstall(t: Task, onFallbackSystemUninstall: (String) -> Unit, onRequeued: () -> Unit) {
        val pkg = t.pkg
        if (pkg.isEmpty()) return
        uninstallSilently(pkg) { ok ->
            if (ok) {
                enqueue(listOf(Task(t.app, t.localFile, t.title, t.source, t.pushId, t.code)))
                onRequeued()
            } else {
                onFallbackSystemUninstall(pkg)
            }
        }
    }
}
