package dev.openstream.tv.ui.settings

import dev.openstream.tv.ui.applyEdgeToEdgeInsets

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.openstream.tv.BuildConfig
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.prefs.AppPrefs
import dev.openstream.tv.data.repo.SyncState
import dev.openstream.tv.databinding.ActivitySettingsBinding
import dev.openstream.tv.notifications.ReminderScheduler
import dev.openstream.tv.ui.adapters.ChipAdapter
import dev.openstream.tv.ui.adapters.SettingAdapter
import dev.openstream.tv.ui.adapters.SettingRow
import dev.openstream.tv.ui.common.CategoryManagerDialog
import dev.openstream.tv.ui.common.Dialogs
import dev.openstream.tv.ui.common.RemindersDialog
import dev.openstream.tv.ui.common.SettingsBackup
import dev.openstream.tv.ui.common.SpeedTestDialog
import dev.openstream.tv.ui.common.ToastHelper
import dev.openstream.tv.ui.player.AspectMode
import dev.openstream.tv.ui.profiles.ProfilesActivity
import dev.openstream.tv.util.Languages
import dev.openstream.tv.work.BackgroundRefresh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SettingsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SECTION = "section"
        const val SECTION_GENERAL = 0
        const val SECTION_PLAYER = 1
        const val SECTION_EPG = 2
        const val SECTION_PARENTAL = 3
        const val SECTION_PROFILES = 4
        const val SECTION_ABOUT = 5
        const val SECTION_METADATA = 6
        const val SECTION_LANGUAGE = 7

        internal fun filterParentalCategories(
            entries: List<Pair<String, String>>,
            query: String
        ): List<Pair<String, String>> {
            val q = query.trim()
            if (q.isEmpty()) return entries
            return entries.filter { (_, label) -> label.contains(q, ignoreCase = true) }
        }

        val LICENSE_TEXT = """
            IPTV Wiser Pro is free software: you can redistribute it and/or modify it under the terms of the
            GNU General Public License as published by the Free Software Foundation, either version 3 of the
            License, or (at your option) any later version.

            This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
            even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
            GNU General Public License for more details.

            You should have received a copy of the GNU General Public License along with this program.
            If not, see <https://www.gnu.org/licenses/>.
        """.trimIndent()

        val SOURCE_TEXT = """
            IPTV Wiser Pro is a free, open-source IPTV player written from scratch in Kotlin (GPL-3.0).

            The full source code, build instructions and architecture notes are in the project repository.
            The interface is inspired by IPTV Smarters Pro, an independent project with no affiliation.

            Third-party components: AndroidX / Material, Media3 (ExoPlayer), libmpv (iptv-wiser-mpv build),
            OkHttp, Coil, Room.
        """.trimIndent()
    }

    private lateinit var b: ActivitySettingsBinding
    private val prefs by lazy { container.prefs }
    private val db by lazy { container.db }
    private val repo by lazy { container.repo }

    private var section = SECTION_GENERAL
    private var menuAdapter: ChipAdapter? = null
    private var menuLabelAdapter: dev.openstream.tv.ui.adapters.LabelAdapter? = null

    private val exportBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) performExport(uri)
    }

    private val importBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) performImport(uri)
    }
    private val sectionLabels by lazy {
        listOf(
            getString(R.string.settings_general),
            getString(R.string.settings_player),
            getString(R.string.settings_epg),
            getString(R.string.settings_parental),
            getString(R.string.settings_profiles),
            getString(R.string.settings_about),
            getString(R.string.settings_metadata),
            getString(R.string.settings_language)
        )
    }
    private var rowsAdapter: SettingAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        applyEdgeToEdgeInsets(b.root)

        section = intent.getIntExtra(EXTRA_SECTION, SECTION_GENERAL)
        b.btnBack.setOnClickListener { finish() }

        val wide = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE ||
            resources.configuration.screenWidthDp >= 600
        if (wide) {
            menuLabelAdapter = dev.openstream.tv.ui.adapters.LabelAdapter(
                sectionLabels.mapIndexed { i, label -> i.toString() to label }
            ) { id ->
                section = id.toIntOrNull() ?: SECTION_GENERAL
                menuLabelAdapter?.setSelected(id)
                refresh()
            }
            menuLabelAdapter?.setSelected(section.toString())
            b.menu.layoutManager = LinearLayoutManager(this)
            b.menu.adapter = menuLabelAdapter
        } else {
            menuAdapter = ChipAdapter(
                labels = sectionLabels,
                selected = section,
                onSelect = { idx ->
                    section = idx
                    menuAdapter?.setSelected(idx)
                    refresh()
                }
            )
            b.menu.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
            b.menu.adapter = menuAdapter
        }

        rowsAdapter = SettingAdapter(emptyList(), onClick = { row -> handleClick(row) }, onToggle = { row, checked -> handleToggle(row, checked) })
        b.rows.layoutManager = LinearLayoutManager(this)
        b.rows.adapter = rowsAdapter

        refresh()
    }

    private fun refresh() {
        b.sectionTitle.text = when (section) {
            SECTION_PLAYER -> getString(R.string.settings_player)
            SECTION_EPG -> getString(R.string.settings_epg)
            SECTION_PARENTAL -> getString(R.string.settings_parental)
            SECTION_PROFILES -> getString(R.string.settings_profiles)
            SECTION_ABOUT -> getString(R.string.settings_about)
            SECTION_METADATA -> getString(R.string.settings_metadata)
            SECTION_LANGUAGE -> getString(R.string.settings_language)
            else -> getString(R.string.settings_general)
        }
        rowsAdapter?.submit(buildRows())
    }

    private fun buildRows(): List<SettingRow> {
        return when (section) {
            SECTION_PLAYER -> listOf(
                SettingRow.Value("player_live", getString(R.string.settings_player_live), engineLabel(prefs.playerLive)),
                SettingRow.Value("player_movies", getString(R.string.settings_player_movies), engineLabel(prefs.playerMovies)),
                SettingRow.Value("player_series", getString(R.string.settings_player_series), engineLabel(prefs.playerSeries)),
                SettingRow.Value("buffer", getString(R.string.settings_buffer), getString(R.string.settings_buffer_value, (prefs.bufferMs / 1000).toString())),
                SettingRow.Value("aspect", getString(R.string.settings_aspect), prefs.aspectRatio),
                SettingRow.Value("subtitle_size", getString(R.string.settings_subtitle_size), getString(R.string.settings_subtitle_size_value, prefs.subtitleSizeSp)),
                SettingRow.Value("subtitle_color", getString(R.string.settings_subtitle_color), if (prefs.subtitleColor == "yellow") getString(R.string.subtitle_color_yellow) else getString(R.string.subtitle_color_white)),
                SettingRow.Value("subtitle_bg", getString(R.string.settings_subtitle_bg), when (prefs.subtitleBgMode) {
                    "solid" -> getString(R.string.subtitle_bg_solid)
                    "outline" -> getString(R.string.subtitle_bg_outline)
                    else -> getString(R.string.subtitle_bg_translucent)
                }),
                SettingRow.Value("subtitle_lang", getString(R.string.settings_subtitle_track), prefs.subtitleLanguage.ifBlank { getString(R.string.settings_subtitle_none) }),
                SettingRow.Value("speed", getString(R.string.settings_playback_speed), "%.2fx".format(prefs.playbackSpeed)),
                SettingRow.Toggle("tls_verify", getString(R.string.settings_tls_verify), getString(R.string.settings_tls_verify_summary), prefs.tlsVerify)
            )
            SECTION_EPG -> listOf(
                SettingRow.Value("epg_url", getString(R.string.settings_epg_url), prefs.epgUrlOverride.ifBlank { "—" }, getString(R.string.settings_epg_url_summary)),
                SettingRow.Value("epg_past", getString(R.string.settings_epg_days_past), prefs.epgDaysPast.toString()),
                SettingRow.Value("epg_future", getString(R.string.settings_epg_days_future), prefs.epgDaysFuture.toString()),
                SettingRow.Action("epg_refresh", getString(R.string.settings_epg_refresh), getString(R.string.settings_epg)), 
                SettingRow.Action("reminders", getString(R.string.epg_reminders_title))
            )
            SECTION_PARENTAL -> listOf(
                SettingRow.Toggle("parental_enabled", getString(R.string.settings_parental_enable), null, prefs.parentalEnabled),
                SettingRow.Action("parental_pin", if (prefs.pin.isBlank()) getString(R.string.settings_parental_set_pin) else getString(R.string.settings_parental_change_pin), pinsSummary()),
                SettingRow.Value("parental_categories", getString(R.string.settings_parental_categories), getString(R.string.settings_parental_categories_summary, prefs.restrictedCategories.size)),
                SettingRow.Action("parental_clear", getString(R.string.settings_parental_clear_pin))
            )
            SECTION_GENERAL -> listOf(
                SettingRow.Action("sync_now", getString(R.string.home_sync), prefs.lastSyncAt.takeIf { it > 0 }?.let { dev.openstream.tv.util.Format.dateShort(it) }),
                SettingRow.Action("manage_categories", getString(R.string.settings_manage_categories), getString(R.string.settings_manage_categories_summary)),
                SettingRow.Action("speed_test", getString(R.string.settings_speed_test), getString(R.string.settings_speed_test_summary)),
                SettingRow.Action("export_backup", getString(R.string.settings_export_backup), getString(R.string.settings_export_backup_summary)),
                SettingRow.Action("import_backup", getString(R.string.settings_import_backup), getString(R.string.settings_import_backup_summary)),
                SettingRow.Toggle("bg_update", getString(R.string.settings_background_update), getString(R.string.settings_background_update_summary), prefs.backgroundUpdate),
                SettingRow.Value("bg_interval", getString(R.string.settings_background_interval), getString(R.string.settings_background_interval_value, prefs.backgroundIntervalHours)),
                SettingRow.Toggle("epg_in_list", getString(R.string.settings_show_epg_in_list), null, prefs.showEpgInList),
                SettingRow.Toggle("clear_cache", getString(R.string.settings_auto_clear_cache), null, prefs.autoClearCache),
                SettingRow.Value("user_agent", "User-Agent", prefs.userAgent.ifBlank { "default" })
            )
            SECTION_PROFILES -> listOf(
                SettingRow.Action("profiles", getString(R.string.settings_profiles), getString(R.string.settings_profiles_summary)),
                SettingRow.Action("sign_out", getString(R.string.account_logout))
            )
            SECTION_LANGUAGE -> listOf(
                SettingRow.Value("app_language", getString(R.string.settings_language_app), appLanguageLabel())
            )
            SECTION_METADATA -> listOf(
                SettingRow.Toggle("tmdb_enabled", getString(R.string.settings_tmdb_enable), getString(R.string.settings_tmdb_enable_summary), prefs.tmdbEnabled),
                SettingRow.Value("tmdb_key", getString(R.string.settings_tmdb_key), if (prefs.tmdbApiKey.isBlank()) getString(R.string.settings_tmdb_not_set) else "••••••••"),
                SettingRow.Value("tmdb_base", getString(R.string.settings_tmdb_base), prefs.tmdbBaseUrl.ifBlank { "https://api.themoviedb.org" }),
                SettingRow.Value("tmdb_key_url", getString(R.string.settings_tmdb_key_url), prefs.tmdbKeyUrl.ifBlank { getString(R.string.settings_tmdb_not_set) }),
                SettingRow.Value("tmdb_lang", getString(R.string.settings_tmdb_lang), container.tmdb.effectiveLanguage()),
                SettingRow.Action("tmdb_test", getString(R.string.settings_tmdb_test)),
                SettingRow.Action("tmdb_clear", getString(R.string.settings_tmdb_clear))
            )
            else -> listOf(
                SettingRow.Value("version", getString(R.string.settings_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE), ""),
                SettingRow.Action("license", getString(R.string.settings_license, "GPL-3.0")),
                SettingRow.Action("source", getString(R.string.settings_source))
            )
        }
    }

    private fun pinsSummary(): String =
        if (prefs.pin.isBlank()) getString(R.string.settings_parental_set_pin) else "••••"

    private fun engineLabel(key: String): String = when (key) {
        "mpv" -> getString(R.string.player_engine_mpv)
        "exo" -> getString(R.string.player_engine_exo)
        else -> getString(R.string.player_engine_auto)
    }

    private fun handleToggle(row: SettingRow.Toggle, checked: Boolean) {
        when (row.key) {
            "parental_enabled" -> {
                if (checked) {
                    if (prefs.pin.isBlank()) {
                        ToastHelper.show(this, getString(R.string.settings_parental_set_pin))
                        refresh()
                        setPinFlow { refresh() }
                        return
                    }
                    prefs.parentalEnabled = true
                    prefs.showRestrictedCategories = false
                } else {
                    if (prefs.pin.isNotBlank()) {
                        requirePin(onCancel = { refresh() }) {
                            prefs.parentalEnabled = false
                            refresh()
                        }
                        return
                    }
                    prefs.parentalEnabled = false
                }
            }
            "bg_update" -> {
                prefs.backgroundUpdate = checked
                BackgroundRefresh.schedule(this)
            }
            "epg_in_list" -> prefs.showEpgInList = checked
            "clear_cache" -> prefs.autoClearCache = checked
            "tmdb_enabled" -> prefs.tmdbEnabled = checked
            "tls_verify" -> prefs.tlsVerify = checked
        }
        refresh()
    }

    private fun handleClick(row: SettingRow) {
        when (row.key) {
            "player_live", "player_movies", "player_series" -> chooseEngine(row.key)
            "buffer" -> chooseBuffer()
            "aspect" -> chooseAspect()
            "subtitle_size" -> chooseNumber(
                getString(R.string.settings_subtitle_size),
                listOf(12, 14, 16, 18, 20, 24, 28, 32),
                prefs.subtitleSizeSp
            ) { v ->
                prefs.subtitleSizeSp = v
                refresh()
            }
            "subtitle_lang" -> Dialogs.input(this, getString(R.string.settings_subtitle_track), "en / fr / …", prefs.subtitleLanguage) { v ->
                prefs.subtitleLanguage = v.trim()
                refresh()
            }
            "subtitle_color" -> {
                val vals = listOf("white", "yellow")
                val lbls = listOf(getString(R.string.subtitle_color_white), getString(R.string.subtitle_color_yellow))
                Dialogs.list(this, getString(R.string.settings_subtitle_color), lbls, vals.indexOf(prefs.subtitleColor)) { i ->
                    prefs.subtitleColor = vals[i]
                    refresh()
                }
            }
            "subtitle_bg" -> {
                val vals = listOf("translucent", "solid", "outline")
                val lbls = listOf(
                    getString(R.string.subtitle_bg_translucent),
                    getString(R.string.subtitle_bg_solid),
                    getString(R.string.subtitle_bg_outline)
                )
                Dialogs.list(this, getString(R.string.settings_subtitle_bg), lbls, vals.indexOf(prefs.subtitleBgMode)) { i ->
                    prefs.subtitleBgMode = vals[i]
                    refresh()
                }
            }
            "speed" -> {
                val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                Dialogs.list(this, getString(R.string.settings_playback_speed), speeds.map { "%.2fx".format(it) }, speeds.indexOfFirst { kotlin.math.abs(it - prefs.playbackSpeed) < 0.01f }) { i ->
                    prefs.playbackSpeed = speeds[i]
                    refresh()
                }
            }
            "epg_url" -> Dialogs.input(this, getString(R.string.settings_epg_url), "https://…/xmltv.php", prefs.epgUrlOverride) { v ->
                prefs.epgUrlOverride = v.trim()
                refresh()
            }
            "epg_past" -> chooseNumber(getString(R.string.settings_epg_days_past), (0..7).toList(), prefs.epgDaysPast) { v ->
                prefs.epgDaysPast = v
                refresh()
            }
            "epg_future" -> chooseNumber(getString(R.string.settings_epg_days_future), (1..14).toList(), prefs.epgDaysFuture) { v ->
                prefs.epgDaysFuture = v
                refresh()
            }
            "epg_refresh" -> refreshEpg()
            "reminders" -> showReminders()
            "parental_pin" -> setPinFlow { refresh() }
            "parental_clear" -> clearPinFlow { refresh() }
            "parental_categories" -> requirePinIfProtected { pickRestrictedCategories() }
            "sync_now" -> syncNow()
            "manage_categories" -> CategoryManagerDialog.show(this, db, prefs.activeProfileId)
            "speed_test" -> SpeedTestDialog.show(this)
            "export_backup" -> exportBackup.launch("openstream-backup.json")
            "import_backup" -> requirePinIfProtected { importBackup.launch(arrayOf("application/json", "*/*")) }
            "bg_interval" -> chooseNumber(
                getString(R.string.settings_background_interval),
                listOf(1, 3, 6, 12, 24, 48),
                prefs.backgroundIntervalHours
            ) { v ->
                prefs.backgroundIntervalHours = v
                BackgroundRefresh.schedule(this)
                refresh()
            }
            "user_agent" -> Dialogs.input(this, "User-Agent", "IPTVWiserPro/1.0", prefs.userAgent) { v ->
                prefs.userAgent = v.trim()
                refresh()
            }
            "profiles" -> startActivity(Intent(this, ProfilesActivity::class.java))
            "sign_out" -> signOut()
            "tmdb_key" -> Dialogs.input(this, getString(R.string.settings_tmdb_key), getString(R.string.settings_tmdb_key_hint), prefs.tmdbApiKey) { v ->
                prefs.tmdbApiKey = v.trim()
                if (v.isNotBlank() && !prefs.tmdbEnabled) prefs.tmdbEnabled = true
                refresh()
            }
            "tmdb_base" -> Dialogs.input(this, getString(R.string.settings_tmdb_base), getString(R.string.settings_tmdb_base_hint), prefs.tmdbBaseUrl) { v ->
                prefs.tmdbBaseUrl = v.trim()
                refresh()
            }
            "tmdb_key_url" -> Dialogs.input(this, getString(R.string.settings_tmdb_key_url), getString(R.string.settings_tmdb_key_url_hint), prefs.tmdbKeyUrl) { v ->
                prefs.tmdbKeyUrl = v.trim()
                refresh()
            }
            "tmdb_lang" -> Dialogs.input(this, getString(R.string.settings_tmdb_lang), getString(R.string.settings_tmdb_lang_hint), prefs.tmdbLanguage) { v ->
                prefs.tmdbLanguage = v.trim()
                refresh()
            }
            "app_language" -> pickLanguage()
            "tmdb_test" -> testTmdb()
            "tmdb_clear" -> lifecycleScope.launch {
                container.tmdb.clearCache()
                ToastHelper.show(this@SettingsActivity, getString(R.string.settings_tmdb_cleared))
            }
            "version" -> ToastHelper.show(this, "IPTV Wiser Pro ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            "license" -> Dialogs.info(this, getString(R.string.settings_license, "GPL-3.0"), LICENSE_TEXT)
            "source" -> Dialogs.info(this, getString(R.string.settings_source), SOURCE_TEXT)
        }
    }

    private fun chooseEngine(key: String) {
        val values = listOf("auto", "mpv", "exo")
        val labels = values.map { engineLabel(it) }
        val current = when (key) {
            "player_live" -> prefs.playerLive
            "player_movies" -> prefs.playerMovies
            else -> prefs.playerSeries
        }
        Dialogs.list(this, getString(R.string.settings_player), labels, values.indexOf(current)) { i ->
            when (key) {
                "player_live" -> prefs.playerLive = values[i]
                "player_movies" -> prefs.playerMovies = values[i]
                else -> prefs.playerSeries = values[i]
            }
            refresh()
        }
    }

    private fun chooseBuffer() {
        val values = listOf(5000, 10000, 15000, 20000, 30000, 45000, 60000, 90000)
        val labels = values.map { (it / 1000).toString() + " s" }
        val idx = values.indexOfFirst { it == prefs.bufferMs }.coerceAtLeast(0)
        Dialogs.list(this, getString(R.string.settings_buffer), labels, idx) { i ->
            prefs.bufferMs = values[i]
            refresh()
        }
    }

    private fun chooseAspect() {
        val labels = AspectMode.labels
        Dialogs.list(this, getString(R.string.settings_aspect), labels, labels.indexOf(prefs.aspectRatio)) { i ->
            prefs.aspectRatio = labels[i]
            refresh()
        }
    }

    private fun chooseNumber(title: String, values: List<Int>, current: Int, onPick: (Int) -> Unit) {
        val idx = values.indexOf(current)
        Dialogs.list(this, title, values.map { it.toString() }, idx) { i -> onPick(values[i]) }
    }

    // -----------------------------------------------------------------------
    // EPG
    // -----------------------------------------------------------------------

    private fun refreshEpg() {
        val id = prefs.activeProfileId
        ToastHelper.show(this, getString(R.string.settings_epg_refreshing))
        lifecycleScope.launch {
            val profile = db.profileDao().byId(id)
            if (profile == null) return@launch
            val count = withContext(Dispatchers.IO) {
                try {
                    repo.syncEpg(profile)
                } catch (e: Exception) {
                    0
                }
            }
            ToastHelper.show(this@SettingsActivity, getString(R.string.epg_updated, count))
        }
    }

    private fun showReminders() {
        RemindersDialog.show(this, db, prefs.activeProfileId)
    }

    private fun performExport(uri: Uri) {
        lifecycleScope.launch {
            try {
                val favs = withContext(Dispatchers.IO) { db.favoriteDao().all(prefs.activeProfileId) }
                val json = SettingsBackup.exportJson(prefs, favs)
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                        ?: throw java.io.IOException("Cannot open output")
                }
                ToastHelper.show(this@SettingsActivity, getString(R.string.backup_exported, favs.size))
            } catch (e: Exception) {
                ToastHelper.show(this@SettingsActivity, getString(R.string.backup_error, e.message ?: "io"))
            }
        }
    }

    private fun performImport(uri: Uri) {
        lifecycleScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw java.io.IOException("Cannot open input")
                }
                val settingsCount = SettingsBackup.applySettings(raw, prefs)
                val favs = SettingsBackup.parseFavorites(raw, prefs.activeProfileId)
                withContext(Dispatchers.IO) {
                    favs.forEach { db.favoriteDao().insert(it) }
                }
                refresh()
                ToastHelper.show(this@SettingsActivity, getString(R.string.backup_imported, settingsCount, favs.size))
            } catch (e: Exception) {
                ToastHelper.show(this@SettingsActivity, getString(R.string.backup_error, e.message ?: "invalid JSON"))
            }
        }
    }

    // -----------------------------------------------------------------------
    // Parental
    // -----------------------------------------------------------------------

    private fun requirePinIfProtected(onVerified: () -> Unit) {
        if (!prefs.parentalEnabled || prefs.pin.isBlank()) {
            onVerified()
        } else {
            requirePin(onCancel = null, onVerified = onVerified)
        }
    }

    private fun requirePin(onCancel: (() -> Unit)?, onVerified: () -> Unit) {
        Dialogs.input(
            this,
            getString(R.string.settings_parental_enter_pin),
            numeric = true,
            password = true,
            onCancel = onCancel
        ) { current ->
            if (current != prefs.pin) {
                ToastHelper.show(this, getString(R.string.settings_parental_wrong_pin))
                onCancel?.invoke()
                return@input
            }
            onVerified()
        }
    }

    private fun setPinFlow(onDone: () -> Unit) {
        val existing = prefs.pin
        if (existing.isNotBlank()) {
            requirePin(onCancel = null) { askNewPin(onDone) }
        } else {
            askNewPin(onDone)
        }
    }

    private fun askNewPin(onDone: () -> Unit) {
        Dialogs.input(this, getString(R.string.settings_parental_new_pin), numeric = true, password = true) { pin ->
            if (pin.length != 4 || !pin.all { it.isDigit() }) {
                ToastHelper.show(this, getString(R.string.settings_parental_pin_too_short))
                return@input
            }
            Dialogs.input(this, getString(R.string.settings_parental_confirm_pin), numeric = true, password = true) { confirm ->
                if (confirm != pin) {
                    ToastHelper.show(this, getString(R.string.settings_parental_pin_mismatch))
                } else {
                    prefs.pin = pin
                    prefs.parentalEnabled = true
                    prefs.showRestrictedCategories = false
                    ToastHelper.show(this, getString(R.string.settings_parental_pin_set))
                    onDone()
                }
            }
        }
    }

    private fun clearPinFlow(onDone: () -> Unit) {
        if (prefs.pin.isBlank()) {
            onDone()
            return
        }
        Dialogs.input(this, getString(R.string.settings_parental_enter_pin), numeric = true, password = true) { current ->
            if (current != prefs.pin) {
                ToastHelper.show(this, getString(R.string.settings_parental_wrong_pin))
                return@input
            }
            prefs.pin = ""
            prefs.parentalEnabled = false
            ToastHelper.show(this, getString(R.string.settings_parental_pin_cleared))
            onDone()
        }
    }

    private fun pickRestrictedCategories() {
        val id = prefs.activeProfileId
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) {
                val out = ArrayList<Pair<String, String>>()
                db.liveDao().categories(id).forEach { out.add("live:${it.categoryId}" to "[Live] ${it.name}") }
                db.movieDao().categories(id).forEach { out.add("movie:${it.categoryId}" to "[Movies] ${it.name}") }
                db.seriesDao().categories(id).forEach { out.add("series:${it.categoryId}" to "[Series] ${it.name}") }
                out
            }
            if (entries.isEmpty()) {
                ToastHelper.show(this@SettingsActivity, getString(R.string.error_no_content))
                return@launch
            }

            val binding = dev.openstream.tv.databinding.DialogParentalCategoriesBinding.inflate(layoutInflater)
            val selectedKeys = HashSet(prefs.restrictedCategories)
            val adapter = ParentalCategoryAdapter(
                selectedKeys = selectedKeys,
                onToggle = { key ->
                    if (!selectedKeys.add(key)) selectedKeys.remove(key)
                }
            )
            binding.categoriesList.layoutManager = LinearLayoutManager(this@SettingsActivity)
            binding.categoriesList.itemAnimator = null
            binding.categoriesList.preserveFocusAfterLayout = true
            binding.categoriesList.adapter = adapter

            fun applyFilter(raw: String) {
                val filtered = filterParentalCategories(entries, raw)
                adapter.submit(filtered)
                binding.btnClearSearch.visibility = if (raw.isEmpty()) View.GONE else View.VISIBLE
                binding.emptyText.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
                binding.categoriesList.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
                if (filtered.isNotEmpty()) binding.categoriesList.scrollToPosition(0)
            }

            applyFilter("")
            binding.searchInput.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    applyFilter(s?.toString().orEmpty())
                }
            })
            binding.btnClearSearch.setOnClickListener {
                binding.searchInput.text?.clear()
                binding.searchInput.requestFocus()
            }
            binding.searchInput.setOnEditorActionListener { v, actionId, event ->
                val isSubmit = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                    (event?.action == android.view.KeyEvent.ACTION_DOWN && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER)
                if (isSubmit) {
                    val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                    imm?.hideSoftInputFromWindow(v.windowToken, 0)
                    binding.categoriesList.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                    true
                } else false
            }

            MaterialAlertDialogBuilder(this@SettingsActivity, R.style.Theme_OpenStream_Dialog)
                .setTitle(R.string.settings_parental_categories)
                .setView(binding.root)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save) { _, _ ->
                    prefs.restrictedCategories = HashSet(selectedKeys)
                    refresh()
                }
                .show()
        }
    }

    private class ParentalCategoryAdapter(
        private val selectedKeys: Set<String>,
        private val onToggle: (String) -> Unit
    ) : RecyclerView.Adapter<ParentalCategoryAdapter.VH>() {
        private var items: List<Pair<String, String>> = emptyList()
        private val stableIds = HashMap<String, Long>()
        private var nextId = 1L

        init {
            setHasStableIds(true)
        }

        fun submit(newItems: List<Pair<String, String>>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getItemId(position: Int): Long {
            val key = items.getOrNull(position)?.first ?: return RecyclerView.NO_ID
            return stableIds.getOrPut(key) { nextId++ }
        }

        override fun getItemCount(): Int = items.size

        class VH(val b: dev.openstream.tv.databinding.ItemParentalCategoryBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH =
            VH(dev.openstream.tv.databinding.ItemParentalCategoryBinding.inflate(android.view.LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val (key, label) = items[position]
            holder.b.label.text = label
            holder.b.checkbox.isChecked = selectedKeys.contains(key)
            holder.itemView.setOnClickListener {
                onToggle(key)
                holder.b.checkbox.isChecked = selectedKeys.contains(key)
            }
        }
    }

    // -----------------------------------------------------------------------
    // General
    // -----------------------------------------------------------------------

    private fun appLanguageLabel(): String {
        val tag = prefs.appLanguage
        return if (tag.isBlank()) getString(R.string.settings_language_system)
        else Languages.displayName(tag)
    }

    private fun pickLanguage() {
        val tags = listOf("") + Languages.supportedTags
        val labels = tags.map { if (it.isBlank()) getString(R.string.settings_language_system) else Languages.displayName(it) }
        val current = tags.indexOf(prefs.appLanguage).coerceAtLeast(0)
        Dialogs.list(this, getString(R.string.settings_language_app), labels, current) { idx ->
            val tag = tags.getOrNull(idx) ?: return@list
            prefs.appLanguage = tag
            androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                if (tag.isBlank()) androidx.core.os.LocaleListCompat.getEmptyLocaleList()
                else androidx.core.os.LocaleListCompat.forLanguageTags(tag)
            )
            refresh()
        }
    }

    private fun testTmdb() {
        if (!container.tmdb.isConfigured()) {
            ToastHelper.show(this, getString(R.string.settings_tmdb_not_configured))
            return
        }
        ToastHelper.show(this, getString(R.string.settings_tmdb_testing))
        lifecycleScope.launch {
            val res = container.tmdb.test()
            res.onSuccess { out ->
                val count = out.substringAfter("ok:", "0").toIntOrNull() ?: 0
                ToastHelper.show(this@SettingsActivity, getString(R.string.settings_tmdb_ok, count))
            }.onFailure { e ->
                ToastHelper.show(this@SettingsActivity, getString(R.string.settings_tmdb_failed, e.message ?: "?"))
            }
            refresh()
        }
    }

    private fun syncNow() {
        val id = prefs.activeProfileId
        if (id == 0L) return
        ToastHelper.show(this, getString(R.string.home_syncing))
        lifecycleScope.launch {
            val res = repo.sync(id, includeEpg = true)
            when (res) {
                is SyncState.Done -> ToastHelper.show(
                    this@SettingsActivity,
                    "Sync complete · ${res.live} channels · ${res.movies} movies · ${res.series} series"
                )
                is SyncState.Failed -> {
                    val detail = when {
                        res.message.contains("404") -> getString(R.string.login_error_404)
                        res.message.contains("403") -> getString(R.string.login_error_403)
                        else -> getString(R.string.error_generic) + " " + res.message
                    }
                    ToastHelper.show(this@SettingsActivity, detail)
                }
                else -> Unit
            }
            refresh()
        }
    }

    private fun signOut() {
        val id = prefs.activeProfileId
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.account_logout)
            .setMessage(getString(R.string.profile_delete_confirm, "current profile"))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.account_logout) { _, _ ->
                lifecycleScope.launch {
                    if (id != 0L) repo.deleteProfile(id)
                    BackgroundRefresh.cancel(this@SettingsActivity)
                    startActivity(Intent(this@SettingsActivity, dev.openstream.tv.ui.LoginActivity::class.java))
                    finishAffinity()
                }
            }
            .show()
    }

}
