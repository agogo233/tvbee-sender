package app.tvbee.pages

import app.tvbee.net.Pm
import app.tvbee.ui.z
import app.tvbee.ui.roundClip
import app.tvbee.ui.tz
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.tvbee.BuildConfig
import app.tvbee.MainActivity
import app.tvbee.Overlay
import app.tvbee.Page
import app.tvbee.R
import app.tvbee.s
import app.tvbee.install.InstallManager
import app.tvbee.install.InstallerCompat
import app.tvbee.net.Async
import app.tvbee.net.Prefs
import app.tvbee.overlays.UpdateOverlay
import app.tvbee.update.UpdateManager
import app.tvbee.ui.Looks
import app.tvbee.ui.SwitchView
import app.tvbee.ui.TvScrollView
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
import app.tvbee.ui.place
import app.tvbee.ui.tint
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File

/**
 * Settings, tvOS style: a short list of categories on the left, the chosen category's options on the right.
 * Every option is the same row: title + one line of explanation on the left, state / switch / value on the right.
 */
class SettingsPage(a: MainActivity) : Page(a) {
    override val root = FrameLayout(a).apply { clipChildren = false }

    private enum class Cat(val titleRes: Int) {
        INSTALL(R.string.settings_cat_install),
        DISPLAY(R.string.settings_cat_display),
        STORAGE(R.string.settings_cat_storage),
        DEVICE(R.string.settings_cat_device),
        ABOUT(R.string.settings_cat_about);
        val title: String get() = s(titleRes)
    }

    private var current = Cat.INSTALL
    private val catRows = mutableMapOf<Cat, LinearLayout>()
    private val catSubs = mutableMapOf<Cat, TextView>()
    private var aboutDot: View? = null
    private val panelHead = a.label("", 40, Ui.INK, W.LIGHT)
    private val panelSub = a.label("", 21, Ui.TER)
    private val list = a.vbox(12).apply { clipChildren = false; clipToPadding = false; setPadding(u(24), u(8), u(24), u(40)) }
    private var diagQrKey: String? = null
    private var diagQrBmp: Bitmap? = null
    private var cacheText = s(R.string.settings_calc_cache)
    private var rebuildingPanel = false
    private val listener = { if (root.visibility == View.VISIBLE) { refreshSummaries(); if (current == Cat.INSTALL) renderPanel(keepFocus = true) } }

    companion object {
        const val LEFT_W = 400
        const val GAP = 96
        const val LIST_Y = 330
    }

    init {
        root.place(a.label(s(R.string.tab_settings), 52, Ui.INK, W.LIGHT), Ui.MX, Ui.TOP - 44)

        // Left: categories
        val cats = a.vbox(6).apply { clipChildren = false; clipToPadding = false }
        for (c in Cat.values()) {
            val sub = a.label("", 19, Ui.TER).tnum()
            val titleView: View = if (c == Cat.ABOUT) {
                val dot = View(a).apply {
                    background = Ui.oval(Ui.RED)
                    visibility = View.GONE
                }
                aboutDot = dot
                a.hbox(10).apply {
                    addView(a.label(c.title, 26, Ui.INK, W.MED))
                    addView(dot, lp(u(10), u(10)))
                }
            } else {
                a.label(c.title, 26, Ui.INK, W.MED)
            }
            val row = a.vbox(4).apply {
                setPadding(u(28), u(18), u(28), u(18))
                addView(titleView)
                addView(sub)
            }
            row.look(app.tvbee.ui.Look(
                { if (c == current) Ui.round(Ui.PLATE, 22) else null },
                { Ui.round(Ui.INK, 22) },
                1.03f, 12
                , onChange = { f -> if (f && !rebuildingPanel && current != c) select(c) }))
            row.setOnClickListener { firstIn(list)?.requestFocus() }
            catRows[c] = row; catSubs[c] = sub
            cats.addView(row, lp(-1, -2))
        }
        root.place(cats, Ui.MX - 28, LIST_Y - 18, u(LEFT_W))

        // Right: the chosen category
        val px = Ui.MX + LEFT_W + GAP
        root.place(a.vbox(8).apply { addView(panelHead); addView(panelSub) }, px, LIST_Y - 14, u(1920 - Ui.MX - px))
        val scroll = TvScrollView(a, topSafePx = 30, bottomSafePx = 60).apply { addView(list) }
        root.place(scroll, px - 24, LIST_Y + 86, u(1920 - Ui.MX - px + 48), u(1080 - LIST_Y - 86 - 40))

        refreshSummaries()
        renderPanel()
        InstallManager.listen(listener)
    }

    override fun first(): View? = catRows[current]

    override fun onKey(keyCode: Int, e: android.view.KeyEvent): Boolean {
        val f = a.currentFocus ?: return false
        val inCats = catRows.values.any { it === f }
        val inList = isInside(f, list)
        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && inCats) { firstIn(list)?.requestFocus(); return true }
        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT && inList) { catRows[current]?.requestFocus(); return true }
        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && inList) return true
        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP && inList && f === firstIn(list)) { a.focusTab(); return true }
        return false
    }

    override fun onShow() {
        if (root.visibility != View.VISIBLE) return
        InstallManager.probeAdb()
        refreshCache()
        refreshSummaries()
        renderPanel(keepFocus = true)
    }

    fun onUpdateStateChanged() {
        refreshSummaries()
        if (root.visibility == View.VISIBLE && current == Cat.ABOUT) {
            renderPanel(keepFocus = true)
        }
    }

    private fun isInside(v: View, parent: View): Boolean {
        var cur: Any? = v
        while (cur is View) { if (cur === parent) return true; cur = cur.parent }
        return false
    }

    private fun firstIn(v: View): View? {
        if (v.isFocusable && v.isShown) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) firstIn(v.getChildAt(i))?.let { return it }
        return null
    }

    /** Opens a category by name (after the screen was rebuilt for a new palette). */
    fun showCategory(name: String) {
        val c = Cat.values().firstOrNull { it.name == name } ?: return
        select(c); catRows[c]?.post { catRows[c]?.requestFocus() }
    }

    val categoryName get() = current.name

    private fun select(c: Cat) {
        val old = current
        current = c
        catRows[old]?.let { if (!it.isFocused) it.background = null }
        renderPanel()
    }

    // ---------------- summaries on the left ----------------
    private fun refreshSummaries() {
        catSubs[Cat.INSTALL]?.text = when (InstallManager.adbState) {
            InstallManager.AdbState.READY -> s(R.string.adb_ready)
            InstallManager.AdbState.NEEDS_APPROVAL -> s(R.string.settings_adb_pending_sub)
            InstallManager.AdbState.UNAVAILABLE -> if (InstallManager.systemInstallerAllowed()) s(R.string.settings_use_sys_sub) else s(R.string.settings_need_install_sub)
            else -> s(R.string.settings_detecting_sub)
        }
        catSubs[Cat.DISPLAY]?.text = s(
            R.string.settings_display_sub,
            if (Ui.dark) s(R.string.settings_theme_dark) else s(R.string.settings_theme_light),
            Prefs.overscan,
            if (Prefs.soundEnabled) s(R.string.settings_sound_on) else s(R.string.settings_sound_off)
        )
        catSubs[Cat.STORAGE]?.text = s(R.string.settings_storage_avail, mb(StatFs(Environment.getDataDirectory().path).availableBytes))
        catSubs[Cat.DEVICE]?.text = Prefs.tvName
        val upd = UpdateManager.latest?.takeIf { UpdateManager.hasUpdate() }
        aboutDot?.visibility = if (UpdateManager.shouldShowBadge()) View.VISIBLE else View.GONE
        catSubs[Cat.ABOUT]?.text = when {
            upd != null && UpdateManager.isSkipped(upd) -> s(R.string.settings_about_skipped, BuildConfig.VERSION_NAME, upd.versionName)
            upd != null -> s(R.string.settings_about_new, upd.versionName)
            else -> s(R.string.settings_about_ver, BuildConfig.VERSION_NAME)
        }
    }

    // ---------------- right panel ----------------
    private fun renderPanel(keepFocus: Boolean = false) {
        val focusIdx = if (keepFocus) (0 until list.childCount).indexOfFirst { list.getChildAt(it).hasFocus() } else -1
        rebuildingPanel = true
        try {
            list.removeAllViews()
            when (current) {
                Cat.INSTALL -> install()
                Cat.DISPLAY -> display()
                Cat.STORAGE -> storage()
                Cat.DEVICE -> device()
                Cat.ABOUT -> about()
            }
            if (focusIdx >= 0) (list.getChildAt(focusIdx.coerceAtMost(list.childCount - 1))?.let { firstIn(it) } ?: firstIn(list))?.requestFocus()
        } finally {
            rebuildingPanel = false
        }
    }

    private fun head(title: String, sub: String) { panelHead.text = title; panelSub.text = sub }

    /** The one row used everywhere on this page. trailing: a value / state label, a switch, or nothing. */
    private fun row(title: String, sub: String, trailing: View?, click: (() -> Unit)?): View =
        row(title, sub, trailing, false, click)

    private fun row(title: String, sub: String, trailing: View?, redDot: Boolean, click: (() -> Unit)?): View {
        val titleView: View = if (redDot) {
            a.hbox(10).apply {
                addView(a.label(title, 25, Ui.INK, W.MED))
                addView(View(a).apply { background = Ui.oval(Ui.RED) }, lp(u(10), u(10)))
            }
        } else {
            a.label(title, 25, Ui.INK, W.MED)
        }
        val r = a.hbox(24).apply {
            setPadding(u(32), u(22), u(32), u(22))
            addView(a.vbox(6).apply {
                addView(titleView)
                addView(a.label(sub, 19, Ui.TER).apply { maxLines = 2; ellipsize = null })
            }, lp(0, -2, 1f))
            if (trailing != null) addView(trailing)
        }
        if (click != null) {
            r.look(Looks.card(22, 1.02f, Ui.PLATE))
            r.setOnClickListener { click() }
        } else {
            r.background = null
        }
        list.addView(r, lp(-1, -2))
        return r
    }

    private fun value(text: String, color: Int = Ui.SUB) = a.label(text, 22, color).tnum()

    private fun sw(on: Boolean) = SwitchView(a).apply { this.on = on; layoutParams = lp(u(76), u(44)) }

    private fun install() {
        head(s(R.string.settings_cat_install), s(R.string.settings_install_sub))
        val adb = InstallManager.adbState
        row(s(R.string.settings_adb_title),
            when (adb) {
                InstallManager.AdbState.READY -> s(R.string.settings_adb_desc_ready)
                InstallManager.AdbState.NEEDS_APPROVAL -> s(R.string.settings_adb_desc_approval)
                InstallManager.AdbState.UNAVAILABLE -> s(R.string.settings_adb_desc_unavail)
                else -> s(R.string.settings_adb_desc_unknown)
            },
            when (adb) {
                InstallManager.AdbState.READY -> value(s(R.string.settings_adb_val_ready), Ui.GREEN)
                InstallManager.AdbState.NEEDS_APPROVAL -> value(s(R.string.settings_adb_val_approve), Ui.BEE_DEEP)
                InstallManager.AdbState.UNAVAILABLE -> value(s(R.string.settings_adb_val_guide), Ui.BEE_DEEP)
                else -> value(s(R.string.adb_unknown), Ui.TER)
            }
        ) {
            when (adb) {
                InstallManager.AdbState.NEEDS_APPROVAL -> {
                    a.toast(s(R.string.settings_adb_toast_allow), 6000)
                    InstallManager.authorizeAdb(onDialog = {}) { ok, err ->
                        a.toast(if (ok) s(R.string.settings_adb_toast_done) else err ?: s(R.string.settings_adb_toast_denied))
                    }
                }
                InstallManager.AdbState.UNAVAILABLE -> a.open(AdbGuideOverlay(a))
                else -> InstallManager.probeAdb { st -> a.toast(if (st == InstallManager.AdbState.READY) s(R.string.settings_adb_toast_ok) else s(R.string.settings_adb_toast_none)) }
            }
        }
        val sys = InstallManager.systemInstallerAllowed()
        row(s(R.string.channel_system), if (sys) s(R.string.settings_sys_desc_allowed) else s(R.string.settings_sys_desc_denied),
            if (sys) value(s(R.string.settings_sys_val_allowed), Ui.GREEN) else value(s(R.string.settings_sys_val_open), Ui.BEE_DEEP)
        ) {
            if (Build.VERSION.SDK_INT >= 26) runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))) }
            else runCatching { a.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }.onFailure { a.toast(s(R.string.install_toast_find_unknown_legacy)) }
        }
        if (Build.VERSION.SDK_INT >= 21) {
            row(s(R.string.settings_compat_title), InstallerCompat.modeDescription(), value(InstallerCompat.modeLabel(), if (InstallerCompat.shouldUseLegacyInstaller()) Ui.BEE_DEEP else Ui.SUB)) {
                Prefs.compatInstallerMode = (Prefs.compatInstallerMode + 1) % 3
                a.toast(s(R.string.settings_compat_toast, InstallerCompat.modeLabel()))
                renderPanel(keepFocus = true)
            }
        }
    }

    private fun display() {
        head(s(R.string.settings_cat_display), s(R.string.settings_display_head_sub))
        row(s(R.string.settings_appearance_title), s(R.string.settings_appearance_sub), value(themeText())) {
            Prefs.theme = (Prefs.theme + 1) % 3
            a.applyThemeIfChanged(reason = themeText())
        }
        val overscan = value(overscanText())
        row(s(R.string.settings_overscan_title), s(R.string.settings_overscan_sub), overscan) {
            Prefs.overscan = when (Prefs.overscan) { 0 -> 3; 3 -> 5; else -> 0 }
            a.applyOverscan(true)
            overscan.tint(Ui.SUB); overscan.text = overscanText()
            refreshSummaries()
        }
        val s = sw(Prefs.soundEnabled)
        row(s(R.string.settings_sound_title), s(R.string.settings_sound_sub), s) {
            Prefs.soundEnabled = !Prefs.soundEnabled
            Ui.soundEnabled = Prefs.soundEnabled
            s.on = Prefs.soundEnabled
            refreshSummaries()
        }
    }

    private fun themeText() = when (Prefs.theme) {
        1 -> s(R.string.settings_theme_always_light)
        2 -> s(R.string.settings_theme_always_dark)
        else -> s(R.string.settings_theme_auto)
    }

    private fun overscanText() = when (Prefs.overscan) {
        3 -> s(R.string.settings_overscan_3)
        5 -> s(R.string.settings_overscan_5)
        else -> s(R.string.settings_overscan_0)
    }

    private fun storage() {
        head(s(R.string.settings_cat_storage), s(R.string.settings_storage_head_sub))
        val swView = sw(Prefs.autoDelete)
        row(s(R.string.settings_autodel_title), s(R.string.settings_autodel_sub), swView) {
            Prefs.autoDelete = !Prefs.autoDelete
            swView.on = Prefs.autoDelete
        }
        row(s(R.string.settings_clear_cache_title), cacheText, value(s(R.string.settings_clear_cache_btn))) { clearApkCache() }
        val st = StatFs(Environment.getDataDirectory().path)
        row(s(R.string.settings_tv_storage_title), s(R.string.settings_tv_storage_sub, mb(st.availableBytes), mb(st.totalBytes)), null, null)
    }

    private fun device() {
        head(s(R.string.settings_cat_device), s(R.string.settings_device_head_sub))
        val name = value(Prefs.tvName)
        row(s(R.string.settings_device_name_title), s(R.string.settings_device_name_sub), name) {
            val names = PushPage.TV_NAMES
            val idx = names.indexOf(Prefs.tvName)
            Prefs.tvName = names[(idx + 1) % names.size]
            name.text = Prefs.tvName
            refreshSummaries()
            a.registerTv { }
        }
        val state = value(if (a.serverOk == false) s(R.string.settings_server_offline) else s(R.string.settings_server_ok), if (a.serverOk == false) Ui.RED else Ui.GREEN)
        val backupCount = (Prefs.apiCandidates().size - 1).coerceAtLeast(0)
        val serverSub = Prefs.server.removePrefix("https://").removePrefix("http://") +
            if (backupCount > 0) s(R.string.settings_server_backups, backupCount) else ""
        row(s(R.string.settings_server_title), serverSub, state) {
            a.toast(s(R.string.settings_server_checking))
            a.registerTv {
                state.text = if (a.serverOk == true) s(R.string.settings_server_ok) else s(R.string.settings_server_offline)
                state.tint(if (a.serverOk == true) Ui.GREEN else Ui.RED)
                a.toast(if (a.serverOk == true) s(R.string.settings_server_toast_ok, Prefs.server.removePrefix("https://")) else s(R.string.settings_server_toast_fail))
            }
        }
        row(s(R.string.settings_push_code_title), s(R.string.settings_push_code_sub), value(a.pushCode?.let { "${it.substring(0, 3)} ${it.substring(3)}" } ?: s(R.string.settings_server_offline)), null)
    }

    private fun about() {
        head(s(R.string.settings_cat_about), s(R.string.settings_about_head_sub))
        val upd = UpdateManager.latest?.takeIf { UpdateManager.hasUpdate() }
        val showDot = UpdateManager.shouldShowBadge()
        val updSub = when {
            UpdateManager.checking -> s(R.string.settings_upd_checking)
            upd != null -> {
                val sizeStr = if (upd.size > 0) " · ${mb(upd.size)}" else ""
                val skipStr = if (UpdateManager.isSkipped(upd)) s(R.string.settings_upd_skipped_tag) else ""
                s(R.string.settings_upd_available, BuildConfig.VERSION_NAME, upd.versionName.ifEmpty { upd.versionCode.toString() }, sizeStr, skipStr)
            }
            UpdateManager.checkedOnce && UpdateManager.lastError == null -> s(R.string.settings_upd_latest, BuildConfig.VERSION_NAME)
            else -> s(R.string.settings_upd_idle, BuildConfig.VERSION_NAME)
        }
        val updTrail = when {
            UpdateManager.checking -> value(s(R.string.settings_upd_val_checking), Ui.TER)
            upd != null -> value(s(R.string.settings_upd_val_go), if (showDot) Ui.RED else Ui.BEE_DEEP)
            else -> value(s(R.string.settings_upd_val_check), Ui.SUB)
        }
        row(s(R.string.update_badge_weak), updSub, updTrail, redDot = showDot) {
            if (UpdateManager.checking) return@row
            val curUpd = UpdateManager.latest?.takeIf { UpdateManager.hasUpdate() }
            if (curUpd != null) {
                a.open(UpdateOverlay(a, curUpd, manual = true))
                return@row
            }
            a.toast(s(R.string.settings_upd_toast_checking))
            UpdateManager.check { r ->
                r.onSuccess { info ->
                    if (info != null) {
                        a.open(UpdateOverlay(a, info, manual = true))
                    } else {
                        a.toast(s(R.string.settings_upd_toast_latest, BuildConfig.VERSION_NAME))
                    }
                }.onFailure { e ->
                    a.toast(e.message ?: s(R.string.settings_upd_toast_fail))
                }
            }
        }
        val specs = listOf(
            s(R.string.settings_spec_model) to "${Build.MANUFACTURER} ${Build.MODEL}",
            s(R.string.settings_spec_os) to s(R.string.settings_spec_os_val, Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
            s(R.string.settings_spec_abi) to Pm.abis.joinToString(" / "),
            s(R.string.settings_spec_ver) to s(R.string.settings_about_ver, BuildConfig.VERSION_NAME),
        )
        val qrView = ImageView(a)
        val box = a.hbox(56, Gravity.TOP).apply {
            setPadding(u(32), u(26), u(32), u(26))
            background = null
            addView(a.vbox(16).apply {
                for ((k, v) in specs) addView(a.hbox(24).apply {
                    addView(a.label(k, 20, Ui.TER), lp(u(96), -2))
                    addView(a.label(v, 21, Ui.INK).tnum())
                })
            }, lp(0, -2, 1f))
            addView(a.vbox(10, Gravity.CENTER_HORIZONTAL).apply {
                addView(qrView, lp(u(150), u(150)))
                addView(a.label(s(R.string.settings_diag_qr), 18, Ui.TER))
            })
        }
        list.addView(box, lp(-1, -2))
        val diagText = "TVBee ${BuildConfig.VERSION_NAME}\nModel: ${Build.MANUFACTURER} ${Build.MODEL}\nAndroid: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\nABI: ${Pm.abis.joinToString(",")}\nADB: ${InstallManager.adbState.name}\nServer: ${Prefs.server}"
        val cached = diagQrBmp
        if (cached != null && diagQrKey == diagText) {
            qrView.setImageBitmap(cached)
        } else {
            Async.run({
                val sz = Ui.u(150)
                val m = QRCodeWriter().encode(diagText, BarcodeFormat.QR_CODE, sz, sz, mapOf(EncodeHintType.MARGIN to 0))
                val px = IntArray(sz * sz)
                for (y in 0 until sz) for (x in 0 until sz) px[y * sz + x] = if (m.get(x, y)) Ui.BLACK else Ui.WHITE
                Bitmap.createBitmap(px, sz, sz, Bitmap.Config.RGB_565)
            }) { r ->
                r.getOrNull()?.let { bmp ->
                    diagQrKey = diagText
                    diagQrBmp = bmp
                    qrView.setImageBitmap(bmp)
                }
            }
        }
    }

    // ---------------- cache ----------------
    private fun refreshCache() {
        Async.run({
            val files = File(a.filesDir, "apks").listFiles() ?: emptyArray()
            files.size to files.sumOf { it.length() }
        }) { r ->
            val (cnt, bytes) = r.getOrDefault(0 to 0L)
            cacheText = if (cnt == 0) s(R.string.settings_cache_empty) else s(R.string.settings_cache_used, cnt, mb(bytes))
            if (current == Cat.STORAGE) renderPanel(keepFocus = true)
        }
    }

    private fun clearApkCache() {
        Async.run({
            var freed = 0L
            File(a.filesDir, "apks").listFiles()?.forEach { f -> freed += f.length(); f.delete() }
            freed
        }) { r ->
            val freed = r.getOrDefault(0L)
            a.toast(if (freed > 0) s(R.string.settings_cache_freed, mb(freed)) else s(R.string.settings_cache_none))
            refreshCache()
        }
    }
}

/** Brand-aware 3-step guide modal helping TV owners turn on ADB silent install without guesswork. */
class AdbGuideOverlay(a: MainActivity) : Overlay(a) {
    override val isModal = true
    override val root = FrameLayout(a).apply { setBackgroundColor(Ui.SCRIM) }
    private val closeBtn: View

    init {
        val sheet = a.vbox(20).apply {
            background = Ui.round(Ui.PLATE, 42, Ui.BORDER, 1)
            setPadding(u(48), u(42), u(48), u(38))
            z(Ui.uf(46))
            clipChildren = false; clipToPadding = false
        }
        sheet.addView(a.label(s(R.string.adb_guide_eyebrow), 21, Ui.TER, W.MED))
        sheet.addView(a.label(s(R.string.adb_guide_title), 38, Ui.INK, W.LIGHT))

        val guides = listOf(
            s(R.string.adb_guide_b1_title) to s(R.string.adb_guide_b1_desc),
            s(R.string.adb_guide_b2_title) to s(R.string.adb_guide_b2_desc),
            s(R.string.adb_guide_b3_title) to s(R.string.adb_guide_b3_desc)
        )
        for ((brand, text) in guides) {
            sheet.addView(a.vbox(6).apply {
                background = Ui.round(Ui.BG, 22); setPadding(u(24), u(18), u(24), u(18))
                addView(a.label(brand, 23, Ui.INK, W.BOLD))
                addView(a.label(text, 20, Ui.SUB).apply { maxLines = 3; setLineSpacing(0f, 1.25f) })
            }, lp(-1, -2))
        }

        val devBtn = a.label(s(R.string.adb_guide_open_dev), 23, Ui.INK, W.BOLD).apply {
            gravity = Gravity.CENTER; setPadding(u(30), u(16), u(30), u(16))
            look(Looks.primary(999, 1.05f))
            setOnClickListener {
                runCatching { a.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                    .onFailure {
                        runCatching { a.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                            .onFailure { a.toast(s(R.string.adb_guide_open_fail)) }
                    }
            }
        }
        val closeText = a.label(s(R.string.adb_guide_close), 23, Ui.INK, W.MED)
        closeBtn = a.hbox().apply {
            gravity = Gravity.CENTER; setPadding(u(34), u(16), u(34), u(16)); addView(closeText)
            look(Looks.onWhite(999, Ui.FILL, 1.05f, closeText.inverts(Ui.INK, Ui.ON_INK)))
            setOnClickListener { a.close(this@AdbGuideOverlay) }
        }
        sheet.addView(a.hbox(18).apply {
            clipChildren = false; clipToPadding = false
            addView(devBtn, lp(0, u(68), 1f))
            addView(closeBtn, lp(-2, u(68)))
        }, lp(-1, -2).apply { topMargin = u(8) })

        root.addView(sheet, FrameLayout.LayoutParams(u(920), -2, Gravity.CENTER))
    }

    override fun first(): View = closeBtn
}
