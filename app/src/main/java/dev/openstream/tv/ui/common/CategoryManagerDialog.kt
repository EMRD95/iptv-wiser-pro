package dev.openstream.tv.ui.common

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
import dev.openstream.tv.databinding.DialogManageCategoriesBinding
import dev.openstream.tv.databinding.ItemManageCategoryBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * D-pad and touch friendly dialog to hide/show and reorder Live, Movie, and Series categories.
 * Changes persist immediately in Room and are preserved across future playlist syncs.
 */
object CategoryManagerDialog {

    private data class CatItem(val id: String, val name: String, var hidden: Boolean, var position: Int)

    fun show(activity: AppCompatActivity, db: AppDatabase, profileId: Long, initialKind: String = "live") {
        if (profileId == 0L) return
        val binding = DialogManageCategoriesBinding.inflate(activity.layoutInflater)
        var activeKind = initialKind
        val items = ArrayList<CatItem>()

        lateinit var adapter: CatAdapter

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

        adapter = CatAdapter(
            items = items,
            onMove = { from, delta ->
                val to = from + delta
                if (from in items.indices && to in items.indices) {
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
                    adapter.notifyItemChanged(pos)
                    persistHidden(item.id, item.hidden)
                }
            }
        )

        binding.manageCategoriesList.layoutManager = LinearLayoutManager(activity)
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
            activity.lifecycleScope.launch {
                val loaded = withContext(Dispatchers.IO) {
                    when (kind) {
                        "live" -> db.liveDao().categories(profileId).map { CatItem(it.categoryId, it.name, it.hidden, it.position) }
                        "movie" -> db.movieDao().categories(profileId).map { CatItem(it.categoryId, it.name, it.hidden, it.position) }
                        else -> db.seriesDao().categories(profileId).map { CatItem(it.categoryId, it.name, it.hidden, it.position) }
                    }
                }
                items.clear()
                items.addAll(loaded)
                adapter.notifyDataSetChanged()
                binding.emptyCats.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                binding.manageCategoriesList.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            }
        }

        binding.btnSortAZ.setOnClickListener {
            items.sortBy { it.name.lowercase() }
            adapter.notifyDataSetChanged()
            persistOrder()
        }
        binding.btnSortZA.setOnClickListener {
            items.sortByDescending { it.name.lowercase() }
            adapter.notifyDataSetChanged()
            persistOrder()
        }
        binding.btnShowAllCats.setOnClickListener {
            val kind = activeKind
            items.forEach { it.hidden = false }
            adapter.notifyDataSetChanged()
            activity.lifecycleScope.launch(Dispatchers.IO) {
                db.withTransaction {
                    items.forEach { c ->
                        when (kind) {
                            "live" -> db.liveDao().setHidden(profileId, c.id, false)
                            "movie" -> db.movieDao().setHidden(profileId, c.id, false)
                            else -> db.seriesDao().setHidden(profileId, c.id, false)
                        }
                    }
                }
            }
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
        private val onToggleHidden: (Int) -> Unit
    ) : RecyclerView.Adapter<CatAdapter.VH>() {

        class VH(val b: ItemManageCategoryBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemManageCategoryBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val b = holder.b
            b.catName.text = item.name
            b.catName.alpha = if (item.hidden) 0.45f else 1.0f
            b.btnToggleHide.setImageResource(if (item.hidden) R.drawable.ic_eye_closed else R.drawable.ic_eye_open)
            b.btnToggleHide.alpha = if (item.hidden) 0.6f else 1.0f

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
        }
    }
}
