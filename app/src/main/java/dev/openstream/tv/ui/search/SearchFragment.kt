package dev.openstream.tv.ui.search

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.db.SearchHistoryEntity
import dev.openstream.tv.databinding.FragmentSearchBinding
import dev.openstream.tv.ui.Nav
import dev.openstream.tv.ui.adapters.ChipAdapter
import dev.openstream.tv.ui.adapters.ResultAdapter
import dev.openstream.tv.ui.adapters.ResultRow
import dev.openstream.tv.util.ParentalFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SearchFragment : Fragment() {

    private var _b: FragmentSearchBinding? = null
    private val b get() = _b!!
    private val db by lazy { requireContext().container.db }
    private val prefs by lazy { requireContext().container.prefs }
    private val repo by lazy { requireContext().container.repo }

    private var profileId = 0L
    private var kind = "all"
    private var query = ""
    private var searchJob: Job? = null
    private var lastParentalSig: String = ""
    private var results: List<ResultRow> = emptyList()
    private var history: List<SearchHistoryEntity> = emptyList()
    private var kinds: List<Pair<String, String>> = listOf()

    private var kindAdapter: ChipAdapter? = null
    private var historyAdapter: ChipAdapter? = null
    private var resultAdapter: ResultAdapter? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentSearchBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        profileId = prefs.activeProfileId
        lastParentalSig = ParentalFilter.signature(prefs)
        kinds = listOf(
            "all" to getString(R.string.search_all),
            "live" to getString(R.string.search_live),
            "movie" to getString(R.string.search_movies),
            "series" to getString(R.string.search_series)
        )

        kindAdapter = ChipAdapter(kinds.map { it.second }, 0) { idx ->
            kind = kinds[idx].first
            kindAdapter?.setSelected(idx)
            runSearch()
        }
        b.kinds.layoutManager = LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, false)
        b.kinds.adapter = kindAdapter

        resultAdapter = ResultAdapter { row -> openResult(row) }
        b.results.layoutManager = LinearLayoutManager(requireContext())
        b.results.adapter = resultAdapter

        historyAdapter = ChipAdapter(emptyList(), -1) { idx ->
            val h = history.getOrNull(idx) ?: return@ChipAdapter
            b.searchInput.setText(h.query)
            b.searchInput.setSelection(h.query.length)
        }
        b.history.layoutManager = LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, false)
        b.history.adapter = historyAdapter
        b.history.visibility = View.GONE

        b.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim() ?: ""
                b.clearInput.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                scheduleSearch()
            }
        })
        b.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                if (query.isNotBlank()) saveHistory(query)
                runSearch()
                true
            } else false
        }
        b.clearInput.setOnClickListener {
            b.searchInput.setText("")
        }
        b.btnSearchAction.setOnClickListener {
            if (query.isNotBlank()) saveHistory(query)
            runSearch()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            db.searchDao().observe(profileId).collect { list ->
                history = list
                val labels = list.map { it.query }.toMutableList()
                if (labels.isNotEmpty()) labels.add(getString(R.string.search_clear_history))
                b.history.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_chip, parent, false)
                        return object : RecyclerView.ViewHolder(v) {}
                    }

                    override fun getItemCount(): Int = labels.size

                    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                        val tv = holder.itemView as android.widget.TextView
                        tv.text = labels[position]
                        tv.isSelected = false
                        tv.setOnClickListener {
                            if (position < list.size) {
                                b.searchInput.setText(list[position].query)
                                b.searchInput.setSelection(list[position].query.length)
                            } else {
                                viewLifecycleOwner.lifecycleScope.launch { db.searchDao().clear(profileId) }
                            }
                        }
                    }
                }
                updateHistoryVisibility()
            }
        }
    }

    private fun updateHistoryVisibility() {
        val show = query.isEmpty() && history.isNotEmpty()
        b.historyLabel.visibility = if (show) View.VISIBLE else View.GONE
        b.history.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun scheduleSearch() {
        searchJob?.cancel()
        searchJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(280)
            runSearch()
        }
    }

    private fun runSearch() {
        val q = query
        val k = kind
        if (q.isEmpty()) {
            b.results.visibility = View.GONE
            b.empty.visibility = View.GONE
            updateHistoryVisibility()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val parentalOn = ParentalFilter.isActive(prefs)
            val rows = withContext(Dispatchers.IO) { queryLocalSearch(q, k, parentalOn) }
            if (_b == null || query != q || kind != k) return@launch
            results = rows
            resultAdapter?.submit(rows)
            b.results.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
            b.empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            updateHistoryVisibility()

            if (q.length >= 2 && (k == "all" || k == "movie" || k == "series")) {
                val prof = withContext(Dispatchers.IO) { db.profileDao().byId(profileId) }
                if (prof != null && prof.type == "stalker") {
                    var fetched = 0
                    if (k == "all" || k == "movie") {
                        fetched += runCatching { repo.searchAndCacheStalker(prof, "movie", q) }.getOrDefault(0)
                    }
                    if (k == "all" || k == "series") {
                        fetched += runCatching { repo.searchAndCacheStalker(prof, "series", q) }.getOrDefault(0)
                    }
                    if (_b == null || query != q || kind != k) return@launch
                    if (fetched > 0) {
                        val merged = withContext(Dispatchers.IO) { queryLocalSearch(q, k, parentalOn) }
                        if (_b == null || query != q || kind != k) return@launch
                        results = merged
                        resultAdapter?.submit(merged)
                        b.results.visibility = if (merged.isEmpty()) View.GONE else View.VISIBLE
                        b.empty.visibility = if (merged.isEmpty()) View.VISIBLE else View.GONE
                        updateHistoryVisibility()
                    }
                }
            }
        }
    }

    private suspend fun queryLocalSearch(q: String, k: String, parentalOn: Boolean): List<ResultRow> {
        val out = ArrayList<ResultRow>()
        if (k == "all" || k == "live") {
            val list = if (parentalOn) db.liveDao().searchFiltered(profileId, q, ParentalFilter.sqlBlockedArg(prefs, "live"))
            else db.liveDao().search(profileId, q)
            list.forEach {
                out.add(ResultRow("live", it.streamId, it.name, getString(R.string.search_live), it.icon))
            }
        }
        if (k == "all" || k == "movie") {
            val list = if (parentalOn) db.movieDao().searchFiltered(profileId, q, ParentalFilter.sqlBlockedArg(prefs, "movie"))
            else db.movieDao().search(profileId, q)
            list.forEach {
                out.add(ResultRow("movie", it.streamId, it.name, getString(R.string.search_movies), it.icon))
            }
        }
        if (k == "all" || k == "series") {
            val list = if (parentalOn) db.seriesDao().searchFiltered(profileId, q, ParentalFilter.sqlBlockedArg(prefs, "series"))
            else db.seriesDao().search(profileId, q)
            list.forEach {
                out.add(ResultRow("series", it.seriesId, it.name, getString(R.string.search_series), it.cover))
            }
        }
        return out
    }

    private fun saveHistory(q: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            db.searchDao().insert(SearchHistoryEntity(profileId = profileId, query = q, lastUsed = System.currentTimeMillis()))
        }
    }

    private fun openResult(row: ResultRow) {
        if (query.isNotBlank()) saveHistory(query)
        val ctx = context ?: return
        when (row.kind) {
            "live" -> viewLifecycleOwner.lifecycleScope.launch {
                val s = withContext(Dispatchers.IO) { db.liveDao().byStreamId(profileId, row.id) }
                if (s != null) Nav.playLive(ctx, profileId, s)
            }
            "movie" -> Nav.details(ctx, "movie", row.id)
            else -> Nav.details(ctx, "series", row.id)
        }
    }

    override fun onResume() {
        super.onResume()
        val sig = ParentalFilter.signature(prefs)
        if (sig != lastParentalSig) {
            lastParentalSig = sig
            if (query.isNotEmpty()) runSearch()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }
}
