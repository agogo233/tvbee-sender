package app.tvbee.overlays

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.tvbee.MainActivity
import app.tvbee.Overlay
import app.tvbee.R
import app.tvbee.Tab
import app.tvbee.s
import app.tvbee.install.InstallManager
import app.tvbee.install.Task
import app.tvbee.ui.Looks
import app.tvbee.ui.Ui
import app.tvbee.ui.W
import app.tvbee.ui.hbox
import app.tvbee.ui.inverts
import app.tvbee.ui.label
import app.tvbee.ui.look
import app.tvbee.ui.lp
import app.tvbee.ui.u
import app.tvbee.ui.vbox
import app.tvbee.ui.z

/**
 * Shown before an install that would fail: the TV allows neither silent install (ADB) nor installs
 * from TVBee. One switch to flip in system settings; when the person comes back with it on, the
 * install starts by itself. Nothing is downloaded first, so a new TV never sees "0 of 4 installed".
 */
class PermissionGate(a: MainActivity, private val pending: List<Task>) : Overlay(a) {
    override val isModal = true
    override val root = FrameLayout(a).apply { setBackgroundColor(Ui.SCRIM) }
    private lateinit var go: View
    private var wentToSettings = false

    init {
        val newApi = Build.VERSION.SDK_INT >= 26
        val sheet = a.vbox().apply {
            background = Ui.round(Ui.PLATE, 44)
            setPadding(u(56), u(48), u(56), u(44))
            z(Ui.uf(48))
            clipChildren = false; clipToPadding = false
        }
        sheet.addView(a.label(s(R.string.perm_gate_eyebrow), 21, Ui.TER, W.MED))
        sheet.addView(a.label(s(R.string.perm_gate_title), 44, Ui.INK, W.MED), lp().apply { topMargin = u(12) })
        val what = if (pending.size == 1) s(R.string.perm_gate_what_one, pending[0].title) else s(R.string.perm_gate_what_many, pending.size)
        sheet.addView(a.label(s(R.string.perm_gate_body, what), 24, Ui.SUB).apply {
            maxLines = 3; ellipsize = null; setLineSpacing(0f, 1.3f)
        }, lp(-1, -2).apply { topMargin = u(18) })

        // The path, as three steps the person will see on screen.
        val steps = if (newApi) listOf(s(R.string.perm_gate_step1_new), s(R.string.perm_gate_step2_new), s(R.string.perm_gate_step3_new))
            else listOf(s(R.string.perm_gate_step1_old), s(R.string.perm_gate_step2_old), s(R.string.perm_gate_step3_old))
        val row = a.hbox(14).apply { setPadding(0, u(30), 0, u(6)) }
        steps.forEachIndexed { i, st ->
            row.addView(a.hbox(14).apply {
                background = Ui.round(Ui.FILL, 18); setPadding(u(20), u(16), u(24), u(16))
                addView(a.label("${i + 1}", 22, Ui.ON_BEE, W.BOLD).apply {
                    gravity = Gravity.CENTER; background = Ui.oval(Ui.BEE)
                }, lp(u(38), u(38)))
                addView(a.label(st, 23, Ui.INK, W.MED))
            }, lp(0, -2, 1f))
        }
        sheet.addView(row, lp(-1, -2))

        val goText = a.label(s(R.string.perm_gate_go), 26, Ui.INK, W.MED)
        go = a.hbox().apply {
            gravity = Gravity.CENTER; addView(goText)
            look(Looks.primary(22, 1.05f))
            setOnClickListener { openSettings() }
        }
        val laterText = a.label(s(R.string.perm_gate_later), 24, Ui.SUB, W.MED)
        val later = a.hbox().apply {
            gravity = Gravity.CENTER; addView(laterText)
            look(Looks.onWhite(22, Ui.FILL, 1.04f, laterText.inverts(Ui.SUB, Ui.ON_INK)))
            setOnClickListener { a.close(this@PermissionGate) }
        }
        sheet.addView(a.hbox(16).apply {
            clipChildren = false; clipToPadding = false
            addView(go, lp(0, u(80), 1.6f))
            addView(later, lp(0, u(80), 1f))
        }, lp(-1, -2).apply { topMargin = u(30) })

        val silentText = a.label(s(R.string.perm_gate_adb_tip), 21, Ui.TER)
        sheet.addView(a.hbox().apply {
            gravity = Gravity.CENTER; setPadding(u(18), u(12), u(18), u(12)); addView(silentText)
            look(Looks.onWhite(16, 0, 1.03f, silentText.inverts(Ui.TER, Ui.ON_INK)))
            setOnClickListener { a.close(this@PermissionGate); a.select(Tab.SETTINGS, focusPage = true) }
        }, lp(-2, -2).apply { topMargin = u(18); gravity = Gravity.CENTER_HORIZONTAL })

        root.addView(sheet, FrameLayout.LayoutParams(u(980), -2, Gravity.CENTER))
        sheet.translationY = Ui.uf(30); sheet.alpha = 0f
        sheet.animate().translationY(0f).alpha(1f).setDuration(240).start()
    }

    override fun first(): View = go

    private fun openSettings() {
        wentToSettings = true
        val ok = if (Build.VERSION.SDK_INT >= 26)
            runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))) }.isSuccess
        else runCatching { a.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }.isSuccess
        if (!ok && !runCatching { a.startActivity(Intent(Settings.ACTION_SETTINGS)) }.isSuccess) {
            a.toast(s(R.string.perm_gate_cant_open))
        }
    }

    override fun onResume() {
        if (!InstallManager.canInstallNow()) {
            if (wentToSettings) a.toast(s(R.string.perm_gate_still_off), 4200)
            return
        }
        a.close(this)
        a.toast(if (pending.size == 1) s(R.string.perm_gate_resumed_one, pending[0].title) else s(R.string.perm_gate_resumed_many, pending.size))
        a.install(pending)
    }
}
