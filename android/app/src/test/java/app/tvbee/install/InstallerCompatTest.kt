package app.tvbee.install

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallerCompatTest {

    @Test
    fun detectsSkyworthAndCoocaaRoms() {
        assertTrue(
            InstallerCompat.matchesRestrictedRom(
                fields = listOf("Skyworth", "Skyworth", "8R734_Q7H", "8R734", "8R734_Q7H", "TQ3A.230805"),
                propValues = emptyList(),
            )
        )
        assertTrue(
            InstallerCompat.matchesRestrictedRom(
                fields = listOf("Amlogic", "generic", "tv", "tv", "Q7H", "CCOS_9.2"),
                propValues = emptyList(),
            )
        )
        assertTrue(
            InstallerCompat.matchesRestrictedRom(
                fields = listOf("创维", "酷开", "tv"),
                propValues = emptyList(),
            )
        )
        assertTrue(
            InstallerCompat.matchesRestrictedRom(
                fields = listOf("Amlogic", "generic", "box", "box", "S905X4", "release-keys"),
                propValues = listOf("", "8R734_Q7H", "", ""),
            )
        )
        assertFalse(
            InstallerCompat.matchesRestrictedRom(
                fields = listOf("Xiaomi", "Xiaomi", "mitv", "mitv", "MiTV-MOOQ1", "user"),
                propValues = listOf("", "", "", ""),
            )
        )
        assertFalse(
            InstallerCompat.matchesRestrictedRom(
                fields = listOf("Sony", "Sony", "BRAVIA", "BRAVIA", "BRAVIA 4K", "user"),
                propValues = emptyList(),
            )
        )
    }

    @Test
    fun resolvesCompatModeAcrossSdkAndSettings() {
        // Android 4.4 (API 19-20) always uses LegacyInstaller regardless of mode
        assertTrue(InstallerCompat.shouldUseLegacyInstaller(19, InstallerCompat.MODE_STANDARD, false, false))
        assertTrue(InstallerCompat.shouldUseLegacyInstaller(20, InstallerCompat.MODE_AUTO, false, false))

        // Auto mode enables compat on restricted ROM or after runtime blacklist detection
        assertTrue(InstallerCompat.shouldUseLegacyInstaller(33, InstallerCompat.MODE_AUTO, true, false))
        assertTrue(InstallerCompat.shouldUseLegacyInstaller(33, InstallerCompat.MODE_AUTO, false, true))
        assertFalse(InstallerCompat.shouldUseLegacyInstaller(33, InstallerCompat.MODE_AUTO, false, false))

        // Manual overrides
        assertTrue(InstallerCompat.shouldUseLegacyInstaller(33, InstallerCompat.MODE_COMPAT, false, false))
        assertFalse(InstallerCompat.shouldUseLegacyInstaller(33, InstallerCompat.MODE_STANDARD, true, true))
    }

    @Test
    fun detectsVendorBlacklistSecurityExceptions() {
        val exactIssue2 = SecurityException("com.xingxuan.tv has found in black list!")
        assertTrue(InstallerCompat.isVendorBlockedError(exactIssue2))

        val wrapped = IllegalStateException("session failed", exactIssue2)
        assertTrue(InstallerCompat.isVendorBlockedError(wrapped))

        assertTrue(
            InstallerCompat.isVendorBlockedMessage(
                "com.xingxuan.tv has found in black list or not system app!!!"
            )
        )
        assertTrue(InstallerCompat.isVendorBlockedMessage("PackageInstallerService.createSessionInternal denied"))
        assertFalse(InstallerCompat.isVendorBlockedMessage("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        assertFalse(InstallerCompat.isVendorBlockedMessage("User rejected"))
        assertFalse(InstallerCompat.isVendorBlockedMessage(null))
    }

    @Test
    fun selectsVerifiedSystemInstallersAndExcludesFileManagers() {
        val candidates = listOf(
            // Third-party file manager hijacking ACTION_VIEW
            InstallerCompat.Candidate("com.estrongs.android.pop", "com.estrongs.ApkActivity", system = false, privileged = false, isView = true),
            // Preinstalled system file manager (no INSTALL_PACKAGE, not privileged)
            InstallerCompat.Candidate("com.skyworth.filemanager", "com.skyworth.ApkViewer", system = true, privileged = false, isView = true),
            // Verified system package installer (declares both ACTION_VIEW and ACTION_INSTALL_PACKAGE)
            InstallerCompat.Candidate("com.android.packageinstaller", "com.android.packageinstaller.InstallStart", system = true, privileged = true, isView = true),
            InstallerCompat.Candidate("com.android.packageinstaller", "com.android.packageinstaller.InstallStart", system = true, privileged = true, isView = false),
            // Privileged VIEW-only vendor screen
            InstallerCompat.Candidate("com.vendor.installer", "com.vendor.InstallUi", system = true, privileged = true, isView = true),
        )

        val routes = InstallerCompat.selectCandidates(candidates)
        assertEquals(3, routes.size)
        // 1st: verified system installer via ACTION_VIEW (keeps Skyworth/Coocaa whitelist compat)
        assertEquals(InstallerCompat.InstallerRoute("com.android.packageinstaller", "com.android.packageinstaller.InstallStart", isView = true), routes[0])
        // 2nd: verified system installer via ACTION_INSTALL_PACKAGE
        assertEquals(InstallerCompat.InstallerRoute("com.android.packageinstaller", "com.android.packageinstaller.InstallStart", isView = false), routes[1])
        // 3rd: privileged VIEW-only system fallback
        assertEquals(InstallerCompat.InstallerRoute("com.vendor.installer", "com.vendor.InstallUi", isView = true), routes[2])
    }

    @Test
    fun classifiesPackageInstallerFailureStatuses() {
        val blocked = SystemInstaller.classifyFailure(PackageInstaller.STATUS_FAILURE_BLOCKED, null)
        assertTrue(blocked.retryWithLegacy)
        assertTrue(blocked.isVendorBlocked)

        val aborted = SystemInstaller.classifyFailure(PackageInstaller.STATUS_FAILURE_ABORTED, null)
        assertFalse(aborted.retryWithLegacy)
        assertFalse(aborted.isVendorBlocked)

        val conflict = SystemInstaller.classifyFailure(PackageInstaller.STATUS_FAILURE_CONFLICT, "INSTALL_FAILED_UPDATE_INCOMPATIBLE")
        assertFalse(conflict.retryWithLegacy)
        assertFalse(conflict.isVendorBlocked)

        val blacklistInGenericFailure = SystemInstaller.classifyFailure(
            PackageInstaller.STATUS_FAILURE,
            "java.lang.SecurityException: com.xingxuan.tv has found in black list!"
        )
        assertTrue(blacklistInGenericFailure.retryWithLegacy)
        assertTrue(blacklistInGenericFailure.isVendorBlocked)

        val unknownVendorCrash = SystemInstaller.classifyFailure(PackageInstaller.STATUS_FAILURE, "binder transaction failed")
        assertTrue(unknownVendorCrash.retryWithLegacy)
        assertFalse(unknownVendorCrash.isVendorBlocked)
    }

    @Test
    fun detectsFreshUpgradeAndSameVersionReinstallAccurately() {
        // Fresh install
        assertTrue(LegacyInstaller.isInstallCompleted(false, -1L, 0L, 10L, 10L, 5000L))
        assertFalse(LegacyInstaller.isInstallCompleted(false, -1L, 0L, 10L, 9L, 5000L))

        // Upgrade
        assertFalse(LegacyInstaller.isInstallCompleted(true, 10L, 1000L, 11L, 10L, 1000L))
        assertTrue(LegacyInstaller.isInstallCompleted(true, 10L, 1000L, 11L, 11L, 2000L))

        // Same-version reinstall: must NOT return true until lastUpdateTime advances!
        assertFalse(LegacyInstaller.isInstallCompleted(true, 10L, 1000L, 10L, 10L, 1000L))
        assertTrue(LegacyInstaller.isInstallCompleted(true, 10L, 1000L, 10L, 10L, 2500L))
    }
}
