package app.tvbee.pages

import app.tvbee.ui.roundClip
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.leanback.widget.BaseGridView
import androidx.leanback.widget.HorizontalGridView
import androidx.leanback.widget.VerticalGridView
import androidx.recyclerview.widget.RecyclerView
import app.tvbee.MainActivity
import app.tvbee.Page
import app.tvbee.R
import app.tvbee.s
import app.tvbee.net.Api
import app.tvbee.net.AppInfo
import app.tvbee.net.Async
import app.tvbee.net.Icons
import app.tvbee.net.Installed
import app.tvbee.net.Pm
import app.tvbee.net.apps
import app.tvbee.net.objects
import app.tvbee.overlays.ResultOverlay
import app.tvbee.ui.HoneycombLoader
import app.tvbee.ui.Looks
import app.tvbee.ui.Ui
import app.tvbee.ui.W
import app.tvbee.ui.hbox
import app.tvbee.ui.label
import app.tvbee.ui.look
import app.tvbee.ui.lp
import app.tvbee.ui.mb
import app.tvbee.ui.tint
import app.tvbee.ui.tnum
import app.tvbee.ui.u
import app.tvbee.ui.vbox
import org.json.JSONObject

/**
 * The shop window built on Leanback nested RecyclerViews: an outer VerticalGridView of rows,
 * where each collection, ranking, and category row is an inner HorizontalGridView with recycled ViewHolders.
 */
class EssentialsPage(a: MainActivity) : Page(a) {
    override val root = FrameLayout(a).apply { clipChildren = false }

    private sealed class RowModel(var lastCol: Int = 0) {
        class Hero(val json: JSONObject, val apps: List<AppInfo>) : RowModel()
        class Scenes(val title: String, val note: String, val items: List<JSONObject>) : RowModel()
        class Rank(val title: String, val note: String, val items: List<AppInfo>) : RowModel()
        class Section(val title: String, val note: String, val items: List<AppInfo>) : RowModel()
    }

    private val rows = mutableListOf<RowModel>()
    private val rowAdapter = OuterRowAdapter()
    private val sharedAppCardPool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 24) }

    private val verticalGrid = VerticalGridView(a).apply {
        setNumColumns(1)
        verticalSpacing = u(14)
        windowAlignment = BaseGridView.WINDOW_ALIGN_BOTH_EDGE
        windowAlignmentOffsetPercent = 36f
        itemAlignmentOffsetPercent = 50f
        clipChildren = true
        clipToPadding = false
        setPadding(0, u(18), 0, u(140))
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        itemAnimator = null
        setItemViewCacheSize(4)
        adapter = rowAdapter
    }

    private val stateBox = a.vbox(16).apply {
        setPadding(u(Ui.MX), u(36), u(Ui.MX), 0)
        visibility = View.GONE
    }
    private var stateFirstFocus: View? = null
    private var loaded = false

    companion object {
        private const val TYPE_HERO = 0
        private const val TYPE_SCENES = 1
        private const val TYPE_RANK = 2
        private const val TYPE_SECTION = 3
        private const val PAYLOAD_STATE = "state"
        const val CARD_W = 382
    }

    init {
        val header = a.hbox(22).apply {
            gravity = Gravity.BOTTOM
            setPadding(u(Ui.MX), 0, u(Ui.MX), 0)
            addView(a.label(s(R.string.tab_essentials), 52, Ui.INK, W.LIGHT))
            addView(a.label(s(R.string.essentials_subtitle), 22, Ui.TER))
        }

        val scrollTop = u(262)
        val gridClip = FrameLayout(a).apply {
            clipChildren = true
            clipToPadding = true
            if (Build.VERSION.SDK_INT >= 21) {
                outlineProvider = android.view.ViewOutlineProvider.BOUNDS
                clipToOutline = true
            }
            addView(verticalGrid, FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(gridClip, FrameLayout.LayoutParams(-1, -1).apply { topMargin = scrollTop })
        root.addView(stateBox, FrameLayout.LayoutParams(-1, -2).apply { topMargin = scrollTop })

        val topFade = FrameLayout(a).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Ui.BG, Ui.alpha(Ui.BG, 0))
            )
        }
        root.addView(topFade, FrameLayout.LayoutParams(-1, u(24), Gravity.TOP).apply { topMargin = scrollTop })
        root.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = u(188) })

        val bottomFade = FrameLayout(a).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Ui.BG, Ui.alpha(Ui.BG, 0xF0), Ui.alpha(Ui.BG, 0))
            )
        }
        root.addView(bottomFade, FrameLayout.LayoutParams(-1, u(120), Gravity.BOTTOM))
        showLoading()
    }

    private fun showLoading() {
        verticalGrid.visibility = View.GONE
        stateBox.visibility = View.VISIBLE
        stateBox.removeAllViews(); stateFirstFocus = null
        stateBox.addView(a.hbox(20).apply {
            addView(HoneycombLoader(a))
            addView(a.label(s(R.string.essentials_loading), 26, Ui.SUB, W.MED))
        })
    }

    private fun isInside(v: View?, parent: View): Boolean {
        var cur: Any? = v
        while (cur is View) { if (cur === parent) return true; cur = cur.parent }
        return false
    }

    override fun first(): View? {
        if (verticalGrid.visibility == View.VISIBLE && rows.isNotEmpty()) {
            val rowIdx = verticalGrid.selectedPosition.coerceIn(0, rows.lastIndex)
            val vh = verticalGrid.findViewHolderForAdapterPosition(rowIdx) as? OuterVH
            vh?.focusTarget(rows[rowIdx].lastCol)?.let { return it }
            if (verticalGrid.childCount > 0) {
                (verticalGrid.getChildViewHolder(verticalGrid.getChildAt(0)) as? OuterVH)?.focusTarget(0)?.let { return it }
            }
        }
        return stateFirstFocus
    }

    override fun onShow() { if (!loaded) load() else refreshStates() }

    private fun focusOuterRow(rowIdx: Int) {
        if (rowIdx !in rows.indices) return
        val col = rows[rowIdx].lastCol
        verticalGrid.setSelectedPositionSmooth(rowIdx)
        val vh = verticalGrid.findViewHolderForAdapterPosition(rowIdx) as? OuterVH
        if (vh != null) {
            vh.focusAt(col)
        } else {
            verticalGrid.post {
                (verticalGrid.findViewHolderForAdapterPosition(rowIdx) as? OuterVH)?.focusAt(col)
            }
        }
    }

    override fun onKey(keyCode: Int, e: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT &&
            keyCode != KeyEvent.KEYCODE_DPAD_RIGHT &&
            keyCode != KeyEvent.KEYCODE_DPAD_UP &&
            keyCode != KeyEvent.KEYCODE_DPAD_DOWN
        ) return false
        val f = a.currentFocus ?: return false
        if (!isInside(f, verticalGrid)) return false

        val rowView = verticalGrid.findContainingItemView(f) ?: return false
        val rowIdx = verticalGrid.getChildAdapterPosition(rowView)
        if (rowIdx !in rows.indices) return false
        val outerVh = verticalGrid.getChildViewHolder(rowView) as? OuterVH ?: return false
        val model = rows[rowIdx]

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (rowIdx == 0) {
                    a.focusTab()
                    return true
                }
                focusOuterRow(rowIdx - 1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (rowIdx < rows.lastIndex) {
                    focusOuterRow(rowIdx + 1)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                outerVh.moveHorizontal(model, -1, f)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                outerVh.moveHorizontal(model, +1, f)
                return true
            }
        }
        return false
    }

    private fun load() {
        showLoading()
        Async.run({ Api.get("/api/featured") }) { r ->
            r.onSuccess { loaded = true; render(it) }
            r.onFailure { e ->
                rows.clear(); rowAdapter.notifyDataSetChanged()
                verticalGrid.visibility = View.GONE
                stateBox.visibility = View.VISIBLE
                stateBox.removeAllViews(); stateFirstFocus = null
                stateBox.addView(a.label(e.message ?: s(R.string.essentials_load_failed), 30, Ui.INK, W.MED))
                stateBox.addView(a.label(s(R.string.essentials_check_net), 22, Ui.SUB), lp().apply { topMargin = u(10) })
                val retry = a.label(s(R.string.essentials_reload), 23, Ui.INK, W.MED).apply {
                    setPadding(u(30), u(15), u(30), u(15))
                    look(Looks.primary(999, 1.07f))
                    setOnClickListener { load() }
                }
                stateFirstFocus = retry
                stateBox.addView(retry, lp().apply { topMargin = u(26) })
            }
        }
    }

    private fun render(j: JSONObject) {
        rows.clear()
        j.optJSONObject("hero")?.let { h ->
            rows += RowModel.Hero(h, h.optJSONArray("apps").apps())
        }
        val heroCode = j.optJSONObject("hero")?.optString("code")
        val scenes = j.optJSONArray("collections").objects().filter { it.optString("code") != heroCode }
        if (scenes.isNotEmpty()) {
            rows += RowModel.Scenes(s(R.string.essentials_scenes_title), s(R.string.essentials_scenes_note), scenes)
        }
        val rankApps = j.optJSONArray("rank").objects().mapNotNull { it.optJSONArray("apps").apps().firstOrNull() }
        if (rankApps.isNotEmpty()) {
            rows += RowModel.Rank(s(R.string.essentials_rank_title), s(R.string.essentials_rank_note), rankApps)
        }
        for (sec in j.optJSONArray("sections").objects()) {
            val list = sec.optJSONArray("apps").apps()
            if (list.isNotEmpty()) {
                rows += RowModel.Section(sec.optString("title"), s(R.string.result_count_unit, list.size), list)
            }
        }

        stateBox.visibility = View.GONE
        stateFirstFocus = null
        verticalGrid.visibility = View.VISIBLE
        rowAdapter.notifyDataSetChanged()
        verticalGrid.selectedPosition = 0
    }

    private fun refreshStates() {
        if (rows.isEmpty()) return
        rowAdapter.notifyItemRangeChanged(0, rows.size, PAYLOAD_STATE)
    }

    private fun open(code: String) {
        Async.run({ Api.get("/api/code/$code") }) { r ->
            r.onSuccess { a.open(ResultOverlay(a, it, s(R.string.tab_essentials))) }
            r.onFailure { a.toast(it.message ?: s(R.string.search_open_failed)) }
        }
    }

    private fun totalSize(list: List<AppInfo>): String {
        val known = list.filter { it.size > 0 }
        return if (known.size == list.size && known.isNotEmpty()) mb(known.sumOf { it.size }) else s(R.string.essentials_channel_official)
    }

    private fun bindCollectionChip(list: List<AppInfo>, chip: TextView) {
        val done = list.count { Pm.state(it).let { st -> st == Installed.SAME || st == Installed.NEWER } }
        when {
            done == list.size && list.isNotEmpty() -> { chip.text = s(R.string.essentials_all_installed); chip.tint(Ui.GREEN) }
            done > 0 -> { chip.text = s(R.string.essentials_partial_installed, done, list.size); chip.tint(Ui.SUB) }
            else -> { chip.text = s(R.string.essentials_install_all_chip); chip.tint(Ui.BEE_DEEP) }
        }
    }

    private fun bindAppStatus(app: AppInfo, status: TextView) {
        when (Pm.state(app)) {
            Installed.SAME, Installed.NEWER -> { status.text = s(R.string.result_state_installed); status.tint(Ui.GREEN) }
            Installed.OLDER -> { status.text = s(R.string.result_state_updatable); status.tint(Ui.BEE_DEEP) }
            Installed.NONE -> { status.text = app.origin; status.tint(Ui.TER) }
        }
    }

    private fun loadIconInto(iv: ImageView, app: AppInfo) {
        val key = "${app.id}:${app.pkg}:${app.icon ?: ""}"
        iv.tag = key
        Icons.load(app) { d -> if (iv.tag == key) iv.setImageDrawable(d) }
    }

    private fun createIconView(size: Int, radius: Int): ImageView = ImageView(a).apply {
        roundClip(); scaleType = ImageView.ScaleType.FIT_CENTER; background = Ui.round(Ui.ICON_BG, radius)
        layoutParams = lp(u(size), u(size))
    }

    private fun createShelfGrid(gapPx: Int, rowHeightPx: Int): HorizontalGridView = HorizontalGridView(a).apply {
        setRowHeight(rowHeightPx)
        horizontalSpacing = u(gapPx)
        windowAlignment = BaseGridView.WINDOW_ALIGN_BOTH_EDGE
        windowAlignmentOffsetPercent = 28f
        itemAlignmentOffsetPercent = 0f
        clipChildren = false
        clipToPadding = false
        setPadding(u(Ui.MX), u(16), u(Ui.MX), u(24))
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        itemAnimator = null
        setItemViewCacheSize(8)
    }

    // ---------------- Outer VerticalGridView ViewHolders ----------------
    private abstract inner class OuterVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        abstract fun focusTarget(col: Int): View?
        abstract fun focusAt(col: Int)
        open fun moveHorizontal(model: RowModel, delta: Int, currentFocus: View) {}
        open fun refreshState(model: RowModel) {}
    }

    private inner class HeroVH(
        wrapper: FrameLayout,
        val card: LinearLayout,
        val codeLabel: TextView,
        val nameLabel: TextView,
        val taglineLabel: TextView,
        val metaLabel: TextView,
        val chip: TextView,
        val iconViews: List<ImageView>,
    ) : OuterVH(wrapper) {
        var boundCode: String = ""

        override fun focusTarget(col: Int): View = card
        override fun focusAt(col: Int) { card.requestFocus() }
        override fun refreshState(model: RowModel) {
            (model as? RowModel.Hero)?.let { bindCollectionChip(it.apps, chip) }
        }
    }

    private inner class ShelfVH(
        container: LinearLayout,
        val titleLabel: TextView,
        val noteLabel: TextView,
        val shelf: HorizontalGridView,
    ) : OuterVH(container) {
        override fun focusTarget(col: Int): View? {
            val count = shelf.adapter?.itemCount ?: 0
            if (count <= 0) return null
            val target = col.coerceIn(0, count - 1)
            return shelf.findViewHolderForAdapterPosition(target)?.itemView
                ?: if (shelf.childCount > 0) shelf.getChildAt(0) else null
        }

        override fun focusAt(col: Int) {
            val count = shelf.adapter?.itemCount ?: 0
            if (count <= 0) return
            val target = col.coerceIn(0, count - 1)
            shelf.setSelectedPositionSmooth(target)
            shelf.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                ?: shelf.post { shelf.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus() }
        }

        override fun moveHorizontal(model: RowModel, delta: Int, currentFocus: View) {
            val count = shelf.adapter?.itemCount ?: 0
            if (count <= 0) return
            val cur = shelf.findContainingViewHolder(currentFocus)?.bindingAdapterPosition ?: model.lastCol
            val next = (cur + delta).coerceIn(0, count - 1)
            if (next == cur) return
            model.lastCol = next
            shelf.setSelectedPositionSmooth(next)
            shelf.findViewHolderForAdapterPosition(next)?.itemView?.requestFocus()
                ?: shelf.post { shelf.findViewHolderForAdapterPosition(next)?.itemView?.requestFocus() }
        }

        override fun refreshState(model: RowModel) {
            val count = shelf.adapter?.itemCount ?: 0
            if (count > 0) shelf.adapter?.notifyItemRangeChanged(0, count, PAYLOAD_STATE)
        }
    }

    private inner class OuterRowAdapter : RecyclerView.Adapter<OuterVH>() {
        override fun getItemCount(): Int = rows.size

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is RowModel.Hero -> TYPE_HERO
            is RowModel.Scenes -> TYPE_SCENES
            is RowModel.Rank -> TYPE_RANK
            is RowModel.Section -> TYPE_SECTION
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): OuterVH = when (viewType) {
            TYPE_HERO -> createHeroVH()
            TYPE_SCENES -> createShelfVH(gapPx = 28, rowHeightPx = u(264), adapter = SceneShelfAdapter())
            TYPE_RANK -> createShelfVH(gapPx = 22, rowHeightPx = u(150), adapter = RankShelfAdapter())
            else -> createShelfVH(gapPx = 24, rowHeightPx = u(250), adapter = AppShelfAdapter(), pool = sharedAppCardPool)
        }

        private fun createHeroVH(): HeroVH {
            val codeLabel = a.label("", 30, Ui.INK, W.BOLD, 0.16f).tnum()
            val nameLabel = a.label("", 58, Ui.INK, W.MED)
            val taglineLabel = a.label("", 25, Ui.SUB).apply {
                maxLines = 2; ellipsize = null; setLineSpacing(0f, 1.25f)
            }
            val metaLabel = a.label("", 21, Ui.TER).tnum()
            val chip = a.label("", 21, Ui.INK, W.MED).tnum()
            val iconViews = mutableListOf<ImageView>()
            val iconsBox = a.vbox(16).apply {
                repeat(2) {
                    addView(a.hbox(16).apply {
                        repeat(4) {
                            val iv = createIconView(92, 24)
                            iconViews += iv
                            addView(iv)
                        }
                    })
                }
            }
            val card = a.hbox(0).apply {
                setPadding(u(56), u(48), u(56), u(48)); clipChildren = false
                addView(a.vbox(0).apply {
                    addView(a.hbox(14).apply {
                        addView(a.label(s(R.string.essentials_featured_badge), 21, Ui.ON_BEE, W.MED).apply { background = Ui.round(Ui.BEE, 999); setPadding(u(16), u(6), u(16), u(6)) })
                        addView(a.label(s(R.string.result_chip_code), 22, Ui.SUB))
                        addView(codeLabel)
                    })
                    addView(nameLabel, lp().apply { topMargin = u(22) })
                    addView(taglineLabel, lp(u(760), -2).apply { topMargin = u(12) })
                    addView(a.hbox(20).apply {
                        addView(metaLabel)
                        addView(chip)
                    }, lp().apply { topMargin = u(30) })
                }, lp(0, -2, 1f))
                addView(iconsBox)
                look(app.tvbee.ui.Look({ Ui.round(Ui.HONEY_PLATE, 40) }, { Ui.round(Ui.INK, 40) }, 1.018f, 10))
            }
            val wrap = FrameLayout(a).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                clipChildren = false; clipToPadding = false
                setPadding(u(Ui.MX), u(14), u(Ui.MX), u(22))
                addView(card, FrameLayout.LayoutParams(-1, -2))
            }
            val vh = HeroVH(wrap, card, codeLabel, nameLabel, taglineLabel, metaLabel, chip, iconViews)
            card.setOnClickListener { if (vh.boundCode.isNotEmpty()) open(vh.boundCode) }
            return vh
        }

        private fun createShelfVH(
            gapPx: Int,
            rowHeightPx: Int,
            adapter: RecyclerView.Adapter<*>,
            pool: RecyclerView.RecycledViewPool? = null,
        ): ShelfVH {
            val titleLabel = a.label("", 28, Ui.INK, W.MED)
            val noteLabel = a.label("", 21, Ui.TER)
            val shelf = createShelfGrid(gapPx, rowHeightPx).apply {
                if (pool != null) setRecycledViewPool(pool)
                this.adapter = adapter
            }
            val container = a.vbox(0).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                clipChildren = false; clipToPadding = false
                addView(a.hbox(16).apply {
                    gravity = Gravity.BOTTOM
                    setPadding(u(Ui.MX), u(18), u(Ui.MX), u(4))
                    addView(titleLabel)
                    addView(noteLabel)
                }, lp(-1, -2))
                addView(shelf, lp(-1, rowHeightPx + u(40)))
            }
            return ShelfVH(container, titleLabel, noteLabel, shelf)
        }

        override fun onBindViewHolder(holder: OuterVH, position: Int) {
            when (val m = rows[position]) {
                is RowModel.Hero -> {
                    val h = holder as HeroVH
                    h.boundCode = m.json.optString("code")
                    h.codeLabel.text = h.boundCode
                    h.nameLabel.text = m.json.optString("name")
                    h.taglineLabel.text = m.json.optString("tagline").ifEmpty { s(R.string.essentials_hero_tagline_default, m.apps.size) }
                    h.metaLabel.text = s(R.string.essentials_hero_meta, m.apps.size, totalSize(m.apps), m.json.optString("creator"))
                    bindCollectionChip(m.apps, h.chip)
                    h.iconViews.forEachIndexed { idx, iv ->
                        val app = m.apps.getOrNull(idx)
                        if (app != null) {
                            iv.visibility = View.VISIBLE
                            loadIconInto(iv, app)
                        } else {
                            iv.visibility = View.INVISIBLE
                        }
                    }
                }
                is RowModel.Scenes -> {
                    val s = holder as ShelfVH
                    s.titleLabel.text = m.title
                    s.noteLabel.text = m.note
                    (s.shelf.adapter as SceneShelfAdapter).submit(m.items)
                    if (m.lastCol > 0) s.shelf.selectedPosition = m.lastCol.coerceIn(0, (m.items.size - 1).coerceAtLeast(0))
                }
                is RowModel.Rank -> {
                    val s = holder as ShelfVH
                    s.titleLabel.text = m.title
                    s.noteLabel.text = m.note
                    (s.shelf.adapter as RankShelfAdapter).submit(m.items)
                    if (m.lastCol > 0) s.shelf.selectedPosition = m.lastCol.coerceIn(0, (m.items.size - 1).coerceAtLeast(0))
                }
                is RowModel.Section -> {
                    val s = holder as ShelfVH
                    s.titleLabel.text = m.title
                    s.noteLabel.text = m.note
                    (s.shelf.adapter as AppShelfAdapter).submit(m.items)
                    if (m.lastCol > 0) s.shelf.selectedPosition = m.lastCol.coerceIn(0, (m.items.size - 1).coerceAtLeast(0))
                }
            }
        }

        override fun onBindViewHolder(holder: OuterVH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_STATE }) {
                holder.refreshState(rows[position])
                return
            }
            onBindViewHolder(holder, position)
        }
    }

    // ---------------- Inner HorizontalGridView Adapters ----------------
    private inner class SceneVH(
        rootView: LinearLayout,
        val codeLabel: TextView,
        val chip: TextView,
        val nameLabel: TextView,
        val taglineLabel: TextView,
        val icons: List<ImageView>,
        val moreLabel: TextView,
    ) : RecyclerView.ViewHolder(rootView) {
        var boundCode = ""
        var boundApps: List<AppInfo> = emptyList()
    }

    private inner class SceneShelfAdapter : RecyclerView.Adapter<SceneVH>() {
        private var items: List<JSONObject> = emptyList()
        fun submit(next: List<JSONObject>) { items = next; notifyDataSetChanged() }
        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SceneVH {
            val codeLabel = a.label("", 24, Ui.INK, W.BOLD, 0.14f).tnum()
            val chip = a.label("", 19, Ui.SUB, W.MED).tnum()
            val nameLabel = a.label("", 34, Ui.INK, W.MED)
            val taglineLabel = a.label("", 20, Ui.SUB)
            val icons = List(5) { createIconView(64, 18) }
            val moreLabel = a.label("", 20, Ui.SUB, W.BOLD).tnum().apply {
                gravity = Gravity.CENTER; background = Ui.round(Ui.FILL, 18); visibility = View.GONE
            }
            val card = a.vbox(0).apply {
                layoutParams = ViewGroup.LayoutParams(u(520), u(264))
                setPadding(u(32), u(28), u(32), u(26))
                addView(FrameLayout(a).apply {
                    addView(codeLabel, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
                    addView(chip, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
                }, lp(-1, -2))
                addView(nameLabel, lp().apply { topMargin = u(14) })
                addView(taglineLabel, lp(-1, -2).apply { topMargin = u(6) })
                addView(a.hbox(12).apply {
                    icons.forEach { addView(it) }
                    addView(moreLabel, lp(u(64), u(64)))
                }, lp().apply { topMargin = u(22) })
                look(Looks.card(32, 1.032f))
            }
            val vh = SceneVH(card, codeLabel, chip, nameLabel, taglineLabel, icons, moreLabel)
            card.setOnClickListener { if (vh.boundCode.isNotEmpty()) open(vh.boundCode) }
            return vh
        }

        override fun onBindViewHolder(holder: SceneVH, position: Int) {
            val c = items[position]
            val list = c.optJSONArray("apps").apps()
            holder.boundCode = c.optString("code")
            holder.boundApps = list
            holder.codeLabel.text = holder.boundCode
            holder.nameLabel.text = c.optString("name")
            holder.taglineLabel.text = c.optString("tagline").ifEmpty { s(R.string.essentials_scene_tagline_default, c.optString("creator")) }
            bindCollectionChip(list, holder.chip)
            holder.icons.forEachIndexed { idx, iv ->
                val app = list.getOrNull(idx)
                if (app != null) { iv.visibility = View.VISIBLE; loadIconInto(iv, app) }
                else iv.visibility = View.GONE
            }
            if (list.size > 5) {
                holder.moreLabel.visibility = View.VISIBLE
                holder.moreLabel.text = "+${list.size - 5}"
            } else {
                holder.moreLabel.visibility = View.GONE
            }
        }

        override fun onBindViewHolder(holder: SceneVH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_STATE }) {
                bindCollectionChip(holder.boundApps, holder.chip)
                return
            }
            onBindViewHolder(holder, position)
        }
    }

    private inner class RankVH(
        rootView: LinearLayout,
        val numLabel: TextView,
        val iv: ImageView,
        val nameLabel: TextView,
        val codeLabel: TextView,
    ) : RecyclerView.ViewHolder(rootView) {
        var boundCode: String? = null
    }

    private inner class RankShelfAdapter : RecyclerView.Adapter<RankVH>() {
        private var items: List<AppInfo> = emptyList()
        fun submit(next: List<AppInfo>) { items = next; notifyDataSetChanged() }
        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RankVH {
            val numLabel = a.label("", 50, Ui.TER, W.BOLD).tnum().apply { gravity = Gravity.CENTER; ellipsize = null }
            val iv = createIconView(76, 20)
            val nameLabel = a.label("", 24, Ui.INK, W.MED)
            val codeLabel = a.label("", 20, Ui.SUB, W.MED, 0.06f).tnum()
            val card = a.hbox(16).apply {
                layoutParams = ViewGroup.LayoutParams(u(386), u(150))
                setPadding(u(20), u(20), u(24), u(20))
                addView(numLabel, lp(u(64), -2))
                addView(iv)
                addView(a.vbox(4).apply { addView(nameLabel); addView(codeLabel) }, lp(0, -2, 1f))
                look(Looks.card(26, 1.035f))
            }
            val vh = RankVH(card, numLabel, iv, nameLabel, codeLabel)
            card.setOnClickListener { vh.boundCode?.let { open(it) } }
            return vh
        }

        override fun onBindViewHolder(holder: RankVH, position: Int) {
            val app = items[position]
            val n = position + 1
            holder.boundCode = app.code
            holder.numLabel.text = "$n"
            holder.numLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.uf(if (n >= 10) 42 else 50))
            holder.numLabel.tint(if (n <= 3) Ui.BEE_DEEP else Ui.TER)
            loadIconInto(holder.iv, app)
            holder.nameLabel.text = app.name
            holder.codeLabel.text = s(R.string.essentials_code_prefix, app.code ?: "")
        }
    }

    private inner class AppCardVH(
        rootView: LinearLayout,
        val iv: ImageView,
        val nameLabel: TextView,
        val codeLabel: TextView,
        val descLabel: TextView,
        val statusLabel: TextView,
    ) : RecyclerView.ViewHolder(rootView) {
        var boundApp: AppInfo? = null
    }

    private inner class AppShelfAdapter : RecyclerView.Adapter<AppCardVH>() {
        private var items: List<AppInfo> = emptyList()
        fun submit(next: List<AppInfo>) { items = next; notifyDataSetChanged() }
        override fun getItemViewType(position: Int): Int = 0
        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppCardVH {
            val iv = createIconView(84, 22)
            val nameLabel = a.label("", 26, Ui.INK, W.MED)
            val codeLabel = a.label("", 21, Ui.SUB, W.MED, 0.06f).tnum()
            val descLabel = a.label("", 21, Ui.SUB).apply {
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(0f, 1.24f)
            }
            val statusLabel = a.label("", 19, Ui.TER).tnum()
            val hint = a.label(s(R.string.essentials_ok_view), 19, Ui.BEE_DEEP, W.MED).apply { alpha = 0f }
            val card = a.vbox().apply {
                layoutParams = ViewGroup.LayoutParams(u(CARD_W), u(250))
                setPadding(u(26), u(24), u(26), u(22))
                addView(a.hbox(18).apply {
                    addView(iv)
                    addView(a.vbox(6).apply { addView(nameLabel); addView(codeLabel) }, lp(0, -2, 1f))
                })
                addView(descLabel, lp(-1, -2).apply { topMargin = u(16) })
                addView(View(a), lp(1, 0, 1f))
                addView(FrameLayout(a).apply {
                    addView(statusLabel, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
                    addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
                }, lp(-1, u(30)))
                look(Looks.card(30, 1.035f) { f -> hint.alpha = if (f) 1f else 0f })
            }
            val vh = AppCardVH(card, iv, nameLabel, codeLabel, descLabel, statusLabel)
            card.setOnClickListener { vh.boundApp?.code?.let { open(it) } }
            return vh
        }

        override fun onBindViewHolder(holder: AppCardVH, position: Int) {
            val app = items[position]
            holder.boundApp = app
            loadIconInto(holder.iv, app)
            holder.nameLabel.text = app.name
            holder.codeLabel.text = s(R.string.essentials_code_prefix, app.code ?: "")
            holder.descLabel.text = app.desc.ifEmpty { s(R.string.essentials_desc_default) }
            bindAppStatus(app, holder.statusLabel)
        }

        override fun onBindViewHolder(holder: AppCardVH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_STATE }) {
                holder.boundApp?.let { bindAppStatus(it, holder.statusLabel) }
                return
            }
            onBindViewHolder(holder, position)
        }
    }
}
