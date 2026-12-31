package dev.openstream.tv.ui.common

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.room.withTransaction
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.openstream.tv.R
import dev.openstream.tv.data.db.AppDatabase
import dev.openstream.tv.data.prefs.AppPrefs
import dev.openstream.tv.databinding.DialogManageCategoriesBinding
import dev.openstream.tv.databinding.ItemManageCategoryBinding
import dev.openstream.tv.util.ParentalFilter
import dev.openstream.tv.util.isCategoryRestricted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * D-pad and touch friendly dialog to hide/show and reorder Live, Movie, and Series categories.
 * Changes persist immediately in Room and are preserved across future playlist syncs.
 */
object CategoryManagerDialog {

    private const val PAYLOAD_HIDE = "hide"

    private data class CatItem(val rowId: Long, val id: String, val name: String, var hidden: Boolean, var position: Int)

    fun show(activity: AppCompatActivity, db: AppDatabase, profileId: Long, initialKind: String = "live") {
        if (profileId == 0L) return
        val prefs = AppPrefs(activity)
        val binding = DialogManageCategoriesBinding.inflate(activity.layoutInflater)
        var activeKind = initialKind
        val items = ArrayList<CatItem>()
        var lastSortOrderUndo: Pair<String, List<String>>? = null

        lateinit var adapter: CatAdapter

        fun updateUndoButton() {
            val hasSortUndo = lastSortOrderUndo?.first == activeKind
            val hasHiddenUndo = prefs.getCategoryHiddenBackup(profileId, activeKind) != null
            val enabled = hasSortUndo || hasHiddenUndo
            binding.btnUndoCats.isEnabled = enabled
            binding.btnUndoCats.alpha = if (enabled) 1.0f else 0.45f
        }

        fun persistOrder() {
            val snapshot = items.mapIndexed { idx, c -> c.id to idx }
            val kind = activeKind
            activity.lifecycleScope.launch(Dispatchers.IO) {
                db.withTransaction {
                    snapshot.forEach { (catId, pos) ->
                        when (kind) {
                            "live" -> db.liveDao().setPosition(profileId, catId, pos)
                            "movie" -> db.movieDao().setPosition(profileId, catId, pos)
                            else -> db.seriesDao().setPosition(profileId, catId, pos)
                        }
                    }
                }
            }
        }

        fun persistHidden(catId: String, hidden: Boolean) {
            val kind = activeKind
            activity.lifecycleScope.launch(Dispatchers.IO) {
                when (kind) {
                    "live" -> db.liveDao().setHidden(profileId, catId, hidden)
                    "movie" -> db.movieDao().setHidden(profileId, catId, hidden)
                    else -> db.seriesDao().setHidden(profileId, catId, hidden)
                }
            }
        }

        fun persistAllHidden(hiddenMap: Map<String, Boolean>) {
            val kind = activeKind
            activity.lifecycleScope.launch(Dispatchers.IO) {
                db.withTransaction {
                    hiddenMap.forEach { (catId, hidden) ->
                        when (kind) {
                            "live" -> db.liveDao().setHidden(profileId, catId, hidden)
                            "movie" -> db.movieDao().setHidden(profileId, catId, hidden)
                            else -> db.seriesDao().setHidden(profileId, catId, hidden)
                        }
                    }
                }
            }
        }

        fun focusActionAt(targetPos: Int, viewId: Int) {
            val rv = binding.manageCategoriesList
            val lm = rv.layoutManager as? LinearLayoutManager ?: return
            val firstFull = lm.findFirstCompletelyVisibleItemPosition()
            val lastFull = lm.findLastCompletelyVisibleItemPosition()
            fun applyFocus() {
                val vh = rv.findViewHolderForAdapterPosition(targetPos) ?: return
                val target = vh.itemView.findViewById<View>(viewId)
                    ?.takeIf { it.isEnabled && it.visibility == View.VISIBLE }
                    ?: vh.itemView.findViewById<View>(R.id.btnToggleHide)
                target?.requestFocus()
            }
            if (firstFull != RecyclerView.NO_POSITION && targetPos in firstFull..lastFull) {
                applyFocus()
            } else {
                val offset = if (lastFull != RecyclerView.NO_POSITION && targetPos > lastFull) {
                    (rv.height - (rv.getChildAt(0)?.height ?: 0)).coerceAtLeast(0)
                } else {
                    0
                }
                lm.scrollToPositionWithOffset(targetPos, offset)
                rv.post { applyFocus() }
            }
        }

        adapter = CatAdapter(
            items = items,
            onMove = { from, delta ->
                val to = from + delta
                if (from in items.indices && to in items.indices) {
                    if (lastSortOrderUndo?.first != activeKind) {
                        lastSortOrderUndo = activeKind to items.map { it.id }
                        updateUndoButton()
                    }
                    val tmp = items[from]
                    items[from] = items[to]
                    items[to] = tmp
                    adapter.notifyItemMoved(from, to)
                    adapter.notifyItemChanged(from)
                    adapter.notifyItemChanged(to)
                    persistOrder()
                }
            },
            onToggleHidden = { pos ->
                if (pos in items.indices) {
                    val item = items[pos]
                    item.hidden = !item.hidden
                    // Partial payload update keeps focus rock-solid on the eye icon.
                    adapter.notifyItemChanged(pos, PAYLOAD_HIDE)
                    persistHidden(item.id, item.hidden)
                }
            },
            onStepVertical = { pos, delta, viewId ->
                val next = pos + delta
                if (next in items.indices) {
                    focusActionAt(next, viewId)
                    true
                } else {
                    false
                }
            }
        )

        binding.manageCategoriesList.layoutManager = LinearLayoutManager(activity)
        binding.manageCategoriesList.itemAnimator = null
        binding.manageCategoriesList.preserveFocusAfterLayout = true
        binding.manageCategoriesList.adapter = adapter

        fun updateTabStyles() {
            fun style(btn: android.widget.Button, active: Boolean) {
                btn.setBackgroundResource(if (active) R.drawable.selector_login_button else R.drawable.selector_button_secondary)
            }
            style(binding.tabLiveCats, activeKind == "live")
            style(binding.tabMovieCats, activeKind == "movie")
            style(binding.tabSeriesCats, activeKind == "series")
        }

        fun load(kind: String) {
            activeKind = kind
            updateTabStyles()
            updateUndoButton()
            activity.lifecycleScope.launch {
                val parentalOn = ParentalFilter.isActive(prefs)
                val loaded = withContext(Dispatchers.IO) {
                    when (kind) {
                        "live" -> db.liveDao().categories(profileId)
                            .filter { !parentalOn || !prefs.isCategoryRestricted("live", it.categoryId, it.restricted) }
                            .map { CatItem(it.id, it.categoryId, it.name, it.hidden, it.position) }
                        "movie" -> db.movieDao().categories(profileId)
                            .filter { !parentalOn || !prefs.isCategoryRestricted("movie", it.categoryId, it.restricted) }
                            .map { CatItem(it.id, it.categoryId, it.name, it.hidden, it.position) }
                        else -> db.seriesDao().categories(profileId)
                            .filter { !parentalOn || !prefs.isCategoryRestricted("series", it.categoryId, it.restricted) }
                            .map { CatItem(it.id, it.categoryId, it.name, it.hidden, it.position) }
                    }
                }
                items.clear()
                items.addAll(loaded)
                adapter.notifyDataSetChanged()
                updateUndoButton()
                binding.emptyCats.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                binding.manageCategoriesList.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            }
        }

        fun applyBulkHidden(targetHidden: Boolean) {
            if (items.isEmpty()) return
            val prevHidden = items.filter { it.hidden }.map { it.id }.toSet()
            prefs.saveCategoryHiddenBackup(profileId, activeKind, prevHidden)
            lastSortOrderUndo = null
            val map = HashMap<String, Boolean>(items.size)
            items.forEach {
                it.hidden = targetHidden
                map[it.id] = targetHidden
            }
            adapter.notifyItemRangeChanged(0, items.size, PAYLOAD_HIDE)
            persistAllHidden(map)
            updateUndoButton()
        }

        binding.btnSortCats.setOnClickListener {
            if (items.isEmpty()) return@setOnClickListener
            val options = listOf(
                activity.getString(R.string.categories_sort_az),
                activity.getString(R.string.categories_sort_za),
                activity.getString(R.string.categories_sort_default)
            )
            Dialogs.list(activity, activity.getString(R.string.categories_sort_menu), options, -1) { idx ->
                lastSortOrderUndo = activeKind to items.map { it.id }
                when (idx) {
                    0 -> items.sortBy { it.name.lowercase() }
                    1 -> items.sortByDescending { it.name.lowercase() }
                    2 -> {
                        val saved = prefs.getCategoryDefaultOrder(profileId, activeKind)
                        if (saved.isNotEmpty()) {
                            val rank = saved.withIndex().associate { (i, id) -> id to i }
                            items.sortWith(compareBy({ rank[it.id] ?: Int.MAX_VALUE }, { it.rowId }, { it.name.lowercase() }))
                        } else {
                            // Room auto-generated row IDs preserve exact insertion order from the last provider sync.
                            items.sortWith(compareBy({ it.rowId }, { it.name.lowercase() }))
                        }
                    }
                }
                adapter.notifyDataSetChanged()
                persistOrder()
                updateUndoButton()
            }
        }

        binding.btnVisibilityCats.setOnClickListener {
            if (items.isEmpty()) return@setOnClickListener
            val options = listOf(
                activity.getString(R.string.categories_show_all),
                activity.getString(R.string.categories_hide_all)
            )
            Dialogs.list(activity, activity.getString(R.string.categories_visibility_menu), options, -1) { idx ->
                if (idx == 0) {
                    val hiddenCount = items.count { it.hidden }
                    if (hiddenCount == 0) return@list
                    val dlg = MaterialAlertDialogBuilder(activity, R.style.Theme_OpenStream_Dialog)
                        .setTitle(R.string.categories_show_all)
                        .setMessage(R.string.categories_show_all_confirm)
                        .setPositiveButton(R.string.categories_show_all) { _, _ -> applyBulkHidden(false) }
                        .setNegativeButton(R.string.cancel, null)
                        .create()
                    dlg.setOnShowListener {
                        dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
                    }
                    dlg.show()
                } else {
                    val visibleCount = items.count { !it.hidden }
                    if (visibleCount == 0) return@list
                    val dlg = MaterialAlertDialogBuilder(activity, R.style.Theme_OpenStream_Dialog)
                        .setTitle(R.string.categories_hide_all)
                        .setMessage(R.string.categories_hide_all_confirm)
                        .setPositiveButton(R.string.categories_hide_all) { _, _ -> applyBulkHidden(true) }
                        .setNegativeButton(R.string.cancel, null)
                        .create()
                    dlg.setOnShowListener {
                        dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.requestFocus()
                    }
                    dlg.show()
                }
            }
        }

        binding.btnUndoCats.setOnClickListener {
            val sortUndo = lastSortOrderUndo
            if (sortUndo != null && sortUndo.first == activeKind) {
                val rank = sortUndo.second.withIndex().associate { (i, id) -> id to i }
                items.sortBy { rank[it.id] ?: Int.MAX_VALUE }
                lastSortOrderUndo = null
                adapter.notifyDataSetChanged()
                persistOrder()
                updateUndoButton()
                return@setOnClickListener
            }
            val backup = prefs.getCategoryHiddenBackup(profileId, activeKind) ?: return@setOnClickListener
            val map = HashMap<String, Boolean>(items.size)
            items.forEach {
                val h = backup.contains(it.id)
                it.hidden = h
                map[it.id] = h
            }
            prefs.clearCategoryHiddenBackup(profileId, activeKind)
            adapter.notifyItemRangeChanged(0, items.size, PAYLOAD_HIDE)
            persistAllHidden(map)
            updateUndoButton()
        }

        binding.tabLiveCats.setOnClickListener { load("live") }
        binding.tabMovieCats.setOnClickListener { load("movie") }
        binding.tabSeriesCats.setOnClickListener { load("series") }
        load(initialKind)

        MaterialAlertDialogBuilder(activity, R.style.Theme_OpenStream_Dialog)
            .setTitle(R.string.settings_manage_categories)
            .setView(binding.root)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private class CatAdapter(
        private val items: List<CatItem>,
        private val onMove: (Int, Int) -> Unit,
        private val onToggleHidden: (Int) -> Unit,
        private val onStepVertical: (pos: Int, delta: Int, viewId: Int) -> Boolean
    ) : RecyclerView.Adapter<CatAdapter.VH>() {

        private val stableIds = HashMap<String, Long>()
        private var nextStableId = 1L

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long {
            val item = items.getOrNull(position) ?: return RecyclerView.NO_ID
            return stableIds.getOrPut(item.id) { nextStableId++ }
        }

        class VH(val b: ItemManageCategoryBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemManageCategoryBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_HIDE }) {
                val item = items.getOrNull(position) ?: return
                bindVisibility(holder.b, item)
                return
            }
            onBindViewHolder(holder, position)
        }

        private fun bindVisibility(b: ItemManageCategoryBinding, item: CatItem) {
            b.catName.alpha = if (item.hidden) 0.45f else 1.0f
            b.btnToggleHide.setImageResource(if (item.hidden) R.drawable.ic_eye_closed else R.drawable.ic_eye_open)
            b.btnToggleHide.alpha = if (item.hidden) 0.6f else 1.0f
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val b = holder.b
            b.catName.text = item.name
            bindVisibility(b, item)

            b.btnMoveUp.isEnabled = position > 0
            b.btnMoveUp.alpha = if (position > 0) 1.0f else 0.3f
            b.btnMoveDown.isEnabled = position < items.lastIndex
            b.btnMoveDown.alpha = if (position < items.lastIndex) 1.0f else 0.3f

            b.btnMoveUp.setOnClickListener {
                val p = holder.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) onMove(p, -1)
            }
            b.btnMoveDown.setOnClickListener {
                val p = holder.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) onMove(p, 1)
            }
            b.btnToggleHide.setOnClickListener {
                val p = holder.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) onToggleHidden(p)
            }

            fun wireVerticalNav(v: View) {
                v.setOnKeyListener { view, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    val delta = when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_DOWN -> 1
                        KeyEvent.KEYCODE_DPAD_UP -> -1
                        else -> return@setOnKeyListener false
                    }
                    val p = holder.bindingAdapterPosition
                    if (p == RecyclerView.NO_POSITION) return@setOnKeyListener false
                    onStepVertical(p, delta, view.id)
                }
            }
            wireVerticalNav(b.btnMoveUp)
            wireVerticalNav(b.btnMoveDown)
            wireVerticalNav(b.btnToggleHide)
        }
    }
}
