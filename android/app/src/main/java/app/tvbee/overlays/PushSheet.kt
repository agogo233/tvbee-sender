package app.tvbee.overlays

import app.tvbee.ui.z
import app.tvbee.ui.roundClip
import app.tvbee.ui.tz
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import app.tvbee.MainActivity
import app.tvbee.Overlay
import app.tvbee.R
import app.tvbee.Tab
import app.tvbee.s
import app.tvbee.install.InstallManager
import app.tvbee.install.Task
import app.tvbee.net.Api
import app.tvbee.net.AppInfo
import app.tvbee.net.Async
import app.tvbee.net.Icons
import app.tvbee.pages.PushPage
import app.tvbee.ui.Looks
import app.tvbee.ui.ProgressBarView
import app.tvbee.ui.SwitchView
import app.tvbee.ui.Ui
import app.tvbee.ui.W
import app.tvbee.ui.hbox
import app.tvbee.ui.inverts
import app.tvbee.ui.label
import app.tvbee.ui.look
import app.tvbee.ui.lp
import app.tvbee.ui.mb
import app.tvbee.ui.tnum
import app.tvbee.ui.u
import app.tvbee.ui.vbox
import org.json.JSONObject

/**
 * Translucent modal confirmation sheet for incoming remote pushes.
 * Features a 60s animated honey countdown bar, prominent trust toggle above actions,
 * and clear visual separation between primary accept, neutral reject, and destructive block.
 */
class PushSheet(a: MainActivity, private val ev: JSONObject) : Overlay(a) {
    override val isModal = true
    override val root = FrameLayout(a).apply { setBackgroundColor(Ui.SCRIM) }

    private val app = AppInfo.from(ev.getJSONObject("app"))
    private val from = ev.optJSONObject("from") ?: JSONObject()
    private var trust = false
    private val countdownBar = ProgressBarView(a, Ui.FILL, Ui.BEE)
    private val countdown = a.label("", 19, Ui.TER).tnum()
    private var left = 60
    private var tick: Runnable? = null
    private var answered = false
    private lateinit var acceptBtn: View

    init {
        val sheet = a.vbox().apply {
            background = Ui.round(Ui.PLATE, 46, Ui.BORDER, 1)
            setPadding(u(48), u(38), u(48), u(36))
            z(Ui.uf(48))
            clipChildren = false; clipToPadding = false
        }

        // Sleek top countdown bar visible from 3 meters away
        countdownBar.set(1f, false)
        sheet.addView(countdownBar, lp(-1, u(6)).apply { bottomMargin = u(24) })

        sheet.addView(a.label(s(R.string.push_sheet_eyebrow), 21, Ui.TER, W.MED))
        val name = from.optString("name", s(R.string.push_sheet_default_phone))
        sheet.addView(a.hbox(18).apply {
            addView(a.label(name.take(1), 28, Ui.INK, W.BOLD).apply {
                gravity = Gravity.CENTER; background = Ui.oval(Ui.BEE)
            }, lp(u(64), u(64)))
            addView(a.vbox(4).apply {
                addView(a.label(name, 31, Ui.INK, W.MED))
                addView(a.label(s(R.string.push_sheet_request), 20, Ui.SUB))
            })
        }, lp().apply { topMargin = u(18) })

        // App preview box
        val iv = ImageView(a).apply {
            roundClip()
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = Ui.round(Ui.ICON_BG, 22); z(Ui.uf(4))
        }
        Icons.load(app) { iv.setImageDrawable(it) }
        sheet.addView(a.hbox(22).apply {
            background = Ui.round(Ui.BG, 26); setPadding(u(22), u(20), u(22), u(20))
            addView(iv, lp(u(82), u(82)))
            addView(a.vbox(6).apply {
                addView(a.label(app.name, 28, Ui.INK, W.MED))
                addView(a.label("${mb(app.size)} · ${if (app.temp) s(R.string.push_sheet_temp_apk) else s(R.string.push_sheet_lib_apk, app.versionName)}", 20, Ui.SUB).tnum())
                addView(a.label(
                    if (app.temp) s(R.string.push_sheet_unreviewed) else s(R.string.push_sheet_reviewed),
                    19, if (app.temp) Ui.BEE_DEEP else Ui.GREEN, W.MED
                ))
            }, lp(0, -2, 1f))
        }, lp(-1, -2).apply { topMargin = u(24) })

        // Trust switch placed BEFORE action buttons so users actually see & toggle it before confirming
        val sw = SwitchView(a)
        val swText = a.label(s(R.string.push_sheet_trust_toggle, name), 22, Ui.INK, W.MED)
        sheet.addView(a.hbox(16).apply {
            setPadding(u(20), u(14), u(20), u(14))
            addView(swText, lp(0, -2, 1f)); addView(sw, lp(u(76), u(44)))
            look(Looks.onWhite(20, Ui.BG, 1.03f, swText.inverts(Ui.INK, Ui.ON_INK)))
            setOnClickListener { trust = !trust; sw.on = trust }
        }, lp(-1, -2).apply { topMargin = u(22) })

        // Primary & Secondary actions in a balanced horizontal row
        val primaryText = a.label(s(R.string.push_sheet_accept), 26, Ui.INK, W.BOLD)
        acceptBtn = a.hbox().apply {
            gravity = Gravity.CENTER; addView(primaryText)
            look(Looks.primary(22, 1.05f))
            setOnClickListener { respond("accept") }
        }
        val rejectText = a.label(s(R.string.push_sheet_reject), 25, Ui.INK, W.MED)
        val rejectBtn = a.hbox().apply {
            gravity = Gravity.CENTER; addView(rejectText)
            look(Looks.onWhite(22, Ui.FILL, 1.04f, rejectText.inverts(Ui.INK, Ui.ON_INK)))
            setOnClickListener { respond("reject") }
        }
        sheet.addView(a.hbox(16).apply {
            clipChildren = false; clipToPadding = false
            addView(acceptBtn, lp(0, u(78), 1.6f))
            addView(rejectBtn, lp(0, u(78), 1f))
        }, lp(-1, -2).apply { topMargin = u(22) })

        // Destructive block button clearly separated below to prevent accidental blocking by elders
        sheet.addView(View(a).apply { setBackgroundColor(Ui.LINE) }, lp(-1, 1).apply { topMargin = u(20); bottomMargin = u(10) })
        val blockText = a.label(s(R.string.push_sheet_block), 21, Ui.RED, W.MED)
        val blockBtn = a.hbox().apply {
            gravity = Gravity.CENTER; addView(blockText)
            look(Looks.danger(18, 0, 1.03f, blockText.inverts(Ui.RED, Ui.WHITE)))
            setOnClickListener { respond("block") }
        }
        sheet.addView(blockBtn, lp(-1, u(60)))

        sheet.addView(countdown, lp().apply { topMargin = u(10); gravity = Gravity.CENTER_HORIZONTAL })

        root.addView(sheet, FrameLayout.LayoutParams(u(840), -2, Gravity.CENTER))
        sheet.translationY = Ui.uf(36); sheet.scaleX = 0.96f; sheet.scaleY = 0.96f
        sheet.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(240).start()
        startCountdown()
    }

    override fun first(): View = acceptBtn
    override fun onBack(): Boolean { respond("later"); return true }
    override fun onClosed() { Async.cancel(tick) }

    private fun startCountdown() {
        countdownBar.set(left / 60f, animate = left < 60)
        countdown.text = s(R.string.push_sheet_countdown, left)
        tick = Async.later(1000) {
            left--
            if (left <= 0) respond("later") else startCountdown()
        }
    }

    private fun respond(action: String) {
        if (answered) return
        answered = true
        Async.cancel(tick)
        val id = ev.optString("id")
        Api.postQuietly("/api/push/$id/respond", JSONObject().put("action", action).put("trust", trust))
        a.close(this)
        when (action) {
            "accept" -> {
                enqueue(a, ev, show = true)
                if (trust) { a.toast(s(R.string.push_sheet_trusted_toast, from.optString("name"))); Async.later(600) { a.registerTv() } }
            }
            "block" -> {
                a.toast(s(R.string.push_sheet_blocked_toast, from.optString("name")))
                Async.later(500) { a.registerTv() }
            }
            "reject" -> a.toast(s(R.string.push_sheet_rejected_toast))
            "later" -> {
                a.deferred += ev
                a.toast(s(R.string.push_sheet_later_toast))
                (a.pages[Tab.PUSH] as? PushPage)?.render()
                a.refreshBadges()
            }
        }
    }

    companion object {
        private fun enqueue(a: MainActivity, ev: JSONObject, show: Boolean = false) {
            val app = AppInfo.from(ev.getJSONObject("app"))
            val who = ev.optJSONObject("from")?.optString("name") ?: s(R.string.push_sheet_default_phone_short)
            a.install(listOf(Task(app, null, app.name, s(R.string.push_source_from, who), pushId = ev.optString("id"))), show)
        }
        /** Trusted devices skip the confirmation sheet. */
        fun accept(a: MainActivity, ev: JSONObject, trust: Boolean, show: Boolean = false) {
            Api.postQuietly("/api/push/${ev.optString("id")}/respond", JSONObject().put("action", "accept").put("trust", trust))
            enqueue(a, ev, show)
        }
    }
}
