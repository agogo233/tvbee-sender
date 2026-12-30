package app.tvbee.install

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import app.tvbee.R
import app.tvbee.net.Pm
import app.tvbee.s
import java.io.File

/**
 * Classic ACTION_VIEW / ACTION_INSTALL_PACKAGE system installer: primary system installer on Android 4.4
 * (no PackageInstaller), and compatibility fallback on Android 5.0+ TV ROMs whose PackageInstaller session
 * is broken, silently dropped, or vendor-blacklisted (e.g. Skyworth / Coocaa CCOS).
 * Uses content:// via ApkFileProvider on Android 7.0+ (API 24+) to avoid FileUriExposedException.
 */
object LegacyInstaller {
    private const val APK_MIME = "application/vnd.android.package-archive"

    /** Set by MainActivity whenever TVBee comes back to the front. */
    @Volatile var resumedAt = 0L

    @Suppress("DEPRECATION")
    fun unknownSourcesAllowed(ctx: Context): Boolean = runCatching {
        Settings.Secure.getInt(ctx.contentResolver, Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1
    }.getOrDefault(true)

    fun install(ctx: Context, file: File, pkg: String, versionCode: Long) {
        val dir = ctx.externalCacheDir ?: ctx.cacheDir
        val safeBase = file.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val shared = File(dir, "install-$safeBase")
        file.inputStream().use { i -> shared.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
        if (Build.VERSION.SDK_INT < 24) {
            makeWorldReadable(ctx, shared)
        }
        val initialInfo = Pm.info(pkg)
        val initialVer = initialInfo?.let { Pm.versionOf(it) } ?: -1L
        val initialUpdatedAt = initialInfo?.lastUpdateTime ?: 0L
        try {
            val uri = if (Build.VERSION.SDK_INT >= 24) ApkFileProvider.uriFor(ctx, shared) else Uri.fromFile(shared)
            if (!launchSystemInstaller(ctx, uri)) {
                throw IllegalStateException(s(R.string.legacy_err_launch))
            }
            val started = SystemClock.elapsedRealtime()
            val launchedAt = System.currentTimeMillis()
            while (SystemClock.elapsedRealtime() - started < 10 * 60 * 1000) {
                Thread.sleep(800)
                val p = Pm.info(pkg)
                if (p != null && isInstallCompleted(
                        wasInstalled = initialInfo != null,
                        initialVer = initialVer,
                        initialUpdatedAt = initialUpdatedAt,
                        targetVer = versionCode,
                        currentVer = Pm.versionOf(p),
                        currentUpdatedAt = p.lastUpdateTime,
                    )
                ) {
                    return
                }
                // Back in TVBee for a few seconds and still not installed: the person cancelled.
                // Allow a 6s grace window for slower TV ROMs finishing dexopt after dismissing the dialog.
                if (resumedAt > launchedAt + 1500 && System.currentTimeMillis() - resumedAt > 6000) {
                    throw IllegalStateException(s(R.string.sys_err_user_cancelled))
                }
            }
            throw IllegalStateException(s(R.string.sys_err_confirm_timeout))
        } finally {
            shared.delete()
        }
    }

    internal fun isInstallCompleted(
        wasInstalled: Boolean,
        initialVer: Long,
        initialUpdatedAt: Long,
        targetVer: Long,
        currentVer: Long,
        currentUpdatedAt: Long,
    ): Boolean {
        if (currentVer < targetVer) return false
        return !wasInstalled || currentVer > initialVer || currentUpdatedAt > initialUpdatedAt
    }

    @Suppress("DEPRECATION")
    private fun buildIntent(uri: Uri, isView: Boolean): Intent =
        Intent(if (isView) Intent.ACTION_VIEW else Intent.ACTION_INSTALL_PACKAGE)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply {
                if (isView) addCategory(Intent.CATEGORY_DEFAULT)
                if (Build.VERSION.SDK_INT >= 24) {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if ("content" == uri.scheme) {
                        clipData = ClipData.newRawUri("apk", uri)
                    }
                }
            }

    /**
     * Prefers verified system installer components (avoiding third-party file managers that hijack
     * implicit ACTION_VIEW), while keeping ACTION_VIEW ahead of ACTION_INSTALL_PACKAGE for vendor
     * compatibility (e.g. Skyworth/Coocaa CCOS). Falls back to implicit ACTION_INSTALL_PACKAGE, then
     * implicit ACTION_VIEW if package queries hide components.
     */
    private fun launchSystemInstaller(ctx: Context, uri: Uri): Boolean {
        val viewIntent = buildIntent(uri, isView = true)
        val installIntent = buildIntent(uri, isView = false)
        val routes = InstallerCompat.selectSystemInstallerRoutes(ctx.packageManager, viewIntent, installIntent)
        for (route in routes) {
            val explicit = buildIntent(uri, isView = route.isView)
                .setComponent(ComponentName(route.packageName, route.className))
            if (Build.VERSION.SDK_INT >= 24 && "content" == uri.scheme) {
                runCatching { ctx.grantUriPermission(route.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            try {
                ctx.startActivity(explicit)
                android.util.Log.i("TVBee", "Launched system installer ${explicit.action} ${route.packageName}/${route.className}")
                return true
            } catch (e: Exception) {
                android.util.Log.w("TVBee", "System installer rejected ${route.packageName}/${route.className}", e)
            }
        }
        // Implicit fallback: try ACTION_INSTALL_PACKAGE first (semantic installer request), then ACTION_VIEW.
        for (fallback in listOf(installIntent, viewIntent)) {
            try {
                ctx.startActivity(fallback)
                android.util.Log.i("TVBee", "Launched implicit installer ${fallback.action}")
                return true
            } catch (e: Exception) {
                android.util.Log.w("TVBee", "Implicit installer failed for ${fallback.action}", e)
            }
        }
        return false
    }

    /** On Android 4.4–6.0, open traversal & read bits when staging in app-private cacheDir. */
    private fun makeWorldReadable(ctx: Context, file: File) {
        val canonical = runCatching { file.canonicalFile }.getOrDefault(file)
        val dataRoot = runCatching { ctx.filesDir.parentFile?.canonicalPath }.getOrNull()
        if (dataRoot != null && canonical.path.startsWith(dataRoot + File.separator)) {
            var cur = canonical.parentFile
            while (cur != null && cur.path != dataRoot) {
                cur.setExecutable(true, false)
                cur = cur.parentFile
            }
        }
        canonical.setReadable(true, false)
    }
}
