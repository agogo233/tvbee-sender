package app.tvbee.install

import android.os.Build
import app.tvbee.net.Prefs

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

    private val RESTRICTED_KEYWORDS = listOf("skyworth", "coocaa", "ccos", "创维", "酷开")
    private val RESTRICTED_PROPS = listOf(
        "ro.build.skytype",
        "ro.build.skymodel",
        "ro.coocaa.version",
        "persist.sys.coocaa.version",
    )

    val isRestrictedRom: Boolean by lazy {
        val fingerprint = listOf(
            Build.MANUFACTURER,
            Build.BRAND,
            Build.PRODUCT,
            Build.DEVICE,
            Build.MODEL,
            Build.DISPLAY,
        ).joinToString(" ").lowercase()
        if (RESTRICTED_KEYWORDS.any { it in fingerprint }) return@lazy true
        RESTRICTED_PROPS.any { getSystemProperty(it).isNotEmpty() }
    }

    fun shouldUseLegacyInstaller(): Boolean {
        if (Build.VERSION.SDK_INT < 21) return true
        return when (Prefs.compatInstallerMode) {
            MODE_COMPAT -> true
            MODE_STANDARD -> false
            else -> isRestrictedRom || Prefs.compatAutoDetected
        }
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
        MODE_COMPAT -> "始终兼容"
        MODE_STANDARD -> "标准会话"
        else -> if (isRestrictedRom || Prefs.compatAutoDetected) "自动 · 已启用兼容" else "自动"
    }

    fun modeDescription(): String = when (Prefs.compatInstallerMode) {
        MODE_COMPAT -> "跳过 PackageInstaller 会话，直接唤起系统安装界面（适配创维/酷开等限制机型）"
        MODE_STANDARD -> "优先使用标准 PackageInstaller 会话，被拦截时自动降级到系统安装界面"
        else -> when {
            isRestrictedRom -> "已识别创维/酷开类受限系统，自动改用系统安装界面以绕过黑名单拦截"
            Prefs.compatAutoDetected -> "检测到系统曾拦截直接安装，已自动切换为系统安装界面兼容模式"
            else -> "默认优先标准安装，遇到创维/酷开等机型拦截时自动降级到系统安装界面"
        }
    }

    private fun getSystemProperty(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val method = cls.getMethod("get", String::class.java, String::class.java)
        (method.invoke(null, key, "") as? String)?.trim().orEmpty()
    }.getOrDefault("")
}
