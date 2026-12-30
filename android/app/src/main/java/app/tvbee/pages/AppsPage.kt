package app.tvbee.pages

import app.tvbee.ui.z
import app.tvbee.ui.roundClip
import app.tvbee.ui.tz
import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.leanback.widget.BaseGridView
import androidx.leanback.widget.VerticalGridView
import androidx.recyclerview.widget.RecyclerView
import app.tvbee.MainActivity
import app.tvbee.Overlay
import app.tvbee.Page
import app.tvbee.R
import app.tvbee.s
import app.tvbee.install.InstallManager
import app.tvbee.install.Task
import app.tvbee.net.Api
import app.tvbee.net.AppInfo
import app.tvbee.net.Async
import app.tvbee.net.Icons
import app.tvbee.net.Pm
import app.tvbee.net.apps
import app.tvbee.overlays.ResultOverlay
import app.tvbee.ui.HoneycombLoader
import app.tvbee.ui.Looks
import app.tvbee.ui.ProgressBarView
import app.tvbee.ui.Ui
import app.tvbee.ui.W
import app.tvbee.ui.hbox
import app.tvbee.ui.inverts
import app.tvbee.ui.label
import app.tvbee.ui.look
import app.tvbee.ui.lp
import app.tvbee.ui.mb
import app.tvbee.ui.tint
import app.tvbee.ui.tnum
import app.tvbee.ui.u
import app.tvbee.ui.vbox
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AppsPage(a: MainActivity) : Page(a) {
    data class Local(val pkg: String, val label: String, val version: String, val size: Long, val sourceApk: String, val installedAt: Long, val system: Boolean)
    data class Apk(val file: File, val label: String, val pkg: String, val version: String, val installed: Boolean, val fromUsb: Boolean, val icon: Drawable)

    override val root = FrameLayout(a).apply { clipChildren = false }
    private val count = a.label("", 22, Ui.TER).tnum()
    private val storeText = a.label("", 22, Ui.SUB, W.MED).tnum()
    private val storeBar = ProgressBarView(a, Ui.FILL2, Ui.INK)
    private val seg = a.hbox(6).apply {
        background = Ui.round(Ui.FILL, 999)
        setPadding(u(8), u(7), u(8), u(7))
        clipChildren = false
        clipToPadding = false
    }
    private val segButtons = mutableListOf<TextView>()
    private val updBtnText = a.label("", 22, Ui.INK, W.BOLD)
    private val updBtn = a.hbox(12).apply { setPadding(u(26), u(12), u(26), u(12)); addView(updBtnText); look(Looks.primary(999, 1.07f)) }

    private val gridView = VerticalGridView(a).apply {
        setNumColumns(6)
        setColumnWidth(u(246))
        horizontalSpacing = u(24)
        verticalSpacing = u(30)
        setGravity(Gravity.CENTER_HORIZONTAL)
        windowAlignment = BaseGridView.WINDOW_ALIGN_BOTH_EDGE
        windowAlignmentOffsetPercent = 38f
        itemAlignmentOffsetPercent = 50f
        clipChildren = true
        clipToPadding = false
        setPadding(u(Ui.MX), u(24), u(Ui.MX), u(140))
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        itemAnimator = null
        setItemViewCacheSize(18)
        recycledViewPool.setMaxRecycledViews(0, 24)
        recycledViewPool.setMaxRecycledViews(1, 16)
    }

    private val stateBox = a.vbox(16).apply {
        setPadding(u(Ui.MX), u(24), u(Ui.MX), 0)
        visibility = View.GONE
    }

    private var mode = 0 // 0 recent, 1 size, 2 name, 3 local packages
    private var apps: List<Local> = emptyList()
    private var sortedApps: List<Local> = emptyList()
    private var localApks: List<Apk> = emptyList()
    private var updates: Map<String, AppInfo> = emptyMap()
    private var renderedKey: String? = null
    private var stateFirstFocus: View? = null

    private val appAdapter = AppGridAdapter()
    private val apkAdapter = ApkGridAdapter()

    val updateCount: Int get() = updates.size

    companion object {
        private const val PAYLOAD_UPDATE = "upd"
    }

    init {
        // Fixed header below the top nav bar so title & filter pills never collide with the nav bar during scroll.
        val header = a.vbox().apply {
            clipChildren = false; clipToPadding = false
            setPadding(u(Ui.MX), 0, u(Ui.MX), 0)
        }
        header.addView(FrameLayout(a).apply {
            addView(a.hbox(18).apply {
                gravity = Gravity.BOTTOM
                addView(a.label(s(R.string.tab_apps), 52, Ui.INK, W.LIGHT))
                addView(count)
            }, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.BOTTOM))
            addView(a.vbox(10, Gravity.END).apply {
                addView(storeText)
                addView(storeBar, lp(u(360), u(6)))
            }, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM))
        }, lp(-1, -2))

        listOf(
            s(R.string.apps_seg_recent),
            s(R.string.apps_seg_size),
            s(R.string.apps_seg_name),
            s(R.string.apps_seg_local)
        ).forEachIndexed { i, t ->
            val b = a.label(t, 22, Ui.SUB, W.MED).apply {
                setPadding(u(26), u(10), u(26), u(10)); gravity = Gravity.CENTER
                look(Looks.card(999, 1.04f, 0) { styleSeg() })
                setOnClickListener { mode = i; styleSeg(); render() }
            }
            segButtons += b; seg.addView(b)
        }
        updBtn.setOnClickListener { updateAll() }
        header.addView(FrameLayout(a).apply {
            clipChildren = false; clipToPadding = false; setPadding(u(8), u(10), u(10), u(10))
            addView(seg, FrameLayout.LayoutParams(-2, -2, Gravity.START))
            addView(updBtn, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        }, lp(-1, -2).apply { topMargin = u(20) })

        val scrollTop = u(368)
        gridView.adapter = appAdapter
        val gridClip = FrameLayout(a).apply {
            clipChildren = true
            clipToPadding = true
            if (Build.VERSION.SDK_INT >= 21) {
                outlineProvider = android.view.ViewOutlineProvider.BOUNDS
                clipToOutline = true
            }
            addView(gridView, FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(gridClip, FrameLayout.LayoutParams(-1, -1).apply { topMargin = scrollTop })
        root.addView(stateBox, FrameLayout.LayoutParams(-1, -2).apply { topMargin = scrollTop })

        // Subtle top fade inside the clipped grid viewport + bottom safe-zone fade.
        val topFade = FrameLayout(a).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Ui.BG, Ui.alpha(Ui.BG, 0))
            )
        }
        root.addView(topFade, FrameLayout.LayoutParams(-1, u(28), Gravity.TOP).apply { topMargin = scrollTop })
        root.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = u(188) })

        val bottomFade = FrameLayout(a).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Ui.BG, Ui.alpha(Ui.BG, 0xF0), Ui.alpha(Ui.BG, 0))
            )
        }
        root.addView(bottomFade, FrameLayout.LayoutParams(-1, u(132), Gravity.BOTTOM))
        styleSeg()
    }

    private fun styleSeg() {
        segButtons.forEachIndexed { i, b ->
            val on = i == mode
            if (!b.isFocused) {
                b.background = if (on) Ui.round(Ui.PLATE, 999, Ui.BORDER, 1) else null
                b.setTextColor(if (on) Ui.INK else Ui.SUB)
            } else {
                b.setTextColor(Ui.ON_INK)
            }
            b.typeface = if (on || b.isFocused) Ui.bold else Ui.medium
        }
    }

    private fun isInside(v: View?, parent: View): Boolean {
        var cur: Any? = v
        while (cur is View) { if (cur === parent) return true; cur = cur.parent }
        return false
    }

    override fun first(): View? {
        if (gridView.visibility == View.VISIBLE && (gridView.adapter?.itemCount ?: 0) > 0) {
            val pos = gridView.selectedPosition.coerceAtLeast(0)
            gridView.findViewHolderForAdapterPosition(pos)?.itemView?.let { return it }
            if (gridView.childCount > 0) return gridView.getChildAt(0)
        }
        return stateFirstFocus ?: segButtons[mode]
    }

    override fun onKey(keyCode: Int, e: KeyEvent): Boolean {
        val f = a.currentFocus ?: return false
        val inGrid = isInside(f, gridView)
        val inHeader = isInside(f, seg) || f === updBtn
        val cols = if (mode == 3) 4 else 6
        val total = gridView.adapter?.itemCount ?: 0

        if (inGrid) {
            val vh = gridView.findContainingViewHolder(f)
            val pos = vh?.bindingAdapterPosition ?: RecyclerView.NO_POSITION
            if (pos == RecyclerView.NO_POSITION) return false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (pos < cols) {
                        segButtons[mode].requestFocus()
                        return true
                    }
                    val target = (pos - cols).coerceAtLeast(0)
                    focusGridPosition(target)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val rowStart = (pos / cols) * cols
                    val nextRowStart = rowStart + cols
                    if (nextRowStart >= total) return true
                    val target = minOf(pos + cols, total - 1)
                    focusGridPosition(target)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (pos % cols == 0) return true
                    focusGridPosition(pos - 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (pos % cols == cols - 1 || pos + 1 >= total) return true
                    focusGridPosition(pos + 1)
                    return true
                }
            }
        } else if (inHeader && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (gridView.visibility == View.VISIBLE && total > 0) {
                val target = gridView.selectedPosition.coerceIn(0, total - 1)
                focusGridPosition(target)
                return true
            }
            stateFirstFocus?.let { it.requestFocus(); return true }
        }
        return false
    }

    private fun focusGridPosition(pos: Int) {
        gridView.setSelectedPositionSmooth(pos)
        gridView.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
            ?: gridView.post { gridView.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
    }

    override fun onShow() { load() }

    fun onUsbChanged() {
        if (root.visibility == View.VISIBLE && mode == 3) renderLocal()
    }

    private fun load() {
        val st = StatFs(Environment.getDataDirectory().path)
        val avail = st.availableBytes; val total = st.totalBytes.coerceAtLeast(1L)
        val usedRatio = 1f - avail.toFloat() / total
        val low = avail < 1024L * 1024 * 1024 || usedRatio > 0.85f
        val warn = !low && usedRatio > 0.75f
        storeBar.setFillColor(when { low -> Ui.RED; warn -> Ui.BEE_DEEP; else -> Ui.INK })
        storeBar.set(usedRatio, false)
        storeText.setTextColor(if (low) Ui.RED else Ui.SUB)
        storeText.text = (if (low) s(R.string.apps_space_low) else "") + s(R.string.apps_space_summary, mb(avail), mb(total))

        Async.run({ installed() }) { r ->
            val next = r.getOrDefault(emptyList())
            val changed = next != apps
            apps = next
            count.text = s(R.string.apps_count_hint, apps.size)
            if (changed || renderedKey == null) render()
            checkUpdates()
        }
    }

    private fun installed(): List<Local> {
        val pm = a.packageManager
        val pkgs = linkedSetOf<String>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0).forEach { pkgs += it.activityInfo.packageName }
        }
        pkgs.remove(a.packageName)
        return pkgs.mapNotNull { p ->
            runCatching {
                val pi = pm.getPackageInfo(p, 0); val ai = pi.applicationInfo ?: return@runCatching null
                val system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 && (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                Local(p, ai.loadLabel(pm).toString(), pi.versionName ?: "", Pm.appSize(ai), ai.sourceDir, pi.lastUpdateTime, system)
            }.getOrNull()
        }.filter { !it.system }
    }

    private fun checkUpdates() {
        val bodyJson = JSONObject()
        apps.forEach { l -> Pm.info(l.pkg)?.let { bodyJson.put(l.pkg, Pm.versionOf(it)) } }
        Async.run({ Api.post("/api/updates", JSONObject().put("installed", bodyJson)) }) { r ->
            r.onSuccess { j ->
                updates = j.optJSONArray("updates").apps().associateBy { it.pkg }
                a.refreshBadges()
                refreshUpdateBadgesInPlace()
            }
        }
    }

    /** Updates "updatable" badges & top button in-place via RecyclerView payload without interrupting scroll. */
    private fun refreshUpdateBadgesInPlace() {
        updBtn.visibility = if (updates.isNotEmpty() && mode != 3) View.VISIBLE else View.GONE
        updBtnText.text = s(R.string.apps_update_all, updates.size)
        if (mode == 3) return
        sortedApps.forEachIndexed { idx, l ->
            appAdapter.notifyItemChanged(idx, PAYLOAD_UPDATE)
        }
    }

    private fun subtitleFor(l: Local): String = when (mode) {
        1 -> mb(l.size)
        2 -> if (l.version.isNotEmpty()) "v${l.version}" else ""
        else -> relativeDay(l.installedAt)
    }

    private fun render() {
        val wasInGrid = isInside(a.currentFocus, gridView)
        val prevPos = if (wasInGrid) gridView.selectedPosition.coerceAtLeast(0) else -1
        renderGrid()
        if (wasInGrid && gridView.visibility == View.VISIBLE && (gridView.adapter?.itemCount ?: 0) > 0) {
            val target = prevPos.coerceIn(0, (gridView.adapter?.itemCount ?: 1) - 1)
            gridView.post { focusGridPosition(target) }
        }
    }

    private fun renderGrid() {
        updBtn.visibility = if (updates.isNotEmpty() && mode != 3) View.VISIBLE else View.GONE
        updBtnText.text = s(R.string.apps_update_all, updates.size)
        if (mode == 3) { renderedKey = "local"; renderLocal(); return }
        sortedApps = when (mode) {
            1 -> apps.sortedByDescending { it.size }
            2 -> apps.sortedBy { it.label }
            else -> apps.sortedByDescending { it.installedAt }
        }
        renderedKey = "$mode:${sortedApps.size}"
        if (sortedApps.isEmpty()) {
            gridView.visibility = View.GONE
            stateBox.visibility = View.VISIBLE
            stateBox.removeAllViews(); stateFirstFocus = null
            stateBox.addView(a.label(s(R.string.apps_empty), 25, Ui.SUB))
            return
        }
        stateBox.visibility = View.GONE
        stateFirstFocus = null
        gridView.visibility = View.VISIBLE
        if (gridView.adapter !== appAdapter) {
            gridView.setNumColumns(6)
            gridView.setColumnWidth(u(246))
            gridView.adapter = appAdapter
        }
        appAdapter.notifyDataSetChanged()
    }

    private fun relativeDay(ts: Long): String {
        val diff = ((System.currentTimeMillis() - ts) / 86400000L).coerceAtLeast(0)
        return when {
            diff == 0L -> s(R.string.apps_day_today)
            diff == 1L -> s(R.string.apps_day_yesterday)
            diff < 7L -> s(R.string.apps_day_ago, diff)
            else -> formatShortDate(ts)
        }
    }

    private inner class AppVH(
        rootView: FrameLayout,
        val iv: ImageView,
        val title: TextView,
        val sub: TextView,
        val dot: View,
        val menuHint: TextView,
    ) : RecyclerView.ViewHolder(rootView) {
        var bound: Local? = null
    }

    private inner class AppGridAdapter : RecyclerView.Adapter<AppVH>() {
        override fun getItemViewType(position: Int): Int = 0
        override fun getItemCount(): Int = sortedApps.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppVH {
            val iv = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            val title = a.label("", 23, Ui.INK, W.MED).apply { gravity = Gravity.CENTER }
            val sub = a.label("", 19, Ui.TER, W.REG).tnum().apply { gravity = Gravity.CENTER }
            val dot = View(a).apply { background = Ui.oval(Ui.BEE); visibility = View.GONE }
            val menuHint = a.label("≡", 20, Ui.TER, W.BOLD).apply {
                gravity = Gravity.CENTER
                background = Ui.round(Ui.FILL, 999)
                alpha = 0f
            }
            val t = FrameLayout(a).apply {
                layoutParams = ViewGroup.LayoutParams(u(246), u(228))
                clipChildren = false
                addView(a.vbox(12, Gravity.CENTER_HORIZONTAL).apply {
                    gravity = Gravity.CENTER
                    addView(iv, lp(u(96), u(96)))
                    addView(title, lp(u(214), -2))
                    addView(sub)
                }, FrameLayout.LayoutParams(-1, -1))
                addView(dot, FrameLayout.LayoutParams(u(14), u(14), Gravity.START or Gravity.TOP).apply { topMargin = u(18); leftMargin = u(18) })
                addView(menuHint, FrameLayout.LayoutParams(u(34), u(34), Gravity.END or Gravity.TOP).apply { topMargin = u(14); rightMargin = u(14) })
                look(Looks.card(30, 1.05f) { f -> menuHint.alpha = if (f) 1f else 0f })
            }
            val vh = AppVH(t, iv, title, sub, dot, menuHint)
            t.setOnClickListener { vh.bound?.let { l -> ResultOverlay.launch(a, l.pkg, l.label) } }
            t.setOnLongClickListener { vh.bound?.let { l -> menu(l) }; true }
            val openMenu: () -> Unit = { vh.bound?.let { l -> menu(l) } }
            t.setTag(R.id.tag_menu, openMenu)
            return vh
        }

        override fun onBindViewHolder(holder: AppVH, position: Int) {
            val l = sortedApps[position]
            holder.bound = l
            holder.title.text = l.label
            bindBadge(holder, l)
            holder.iv.tag = l.pkg
            Icons.loadPackage(l.pkg, l.label, u(112)) { d ->
                if (holder.iv.tag == l.pkg) holder.iv.setImageDrawable(d)
            }
        }

        override fun onBindViewHolder(holder: AppVH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_UPDATE }) {
                val l = sortedApps[position]
                holder.bound = l
                bindBadge(holder, l)
                return
            }
            onBindViewHolder(holder, position)
        }

        private fun bindBadge(holder: AppVH, l: Local) {
            val hasUpd = updates.containsKey(l.pkg)
            holder.dot.visibility = if (hasUpd) View.VISIBLE else View.GONE
            holder.sub.text = if (hasUpd) s(R.string.search_badge_updatable) else subtitleFor(l)
            holder.sub.tint(if (hasUpd) Ui.BEE_DEEP else Ui.TER)
            holder.sub.typeface = if (hasUpd) Ui.bold else Ui.regular
        }
    }

    private fun menu(l: Local) { a.open(AppMenu(a, l, updates[l.pkg]) { load() }) }

    private fun updateAll() {
        if (updates.isEmpty()) return
        a.install(updates.values.map { Task(it, null, it.name, s(R.string.apps_update_to, it.versionName), code = it.code) })
    }

    // ---------------- local packages (USB drives & Download folder, Android 5–14 compatible) ----------------
    private fun hasStorageAccess(): Boolean = when {
        Build.VERSION.SDK_INT >= 30 -> Environment.isExternalStorageManager()
        Build.VERSION.SDK_INT >= 23 -> a.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        else -> true
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${a.packageName}"))
            runCatching { a.startActivity(intent) }.onFailure {
                runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                    .onFailure { a.toast(s(R.string.apps_storage_toast)) }
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            a.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 7)
        }
    }

    private fun renderLocal() {
        gridView.visibility = View.GONE
        stateBox.visibility = View.VISIBLE
        stateBox.removeAllViews(); stateFirstFocus = null
        if (!hasStorageAccess()) {
            stateBox.addView(a.label(s(R.string.apps_storage_title), 28, Ui.INK, W.MED))
            stateBox.addView(a.label(if (Build.VERSION.SDK_INT >= 30) s(R.string.apps_storage_desc_api30) else s(R.string.apps_storage_desc_legacy), 22, Ui.SUB))
            val allowBtn = a.label(s(R.string.apps_storage_allow), 23, Ui.INK, W.BOLD).apply {
                setPadding(u(32), u(16), u(32), u(16))
                look(Looks.primary(999, 1.07f))
                setOnClickListener { requestStorageAccess() }
            }
            stateFirstFocus = allowBtn
            stateBox.addView(allowBtn, lp().apply { topMargin = u(10) })
            return
        }
        stateBox.addView(a.hbox(18).apply {
            setPadding(0, u(4), 0, 0)
            addView(HoneycombLoader(a))
            addView(a.label(s(R.string.apps_scanning), 24, Ui.SUB))
        })
        Async.run({ scan() }) { r ->
            if (mode != 3) return@run
            val list = r.getOrDefault(emptyList())
            a.usbApkCount = list.count { it.fromUsb }
            a.refreshBadges()
            if (list.isEmpty()) {
                stateBox.removeAllViews(); stateFirstFocus = null
                stateBox.addView(a.label(s(R.string.apps_no_apk_title), 28, Ui.INK, W.MED))
                stateBox.addView(a.label(s(R.string.apps_no_apk_sub), 23, Ui.SUB).apply { maxLines = 2 })
                return@run
            }
            localApks = list
            stateBox.visibility = View.GONE
            gridView.visibility = View.VISIBLE
            if (gridView.adapter !== apkAdapter) {
                gridView.setNumColumns(4)
                gridView.setColumnWidth(u(380))
                gridView.adapter = apkAdapter
            }
            apkAdapter.notifyDataSetChanged()
        }
    }

    private fun scan(): List<Apk> {
        val roots = mutableListOf<Pair<File, Boolean>>(
            File(Environment.getExternalStorageDirectory(), "Download") to false,
            File(Environment.getExternalStorageDirectory(), "TVBee") to false,
            File(Environment.getExternalStorageDirectory(), "Download/TVBee") to false,
        )
        File("/storage").listFiles()?.filter { it.isDirectory && it.name != "emulated" && it.name != "self" }?.forEach { drive ->
            roots += drive to true
            roots += File(drive, "TVBee") to true
            roots += File(drive, "Download") to true
        }
        val pm = a.packageManager
        val found = mutableListOf<Apk>()
        for ((dir, isUsb) in roots) {
            dir.listFiles()?.filter { it.isFile && it.name.endsWith(".apk", true) }?.take(40)?.forEach { f ->
                val info = pm.getPackageArchiveInfo(f.path, 0) ?: return@forEach
                info.applicationInfo?.let { it.sourceDir = f.path; it.publicSourceDir = f.path }
                val label = info.applicationInfo?.loadLabel(pm)?.toString() ?: f.nameWithoutExtension
                val icon = Icons.ofApkFile(f, label)
                found += Apk(f, label, info.packageName, info.versionName ?: "", Pm.info(info.packageName) != null, isUsb, icon)
            }
        }
        return found.distinctBy { it.file.canonicalPath }.sortedByDescending { it.fromUsb }
    }

    private inner class ApkVH(
        rootView: LinearLayout,
        val iv: ImageView,
        val badge: TextView,
        val installedTag: TextView,
        val title: TextView,
        val sub: TextView,
    ) : RecyclerView.ViewHolder(rootView) {
        var bound: Apk? = null
    }

    private inner class ApkGridAdapter : RecyclerView.Adapter<ApkVH>() {
        override fun getItemViewType(position: Int): Int = 1
        override fun getItemCount(): Int = localApks.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ApkVH {
            val iv = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            val badge = a.label("", 17, Ui.SUB, W.BOLD).apply { setPadding(u(12), u(3), u(12), u(3)) }
            val installedTag = a.label(s(R.string.apps_tag_overwrite), 17, Ui.GREEN, W.MED)
            val title = a.label("", 25, Ui.INK, W.MED)
            val sub = a.label("", 19, Ui.TER).tnum()
            val c = a.hbox(18).apply {
                layoutParams = ViewGroup.LayoutParams(u(380), u(204))
                setPadding(u(24), u(22), u(24), u(22))
                addView(iv, lp(u(86), u(86)))
                addView(a.vbox(7).apply {
                    addView(a.hbox(10).apply { addView(badge); addView(installedTag) })
                    addView(title)
                    addView(sub)
                }, lp(0, -2, 1f))
                look(Looks.card(28, 1.055f))
            }
            val vh = ApkVH(c, iv, badge, installedTag, title, sub)
            c.setOnClickListener {
                vh.bound?.let { apk ->
                    a.install(listOf(Task(null, apk.file, apk.label, (if (apk.fromUsb) s(R.string.apps_source_usb_prefix) else s(R.string.apps_source_local_prefix)) + (apk.file.parentFile?.name ?: ""))))
                }
            }
            val openDel = { vh.bound?.let { apk -> a.open(LocalApkMenu(a, apk) { renderLocal() }) }; Unit }
            c.setOnLongClickListener { openDel(); true }
            c.setTag(R.id.tag_menu, openDel)
            return vh
        }

        override fun onBindViewHolder(holder: ApkVH, position: Int) {
            val apk = localApks[position]
            holder.bound = apk
            holder.iv.setImageDrawable(apk.icon)
            holder.badge.text = if (apk.fromUsb) s(R.string.apps_badge_usb) else s(R.string.apps_badge_local)
            holder.badge.tint(if (apk.fromUsb) Ui.INK else Ui.SUB)
            holder.badge.background = Ui.round(if (apk.fromUsb) Ui.BEE_TINT else Ui.FILL, 999)
            holder.installedTag.visibility = if (apk.installed) View.VISIBLE else View.GONE
            holder.title.text = apk.label
            holder.sub.text = "${apk.version.ifEmpty { s(R.string.apps_local_pkg_label) }} · ${mb(apk.file.length())}"
        }
    }
}

private fun formatShortDate(ts: Long): String {
    val loc = Locale.getDefault()
    val pattern = if (loc.language == "zh") "M 月 d 日" else "MMM d"
    return SimpleDateFormat(pattern, loc).format(Date(ts))
}

/** Modal context menu for an installed app: Open, Update, Export APK to USB/Download, Info, Silent Uninstall. */
class AppMenu(a: MainActivity, private val l: AppsPage.Local, private val update: AppInfo?, private val changed: () -> Unit) : Overlay(a) {
    override val isModal = true
    override val root = FrameLayout(a).apply { setBackgroundColor(Ui.SCRIM) }
    private lateinit var firstItem: View
    private var armed = false

    init {
        val m = a.vbox(6).apply {
            background = Ui.round(Ui.PLATE, 36, Ui.BORDER, 1); setPadding(u(16), u(16), u(16), u(16)); z(Ui.uf(44))
            clipChildren = false; clipToPadding = false
        }
        m.addView(a.hbox(18).apply {
            setPadding(u(20), u(14), u(20), u(18))
            addView(ImageView(a).apply { setImageDrawable(Icons.ofPackage(l.pkg, l.label)) }, lp(u(68), u(68)))
            addView(a.vbox(5).apply {
                addView(a.label(l.label, 27, Ui.INK, W.MED))
                addView(a.label("v${l.version} · ${mb(l.size)} · ${formatShortDate(l.installedAt)}", 19, Ui.TER).tnum())
            })
        })
        m.addView(View(a).apply { setBackgroundColor(Ui.LINE) }, lp(-1, 1).apply { bottomMargin = u(8) })

        firstItem = item(m, s(R.string.apps_menu_open)) { a.close(this); ResultOverlay.launch(a, l.pkg, l.label) }
        if (update != null) {
            item(m, s(R.string.apps_menu_update), "v${update.versionName}", Ui.INK, honey = true) {
                a.close(this)
                a.install(listOf(Task(update, null, update.name, s(R.string.apps_update_to, update.versionName), code = update.code)))
            }
        }
        item(m, s(R.string.apps_menu_export)) {
            a.close(this)
            exportApk(l)
        }
        item(m, s(R.string.apps_menu_details)) {
            a.close(this)
            runCatching { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${l.pkg}"))) }
                .onFailure { a.toast(s(R.string.apps_menu_details_fail)) }
        }

        // Destructive action clearly separated & auto-resets armed state on focus loss
        m.addView(View(a).apply { setBackgroundColor(Ui.LINE) }, lp(-1, 1).apply { topMargin = u(6); bottomMargin = u(6) })
        val uninstallText = a.label(s(R.string.apps_menu_uninstall), 24, Ui.RED, W.MED)
        val uninstallRow = a.hbox(12).apply {
            setPadding(u(22), 0, u(22), 0)
            addView(uninstallText, lp(0, -2, 1f))
            look(Looks.danger(20, 0, 1.035f) { f ->
                if (!f && armed) { armed = false; uninstallText.text = s(R.string.apps_menu_uninstall) }
                uninstallText.setTextColor(if (f) Ui.WHITE else Ui.RED)
            })
            setOnClickListener {
                if (!armed) { armed = true; uninstallText.text = s(R.string.apps_menu_uninstall_confirm, l.label); return@setOnClickListener }
                a.close(this@AppMenu)
                InstallManager.uninstallSilently(l.pkg) { ok ->
                    if (ok) { a.toast(s(R.string.apps_menu_uninstalled, l.label)); changed() }
                    else runCatching { a.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${l.pkg}"))) }
                }
            }
        }
        m.addView(uninstallRow, lp(-1, u(72)))

        root.addView(m, FrameLayout.LayoutParams(u(500), -2, Gravity.CENTER))
        m.scaleX = 0.94f; m.scaleY = 0.94f
        m.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
    }

    private fun exportApk(l: AppsPage.Local) {
        a.toast(s(R.string.apps_exporting, l.label))
        Async.run({
            val usb = File("/storage").listFiles()?.firstOrNull { it.isDirectory && it.name != "emulated" && it.name != "self" && it.canWrite() }
            val dir = File(usb ?: File(Environment.getExternalStorageDirectory(), "Download"), "TVBee").apply { mkdirs() }
            val safeName = l.label.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val dest = File(dir, "${safeName}_${l.version.ifEmpty { "backup" }}.apk")
            File(l.sourceApk).copyTo(dest, overwrite = true)
            (if (usb != null) s(R.string.apps_usb_tvbee) else "Download/TVBee") + "/${dest.name}"
        }) { r ->
            r.onSuccess { path -> a.toast(s(R.string.apps_exported, path), 4000) }
            r.onFailure { a.toast(s(R.string.apps_export_failed)) }
        }
    }

    private fun item(parent: LinearLayout, text: String, sub: String? = null, color: Int = Ui.INK, honey: Boolean = false, click: () -> Unit): View {
        val t = a.label(text, 24, color, W.MED)
        val s = sub?.let { a.label(it, 18, Ui.INK, W.BOLD).apply { background = Ui.round(if (honey) Ui.BEE else Ui.FILL, 999); setPadding(u(12), u(4), u(12), u(4)) } }
        val v = a.hbox(12).apply {
            setPadding(u(22), 0, u(22), 0)
            addView(t, lp(0, -2, 1f)); s?.let { addView(it) }
            look(Looks.onWhite(20, 0, 1.035f, t.inverts(color, if (color == Ui.RED) Ui.WHITE else Ui.ON_INK)))
            setOnClickListener { click() }
        }
        parent.addView(v, lp(-1, u(72)))
        return v
    }

    override fun first(): View = firstItem
}

/** Modal context menu for a local/USB APK file: Install or Delete file to free storage. */
class LocalApkMenu(a: MainActivity, private val apk: AppsPage.Apk, private val changed: () -> Unit) : Overlay(a) {
    override val isModal = true
    override val root = FrameLayout(a).apply { setBackgroundColor(Ui.SCRIM) }
    private val firstItem: View
    private var armed = false

    init {
        val m = a.vbox(8).apply {
            background = Ui.round(Ui.PLATE, 34, Ui.BORDER, 1); setPadding(u(18), u(18), u(18), u(18)); z(Ui.uf(42))
            clipChildren = false; clipToPadding = false
        }
        m.addView(a.vbox(4).apply {
            setPadding(u(18), u(10), u(18), u(14))
            addView(a.label(apk.label, 26, Ui.INK, W.MED))
            addView(a.label("${apk.file.name} · ${mb(apk.file.length())}", 19, Ui.TER).tnum())
        })
        val installT = a.label(s(R.string.apps_local_apk_install), 24, Ui.INK, W.BOLD)
        firstItem = a.hbox().apply {
            setPadding(u(22), 0, u(22), 0); addView(installT)
            look(Looks.primary(20, 1.035f))
            setOnClickListener {
                a.close(this@LocalApkMenu)
                a.install(listOf(Task(null, apk.file, apk.label, if (apk.fromUsb) s(R.string.apps_local_apk_source_usb) else s(R.string.apps_local_apk_source_local))))
            }
        }
        m.addView(firstItem, lp(-1, u(72)))

        val delT = a.label(s(R.string.apps_local_apk_delete), 23, Ui.RED, W.MED)
        val delRow = a.hbox().apply {
            setPadding(u(22), 0, u(22), 0); addView(delT)
            look(Looks.danger(20, 0, 1.035f) { f ->
                if (!f && armed) { armed = false; delT.text = s(R.string.apps_local_apk_delete) }
                delT.setTextColor(if (f) Ui.WHITE else Ui.RED)
            })
            setOnClickListener {
                if (!armed) { armed = true; delT.text = s(R.string.apps_local_apk_delete_confirm); return@setOnClickListener }
                val ok = runCatching { apk.file.delete() }.getOrDefault(false)
                a.close(this@LocalApkMenu)
                a.toast(if (ok) s(R.string.apps_local_apk_deleted, apk.file.name) else s(R.string.apps_local_apk_delete_fail))
                if (ok) changed()
            }
        }
        m.addView(delRow, lp(-1, u(72)))
        root.addView(m, FrameLayout.LayoutParams(u(480), -2, Gravity.CENTER))
    }

    override fun first(): View = firstItem
}
