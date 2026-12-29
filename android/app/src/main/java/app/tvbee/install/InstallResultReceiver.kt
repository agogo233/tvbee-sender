package app.tvbee.install

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import app.tvbee.net.Pm
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Receives PackageInstaller session results and hands them back to the waiting install thread. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sid = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(confirm)
                    SystemInstaller.markConfirmationShown(sid)
                } catch (e: Exception) {
                    android.util.Log.w("TVBee", "Failed to launch PackageInstaller confirmation UI", e)
                    SystemInstaller.finish(sid, PackageInstaller.STATUS_FAILURE, "无法打开系统安装确认")
                }
            } else {
                SystemInstaller.finish(sid, PackageInstaller.STATUS_FAILURE, "系统未返回安装确认页面")
            }
            return
        }
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        SystemInstaller.finish(sid, status, msg)
    }
}

class SystemInstallerException(
    message: String,
    val retryWithLegacy: Boolean = false,
    val isVendorBlocked: Boolean = false,
) : IllegalStateException(message)

object SystemInstaller {
    private const val HANDOFF_TIMEOUT_MS = 15_000L
    private const val TOTAL_TIMEOUT_MS = 10 * 60 * 1000L

    private class Wait {
        val latch = CountDownLatch(1)
        @Volatile var status = PackageInstaller.STATUS_FAILURE
        @Volatile var msg: String? = null
        @Volatile var confirmationAt = 0L
    }

    private val waits = ConcurrentHashMap<Int, Wait>()

    fun markConfirmationShown(sid: Int) {
        waits[sid]?.confirmationAt = System.currentTimeMillis()
    }

    fun finish(sid: Int, status: Int, msg: String?) {
        val w = waits[sid] ?: return
        w.status = status
        w.msg = msg
        w.latch.countDown()
    }

    private fun abandonQuietly(pi: PackageInstaller, sid: Int) {
        runCatching { pi.abandonSession(sid) }
            .onFailure { android.util.Log.w("TVBee", "Cannot abandon session $sid", it) }
    }

    /** Installs through the system's PackageInstaller. Blocks until done; throws with a readable reason on failure. */
    fun install(ctx: Context, file: File, pkg: String, onCommitted: () -> Unit) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(pkg)
        params.setSize(file.length())
        if (Build.VERSION.SDK_INT >= 31) {
            runCatching { params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED) }
        }
        val sid = try { pi.createSession(params) } catch (e: Exception) {
            android.util.Log.w("TVBee", "PackageInstaller.createSession failed", e)
            val blocked = InstallerCompat.isVendorBlockedError(e)
            throw SystemInstallerException(
                if (blocked) "系统拦截了直接安装会话，正在切换到系统安装界面" else "系统安装会话创建失败",
                retryWithLegacy = true,
                isVendorBlocked = blocked,
            )
        }
        val initialInfo = Pm.info(pkg)
        val initialVer = initialInfo?.let { Pm.versionOf(it) } ?: -1L
        val initialUpdatedAt = initialInfo?.lastUpdateTime ?: 0L

        val wait = Wait(); waits[sid] = wait
        var committed = false
        try {
            pi.openSession(sid).use { s ->
                s.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out, 256 * 1024) }
                    s.fsync(out)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(ctx, sid, Intent(ctx, InstallResultReceiver::class.java), flags)
                s.commit(pending.intentSender)
                committed = true
            }
            onCommitted()

            // Wait in two phases:
            // 1. Handoff phase (15s): some TV ROMs silently drop committed sessions without sending any broadcast.
            //    Abandon and immediately fall back to ACTION_VIEW instead of hanging for 10 minutes.
            // 2. Confirmation phase (up to 10 min): also recover if a vendor ROM closes the confirmation dialog
            //    without sending the final result broadcast.
            val started = SystemClock.elapsedRealtime()
            while (true) {
                if (wait.latch.await(800, TimeUnit.MILLISECONDS)) break
                val elapsed = SystemClock.elapsedRealtime() - started
                val confirmAt = wait.confirmationAt
                if (confirmAt == 0L && elapsed >= HANDOFF_TIMEOUT_MS) {
                    abandonQuietly(pi, sid)
                    throw SystemInstallerException("系统安装器未响应，正在切换到系统安装界面", retryWithLegacy = true)
                }
                if (confirmAt > 0L) {
                    val resumedAt = LegacyInstaller.resumedAt
                    if (resumedAt > confirmAt + 1500 && System.currentTimeMillis() - resumedAt > 6000) {
                        val p = Pm.info(pkg)
                        val installedNow = p != null && (initialInfo == null || Pm.versionOf(p) > initialVer || p.lastUpdateTime > initialUpdatedAt)
                        if (installedNow) return
                        abandonQuietly(pi, sid)
                        throw SystemInstallerException("在系统安装确认里选择了取消", retryWithLegacy = false)
                    }
                }
                if (elapsed >= TOTAL_TIMEOUT_MS) {
                    abandonQuietly(pi, sid)
                    throw SystemInstallerException("等待安装确认超时", retryWithLegacy = false)
                }
            }

            if (wait.status != PackageInstaller.STATUS_SUCCESS) {
                val failure = classifyFailure(wait.status, wait.msg)
                throw SystemInstallerException(
                    failure.message,
                    retryWithLegacy = failure.retryWithLegacy,
                    isVendorBlocked = failure.isVendorBlocked,
                )
            }
        } catch (e: SystemInstallerException) {
            throw e
        } catch (e: Throwable) {
            if (e is Error && e !is OutOfMemoryError) throw e
            android.util.Log.w("TVBee", "PackageInstaller session error", e)
            val blocked = InstallerCompat.isVendorBlockedError(e)
            throw SystemInstallerException(e.message ?: "系统安装会话异常", retryWithLegacy = true, isVendorBlocked = blocked)
        } finally {
            if (!committed) abandonQuietly(pi, sid)
            waits.remove(sid)
        }
    }

    internal data class FailureDecision(
        val message: String,
        val retryWithLegacy: Boolean,
        val isVendorBlocked: Boolean,
    )

    internal fun classifyFailure(status: Int, raw: String?): FailureDecision {
        val blocked = status == PackageInstaller.STATUS_FAILURE_BLOCKED ||
            InstallerCompat.isVendorBlockedMessage(raw)
        val fatal = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED,
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_STORAGE,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            PackageInstaller.STATUS_FAILURE_INVALID -> !blocked
            else -> !blocked && raw != null && (
                raw.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") ||
                raw.contains("signatures do not match", true) ||
                raw.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE") ||
                raw.contains("INSTALL_FAILED_VERSION_DOWNGRADE") ||
                raw.contains("INSTALL_FAILED_NO_MATCHING_ABIS") ||
                raw.contains("INSTALL_FAILED_OLDER_SDK") ||
                raw.contains("INSTALL_PARSE_FAILED") ||
                raw.contains("aborted", true) ||
                raw.contains("User rejected", true)
            )
        }
        val message = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> "在系统安装确认里选择了取消"
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "系统拦截了直接安装，正在切换到系统安装界面"
            else -> readable(raw)
        }
        return FailureDecision(message, retryWithLegacy = !fatal, isVendorBlocked = blocked)
    }

    fun readable(msg: String?): String {
        val m = msg ?: return "系统安装器没有完成安装"
        return when {
            m.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") || m.contains("signatures do not match", true) -> "签名与已安装版本不一致，需要先卸载旧版"
            m.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE") -> "存储空间不足"
            m.contains("INSTALL_FAILED_VERSION_DOWNGRADE") -> "已安装更新的版本，不能降级"
            m.contains("INSTALL_FAILED_NO_MATCHING_ABIS") -> "这台设备的处理器不支持这个应用"
            m.contains("INSTALL_FAILED_OLDER_SDK") -> "系统版本太低"
            m.contains("INSTALL_FAILED_DEPRECATED_SDK_VERSION") -> "安装包目标系统过旧，需开启本机 ADB 安装"
            m.contains("INSTALL_PARSE_FAILED") -> "安装包已损坏"
            m.contains("aborted", true) || m.contains("User rejected", true) -> "在系统安装确认里选择了取消"
            else -> "系统安装失败：$m"
        }
    }
}
