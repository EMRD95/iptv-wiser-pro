package dev.openstream.tv.ui.profiles

import dev.openstream.tv.ui.applyEdgeToEdgeInsets

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.db.ProfileEntity
import dev.openstream.tv.databinding.ActivityProfilesBinding
import dev.openstream.tv.ui.LoginActivity
import dev.openstream.tv.ui.MainActivity
import dev.openstream.tv.ui.adapters.ProfileAdapter
import dev.openstream.tv.ui.common.ToastHelper
import dev.openstream.tv.util.Format
import kotlinx.coroutines.launch

class ProfilesActivity : AppCompatActivity() {

    private lateinit var b: ActivityProfilesBinding
    private val prefs by lazy { container.prefs }
    private val repo by lazy { container.repo }
    private var profiles: List<ProfileEntity> = emptyList()
    private var adapter: ProfileAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityProfilesBinding.inflate(layoutInflater)
        setContentView(b.root)
        applyEdgeToEdgeInsets(b.root)

        b.btnBack.setOnClickListener { finish() }
        adapter = ProfileAdapter(emptyList(), prefs.activeProfileId, onClick = { p -> switchTo(p) }, onLongClick = { p -> showProfileActions(p) })
        b.profiles.layoutManager = LinearLayoutManager(this)
        b.profiles.adapter = adapter

        b.addBtn.setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java).putExtra(LoginActivity.EXTRA_ADD_ONLY, true))
        }
        b.signOutBtn.setOnClickListener { signOut() }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            profiles = repo.profiles()
            adapter?.submit(profiles, prefs.activeProfileId)
            renderAccount()
        }
    }

    private fun renderAccount() {
        val active = profiles.firstOrNull { it.id == prefs.activeProfileId }
        if (active == null) {
            b.accountInfo.text = getString(R.string.no_profiles)
            return
        }
        val lines = ArrayList<String>()
        val typeLabel = when (active.type) {
            "xtream" -> "Xtream Codes"
            "stalker" -> "MAG / Stalker"
            else -> "M3U playlist"
        }
        lines.add(active.name + " · " + typeLabel)
        if (active.type == "xtream" || active.type == "stalker") {
            lines.add(getString(R.string.account_status) + ": " + active.status.ifBlank { "?" })
            val exp = Format.epochSecondsToMillis(active.expDate)
            lines.add(if (exp > 0) getString(R.string.account_expires, Format.dateOnly(exp)) else getString(R.string.account_never_expires))
            if (active.type == "xtream") {
                lines.add(getString(R.string.account_connections, active.activeCons.ifBlank { "0" }, active.maxConnections.ifBlank { "?" }))
                if (active.isTrial) lines.add(getString(R.string.account_trial))
            } else {
                lines.add(getString(R.string.field_mac) + ": " + active.username)
            }
        } else if (active.m3uUrl.isNotBlank()) {
            lines.add(active.m3uUrl)
        }
        if (active.lastSyncAt > 0) lines.add(getString(R.string.home_last_sync, Format.dateShort(active.lastSyncAt)))
        b.accountInfo.text = lines.joinToString("\n")
    }

    private fun switchTo(p: ProfileEntity) {
        if (p.id == prefs.activeProfileId) {
            finish()
            return
        }
        lifecycleScope.launch {
            repo.setActiveProfile(p.id)
            ToastHelper.show(this@ProfilesActivity, getString(R.string.login_success_welcome, p.name))
            startActivity(MainActivity.intent(this@ProfilesActivity))
            finish()
        }
    }

    private fun showProfileActions(p: ProfileEntity) {
        val actions = arrayOf(getString(R.string.edit), getString(R.string.delete))
        MaterialAlertDialogBuilder(this)
            .setTitle(p.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> startActivity(
                        Intent(this, LoginActivity::class.java)
                            .putExtra(LoginActivity.EXTRA_ADD_ONLY, true)
                            .putExtra(LoginActivity.EXTRA_EDIT_PROFILE_ID, p.id)
                    )
                    1 -> confirmDelete(p)
                }
            }
            .show()
    }

    private fun confirmDelete(p: ProfileEntity) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.profile_delete_confirm, p.name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    repo.deleteProfile(p.id)
                    load()
                }
            }
            .show()
    }

    private fun signOut() {
        val id = prefs.activeProfileId
        if (id == 0L) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.account_logout)
            .setMessage(getString(R.string.profile_delete_confirm, profiles.firstOrNull { it.id == id }?.name ?: ""))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.account_logout) { _, _ ->
                lifecycleScope.launch {
                    repo.deleteProfile(id)
                    dev.openstream.tv.work.BackgroundRefresh.cancel(this@ProfilesActivity)
                    startActivity(Intent(this@ProfilesActivity, LoginActivity::class.java))
                    finishAffinity()
                }
            }
            .show()
    }
}
