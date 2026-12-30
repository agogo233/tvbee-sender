package app.tvbee.pages

import app.tvbee.ui.z
import app.tvbee.ui.roundClip
import app.tvbee.ui.tz
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import app.tvbee.MainActivity
import app.tvbee.Page
import app.tvbee.R
import app.tvbee.s
import app.tvbee.net.Api
import app.tvbee.net.Async
import app.tvbee.net.Prefs
import app.tvbee.overlays.CreateCodeOverlay
import app.tvbee.overlays.PushSheet
import app.tvbee.overlays.makeQrBitmap
import app.tvbee.ui.Looks
import app.tvbee.ui.PulseDot
import app.tvbee.ui.TvScrollView
import app.tvbee.ui.Ui
import app.tvbee.ui.W
import app.tvbee.ui.hbox
import app.tvbee.ui.inverts
import app.tvbee.ui.label
import app.tvbee.ui.look
import app.tvbee.ui.lp
import app.tvbee.ui.place
import app.tvbee.ui.tnum
import app.tvbee.ui.u
import app.tvbee.ui.vbox
import org.json.JSONObject

class PushPage(a: MainActivity) : Page(a) {
    override val root = FrameLayout(a).apply { clipChildren = false }
    private val codeText = a.label("— — —", 116, Ui.INK, W.LIGHT, 0.14f).tnum().apply {
        ellipsize = null; setHorizontallyScrolling(false); maxLines = 1; isSingleLine = true
    }
    private val underline = View(a).apply { background = Ui.round(Ui.BEE, 3) }
    private val meta = a.label("", 22, Ui.SUB).tnum()
    private val refreshBtn: View
    private val toggleBtnText = a.label("", 21, Ui.INK, W.MED)
    private val toggleBtn: View
    private val renameBtn: View
    private val createCodeBtn: View
    private val trustBox = a.vbox(12).apply { clipChildren = false; clipToPadding = false }
    private val blockedBox = a.vbox(12).apply { clipChildren = false; clipToPadding = false }
    private val laterBox = a.vbox(12).apply { clipChildren = false; clipToPadding = false }

    // Right QR card views
    private val netBadge = a.label("", 19, Ui.INK, W.MED).apply { gravity = Gravity.CENTER; setPadding(u(20), u(8), u(20), u(8)); ellipsize = null }
    private val qr = ImageView(a)
    private val qrPausedMask = a.label(s(R.string.push_paused_mask), 22, Ui.ON_INK, W.MED).apply {
        gravity = Gravity.CENTER; background = Ui.round(Ui.INK, 18); setPadding(u(24), u(14), u(24), u(14)); visibility = View.GONE
    }
    private val liveDot = PulseDot(a, Ui.BEE)
    private val liveText = a.label(s(R.string.push_live_waiting), 20, Ui.SUB, W.MED).apply { ellipsize = null }
    private val qrCap = a.label("", 21, Ui.INK, W.MED).apply { gravity = Gravity.CENTER }
    private val qrUrl = a.label("", 19, Ui.TER).tnum().apply { gravity = Gravity.CENTER }

    private var removeArmed: String? = null
    private var unblockArmed: String? = null
    private var connReset: Runnable? = null

    companion object {
        val TV_NAMES: List<String>
            get() = listOf(
                s(R.string.tv_name_living),
                s(R.string.tv_name_bedroom),
                s(R.string.tv_name_study),
                s(R.string.tv_name_parents),
                s(R.string.tv_name_theater)
            )
    }

    init {
        val left = a.vbox().apply {
            clipChildren = false; clipToPadding = false
            setPadding(u(12), u(12), u(20), u(80))
        }
        left.addView(a.label(s(R.string.push_title), 52, Ui.INK, W.LIGHT))

        val steps = a.vbox(12)
        listOf(
            s(R.string.push_step1),
            s(R.string.push_step2),
            s(R.string.push_step3)
        ).forEachIndexed { i, step ->
            steps.addView(a.hbox(16).apply {
                addView(a.label("${i + 1}", 17, Ui.SUB, W.MED).apply {
                    gravity = Gravity.CENTER; background = Ui.oval(Ui.FILL)
                }, lp(u(34), u(34)))
                addView(a.label(step, 22, Ui.SUB))
            })
        }
        left.addView(steps, lp().apply { topMargin = u(24) })

        left.addView(a.vbox().apply {
            addView(codeText, lp(u(760), -2))
            addView(underline, lp(u(500), u(6)).apply { topMargin = u(10) })
        }, lp().apply { topMargin = u(36) })

        refreshBtn = a.label(s(R.string.push_btn_refresh), 21, Ui.INK, W.MED).apply {
            setPadding(u(22), u(12), u(22), u(12))
            look(Looks.card(999, 1.05f, Ui.FILL))
            setOnClickListener { a.registerTv(refresh = true) { a.toast(s(R.string.push_toast_refreshed)) } }
        }
        toggleBtn = a.hbox().apply {
            setPadding(u(22), u(12), u(22), u(12)); addView(toggleBtnText)
            look(Looks.card(999, 1.05f, Ui.FILL))
            setOnClickListener {
                Prefs.pushEnabled = !Prefs.pushEnabled
                a.restartPushPolling()
                render()
                a.toast(if (Prefs.pushEnabled) s(R.string.push_toast_enabled) else s(R.string.push_toast_disabled))
            }
        }
        renameBtn = a.label(s(R.string.push_btn_rename), 21, Ui.INK, W.MED).apply {
            setPadding(u(22), u(12), u(22), u(12))
            look(Looks.card(999, 1.05f, Ui.FILL))
            setOnClickListener {
                val names = TV_NAMES
                val idx = names.indexOf(Prefs.tvName)
                Prefs.tvName = names[(idx + 1) % names.size]
                a.registerTv() { a.toast(s(R.string.push_toast_renamed, Prefs.tvName)) }
            }
        }
        createCodeBtn = a.label(s(R.string.push_btn_create_code), 21, Ui.BEE_DEEP, W.MED).apply {
            setPadding(u(22), u(12), u(22), u(12))
            look(Looks.card(999, 1.05f, Ui.BEE_TINT))
            setOnClickListener { a.open(CreateCodeOverlay(a)) }
        }
        left.addView(meta, lp().apply { topMargin = u(16) })
        left.addView(a.hbox(14).apply {
            clipChildren = false; clipToPadding = false; setPadding(0, u(10), u(16), u(10))
            addView(refreshBtn); addView(toggleBtn); addView(renameBtn); addView(createCodeBtn)
        }, lp().apply { topMargin = u(4) })

        left.addView(trustBox, lp(-1, -2).apply { topMargin = u(22) })
        left.addView(blockedBox, lp(-1, -2).apply { topMargin = u(18) })
        left.addView(laterBox, lp(-1, -2).apply { topMargin = u(20) })

        val scroll = TvScrollView(a, topSafePx = 28, bottomSafePx = 64).apply { addView(left) }
        root.place(scroll, Ui.MX - 12, 196, u(1000), u(830))

        // Right elevated QR card
        val qrFrame = FrameLayout(a).apply {
            addView(qr, FrameLayout.LayoutParams(u(340), u(340), Gravity.CENTER))
            addView(qrPausedMask, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        val liveBar = a.hbox(10).apply {
            gravity = Gravity.CENTER
            background = Ui.round(Ui.BG, 999); setPadding(u(18), u(9), u(20), u(9))
            addView(liveDot, lp(u(16), u(16)))
            addView(liveText)
        }
        val card = a.vbox(16, Gravity.CENTER_HORIZONTAL).apply {
            background = Ui.round(Ui.PLATE, 36)
            setPadding(u(40), u(32), u(40), u(32))
            addView(netBadge, lp(-2, -2))
            addView(qrFrame, lp(u(340), u(340)))
            addView(liveBar, lp(-2, -2).apply { topMargin = u(4) })
            addView(qrCap, lp(-1, -2))
            addView(qrUrl, lp(-1, -2))
        }
        root.place(card, 1920 - Ui.MX - 520, 212, u(520))
    }

    override fun first(): View? = refreshBtn

    override fun onShow() {
        if (a.pushCode == null) a.registerTv() else render()
    }

    /** Triggered in real time when a phone opens /p/<code> and verifies this TV. */
    fun onPhoneConnected() {
        liveDot.setState(Ui.GREEN, true)
        liveText.text = s(R.string.push_live_connected)
        liveText.setTextColor(Ui.GREEN)
        Async.cancel(connReset)
        connReset = Async.later(45000) { updateLiveStatus() }
        if (root.visibility == View.VISIBLE) a.toast(s(R.string.push_live_connected_toast))
    }

    private fun updateLiveStatus() {
        val enabled = Prefs.pushEnabled
        when {
            !enabled -> {
                liveDot.setState(Ui.TER, false)
                liveText.text = s(R.string.push_live_paused)
                liveText.setTextColor(Ui.TER)
            }
            a.serverOk == false -> {
                liveDot.setState(Ui.RED, false)
                liveText.text = s(R.string.push_live_offline)
                liveText.setTextColor(Ui.RED)
            }
            System.currentTimeMillis() - a.phoneConnectedAt < 45000 -> {
                liveDot.setState(Ui.GREEN, true)
                liveText.text = s(R.string.push_live_connected)
                liveText.setTextColor(Ui.GREEN)
            }
            else -> {
                liveDot.setState(Ui.BEE, true)
                liveText.text = s(R.string.push_live_waiting)
                liveText.setTextColor(Ui.SUB)
            }
        }
    }

    fun render() {
        val enabled = Prefs.pushEnabled
        toggleBtnText.text = if (enabled) s(R.string.push_btn_on) else s(R.string.push_btn_off)
        toggleBtnText.setTextColor(if (enabled) Ui.GREEN else Ui.RED)
        qr.alpha = if (enabled) 1f else 0.2f
        qrPausedMask.visibility = if (enabled) View.GONE else View.VISIBLE

        val code = a.pushCode
        if (code == null) {
            codeText.text = "— — —"
            meta.text = if (a.serverOk == false) s(R.string.push_err_server, Prefs.server) else s(R.string.push_fetching_code)
            netBadge.text = s(R.string.push_badge_connecting)
            netBadge.background = Ui.round(Ui.FILL, 999); netBadge.setTextColor(Ui.SUB)
            qr.setImageDrawable(null); qrCap.text = ""; qrUrl.text = ""
        } else {
            codeText.text = code.substring(0, 3) + " " + code.substring(3)
            underline.layoutParams.width = codeText.paint.measureText(codeText.text.toString()).toInt()
            underline.requestLayout()
            val days = ((a.pushExpiresAt - System.currentTimeMillis()) / 86400000L).coerceAtLeast(0) + 1
            meta.text = s(R.string.push_meta_days, days)
            val url = a.pushUrl ?: ""
            val cleanUrl = url.removePrefix("http://").removePrefix("https://")
            val isLan = cleanUrl.startsWith("192.168.") || cleanUrl.startsWith("10.") || cleanUrl.startsWith("172.") || cleanUrl.startsWith("127.")
            netBadge.text = if (isLan) s(R.string.push_badge_lan) else s(R.string.push_badge_remote)
            netBadge.background = Ui.round(if (isLan) Ui.BEE_TINT else Ui.GREEN_SOFT, 999)
            netBadge.setTextColor(if (isLan) Ui.INK else Ui.GREEN)
            qrUrl.text = cleanUrl
            qrCap.text = s(R.string.push_qr_cap, Prefs.tvName)
            Async.run({ makeQrBitmap(url, Ui.u(340)) }) { r -> r.getOrNull()?.let { qr.setImageBitmap(it) } }
        }
        updateLiveStatus()
        renderTrusted()
        renderBlocked()
        renderLater()
    }

    private fun renderTrusted() {
        trustBox.removeAllViews()
        trustBox.addView(a.label(s(R.string.push_trusted_head, a.trusted.size), 22, Ui.INK, W.MED))
        if (a.trusted.isEmpty()) {
            trustBox.addView(a.label(s(R.string.push_trusted_empty), 20, Ui.TER))
            return
        }
        val row = a.hbox(12).apply { clipChildren = false; clipToPadding = false; setPadding(0, u(4), u(16), u(8)) }
        for (t in a.trusted) {
            val id = t.optString("deviceId"); val name = t.optString("name")
            val lbl = a.label(if (removeArmed == id) s(R.string.push_trusted_remove_confirm, name) else "✓ $name", 21, if (removeArmed == id) Ui.RED else Ui.INK, W.MED)
            row.addView(a.hbox().apply {
                setPadding(u(20), u(11), u(20), u(11)); addView(lbl)
                look(Looks.card(16, 1.05f) { f ->
                    if (!f && removeArmed == id) { removeArmed = null; lbl.text = "✓ $name"; lbl.setTextColor(Ui.INK) }
                })
                setOnClickListener {
                    if (removeArmed == id) {
                        Async.run({ Api.post("/api/tv/${Prefs.tvId}/trusted", JSONObject().put("remove", id)) }) { r ->
                            r.onSuccess { removeArmed = null; a.registerTv(); a.toast(s(R.string.push_trusted_removed, name)) }
                        }
                    } else {
                        removeArmed = id
                        lbl.text = s(R.string.push_trusted_remove_confirm, name)
                        lbl.setTextColor(Ui.RED)
                    }
                }
            })
        }
        trustBox.addView(row)
    }

    private fun renderBlocked() {
        blockedBox.removeAllViews()
        if (a.blocked.isEmpty()) return
        blockedBox.addView(a.label(s(R.string.push_blocked_head, a.blocked.size), 21, Ui.SUB, W.MED))
        val row = a.hbox(12).apply { clipChildren = false; clipToPadding = false; setPadding(0, u(4), u(16), u(8)) }
        for (b in a.blocked) {
            val id = b.optString("deviceId"); val name = b.optString("name", s(R.string.push_blocked_default))
            val lbl = a.label(if (unblockArmed == id) s(R.string.push_blocked_unblock_confirm) else "⊘ $name", 20, Ui.RED, W.MED)
            row.addView(a.hbox().apply {
                setPadding(u(18), u(10), u(18), u(10)); addView(lbl)
                look(Looks.card(16, 1.05f, Ui.RED_SOFT) { f ->
                    if (!f && unblockArmed == id) { unblockArmed = null; lbl.text = "⊘ $name"; lbl.setTextColor(Ui.RED) }
                })
                setOnClickListener {
                    if (unblockArmed == id) {
                        Async.run({ Api.post("/api/tv/${Prefs.tvId}/blocked", JSONObject().put("unblock", id)) }) { r ->
                            r.onSuccess { unblockArmed = null; a.registerTv(); a.toast(s(R.string.push_blocked_unblocked, name)) }
                        }
                    } else {
                        unblockArmed = id
                        lbl.text = s(R.string.push_blocked_unblock_confirm)
                        lbl.setTextColor(Ui.INK)
                    }
                }
            })
        }
        blockedBox.addView(row)
    }

    private fun renderLater() {
        laterBox.removeAllViews()
        a.refreshBadges()
        if (a.deferred.isEmpty()) return
        laterBox.addView(a.label(s(R.string.push_later_head, a.deferred.size), 22, Ui.INK, W.MED))
        for (ev in a.deferred.toList()) {
            val appName = ev.optJSONObject("app")?.optString("name") ?: ""
            val who = ev.optJSONObject("from")?.optString("name") ?: ""
            val acceptText = a.label(s(R.string.push_later_accept), 21, Ui.INK, W.BOLD)
            val rejectText = a.label(s(R.string.push_sheet_reject), 21, Ui.INK, W.MED)
            laterBox.addView(a.hbox(14).apply {
                clipChildren = false; clipToPadding = false
                background = Ui.round(Ui.SURFACE, 24, Ui.BORDER, 1); setPadding(u(24), u(16), u(16), u(16))
                addView(a.label(s(R.string.push_later_item, who, appName), 23, Ui.INK, W.MED), lp(0, -2, 1f))
                addView(a.hbox().apply {
                    setPadding(u(22), u(11), u(22), u(11)); addView(acceptText)
                    look(Looks.primary(999, 1.07f))
                    setOnClickListener { a.deferred.remove(ev); PushSheet.accept(a, ev, false, show = true); renderLater() }
                })
                addView(a.hbox().apply {
                    setPadding(u(22), u(11), u(22), u(11)); addView(rejectText)
                    look(Looks.onWhite(999, Ui.FILL, 1.06f, rejectText.inverts(Ui.INK, Ui.ON_INK)))
                    setOnClickListener {
                        a.deferred.remove(ev)
                        Api.postQuietly("/api/push/${ev.optString("id")}/respond", JSONObject().put("action", "reject"))
                        renderLater(); a.focusPage()
                    }
                })
            }, lp(-1, -2))
        }
    }
}
