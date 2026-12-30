package app.tvbee.install

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import app.tvbee.R
import app.tvbee.net.Prefs
import app.tvbee.s

/**
 * Compatibility helper for TV ROMs (notably Skyworth / Coocaa CCOS) whose PackageInstallerService
 * blocks third-party callers in createSessionInternal with a blacklist SecurityException.
 * On such devices, launching the system package installer UI via ACTION_VIEW lets the system's own
 * com.android.packageinstaller create the install session and pass the vendor check.
 */
object InstallerCompat {
    const val MODE_AUTO = 0
    const val MODE_COMPAT = 1
    const val MODE_STANDARD = 2

    data class InstallerRoute(
        val packageName: String,
        val className: String,
        val isView: Boolean,
    )

    internal data class Candidate(
        val packageName: String,
        val className: String,
        val system: Boolean,
        val privileged: Boolean,
        val isView: Boolean,
    )

    private val RESTRICTED_KEYWORDS = listOf("skyworth", "coocaa", "ccos", "创维", "酷开")
    private val RESTRICTED_PROPS = listOf(
        "ro.build.skytype",
        "ro.build.skymodel",
        "ro.coocaa.version",
        "persist.sys.coocaa.version",
    )

    val isRestrictedRom: Boolean by lazy {
        matchesRestrictedRom(
            fields = listOf(
                Build.MANUFACTURER,
                Build.BRAND,
                Build.PRODUCT,
                Build.DEVICE,
                Build.MODEL,
                Build.DISPLAY,
            ),
            propValues = RESTRICTED_PROPS.map { getSystemProperty(it) },
        )
    }

    internal fun matchesRestrictedRom(fields: List<String?>, propValues: List<String?>): Boolean {
        val fingerprint = fields.filterNotNull().joinToString(" ").lowercase()
        if (RESTRICTED_KEYWORDS.any { it in fingerprint }) return true
        return propValues.any { !it.isNullOrBlank() }
    }

    fun shouldUseLegacyInstaller(): Boolean =
        shouldUseLegacyInstaller(
            sdkInt = Build.VERSION.SDK_INT,
            mode = Prefs.compatInstallerMode,
            restrictedRom = isRestrictedRom,
            autoDetected = Prefs.compatAutoDetected,
        )

    internal fun shouldUseLegacyInstaller(
        sdkInt: Int,
        mode: Int,
        restrictedRom: Boolean,
        autoDetected: Boolean,
    ): Boolean {
        if (sdkInt < 21) return true
        return when (mode) {
            MODE_COMPAT -> true
            MODE_STANDARD -> false
            else -> restrictedRom || autoDetected
        }
    }

    /**
     * Checks whether this Android 8.0+ TV actually exposes the per-app "Install unknown apps" page.
     * Some TV firmwares (e.g. Dangbei) omit this Settings activity and instead enforce a TV-wide switch
     * inside their own install screen.
     */
    fun hasUnknownSourcesPage(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 26) return true
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
        return runCatching {
            ctx.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null
        }.getOrDefault(false)
    }

    /**
     * Selects verified system installer components in priority order (avoiding third-party file managers
     * that also register ACTION_VIEW for APKs):
     * 1. ACTION_VIEW on system packages that also declare ACTION_INSTALL_PACKAGE (best vendor compat).
     * 2. ACTION_INSTALL_PACKAGE on those same verified system installers.
     * 3. ACTION_VIEW on privileged system apps holding INSTALL_PACKAGES as fallback.
     */
    fun selectSystemInstallerRoutes(
        pm: PackageManager,
        viewIntent: Intent,
        installIntent: Intent,
    ): List<InstallerRoute> {
        val candidates = ArrayList<Candidate>()
        for ((intent, isView) in listOf(viewIntent to true, installIntent to false)) {
            val resolved = runCatching {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrDefault(emptyList())
            for (ri in resolved) {
                val ai = ri.activityInfo ?: continue
                val appInfo = ai.applicationInfo ?: continue
                if (!ai.exported || !ai.enabled) continue
                val pkg = ai.packageName
                val isSystem = (appInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                val isPrivileged = runCatching {
                    pm.checkPermission("android.permission.INSTALL_PACKAGES", pkg) == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
                candidates += Candidate(pkg, ai.name, isSystem, isPrivileged, isView)
            }
        }
        return selectCandidates(candidates)
    }

    internal fun selectCandidates(candidates: List<Candidate>): List<InstallerRoute> {
        val verifiedInstallerPkgs = candidates
            .asSequence()
            .filter { it.system && !it.isView }
            .map { it.packageName }
            .toSet()

        val routes = ArrayList<InstallerRoute>()
        val seen = HashSet<String>()
        fun addIfNew(c: Candidate) {
            val key = "${c.isView}:${c.packageName}/${c.className}"
            if (seen.add(key)) routes += InstallerRoute(c.packageName, c.className, c.isView)
        }
        for (isView in listOf(true, false)) {
            for (c in candidates) {
                if (c.system && c.isView == isView && c.packageName in verifiedInstallerPkgs) {
                    addIfNew(c)
                }
            }
        }
        for (c in candidates) {
            if (c.system && c.isView && c.privileged && c.packageName !in verifiedInstallerPkgs) {
                addIfNew(c)
            }
        }
        return routes
    }

    fun markVendorBlocked() {
        if (!Prefs.compatAutoDetected) {
            Prefs.compatAutoDetected = true
        }
    }

    fun isVendorBlockedError(t: Throwable?): Boolean {
        var cur: Throwable? = t
        var hops = 0
        while (cur != null && hops < 5) {
            if (cur is SecurityException) return true
            if (isVendorBlockedMessage(cur.message)) return true
            cur = cur.cause
            hops++
        }
        return false
    }

    fun isVendorBlockedMessage(msg: String?): Boolean {
        if (msg.isNullOrBlank()) return false
        val m = msg.lowercase()
        return m.contains("black list") ||
            m.contains("blacklist") ||
            m.contains("not system app") ||
            m.contains("createsessioninternal") ||
            m.contains("not allowed to install") ||
            m.contains("securityexception")
    }

    fun modeLabel(): String = when (Prefs.compatInstallerMode) {
        MODE_COMPAT -> s(R.string.compat_mode_always)
        MODE_STANDARD -> s(R.string.compat_mode_standard)
        else -> if (isRestrictedRom || Prefs.compatAutoDetected) s(R.string.compat_mode_auto_active) else s(R.string.compat_mode_auto)
    }

    fun modeDescription(): String = when (Prefs.compatInstallerMode) {
        MODE_COMPAT -> s(R.string.compat_desc_always)
        MODE_STANDARD -> s(R.string.compat_desc_standard)
        else -> when {
            isRestrictedRom -> s(R.string.compat_desc_auto_rom)
            Prefs.compatAutoDetected -> s(R.string.compat_desc_auto_detected)
            else -> s(R.string.compat_desc_auto_default)
        }
    }

    private fun getSystemProperty(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val method = cls.getMethod("get", String::class.java, String::class.java)
        (method.invoke(null, key, "") as? String)?.trim().orEmpty()
    }.getOrDefault("")
}
