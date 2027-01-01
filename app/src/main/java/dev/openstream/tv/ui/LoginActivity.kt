package dev.openstream.tv.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.api.StalkerClient
import dev.openstream.tv.data.api.StalkerConfig
import dev.openstream.tv.data.api.StalkerException
import dev.openstream.tv.data.api.XtreamException
import dev.openstream.tv.data.db.ProfileEntity
import dev.openstream.tv.data.transfer.LocalSetupServer
import dev.openstream.tv.data.transfer.TransferPayload
import dev.openstream.tv.databinding.ActivityLoginBinding
import dev.openstream.tv.databinding.DialogLocalSetupBinding
import dev.openstream.tv.ui.adapters.ChipAdapter
import dev.openstream.tv.ui.adapters.ProfileAdapter
import dev.openstream.tv.ui.common.Dialogs
import dev.openstream.tv.ui.common.QrCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ADD_ONLY = "add_only"
        const val EXTRA_EDIT_PROFILE_ID = "edit_profile_id"
    }

    private lateinit var b: ActivityLoginBinding
    private val prefs by lazy { container.prefs }
    private val repo by lazy { container.repo }
    private var tab = 0
    private var fileText: String? = null
    private var fileName: String = ""
    private var busy = false
    private var passVisible = false
    private var profileAdapter: ProfileAdapter? = null
    private var tabsAdapter: ChipAdapter? = null
    private var profiles: List<ProfileEntity> = emptyList()
    private var editingProfile: ProfileEntity? = null
    private var launchedForEdit = false
    private var selectedStbModel: String = "MAG250"

    private val editBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            exitEditMode(returnToProfilesTab = true)
        }
    }
    private var sliderJob: Job? = null
    private var localServer: LocalSetupServer? = null
    private var localDialog: AlertDialog? = null

    private val sliderImages = intArrayOf(
        R.drawable.login_slider_1,
        R.drawable.login_slider_2,
        R.drawable.login_slider_3
    )

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) readPickedFile(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(b.root)
        applyEdgeToEdgeInsets(b.root, includeIme = true)

        val editProfileId = intent.getLongExtra(EXTRA_EDIT_PROFILE_ID, 0L)
        launchedForEdit = editProfileId > 0L
        if (!launchedForEdit && !intent.getBooleanExtra(EXTRA_ADD_ONLY, false) && prefs.activeProfileId != 0L) {
            startActivity(MainActivity.intent(this))
            finish()
            return
        }
        onBackPressedDispatcher.addCallback(this, editBackCallback)

        setupSlider()

        val labels = listOf(
            getString(R.string.login_tab_xtream),
            getString(R.string.login_tab_m3u_url),
            getString(R.string.login_tab_m3u_file),
            getString(R.string.login_tab_stalker),
            getString(R.string.login_tab_profiles)
        )
        tabsAdapter = ChipAdapter(
            labels = labels,
            selected = 0,
            onSelect = { i -> selectTab(i) }
        )
        b.tabs.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        b.tabs.adapter = tabsAdapter

        b.btnChooseFile.setOnClickListener { pickFile.launch(arrayOf("*/*")) }
        b.submitBtn.setOnClickListener { submit() }
        b.listPlaylistsBtn.setOnClickListener { selectTab(4) }
        b.btnSendFromPhone.setOnClickListener { openLocalSetupDialog() }
        b.demoBtn.setOnClickListener { loadDemo() }
        b.btnTogglePass.setOnClickListener { togglePasswordVisibility() }
        b.termsLink.setOnClickListener {
            Dialogs.info(this, getString(R.string.terms_link), getString(R.string.terms_body))
        }

        b.xtreamServer.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else false
        }
        b.m3uEpg.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else false
        }
        b.stalkerPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else false
        }
        b.stalkerStbModelBtn.text = "${getString(R.string.field_stalker_stb_model)}: $selectedStbModel"
        b.stalkerStbModelBtn.setOnClickListener {
            val models = StalkerClient.STB_MODEL_NAMES.toTypedArray()
            val checked = models.indexOf(selectedStbModel).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this, R.style.Theme_OpenStream_Dialog)
                .setTitle(R.string.field_stalker_stb_model)
                .setSingleChoiceItems(models, checked) { dlg, which ->
                    selectedStbModel = models[which]
                    b.stalkerStbModelBtn.text = "${getString(R.string.field_stalker_stb_model)}: $selectedStbModel"
                    dlg.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        profileAdapter = ProfileAdapter(
            emptyList(),
            prefs.activeProfileId,
            onClick = { p -> activate(p) },
            onLongClick = { p -> showProfileActions(p) }
        )
        b.profilesList.layoutManager = LinearLayoutManager(this)
        b.profilesList.adapter = profileAdapter

        selectTab(0)
        loadProfiles()
        if (launchedForEdit) {
            lifecycleScope.launch {
                val p = withContext(Dispatchers.IO) { repo.db.profileDao().byId(editProfileId) }
                if (p == null) {
                    finish()
                } else {
                    enterEditMode(p)
                }
            }
        }
    }

    private fun setupSlider() {
        b.loginSlider.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val iv = ImageView(parent.context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(android.graphics.Color.WHITE)
                    val pad = (16 * resources.displayMetrics.density).toInt()
                    setPadding(pad, pad, pad, (28 * resources.displayMetrics.density).toInt())
                }
                return object : RecyclerView.ViewHolder(iv) {}
            }

            override fun getItemCount(): Int = sliderImages.size

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                (holder.itemView as ImageView).setImageResource(sliderImages[position])
            }
        }
        renderSliderDots(0)
        b.loginSlider.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                renderSliderDots(position)
            }
        })
    }

    private fun renderSliderDots(activeIndex: Int) {
        if (!::b.isInitialized) return
        val density = resources.displayMetrics.density
        b.sliderDots.removeAllViews()
        for (i in sliderImages.indices) {
            val active = i == activeIndex
            val dot = View(this).apply {
                val lp = LinearLayout.LayoutParams(
                    ((if (active) 20 else 7) * density).toInt(),
                    (7 * density).toInt()
                ).apply {
                    marginStart = (4 * density).toInt()
                    marginEnd = (4 * density).toInt()
                }
                layoutParams = lp
                setBackgroundResource(if (active) R.drawable.bg_dot_slider_active else R.drawable.bg_dot_slider_inactive)
            }
            b.sliderDots.addView(dot)
        }
    }

    private fun startSliderAutoAdvance() {
        sliderJob?.cancel()
        sliderJob = lifecycleScope.launch {
            while (true) {
                delay(4000)
                if (::b.isInitialized) {
                    val next = (b.loginSlider.currentItem + 1) % sliderImages.size
                    b.loginSlider.setCurrentItem(next, true)
                }
            }
        }
    }

    private fun togglePasswordVisibility() {
        passVisible = !passVisible
        val sel = b.xtreamPass.selectionEnd
        b.xtreamPass.transformationMethod = if (passVisible) {
            HideReturnsTransformationMethod.getInstance()
        } else {
            PasswordTransformationMethod.getInstance()
        }
        b.btnTogglePass.setImageResource(if (passVisible) R.drawable.ic_eye_open else R.drawable.ic_eye_closed)
        if (sel >= 0) b.xtreamPass.setSelection(sel.coerceAtMost(b.xtreamPass.text.length))
    }

    override fun onResume() {
        super.onResume()
        loadProfiles()
        startSliderAutoAdvance()
    }

    override fun onPause() {
        sliderJob?.cancel()
        super.onPause()
    }

    override fun onStop() {
        stopLocalSetup()
        super.onStop()
    }

    override fun onDestroy() {
        stopLocalSetup()
        super.onDestroy()
    }

    private fun stopLocalSetup() {
        localDialog?.setOnDismissListener(null)
        localDialog?.dismiss()
        localDialog = null
        localServer?.stop()
        localServer = null
    }

    private fun openLocalSetupDialog() {
        stopLocalSetup()
        val ips = LocalSetupServer.detectLanAddresses()
        if (ips.isEmpty()) {
            showError(getString(R.string.local_setup_no_wifi))
            return
        }
        val dbind = DialogLocalSetupBinding.inflate(layoutInflater)
        var ipIndex = 0

        val server = LocalSetupServer { payload ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                dbind.setupStatus.text = getString(R.string.local_setup_received)
                dbind.setupSpinner.visibility = View.GONE
                stopLocalSetup()
                applyTransferPayload(payload)
            }
        }
        val startedPort = try {
            server.start()
        } catch (_: Exception) {
            showError(getString(R.string.local_setup_server_error))
            return
        }
        if (startedPort <= 0) {
            server.stop()
            showError(getString(R.string.local_setup_server_error))
            return
        }
        localServer = server

        fun renderEndpoint() {
            val ip = ips[ipIndex]
            dbind.setupUrl.text = server.shortUrlFor(ip)
            dbind.setupPin.text = server.formattedToken()
            val qrUrl = server.urlFor(ip)
            val bmp = runCatching { QrCode.toBitmap(qrUrl, modulePx = 8, quietZone = 4) }.getOrNull()
            dbind.qrImage.setImageBitmap(bmp)
        }
        renderEndpoint()

        if (ips.size > 1) {
            dbind.btnSwitchIp.visibility = View.VISIBLE
            dbind.btnSwitchIp.setOnClickListener {
                ipIndex = (ipIndex + 1) % ips.size
                renderEndpoint()
            }
        }

        val dialog = MaterialAlertDialogBuilder(this, R.style.Theme_OpenStream_Dialog)
            .setTitle(R.string.local_setup_title)
            .setView(dbind.root)
            .setNegativeButton(R.string.close) { _, _ -> stopLocalSetup() }
            .setOnDismissListener {
                localServer?.stop()
                localServer = null
                localDialog = null
            }
            .show()
        localDialog = dialog
    }

    private fun applyTransferPayload(payload: TransferPayload) {
        when (payload) {
            is TransferPayload.Xtream -> {
                selectTab(0)
                b.xtreamName.setText(payload.name)
                b.xtreamServer.setText(payload.serverUrl)
                b.xtreamUser.setText(payload.username)
                b.xtreamPass.setText(payload.password)
                submit()
            }
            is TransferPayload.M3uUrl -> {
                selectTab(1)
                b.m3uName.setText(payload.name)
                b.m3uUrl.setText(payload.m3uUrl)
                b.m3uEpg.setText(payload.epgUrl)
                submit()
            }
            is TransferPayload.Stalker -> {
                selectTab(3)
                b.stalkerName.setText(payload.name)
                b.stalkerUrl.setText(payload.portalUrl)
                b.stalkerMac.setText(payload.macAddress)
                b.stalkerSn.setText(payload.serialNumber)
                b.stalkerDeviceId.setText(payload.deviceId)
                b.stalkerDeviceId2.setText(payload.deviceId2)
                b.stalkerSignature.setText(payload.signature)
                selectedStbModel = StalkerClient.modelSpecFor(payload.stbModel).model
                b.stalkerStbModelBtn.text = "${getString(R.string.field_stalker_stb_model)}: $selectedStbModel"
                b.stalkerLogin.setText(payload.portalLogin)
                b.stalkerPassword.setText(payload.portalPassword)
                submit()
            }
        }
    }

    private fun loadProfiles() {
        lifecycleScope.launch {
            profiles = repo.profiles()
            profileAdapter?.submit(profiles, prefs.activeProfileId)
            b.profilesEmpty.visibility = if (profiles.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun selectTab(index: Int) {
        tab = index
        val isEditing = editingProfile != null
        tabsAdapter?.setSelected(index)
        b.groupXtream.visibility = if (index == 0) View.VISIBLE else View.GONE
        b.groupM3uUrl.visibility = if (index == 1) View.VISIBLE else View.GONE
        b.groupM3uFile.visibility = if (index == 2) View.VISIBLE else View.GONE
        b.groupStalker.visibility = if (index == 3) View.VISIBLE else View.GONE
        b.groupProfiles.visibility = if (index == 4) View.VISIBLE else View.GONE
        b.tabs.visibility = if (isEditing) View.GONE else View.VISIBLE
        b.submitBtn.visibility = if (index == 4) View.GONE else View.VISIBLE
        b.listPlaylistsBtn.visibility = if (isEditing || index == 4) View.GONE else View.VISIBLE
        b.btnSendFromPhone.visibility = if (isEditing) View.GONE else View.VISIBLE
        b.demoBtn.visibility = if (isEditing) View.GONE else View.VISIBLE
        b.errorText.visibility = View.GONE
        if (isEditing) {
            b.submitBtn.text = getString(R.string.save)
        } else {
            when (index) {
                0, 1, 3 -> b.submitBtn.text = getString(R.string.action_add_playlist)
                2 -> b.submitBtn.text = getString(R.string.action_import_file)
            }
        }
    }

    private fun enterEditMode(p: ProfileEntity) {
        editingProfile = p
        fileText = null
        fileName = ""
        editBackCallback.isEnabled = !launchedForEdit
        when {
            p.type == "xtream" -> {
                b.xtreamName.setText(p.name)
                b.xtreamServer.setText(p.serverUrl)
                b.xtreamUser.setText(p.username)
                b.xtreamPass.setText(p.password)
                selectTab(0)
            }
            p.type == "stalker" -> {
                val cfg = StalkerConfig.fromJson(p.password)
                b.stalkerName.setText(p.name)
                b.stalkerUrl.setText(p.serverUrl)
                b.stalkerMac.setText(p.username)
                b.stalkerSn.setText(cfg.serialNumber)
                b.stalkerDeviceId.setText(cfg.deviceId)
                b.stalkerDeviceId2.setText(cfg.deviceId2)
                b.stalkerSignature.setText(cfg.signature)
                selectedStbModel = StalkerClient.modelSpecFor(cfg.stbModel).model
                b.stalkerStbModelBtn.text = "${getString(R.string.field_stalker_stb_model)}: $selectedStbModel"
                b.stalkerLogin.setText(cfg.login)
                b.stalkerPassword.setText(cfg.password)
                selectTab(3)
            }
            p.m3uUrl.startsWith("http://", ignoreCase = true) || p.m3uUrl.startsWith("https://", ignoreCase = true) -> {
                b.m3uName.setText(p.name)
                b.m3uUrl.setText(p.m3uUrl)
                b.m3uEpg.setText(p.epgUrl)
                selectTab(1)
            }
            else -> {
                b.fileName.setText(p.name)
                val label = p.m3uUrl.removePrefix("file:").ifBlank { p.name }
                b.fileChosen.text = getString(R.string.profile_file_keep_current, label)
                selectTab(2)
            }
        }
    }

    private fun exitEditMode(returnToProfilesTab: Boolean) {
        editingProfile = null
        editBackCallback.isEnabled = false
        fileText = null
        fileName = ""
        if (returnToProfilesTab) {
            selectTab(4)
            loadProfiles()
        }
    }

    private fun showError(message: String) {
        b.errorText.text = message
        b.errorText.visibility = View.VISIBLE
    }

    private fun setBusy(value: Boolean) {
        busy = value
        b.progress.visibility = if (value) View.VISIBLE else View.GONE
        b.submitBtn.isEnabled = !value
    }

    private fun submit() {
        if (busy) return
        b.errorText.visibility = View.GONE
        when (tab) {
            0 -> submitXtream()
            1 -> submitM3uUrl()
            2 -> submitM3uFile()
            3 -> submitStalker()
        }
    }

    private fun submitXtream() {
        val server = b.xtreamServer.text.toString().trim()
        val user = b.xtreamUser.text.toString().trim()
        val pass = b.xtreamPass.text.toString().trim()
        val name = b.xtreamName.text.toString().trim()
        if (server.isBlank() || user.isBlank() || pass.isBlank()) {
            showError(getString(R.string.login_missing_fields))
            return
        }
        val editing = editingProfile
        setBusy(true)
        lifecycleScope.launch {
            if (editing != null) {
                val res = repo.updateXtream(editing.id, name, server, user, pass)
                setBusy(false)
                res.onSuccess { r -> onProfileUpdated(r.profile, r.needsSync, skipAuth = true) }
                    .onFailure { e -> showError(errorMessage(e)) }
            } else {
                val res = repo.loginXtream(name, server, user, pass)
                setBusy(false)
                res.onSuccess { p -> onProfileReady(p, skipAuth = p.type == "xtream") }
                    .onFailure { e -> showError(errorMessage(e)) }
            }
        }
    }

    private fun submitM3uUrl() {
        val url = b.m3uUrl.text.toString().trim()
        val name = b.m3uName.text.toString().trim()
        val epg = b.m3uEpg.text.toString().trim()
        if (url.isBlank()) {
            showError(getString(R.string.login_missing_fields))
            return
        }
        val editing = editingProfile
        setBusy(true)
        lifecycleScope.launch {
            if (editing != null) {
                val res = repo.updateM3uUrl(editing.id, name, url, epg)
                setBusy(false)
                res.onSuccess { r -> onProfileUpdated(r.profile, r.needsSync) }
                    .onFailure { e -> showError(errorMessage(e)) }
            } else {
                val res = repo.importM3uUrl(name, url, epg)
                setBusy(false)
                res.onSuccess { p -> onProfileReady(p) }
                    .onFailure { e -> showError(errorMessage(e)) }
            }
        }
    }

    private fun submitM3uFile() {
        val editing = editingProfile
        val text = fileText
        if (editing == null && text.isNullOrBlank()) {
            showError(getString(R.string.login_missing_fields))
            return
        }
        val name = b.fileName.text.toString().trim().ifBlank { fileName }
        setBusy(true)
        lifecycleScope.launch {
            if (editing != null) {
                val res = repo.updateM3uFile(
                    profileId = editing.id,
                    name = name,
                    content = text?.takeIf { it.isNotBlank() },
                    sourceLabel = if (fileName.isNotBlank()) "file:$fileName" else null
                )
                setBusy(false)
                res.onSuccess { r -> onProfileUpdated(r.profile, r.needsSync) }
                    .onFailure { e -> showError(errorMessage(e)) }
            } else {
                val res = repo.importM3uText(name, text!!, "file:$fileName")
                setBusy(false)
                res.onSuccess { p -> onProfileReady(p) }
                    .onFailure { e -> showError(errorMessage(e)) }
            }
        }
    }

    private fun submitStalker() {
        val url = b.stalkerUrl.text.toString().trim()
        val macRaw = b.stalkerMac.text.toString().trim()
        val name = b.stalkerName.text.toString().trim()
        val sn = b.stalkerSn.text.toString().trim()
        val deviceId = b.stalkerDeviceId.text.toString().trim()
        val deviceId2 = b.stalkerDeviceId2.text.toString().trim()
        val signature = b.stalkerSignature.text.toString().trim()
        val portalLogin = b.stalkerLogin.text.toString().trim()
        val portalPassword = b.stalkerPassword.text.toString()
        if (url.isBlank() || macRaw.isBlank()) {
            showError(getString(R.string.login_missing_fields))
            return
        }
        val normalizedMac = StalkerClient.normalizeMac(macRaw)
        if (normalizedMac == null) {
            showError(getString(R.string.login_invalid_mac))
            return
        }
        b.stalkerMac.setText(normalizedMac)
        val editing = editingProfile
        setBusy(true)
        lifecycleScope.launch {
            if (editing != null) {
                val res = repo.updateStalker(
                    profileId = editing.id,
                    name = name,
                    portalUrl = url,
                    macAddress = normalizedMac,
                    serialNumber = sn,
                    deviceId = deviceId,
                    deviceId2 = deviceId2,
                    signature = signature,
                    stbModel = selectedStbModel,
                    portalLogin = portalLogin,
                    portalPassword = portalPassword
                )
                setBusy(false)
                res.onSuccess { r -> onProfileUpdated(r.profile, r.needsSync, skipAuth = true) }
                    .onFailure { e -> showError(errorMessage(e)) }
            } else {
                val res = repo.loginStalker(
                    name = name,
                    portalUrl = url,
                    macAddress = normalizedMac,
                    serialNumber = sn,
                    deviceId = deviceId,
                    deviceId2 = deviceId2,
                    signature = signature,
                    stbModel = selectedStbModel,
                    portalLogin = portalLogin,
                    portalPassword = portalPassword
                )
                setBusy(false)
                res.onSuccess { p -> onProfileReady(p, skipAuth = true) }
                    .onFailure { e -> showError(errorMessage(e)) }
            }
        }
    }

    private fun readPickedFile(uri: Uri) {
        lifecycleScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                }
                fileName = uri.lastPathSegment ?: "playlist.m3u"
                fileText = text
                b.fileChosen.text = fileName
                if (b.fileName.text.isNullOrBlank()) {
                    b.fileName.setText(fileName.substringBeforeLast('.'))
                }
                b.errorText.visibility = View.GONE
            } catch (e: Exception) {
                showError(getString(R.string.login_failed) + ": " + (e.message ?: ""))
            }
        }
    }

    private fun onProfileReady(p: ProfileEntity, skipAuth: Boolean = false) {
        prefs.firstRunDone = true
        lifecycleScope.launch {
            repo.setActiveProfile(p.id)
            startActivity(MainActivity.intent(this@LoginActivity, MainActivity.TAB_HOME, sync = true, skipAuth = skipAuth))
            finish()
        }
    }

    private fun activate(p: ProfileEntity) {
        lifecycleScope.launch {
            repo.setActiveProfile(p.id)
            startActivity(MainActivity.intent(this@LoginActivity))
            finish()
        }
    }

    private fun onProfileUpdated(p: ProfileEntity, needsSync: Boolean, skipAuth: Boolean = false) {
        Toast.makeText(this, R.string.profile_updated, Toast.LENGTH_SHORT).show()
        if (needsSync && prefs.activeProfileId == p.id) {
            startActivity(MainActivity.intent(this, MainActivity.TAB_HOME, sync = true, skipAuth = skipAuth))
            finish()
        } else if (launchedForEdit) {
            finish()
        } else {
            exitEditMode(returnToProfilesTab = true)
        }
    }

    private fun showProfileActions(p: ProfileEntity) {
        val actions = arrayOf(getString(R.string.edit), getString(R.string.delete))
        MaterialAlertDialogBuilder(this)
            .setTitle(p.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> enterEditMode(p)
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
                    loadProfiles()
                    Toast.makeText(this@LoginActivity, getString(R.string.delete) + ": " + p.name, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun errorMessage(e: Throwable?): String {
        if (e is StalkerException) {
            return when {
                e.httpCode == 404 -> getString(R.string.login_error_404)
                e.httpCode == 401 && e.message?.contains("do_auth", ignoreCase = true) == true ->
                    getString(R.string.login_stalker_auth_required)
                e.httpCode == 401 -> getString(R.string.login_invalid_credentials)
                e.httpCode == 403 && (e.message?.contains("expired", ignoreCase = true) == true ||
                    e.message?.contains("disabled", ignoreCase = true) == true) ->
                    getString(R.string.login_expired)
                e.httpCode == 403 -> getString(R.string.login_error_403)
                e.httpCode in 500..599 -> getString(R.string.login_error_server, e.httpCode)
                e.message?.contains("Invalid Stalker", ignoreCase = true) == true ->
                    getString(R.string.login_stalker_bad_response)
                else -> getString(R.string.login_failed) + ": " + (e.message ?: "")
            }
        }
        if (e is XtreamException) {
            return when {
                e.httpCode == 404 -> getString(R.string.login_error_404)
                e.httpCode == 403 -> getString(R.string.login_error_403)
                e.httpCode == 401 -> getString(R.string.login_invalid_credentials)
                e.httpCode in 500..599 -> getString(R.string.login_error_server, e.httpCode)
                e.message?.contains("Invalid server response", ignoreCase = true) == true ->
                    getString(R.string.login_error_bad_response)
                e.message?.contains("expired", ignoreCase = true) == true ||
                    e.message?.contains("disabled", ignoreCase = true) == true ->
                    getString(R.string.login_expired)
                e.message?.contains("auth", ignoreCase = true) == true ||
                    e.message?.contains("invalid", ignoreCase = true) == true ||
                    e.message?.contains("credential", ignoreCase = true) == true ->
                    getString(R.string.login_invalid_credentials)
                else -> getString(R.string.login_failed) + ": " + (e.message ?: "")
            }
        }
        val m = e?.message ?: ""
        val lower = m.lowercase()
        return when {
            lower.contains("invalid_mac") -> getString(R.string.login_invalid_mac)
            lower.contains("missing_fields") -> getString(R.string.login_missing_fields)
            lower.contains("http 404") -> getString(R.string.login_error_404)
            lower.contains("http 403") -> getString(R.string.login_error_403)
            lower.contains("auth") || lower.contains("invalid") || lower.contains("credential") ->
                getString(R.string.login_invalid_credentials)
            lower.contains("expired") || lower.contains("disabled") -> getString(R.string.login_expired)
            lower.contains("empty_playlist") -> getString(R.string.error_no_content)
            e is java.io.IOException || lower.contains("http") || lower.contains("network") || lower.contains("timeout") ->
                getString(R.string.login_network, m)
            else -> getString(R.string.login_failed) + ": " + m
        }
    }

    private fun loadDemo() {
        if (busy) return
        setBusy(true)
        lifecycleScope.launch {
            val name = "Demo playlist"
            val res = repo.importM3uText(name, DEMO_M3U, "demo")
            setBusy(false)
            res.onSuccess { p ->
                Toast.makeText(this@LoginActivity, R.string.demo_loaded, Toast.LENGTH_LONG).show()
                onProfileReady(p)
            }.onFailure { e -> showError(errorMessage(e)) }
        }
    }

    private val DEMO_M3U = """
        #EXTM3U
        #EXTINF:-1 tvg-id="demo.bigbuck" group-title="Demo Live",Big Buck Bunny
        https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8
        #EXTINF:-1 tvg-id="demo.tearsofsteel" group-title="Demo Live",Tears of Steel
        https://demo.unified-streaming.com/k8s/features/stable/video/tears-of-steel/tears-of-steel.ism/.m3u8
        #EXTINF:-1 tvg-id="demo.apple" group-title="Demo Live",Apple BipBop
        https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8
        #EXTINF:-1 tvg-id="demo.angel" group-title="Demo Live",Angel One
        https://storage.googleapis.com/shaka-demo-assets/angel-one-hls/hls.m3u8
        #EXTINF:-1 group-title="Demo Movies",Big Buck Bunny
        https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4
        #EXTINF:-1 group-title="Demo Movies",Sintel
        https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/Sintel.mp4
        #EXTINF:-1 group-title="Demo Movies",Elephants Dream
        https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/ElephantsDream.mp4
        #EXTINF:-1 group-title="Demo Movies",Tears of Steel
        https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/TearsOfSteel.mp4
    """.trimIndent()
}
