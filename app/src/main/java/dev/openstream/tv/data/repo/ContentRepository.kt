package dev.openstream.tv.data.repo

import android.content.Context
import androidx.room.withTransaction
import dev.openstream.tv.data.api.AccountInfo
import dev.openstream.tv.data.api.M3uParser
import dev.openstream.tv.data.api.StalkerClient
import dev.openstream.tv.data.api.StalkerConfig
import dev.openstream.tv.data.api.StalkerException
import dev.openstream.tv.data.api.XmltvParser
import dev.openstream.tv.data.db.AppDatabase
import dev.openstream.tv.data.db.EpisodeEntity
import dev.openstream.tv.data.db.LiveCategoryEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.data.db.MovieCategoryEntity
import dev.openstream.tv.data.db.MovieStreamEntity
import dev.openstream.tv.data.db.ProfileEntity
import dev.openstream.tv.data.db.SeriesCategoryEntity
import dev.openstream.tv.data.db.SeriesStreamEntity
import dev.openstream.tv.data.api.XtreamClient
import dev.openstream.tv.data.api.XtreamJsonScanner
import dev.openstream.tv.data.prefs.AppPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

sealed class SyncState {
    data object Idle : SyncState()
    data class Running(
        val phase: String,
        val current: Int = 0,
        val total: Int = 0,
        val step: String = "",
        val liveDone: Boolean = false,
        val moviesDone: Boolean = false,
        val seriesDone: Boolean = false,
        val liveCount: Int = 0,
        val moviesCount: Int = 0,
        val seriesCount: Int = 0,
        val bytesRead: Long = 0L
    ) : SyncState()
    data class Done(val live: Int, val movies: Int, val series: Int, val epg: Int, val error: String? = null) : SyncState()
    data class Failed(val message: String) : SyncState()
}

class ContentRepository(
    private val context: Context,
    val db: AppDatabase,
    private val prefs: AppPrefs
) {
    val activeProfileId = MutableStateFlow(prefs.activeProfileId)
    private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _syncState

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val m3uDir: File
        get() = File(context.filesDir, "playlists").apply { mkdirs() }

    // -----------------------------------------------------------------------
    // Profile helpers
    // -----------------------------------------------------------------------

    private val stalkerClients = java.util.concurrent.ConcurrentHashMap<Long, StalkerClient>()

    fun client(profile: ProfileEntity): XtreamClient =
        XtreamClient(
            profile.serverUrl,
            profile.username,
            profile.password,
            uaFor(profile),
            cacheDir = File(context.cacheDir, "xtream_sync")
        ).withAllowedFormats(profile.allowedFormats)

    fun stalkerClient(profile: ProfileEntity): StalkerClient =
        stalkerClients.computeIfAbsent(profile.id) {
            StalkerClient(
                portalUrl = profile.serverUrl,
                macAddress = profile.username,
                config = StalkerConfig.fromJson(profile.password),
                userAgent = profile.userAgent.ifBlank { prefs.userAgent.ifBlank { StalkerClient.DEFAULT_USER_AGENT } }
            )
        }

    fun clearStalkerClient(profileId: Long) {
        stalkerClients.remove(profileId)
    }

    fun stalkerStreamHeaders(profile: ProfileEntity): Map<String, String> =
        if (profile.type == "stalker") stalkerClient(profile).streamHeaders() else emptyMap()

    suspend fun sendStalkerWatchdog(profile: ProfileEntity, isLive: Boolean) = withContext(Dispatchers.IO) {
        if (profile.type == "stalker") {
            stalkerClient(profile).sendWatchdog(isLive)
        }
    }

    private fun uaFor(profile: ProfileEntity): String =
        profile.userAgent.ifBlank { prefs.userAgent.ifBlank { XtreamClient.DEFAULT_USER_AGENT } }

    suspend fun setActiveProfile(id: Long) {
        prefs.activeProfileId = id
        activeProfileId.value = id
    }

    suspend fun activeProfile(): ProfileEntity? =
        db.profileDao().byId(activeProfileId.value) ?: db.profileDao().all().firstOrNull()

    suspend fun profiles(): List<ProfileEntity> = db.profileDao().all()

    suspend fun deleteProfile(profileId: Long) = withContext(Dispatchers.IO) {
        val p = db.profileDao().byId(profileId)
        db.clearContent(profileId)
        db.epgDao().clear(profileId)
        db.favoriteDao().clear(profileId)
        db.recentLiveDao().clear(profileId)
        db.continueDao().clear(profileId)
        db.reminderDao().clear(profileId)
        db.searchDao().clear(profileId)
        db.profileDao().delete(profileId)
        if (p?.type == "m3u") {
            File(m3uDir, "profile_$profileId.m3u").delete()
        }
        stalkerClients.remove(profileId)
        if (activeProfileId.value == profileId) {
            val next = db.profileDao().all().firstOrNull()
            setActiveProfile(next?.id ?: 0L)
        }
    }

    data class UpdateProfileResult(val profile: ProfileEntity, val needsSync: Boolean)

    suspend fun updateXtream(
        profileId: Long,
        name: String,
        serverUrl: String,
        username: String,
        password: String
    ): Result<UpdateProfileResult> = withContext(Dispatchers.IO) {
        try {
            val existing = db.profileDao().byId(profileId)
                ?: return@withContext Result.failure(IllegalStateException("no_profile"))
            if (existing.type != "xtream") {
                return@withContext Result.failure(IllegalStateException("wrong_profile_type"))
            }
            val base = XtreamClient.normalizeBase(serverUrl)
            val cleanUser = username.trim()
            val cleanPass = password.trim()
            if (base.isEmpty() || cleanUser.isBlank() || cleanPass.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("missing_fields"))
            }
            val configuredUa = prefs.userAgent.trim()
            val client = XtreamClient(base, cleanUser, cleanPass, configuredUa.ifBlank { XtreamClient.DEFAULT_USER_AGENT })
            val info = client.login()
            val savedUa = if (configuredUa.isNotBlank()) configuredUa else info.userAgent
            val resolvedServer = info.serverUrl.ifBlank { base }
            val needsSync = resolvedServer != existing.serverUrl ||
                cleanUser != existing.username ||
                cleanPass != existing.password
            val updated = existing.copy(
                name = name.trim().ifBlank { cleanUser },
                serverUrl = resolvedServer,
                username = cleanUser,
                password = cleanPass,
                status = info.status,
                expDate = info.expDate,
                isTrial = info.isTrial,
                activeCons = info.activeCons,
                maxConnections = info.maxConnections,
                allowedFormats = info.allowedFormats,
                serverTimezone = info.timezone,
                userAgent = savedUa
            )
            db.profileDao().update(updated)
            Result.success(UpdateProfileResult(updated, needsSync))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateStalker(
        profileId: Long,
        name: String,
        portalUrl: String,
        macAddress: String,
        serialNumber: String = "",
        deviceId: String = "",
        deviceId2: String = "",
        signature: String = "",
        stbModel: String = "MAG250",
        portalLogin: String = "",
        portalPassword: String = ""
    ): Result<UpdateProfileResult> = withContext(Dispatchers.IO) {
        try {
            val existing = db.profileDao().byId(profileId)
                ?: return@withContext Result.failure(IllegalStateException("no_profile"))
            if (existing.type != "stalker") {
                return@withContext Result.failure(IllegalStateException("wrong_profile_type"))
            }
            val cleanUrl = StalkerClient.normalizePortalUrl(portalUrl)
            val cleanMac = StalkerClient.normalizeMac(macAddress)
                ?: return@withContext Result.failure(IllegalArgumentException("invalid_mac"))
            if (cleanUrl.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("missing_fields"))
            }
            val modelSpec = StalkerClient.modelSpecFor(stbModel)
            val cfg = StalkerConfig(
                serialNumber = serialNumber.trim(),
                deviceId = deviceId.trim(),
                deviceId2 = deviceId2.trim(),
                signature = signature.trim(),
                stbModel = modelSpec.model,
                login = portalLogin.trim(),
                password = portalPassword
            )
            val configuredUa = prefs.userAgent.trim()
            val c = StalkerClient(
                portalUrl = cleanUrl,
                macAddress = cleanMac,
                config = cfg,
                userAgent = configuredUa.ifBlank { modelSpec.userAgent }
            )
            val info = c.login()
            val savedUa = if (configuredUa.isNotBlank()) configuredUa else info.userAgent
            val resolvedServer = info.serverUrl.ifBlank { cleanUrl }
            val oldCfg = StalkerConfig.fromJson(existing.password).copy(timezone = "")
            val newCfg = cfg.copy(timezone = "")
            val needsSync = resolvedServer != existing.serverUrl ||
                cleanMac != existing.username ||
                newCfg != oldCfg
            val displayName = name.trim().ifBlank { hostOf(resolvedServer) }
            val updated = existing.copy(
                name = displayName,
                serverUrl = resolvedServer,
                username = cleanMac,
                password = info.password,
                status = info.status,
                expDate = info.expDate,
                isTrial = false,
                allowedFormats = info.allowedFormats,
                serverTimezone = info.timezone,
                userAgent = savedUa
            )
            db.profileDao().update(updated)
            clearStalkerClient(profileId)
            stalkerClients[profileId] = c
            Result.success(UpdateProfileResult(updated, needsSync))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateM3uUrl(
        profileId: Long,
        name: String,
        url: String,
        epgUrl: String = ""
    ): Result<UpdateProfileResult> = withContext(Dispatchers.IO) {
        val tmp = File(m3uDir, "tmp_edit_${System.nanoTime()}.m3u")
        try {
            val existing = db.profileDao().byId(profileId)
                ?: return@withContext Result.failure(IllegalStateException("no_profile"))
            if (existing.type != "m3u") {
                return@withContext Result.failure(IllegalStateException("wrong_profile_type"))
            }
            val cleanUrl = url.trim()
            val cleanEpg = epgUrl.trim()
            if (cleanUrl.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("missing_fields"))
            }
            val sourceChanged = cleanUrl != existing.m3uUrl.trim()
            var finalEpg = cleanEpg
            if (sourceChanged) {
                downloadToFile(cleanUrl, tmp)
                var count = 0
                val parsedEpg = tmp.inputStream().use { M3uParser.parseStream(it) { count++ } }
                if (count == 0) {
                    tmp.delete()
                    return@withContext Result.failure(IllegalStateException("empty_playlist"))
                }
                val dest = File(m3uDir, "profile_$profileId.m3u")
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                if (finalEpg.isBlank()) finalEpg = parsedEpg
            }
            val epgChanged = finalEpg != existing.epgUrl
            val updated = existing.copy(
                name = name.trim().ifBlank { hostOf(cleanUrl) },
                m3uUrl = cleanUrl,
                epgUrl = finalEpg
            )
            db.profileDao().update(updated)
            Result.success(UpdateProfileResult(updated, needsSync = sourceChanged || epgChanged))
        } catch (e: Exception) {
            tmp.delete()
            Result.failure(e)
        }
    }

    suspend fun updateM3uFile(
        profileId: Long,
        name: String,
        content: String? = null,
        sourceLabel: String? = null,
        epgUrl: String = ""
    ): Result<UpdateProfileResult> = withContext(Dispatchers.IO) {
        try {
            val existing = db.profileDao().byId(profileId)
                ?: return@withContext Result.failure(IllegalStateException("no_profile"))
            if (existing.type != "m3u") {
                return@withContext Result.failure(IllegalStateException("wrong_profile_type"))
            }
            var finalEpg = epgUrl.trim().ifBlank { existing.epgUrl }
            var finalSource = existing.m3uUrl
            var fileReplaced = false
            if (content != null) {
                var count = 0
                val parsedEpg = M3uParser.parseStream(content.byteInputStream(Charsets.UTF_8)) { count++ }
                if (count == 0) {
                    return@withContext Result.failure(IllegalStateException("empty_playlist"))
                }
                File(m3uDir, "profile_$profileId.m3u").writeText(content)
                if (!sourceLabel.isNullOrBlank()) finalSource = sourceLabel
                if (epgUrl.isBlank() && parsedEpg.isNotBlank()) finalEpg = parsedEpg
                fileReplaced = true
            }
            val updated = existing.copy(
                name = name.trim().ifBlank { existing.name.ifBlank { "M3U playlist" } },
                m3uUrl = finalSource,
                epgUrl = finalEpg
            )
            db.profileDao().update(updated)
            Result.success(UpdateProfileResult(updated, needsSync = fileReplaced || finalEpg != existing.epgUrl))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // -----------------------------------------------------------------------
    // Account creation
    // -----------------------------------------------------------------------

    suspend fun loginXtream(
        name: String,
        serverUrl: String,
        username: String,
        password: String
    ): Result<ProfileEntity> = withContext(Dispatchers.IO) {
        try {
            val base = XtreamClient.normalizeBase(serverUrl)
            val cleanUser = username.trim()
            val cleanPass = password.trim()
            if (base.isEmpty() || cleanUser.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("missing_fields"))
            }
            val configuredUa = prefs.userAgent.trim()
            val client = XtreamClient(base, cleanUser, cleanPass, configuredUa.ifBlank { XtreamClient.DEFAULT_USER_AGENT })
            val info = client.login()
            val savedUa = if (configuredUa.isNotBlank()) configuredUa else info.userAgent
            val id = db.profileDao().insert(
                ProfileEntity(
                    name = name.ifBlank { cleanUser },
                    type = "xtream",
                    serverUrl = info.serverUrl.ifBlank { base },
                    username = cleanUser,
                    password = cleanPass,
                    epgUrl = "",
                    status = info.status,
                    expDate = info.expDate,
                    isTrial = info.isTrial,
                    activeCons = info.activeCons,
                    maxConnections = info.maxConnections,
                    allowedFormats = info.allowedFormats,
                    serverTimezone = info.timezone,
                    userAgent = savedUa
                )
            )
            val profile = db.profileDao().byId(id)
            Result.success(profile ?: error("insert failed"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun loginStalker(
        name: String,
        portalUrl: String,
        macAddress: String,
        serialNumber: String = "",
        deviceId: String = "",
        deviceId2: String = "",
        signature: String = "",
        stbModel: String = "MAG250",
        portalLogin: String = "",
        portalPassword: String = ""
    ): Result<ProfileEntity> = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = StalkerClient.normalizePortalUrl(portalUrl)
            val cleanMac = StalkerClient.normalizeMac(macAddress)
                ?: return@withContext Result.failure(IllegalArgumentException("invalid_mac"))
            if (cleanUrl.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("missing_fields"))
            }
            val modelSpec = StalkerClient.modelSpecFor(stbModel)
            val cfg = StalkerConfig(
                serialNumber = serialNumber.trim(),
                deviceId = deviceId.trim(),
                deviceId2 = deviceId2.trim(),
                signature = signature.trim(),
                stbModel = modelSpec.model,
                login = portalLogin.trim(),
                password = portalPassword
            )
            val configuredUa = prefs.userAgent.trim()
            val c = StalkerClient(
                portalUrl = cleanUrl,
                macAddress = cleanMac,
                config = cfg,
                userAgent = configuredUa.ifBlank { modelSpec.userAgent }
            )
            val info = c.login()
            val savedUa = if (configuredUa.isNotBlank()) configuredUa else info.userAgent
            val displayName = name.trim().ifBlank { hostOf(info.serverUrl.ifBlank { cleanUrl }) }
            val id = db.profileDao().insert(
                ProfileEntity(
                    name = displayName,
                    type = "stalker",
                    serverUrl = info.serverUrl.ifBlank { cleanUrl },
                    username = cleanMac,
                    password = info.password,
                    epgUrl = "",
                    status = info.status,
                    expDate = info.expDate,
                    isTrial = false,
                    allowedFormats = info.allowedFormats,
                    serverTimezone = info.timezone,
                    userAgent = savedUa
                )
            )
            stalkerClients[id] = c
            val profile = db.profileDao().byId(id)
            Result.success(profile ?: error("insert failed"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun importM3uText(
        name: String,
        content: String,
        sourceLabel: String,
        epgUrl: String = ""
    ): Result<ProfileEntity> = withContext(Dispatchers.IO) {
        try {
            var count = 0
            val parsedEpg = M3uParser.parseStream(content.byteInputStream(Charsets.UTF_8)) { count++ }
            if (count == 0) {
                return@withContext Result.failure(IllegalStateException("empty_playlist"))
            }
            val profileId = db.profileDao().insert(
                ProfileEntity(
                    name = name.ifBlank { "M3U playlist" },
                    type = "m3u",
                    m3uUrl = sourceLabel,
                    epgUrl = epgUrl.ifBlank { parsedEpg },
                    status = "Active"
                )
            )
            File(m3uDir, "profile_$profileId.m3u").writeText(content)
            val profile = db.profileDao().byId(profileId)
            Result.success(profile ?: error("insert failed"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun importM3uUrl(
        name: String,
        url: String,
        epgUrl: String = ""
    ): Result<ProfileEntity> = withContext(Dispatchers.IO) {
        val tmp = File(m3uDir, "tmp_import_${System.nanoTime()}.m3u")
        try {
            downloadToFile(url, tmp)
            var count = 0
            val parsedEpg = tmp.inputStream().use { M3uParser.parseStream(it) { count++ } }
            if (count == 0) {
                tmp.delete()
                return@withContext Result.failure(IllegalStateException("empty_playlist"))
            }
            val profileId = db.profileDao().insert(
                ProfileEntity(
                    name = name.ifBlank { hostOf(url) },
                    type = "m3u",
                    m3uUrl = url,
                    epgUrl = epgUrl.ifBlank { parsedEpg },
                    status = "Active"
                )
            )
            val dest = File(m3uDir, "profile_$profileId.m3u")
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            val profile = db.profileDao().byId(profileId)
            Result.success(profile ?: error("insert failed"))
        } catch (e: Exception) {
            tmp.delete()
            Result.failure(e)
        }
    }

    private fun hostOf(url: String): String {
        return try {
            java.net.URI(url).host ?: url
        } catch (e: Exception) {
            url
        }
    }

    suspend fun refreshAccount(profileId: Long): Result<AccountInfo> = withContext(Dispatchers.IO) {
        try {
            val p = db.profileDao().byId(profileId) ?: return@withContext Result.failure(IllegalStateException("no_profile"))
            if (p.type == "stalker") {
                val info = stalkerClient(p).login()
                db.profileDao().updateAccount(
                    id = p.id,
                    status = info.status,
                    expDate = info.expDate,
                    trial = false,
                    activeCons = info.activeCons,
                    maxConnections = info.maxConnections,
                    formats = info.allowedFormats,
                    timezone = info.timezone,
                    username = p.username,
                    password = info.password,
                    serverUrl = info.serverUrl.ifBlank { p.serverUrl }
                )
                return@withContext Result.success(info)
            }
            if (p.type != "xtream") {
                return@withContext Result.success(AccountInfo(status = "Active", username = p.username, serverUrl = p.serverUrl))
            }
            val info = client(p).login()
            db.profileDao().updateAccount(
                id = p.id,
                status = info.status,
                expDate = info.expDate,
                trial = info.isTrial,
                activeCons = info.activeCons,
                maxConnections = info.maxConnections,
                formats = info.allowedFormats,
                timezone = info.timezone,
                username = p.username,
                password = p.password,
                serverUrl = info.serverUrl.ifBlank { p.serverUrl }
            )
            Result.success(info)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // -----------------------------------------------------------------------
    // Sync
    // -----------------------------------------------------------------------

    suspend fun sync(profileId: Long, includeEpg: Boolean = true, skipAuth: Boolean = false): SyncState = withContext(Dispatchers.IO) {
        val profile = db.profileDao().byId(profileId)
        if (profile == null) {
            _syncState.value = SyncState.Failed("Profile not found")
            return@withContext SyncState.Failed("Profile not found")
        }
        _syncState.value = SyncState.Running("Connecting")
        try {
            val result = when (profile.type) {
                "xtream" -> syncXtream(profile, skipAuth)
                "stalker" -> syncStalker(profile, skipAuth)
                else -> syncM3u(profile)
            }
            var epgCount = 0
            if (includeEpg) {
                epgCount = try {
                    syncEpg(profile, result.first, result.second, result.third)
                } catch (e: Exception) {
                    0
                }
            }
            val now = System.currentTimeMillis()
            db.profileDao().setLastSync(profileId, now)
            prefs.lastSyncAt = now
            val done = SyncState.Done(result.first, result.second, result.third, epgCount)
            _syncState.value = done
            done
        } catch (e: Exception) {
            val failed = SyncState.Failed(e.message ?: "Sync failed")
            _syncState.value = failed
            failed
        }
    }

    private suspend fun syncStalker(profile: ProfileEntity, skipAuth: Boolean = false): Triple<Int, Int, Int> {
        val c = stalkerClient(profile)
        if (!skipAuth) {
            _syncState.value = SyncState.Running("Account")
            val info = c.login()
            db.profileDao().updateAccount(
                profile.id, info.status, info.expDate, false, "", "",
                info.allowedFormats, info.timezone, profile.username, info.password,
                info.serverUrl.ifBlank { profile.serverUrl }
            )
        }

        // Live channels
        _syncState.value = SyncState.Running("Live categories", step = "live")
        val liveCats = runCatching { c.liveCategories() }.getOrDefault(emptyList())
        val liveCatRestricted = liveCats.associate { it.id to (it.censored || isAdultName(it.name)) }
        _syncState.value = SyncState.Running("Live channels", step = "live")
        val liveList = c.liveStreams(liveCats, onProgress = { cur, tot ->
            _syncState.value = SyncState.Running("Live channels", current = cur, total = tot, step = "live", liveCount = cur)
        })
        val liveEntities = liveList.mapIndexed { idx, s ->
            LiveStreamEntity(
                profileId = profile.id,
                streamId = s.streamId,
                name = s.name,
                icon = s.icon,
                epgChannelId = s.streamId,
                categoryId = s.categoryId,
                num = if (s.num > 0) s.num else idx + 1,
                tvArchive = s.tvArchive,
                tvArchiveDuration = s.tvArchiveDuration,
                url = s.cmd,
                isAdult = s.isAdult || (liveCatRestricted[s.categoryId] == true) || isAdultName(s.name),
                position = idx
            )
        }
        db.withTransaction {
            val prevPrefs = db.liveDao().categories(profile.id).associateBy { it.categoryId }
            val catEntities = liveCats.mapIndexed { i, cat ->
                val prev = prevPrefs[cat.id]
                LiveCategoryEntity(
                    profileId = profile.id,
                    categoryId = cat.id,
                    name = cat.name,
                    position = prev?.position ?: i,
                    hidden = prev?.hidden ?: false,
                    restricted = cat.censored || isAdultName(cat.name)
                )
            }
            db.liveDao().clearStreams(profile.id)
            db.liveDao().clearCategories(profile.id)
            chunked(catEntities, 300) { db.liveDao().insertCategories(it) }
            chunked(liveEntities, 300) { db.liveDao().insertStreams(it) }
        }
        val liveCount = liveEntities.size

        // VOD movies (+ capture any legacy Stalker 5.2 `is_series=1` items inside VOD!).
        // Persist categories immediately and flush each page batch right into Room, capping initial
        // sync to STALKER_INITIAL_PAGES so huge portals (100k+ titles at 14/page) finish in seconds
        // instead of hours. Remaining categories/pages load lazily in MediaGridFragment.
        _syncState.value = SyncState.Running("Movie categories", step = "movies", liveDone = true, liveCount = liveCount)
        val movieCats = runCatching { c.movieCategories() }.getOrDefault(emptyList())
        val movieCatRestricted = movieCats.associate { it.id to (it.censored || isAdultName(it.name)) }
        db.withTransaction {
            val prevPrefs = db.movieDao().categories(profile.id).associateBy { it.categoryId }
            val catEntities = movieCats.mapIndexed { i, cat ->
                val prev = prevPrefs[cat.id]
                MovieCategoryEntity(
                    profileId = profile.id,
                    categoryId = cat.id,
                    name = cat.name,
                    position = prev?.position ?: i,
                    hidden = prev?.hidden ?: false,
                    restricted = cat.censored || isAdultName(cat.name)
                )
            }
            db.movieDao().clearCategories(profile.id)
            chunked(catEntities, 300) { db.movieDao().insertCategories(it) }
        }

        val flushedMovieIds = HashSet<String>()
        val legacySeriesItems = ArrayList<dev.openstream.tv.data.api.StalkerVodItem>()
        var moviesFlushed = 0
        var moviesTotalReported = 0
        val vodAll = runCatching {
            c.movieAndLegacySeriesItems(
                categories = movieCats,
                maxPages = STALKER_INITIAL_PAGES,
                onPageBatch = { batch, total ->
                    if (total > 0) moviesTotalReported = total
                    val batchMovies = batch.filter { !it.isSeries }
                    val batchLegacy = batch.filter { it.isSeries }
                    if (batchLegacy.isNotEmpty()) legacySeriesItems.addAll(batchLegacy)
                    if (batchMovies.isNotEmpty()) {
                        kotlinx.coroutines.runBlocking {
                            val added = upsertStalkerMovies(profile.id, batchMovies, movieCatRestricted, moviesFlushed)
                            moviesFlushed += added
                            batchMovies.forEach { flushedMovieIds.add(it.streamId) }
                        }
                    }
                    _syncState.value = SyncState.Running(
                        "Movies",
                        current = flushedMovieIds.size,
                        total = moviesTotalReported,
                        step = "movies",
                        liveDone = true,
                        liveCount = liveCount,
                        moviesCount = flushedMovieIds.size
                    )
                }
            )
        }.getOrDefault(emptyList())
        // If legacy test/mock path returned items without firing onPageBatch, flush them now.
        if (flushedMovieIds.isEmpty()) {
            val movieItems = vodAll.filter { !it.isSeries }
            if (movieItems.isNotEmpty()) {
                moviesFlushed += upsertStalkerMovies(profile.id, movieItems, movieCatRestricted, moviesFlushed)
                movieItems.forEach { flushedMovieIds.add(it.streamId) }
            }
            if (legacySeriesItems.isEmpty()) {
                legacySeriesItems.addAll(vodAll.filter { it.isSeries })
            }
        }
        val moviesCount = db.movieDao().count(profile.id).coerceAtLeast(flushedMovieIds.size)

        // Series (modern Ministra `type=series`, falling back to legacy VOD `is_series=1` items)
        _syncState.value = SyncState.Running(
            "Series categories",
            step = "series",
            liveDone = true,
            moviesDone = true,
            liveCount = liveCount,
            moviesCount = moviesCount
        )
        val modernSeriesCats = runCatching { c.seriesCategories() }.getOrDefault(emptyList())
        val modernSeriesCatRestricted = modernSeriesCats.associate { it.id to (it.censored || isAdultName(it.name)) }
        if (modernSeriesCats.isNotEmpty()) {
            db.withTransaction {
                val prevPrefs = db.seriesDao().categories(profile.id).associateBy { it.categoryId }
                val catEntities = modernSeriesCats.mapIndexed { i, cat ->
                    val prev = prevPrefs[cat.id]
                    SeriesCategoryEntity(
                        profileId = profile.id,
                        categoryId = cat.id,
                        name = cat.name,
                        position = prev?.position ?: i,
                        hidden = prev?.hidden ?: false,
                        restricted = cat.censored || isAdultName(cat.name)
                    )
                }
                db.seriesDao().clearCategories(profile.id)
                chunked(catEntities, 300) { db.seriesDao().insertCategories(it) }
            }
        }

        val flushedSeriesIds = HashSet<String>()
        var seriesFlushed = 0
        var seriesTotalReported = 0
        val modernSeriesItems = runCatching {
            c.seriesStreams(
                categories = modernSeriesCats,
                maxPages = STALKER_INITIAL_PAGES,
                onPageBatch = { batch, total ->
                    if (total > 0) seriesTotalReported = total
                    kotlinx.coroutines.runBlocking {
                        val added = upsertStalkerSeries(profile.id, batch, "series", modernSeriesCatRestricted, seriesFlushed)
                        seriesFlushed += added
                        batch.forEach { flushedSeriesIds.add(it.streamId) }
                    }
                    _syncState.value = SyncState.Running(
                        "Series",
                        current = flushedSeriesIds.size,
                        total = seriesTotalReported,
                        step = "series",
                        liveDone = true,
                        moviesDone = true,
                        liveCount = liveCount,
                        moviesCount = moviesCount,
                        seriesCount = flushedSeriesIds.size
                    )
                }
            )
        }.getOrDefault(emptyList())

        if (modernSeriesItems.isEmpty() && legacySeriesItems.isNotEmpty()) {
            val used = legacySeriesItems.map { it.categoryId }.toSet()
            val legacyCats = movieCats.filter { it.id in used }
            val legacyCatRestricted = legacyCats.associate { it.id to (it.censored || isAdultName(it.name)) }
            db.withTransaction {
                val prevPrefs = db.seriesDao().categories(profile.id).associateBy { it.categoryId }
                val catEntities = legacyCats.mapIndexed { i, cat ->
                    val prev = prevPrefs[cat.id]
                    SeriesCategoryEntity(
                        profileId = profile.id,
                        categoryId = cat.id,
                        name = cat.name,
                        position = prev?.position ?: i,
                        hidden = prev?.hidden ?: false,
                        restricted = cat.censored || isAdultName(cat.name)
                    )
                }
                db.seriesDao().clearCategories(profile.id)
                chunked(catEntities, 300) { db.seriesDao().insertCategories(it) }
            }
            upsertStalkerSeries(profile.id, legacySeriesItems, "vod", legacyCatRestricted, 0)
            legacySeriesItems.forEach { flushedSeriesIds.add(it.streamId) }
        }
        val seriesCount = db.seriesDao().count(profile.id).coerceAtLeast(flushedSeriesIds.size)
        return Triple(liveCount, moviesCount, seriesCount)
    }

    data class StalkerCachedPage(
        val itemIds: List<String>,
        val totalItems: Int,
        val maxPageItems: Int,
        val rawCount: Int
    )

    private suspend fun upsertStalkerMovies(
        profileId: Long,
        items: List<dev.openstream.tv.data.api.StalkerVodItem>,
        restrictedCats: Map<String, Boolean>,
        startNum: Int
    ): Int {
        if (items.isEmpty()) return 0
        val ids = items.map { it.streamId }.distinct()
        val existing = db.movieDao().byStreamIds(profileId, ids).map { it.streamId }.toSet()
        val toInsert = ArrayList<MovieStreamEntity>(items.size)
        val seen = HashSet<String>(existing)
        var n = startNum
        for (m in items) {
            if (!seen.add(m.streamId)) continue
            n++
            toInsert.add(
                MovieStreamEntity(
                    profileId = profileId,
                    streamId = m.streamId,
                    name = m.name,
                    icon = m.icon,
                    categoryId = m.categoryId,
                    containerExtension = m.containerExtension,
                    rating = m.rating,
                    added = m.added,
                    tmdbId = m.tmdbId,
                    num = n,
                    url = m.cmd,
                    isAdult = m.isAdult || (restrictedCats[m.categoryId] == true) || isAdultName(m.name)
                )
            )
        }
        if (toInsert.isNotEmpty()) {
            db.withTransaction {
                chunked(toInsert, 300) { db.movieDao().insertStreams(it) }
            }
        }
        return toInsert.size
    }

    private suspend fun upsertStalkerSeries(
        profileId: Long,
        items: List<dev.openstream.tv.data.api.StalkerVodItem>,
        sourceTag: String,
        restrictedCats: Map<String, Boolean>,
        startNum: Int
    ): Int {
        if (items.isEmpty()) return 0
        val ids = items.map { it.streamId }.distinct()
        val existing = db.seriesDao().bySeriesIds(profileId, ids).map { it.seriesId }.toSet()
        val toInsert = ArrayList<SeriesStreamEntity>(items.size)
        val seen = HashSet<String>(existing)
        var n = startNum
        for (s in items) {
            if (!seen.add(s.streamId)) continue
            n++
            toInsert.add(
                SeriesStreamEntity(
                    profileId = profileId,
                    seriesId = s.streamId,
                    name = s.name,
                    cover = s.icon,
                    categoryId = s.categoryId,
                    plot = s.plot,
                    cast = s.cast,
                    director = s.director,
                    genre = s.genre,
                    releaseDate = s.releaseDate,
                    lastModified = s.added,
                    rating = s.rating,
                    backdrop = s.backdrop,
                    episodeRunTime = s.duration,
                    tmdbId = s.tmdbId,
                    num = n,
                    url = "$sourceTag:${s.cmd}",
                    isAdult = s.isAdult || (restrictedCats[s.categoryId] == true) || isAdultName(s.name)
                )
            )
        }
        if (toInsert.isNotEmpty()) {
            db.withTransaction {
                chunked(toInsert, 300) { db.seriesDao().insertStreams(it) }
            }
        }
        return toInsert.size
    }

    /** Lazy page loader for Stalker VOD/Series categories (14 items/page on typical portals). */
    suspend fun fetchAndCacheStalkerPage(
        profile: ProfileEntity,
        kind: String,
        categoryId: String,
        page: Int,
        sort: String = "added",
        search: String = ""
    ): StalkerCachedPage = withContext(Dispatchers.IO) {
        if (profile.type != "stalker") return@withContext StalkerCachedPage(emptyList(), 0, 0, 0)
        val c = stalkerClient(profile)
        if (kind == "movie") {
            val restrictedCats = db.movieDao().categories(profile.id).associate { it.categoryId to it.restricted }
            val resp = c.moviePage(categoryId = categoryId, page = page, sortBy = sort, search = search)
            val movies = resp.items.filter { !it.isSeries }
            val baseNum = db.movieDao().count(profile.id)
            upsertStalkerMovies(profile.id, movies, restrictedCats, baseNum)
            StalkerCachedPage(movies.map { it.streamId }, resp.totalItems, resp.maxPageItems, resp.items.size)
        } else {
            val restrictedCats = db.seriesDao().categories(profile.id).associate { it.categoryId to it.restricted }
            val resp = c.seriesPage(categoryId = categoryId, page = page, sortBy = sort, search = search)
            val baseNum = db.seriesDao().count(profile.id)
            upsertStalkerSeries(profile.id, resp.items, "series", restrictedCats, baseNum)
            StalkerCachedPage(resp.items.map { it.streamId }, resp.totalItems, resp.maxPageItems, resp.items.size)
        }
    }

    /** Fast server-side search for Stalker VOD/Series; caches hits in Room so detail pages work offline. */
    suspend fun searchAndCacheStalker(
        profile: ProfileEntity,
        kind: String,
        query: String
    ): Int = withContext(Dispatchers.IO) {
        if (profile.type != "stalker" || query.isBlank()) return@withContext 0
        val res = fetchAndCacheStalkerPage(profile, kind, "*", page = 1, sort = "added", search = query.trim())
        res.itemIds.size
    }

    private val STALKER_INITIAL_PAGES = 3

    /**
     * Resolves the playable stream URL across all profile types:
     * - `m3u`: stored direct URL
     * - `xtream`: built deterministically (or direct override)
     * - `stalker`: always resolves via `create_link` (tokens/URLs are ephemeral)
     */
    suspend fun resolveStalkerPlayLink(
        profile: ProfileEntity,
        kind: String,
        streamId: String,
        directUrl: String = ""
    ): dev.openstream.tv.data.api.StalkerPlayLink? = withContext(Dispatchers.IO) {
        if (profile.type != "stalker") return@withContext null
        val rawCmd = when (kind) {
            "live" -> db.liveDao().byStreamId(profile.id, streamId)?.url.orEmpty().ifBlank { directUrl }
            "movie" -> db.movieDao().byStreamId(profile.id, streamId)?.url.orEmpty().ifBlank { directUrl }
            else -> db.episodeDao().byEpisodeId(profile.id, streamId)?.url.orEmpty().ifBlank { directUrl }
        }
        if (rawCmd.isBlank()) return@withContext null
        stalkerClient(profile).createPlayLink(kind, rawCmd, streamId)
    }

    suspend fun resolvePlayUrl(
        profile: ProfileEntity,
        kind: String,
        streamId: String,
        directUrl: String = ""
    ): String? = withContext(Dispatchers.IO) {
        when (profile.type) {
            "stalker" -> {
                val rawCmd = when (kind) {
                    "live" -> db.liveDao().byStreamId(profile.id, streamId)?.url.orEmpty().ifBlank { directUrl }
                    "movie" -> db.movieDao().byStreamId(profile.id, streamId)?.url.orEmpty().ifBlank { directUrl }
                    else -> db.episodeDao().byEpisodeId(profile.id, streamId)?.url.orEmpty().ifBlank { directUrl }
                }
                if (rawCmd.isBlank()) return@withContext null
                stalkerClient(profile).createLink(kind, rawCmd, streamId)
            }
            "m3u" -> {
                if (directUrl.isNotBlank()) directUrl
                else when (kind) {
                    "live" -> db.liveDao().byStreamId(profile.id, streamId)?.url
                    "movie" -> db.movieDao().byStreamId(profile.id, streamId)?.url
                    else -> db.episodeDao().byEpisodeId(profile.id, streamId)?.url
                }
            }
            else -> {
                if (directUrl.isNotBlank()) directUrl
                else {
                    val c = client(profile)
                    when (kind) {
                        "live" -> c.liveUrl(streamId)
                        "movie" -> {
                            val movie = db.movieDao().byStreamId(profile.id, streamId)
                            c.movieUrl(streamId, movie?.containerExtension ?: "mp4")
                        }
                        else -> {
                            val ep = db.episodeDao().byEpisodeId(profile.id, streamId)
                            c.seriesUrl(streamId, ep?.containerExtension ?: "mp4")
                        }
                    }
                }
            }
        }
    }

    suspend fun resolveCatchupUrl(
        profile: ProfileEntity,
        channel: LiveStreamEntity,
        startUtcMs: Long,
        durationMin: Int
    ): String? = withContext(Dispatchers.IO) {
        when (profile.type) {
            "m3u" -> null
            "stalker" -> stalkerClient(profile).timeshiftUrl(channel.streamId, startUtcMs, durationMin).takeIf { it.isNotBlank() }
            else -> client(profile).timeshiftUrl(channel.streamId, startUtcMs, durationMin, profile.serverTimezone)
        }
    }

    private suspend fun syncXtream(profile: ProfileEntity, skipAuth: Boolean = false): Triple<Int, Int, Int> {
        val c = client(profile)

        if (!skipAuth) {
            _syncState.value = SyncState.Running("Account")
            try {
                val info = c.login()
                db.profileDao().updateAccount(
                    profile.id, info.status, info.expDate, info.isTrial, info.activeCons,
                    info.maxConnections, info.allowedFormats, info.timezone,
                    profile.username, profile.password,
                    info.serverUrl.ifBlank { profile.serverUrl }
                )
            } catch (e: Exception) {
                // Login failure means expired/blocked/unreachable account: keep cached content and report cleanly.
                if (e is dev.openstream.tv.data.api.XtreamException) {
                    if (e.httpCode == 404) {
                        throw IOException("HTTP 404 (server URL or endpoint not found)")
                    }
                    throw e
                }
                throw IOException(e.message ?: "Auth failed")
            }
        }

        // Download categories and stream JSON payloads concurrently straight to disk, then ingest
        // each payload via a compiled SQLite statement so RAM stays flat even on 300k+ panels.
        _syncState.value = SyncState.Running("Live channels", step = "live")
        val downloaded = coroutineScope {
            val liveCatsDef = async(Dispatchers.IO) { c.liveCategories() }
            val vodCatsDef = async(Dispatchers.IO) { c.vodCategories() }
            val seriesCatsDef = async(Dispatchers.IO) { c.seriesCategories() }
            val liveFileDef = async(Dispatchers.IO) {
                runCatching {
                    c.downloadActionToFile("get_live_streams") { bytes ->
                        _syncState.value = SyncState.Running("Live channels", step = "live", bytesRead = bytes)
                    }
                }
            }
            val vodFileDef = async(Dispatchers.IO) {
                runCatching { c.downloadActionToFile("get_vod_streams") }
            }
            val seriesFileDef = async(Dispatchers.IO) {
                runCatching { c.downloadActionToFile("get_series") }
            }
            Triple(
                liveCatsDef.await() to liveFileDef.await(),
                vodCatsDef.await() to vodFileDef.await(),
                seriesCatsDef.await() to seriesFileDef.await()
            )
        }

        val liveFile = downloaded.first.second.getOrElse {
            downloaded.second.second.getOrNull()?.delete()
            downloaded.third.second.getOrNull()?.delete()
            throw it
        }
        val vodFile = downloaded.second.second.getOrElse {
            liveFile.delete()
            downloaded.third.second.getOrNull()?.delete()
            throw it
        }
        val seriesFile = downloaded.third.second.getOrElse {
            liveFile.delete()
            vodFile.delete()
            throw it
        }

        val liveCount = syncXtreamLive(profile.id, c, downloaded.first.first, liveFile)
        val moviesCount = syncXtreamMovies(profile.id, c, downloaded.second.first, vodFile, liveCount)
        val seriesCount = syncXtreamSeries(profile.id, c, downloaded.third.first, seriesFile, liveCount, moviesCount)

        return Triple(liveCount, moviesCount, seriesCount)
    }

    private suspend fun syncXtreamLive(
        profileId: Long,
        c: XtreamClient,
        cats: List<dev.openstream.tv.data.api.XtCategory>,
        mainFile: File
    ): Int {
        _syncState.value = SyncState.Running("Live channels", step = "live")
        val files = ArrayList<File>()
        try {
            files.add(mainFile)
            val validMain = XtreamClient.isJsonArrayFile(mainFile)
            val mainEmpty = !validMain || (XtreamClient.openJsonArrayReader(mainFile)?.use { !it.hasNext() } ?: true)
            if (mainEmpty && cats.isNotEmpty()) {
                // Some panels only answer when category_id is supplied.
                mainFile.delete()
                files.clear()
                for (cat in cats) {
                    val f = try {
                        c.downloadActionToFile("get_live_streams", mapOf("category_id" to cat.id))
                    } catch (_: Exception) {
                        continue
                    }
                    if (XtreamClient.isJsonArrayFile(f)) files.add(f) else f.delete()
                }
            }
            if (!validMain && files.isEmpty()) return db.liveDao().count(profileId)
            var inserted = 0
            db.withTransaction {
                val prevPrefs = db.liveDao().categories(profileId).associateBy { it.categoryId }
                val catEntities = cats.mapIndexed { i, cat ->
                    val prev = prevPrefs[cat.id]
                    LiveCategoryEntity(
                        profileId = profileId,
                        categoryId = cat.id,
                        name = cat.name,
                        position = prev?.position ?: i,
                        hidden = prev?.hidden ?: false,
                        restricted = isAdultName(cat.name)
                    )
                }
                val sqlDb = db.openHelper.writableDatabase
                val soleProfile = !hasOtherProfileRows(sqlDb, "live_streams", profileId)
                if (soleProfile) {
                    sqlDb.execSQL("DELETE FROM live_streams")
                    sqlDb.execSQL("DROP INDEX IF EXISTS `index_live_streams_profileId_categoryId_streamId`")
                    sqlDb.execSQL("DROP INDEX IF EXISTS `index_live_streams_profileId_name`")
                } else {
                    db.liveDao().clearStreams(profileId)
                }
                db.liveDao().clearCategories(profileId)
                chunked(catEntities, 300) { db.liveDao().insertCategories(it) }
                val stmt = sqlDb.compileStatement(
                    "INSERT INTO live_streams (profileId, streamId, name, icon, epgChannelId, categoryId, num, tvArchive, tvArchiveDuration, added, url, isAdult, position, drmType, drmKey, manifestType, userAgent, referer) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
                )
                val stmtBatch = sqlDb.compileStatement(
                    "INSERT INTO live_streams (profileId, streamId, name, icon, epgChannelId, categoryId, num, tvArchive, tvArchiveDuration, added, url, isAdult, position, drmType, drmKey, manifestType, userAgent, referer) VALUES $LIVE_BATCH_PLACEHOLDERS"
                )
                val liveStreamIds = Array(INSERT_BATCH_SIZE) { "" }
                val liveNames = Array(INSERT_BATCH_SIZE) { "" }
                val liveIcons = Array(INSERT_BATCH_SIZE) { "" }
                val liveEpgIds = Array(INSERT_BATCH_SIZE) { "" }
                val liveCatIds = Array(INSERT_BATCH_SIZE) { "" }
                val liveNums = IntArray(INSERT_BATCH_SIZE)
                val liveArchive = BooleanArray(INSERT_BATCH_SIZE)
                val liveArchiveDur = IntArray(INSERT_BATCH_SIZE)
                val liveAdded = Array(INSERT_BATCH_SIZE) { "" }
                val liveAdult = BooleanArray(INSERT_BATCH_SIZE)
                val livePos = IntArray(INSERT_BATCH_SIZE)
                var batchIdx = 0
                try {
                    for (f in files) {
                        XtreamJsonScanner.scanLiveArray(f) { streamId, name, icon, epgChannelId, categoryId, num, tvArchive, tvArchiveDuration, added, isAdult ->
                            val b = batchIdx * LIVE_COLS
                            stmtBatch.bindLong(b + 1, profileId)
                            stmtBatch.bindString(b + 2, streamId)
                            stmtBatch.bindString(b + 3, name)
                            stmtBatch.bindString(b + 4, icon)
                            stmtBatch.bindString(b + 5, epgChannelId)
                            stmtBatch.bindString(b + 6, categoryId)
                            stmtBatch.bindLong(b + 7, num.toLong())
                            stmtBatch.bindLong(b + 8, if (tvArchive) 1L else 0L)
                            stmtBatch.bindLong(b + 9, tvArchiveDuration.toLong())
                            stmtBatch.bindString(b + 10, added)
                            stmtBatch.bindString(b + 11, "")
                            val adultFlag = isAdult || isAdultName(name)
                            stmtBatch.bindLong(b + 12, if (adultFlag) 1L else 0L)
                            stmtBatch.bindLong(b + 13, inserted.toLong())
                            stmtBatch.bindString(b + 14, "")
                            stmtBatch.bindString(b + 15, "")
                            stmtBatch.bindString(b + 16, "")
                            stmtBatch.bindString(b + 17, "")
                            stmtBatch.bindString(b + 18, "")
                            liveStreamIds[batchIdx] = streamId
                            liveNames[batchIdx] = name
                            liveIcons[batchIdx] = icon
                            liveEpgIds[batchIdx] = epgChannelId
                            liveCatIds[batchIdx] = categoryId
                            liveNums[batchIdx] = num
                            liveArchive[batchIdx] = tvArchive
                            liveArchiveDur[batchIdx] = tvArchiveDuration
                            liveAdded[batchIdx] = added
                            liveAdult[batchIdx] = adultFlag
                            livePos[batchIdx] = inserted
                            batchIdx++
                            inserted++
                            if (batchIdx == INSERT_BATCH_SIZE) {
                                stmtBatch.execute()
                                batchIdx = 0
                            }
                            if ((inserted and 4095) == 0) {
                                _syncState.value = SyncState.Running(
                                    "Live channels",
                                    current = inserted,
                                    step = "live",
                                    liveCount = inserted
                                )
                            }
                        }
                    }
                    for (i in 0 until batchIdx) {
                        stmt.bindLong(1, profileId)
                        stmt.bindString(2, liveStreamIds[i])
                        stmt.bindString(3, liveNames[i])
                        stmt.bindString(4, liveIcons[i])
                        stmt.bindString(5, liveEpgIds[i])
                        stmt.bindString(6, liveCatIds[i])
                        stmt.bindLong(7, liveNums[i].toLong())
                        stmt.bindLong(8, if (liveArchive[i]) 1L else 0L)
                        stmt.bindLong(9, liveArchiveDur[i].toLong())
                        stmt.bindString(10, liveAdded[i])
                        stmt.bindString(11, "")
                        stmt.bindLong(12, if (liveAdult[i]) 1L else 0L)
                        stmt.bindLong(13, livePos[i].toLong())
                        stmt.bindString(14, "")
                        stmt.bindString(15, "")
                        stmt.bindString(16, "")
                        stmt.bindString(17, "")
                        stmt.bindString(18, "")
                        stmt.execute()
                    }
                    if (soleProfile) {
                        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_categoryId_streamId` ON `live_streams` (`profileId`, `categoryId`, `streamId`)")
                        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_name` ON `live_streams` (`profileId`, `name`)")
                    }
                } finally {
                    stmtBatch.close()
                    stmt.close()
                }
            }
            if (cats.isNotEmpty()) {
                prefs.saveCategoryDefaultOrder(profileId, "live", cats.map { it.id }.distinct())
            }
            return inserted
        } finally {
            files.forEach { it.delete() }
        }
    }

    private suspend fun syncXtreamMovies(
        profileId: Long,
        c: XtreamClient,
        cats: List<dev.openstream.tv.data.api.XtCategory>,
        mainFile: File,
        liveCount: Int
    ): Int {
        _syncState.value = SyncState.Running("Movies", step = "movies", liveDone = true, liveCount = liveCount)
        val files = ArrayList<File>()
        try {
            files.add(mainFile)
            val validMain = XtreamClient.isJsonArrayFile(mainFile)
            val mainEmpty = !validMain || (XtreamClient.openJsonArrayReader(mainFile)?.use { !it.hasNext() } ?: true)
            if (mainEmpty && cats.isNotEmpty()) {
                mainFile.delete()
                files.clear()
                for (cat in cats) {
                    val f = try {
                        c.downloadActionToFile("get_vod_streams", mapOf("category_id" to cat.id))
                    } catch (_: Exception) {
                        continue
                    }
                    if (XtreamClient.isJsonArrayFile(f)) files.add(f) else f.delete()
                }
            }
            if (!validMain && files.isEmpty()) return db.movieDao().count(profileId)
            var inserted = 0
            db.withTransaction {
                val prevPrefs = db.movieDao().categories(profileId).associateBy { it.categoryId }
                val catEntities = cats.mapIndexed { i, cat ->
                    val prev = prevPrefs[cat.id]
                    MovieCategoryEntity(
                        profileId = profileId,
                        categoryId = cat.id,
                        name = cat.name,
                        position = prev?.position ?: i,
                        hidden = prev?.hidden ?: false,
                        restricted = isAdultName(cat.name)
                    )
                }
                val sqlDb = db.openHelper.writableDatabase
                val soleProfile = !hasOtherProfileRows(sqlDb, "movie_streams", profileId)
                if (soleProfile) {
                    sqlDb.execSQL("DELETE FROM movie_streams")
                    sqlDb.execSQL("DROP INDEX IF EXISTS `index_movie_streams_profileId_categoryId_streamId`")
                    sqlDb.execSQL("DROP INDEX IF EXISTS `index_movie_streams_profileId_name`")
                } else {
                    db.movieDao().clearStreams(profileId)
                }
                db.movieDao().clearCategories(profileId)
                chunked(catEntities, 300) { db.movieDao().insertCategories(it) }
                val stmt = sqlDb.compileStatement(
                    "INSERT INTO movie_streams (profileId, streamId, name, icon, categoryId, containerExtension, rating, added, tmdbId, num, url, isAdult) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)"
                )
                val stmtBatch = sqlDb.compileStatement(
                    "INSERT INTO movie_streams (profileId, streamId, name, icon, categoryId, containerExtension, rating, added, tmdbId, num, url, isAdult) VALUES $MOVIE_BATCH_PLACEHOLDERS"
                )
                val movieStreamIds = Array(INSERT_BATCH_SIZE) { "" }
                val movieNames = Array(INSERT_BATCH_SIZE) { "" }
                val movieIcons = Array(INSERT_BATCH_SIZE) { "" }
                val movieCatIds = Array(INSERT_BATCH_SIZE) { "" }
                val movieExts = Array(INSERT_BATCH_SIZE) { "" }
                val movieRatings = Array(INSERT_BATCH_SIZE) { "" }
                val movieAdded = Array(INSERT_BATCH_SIZE) { "" }
                val movieTmdb = Array(INSERT_BATCH_SIZE) { "" }
                val movieNums = IntArray(INSERT_BATCH_SIZE)
                val movieAdult = BooleanArray(INSERT_BATCH_SIZE)
                var batchIdx = 0
                try {
                    for (f in files) {
                        XtreamJsonScanner.scanMovieArray(f) { streamId, name, icon, categoryId, ext, rating, added, tmdbId, num, isAdult ->
                            val b = batchIdx * MOVIE_COLS
                            val adultFlag = isAdult || isAdultName(name)
                            stmtBatch.bindLong(b + 1, profileId)
                            stmtBatch.bindString(b + 2, streamId)
                            stmtBatch.bindString(b + 3, name)
                            stmtBatch.bindString(b + 4, icon)
                            stmtBatch.bindString(b + 5, categoryId)
                            stmtBatch.bindString(b + 6, ext)
                            stmtBatch.bindString(b + 7, rating)
                            stmtBatch.bindString(b + 8, added)
                            stmtBatch.bindString(b + 9, tmdbId)
                            stmtBatch.bindLong(b + 10, num.toLong())
                            stmtBatch.bindString(b + 11, "")
                            stmtBatch.bindLong(b + 12, if (adultFlag) 1L else 0L)
                            movieStreamIds[batchIdx] = streamId
                            movieNames[batchIdx] = name
                            movieIcons[batchIdx] = icon
                            movieCatIds[batchIdx] = categoryId
                            movieExts[batchIdx] = ext
                            movieRatings[batchIdx] = rating
                            movieAdded[batchIdx] = added
                            movieTmdb[batchIdx] = tmdbId
                            movieNums[batchIdx] = num
                            movieAdult[batchIdx] = adultFlag
                            batchIdx++
                            inserted++
                            if (batchIdx == INSERT_BATCH_SIZE) {
                                stmtBatch.execute()
                                batchIdx = 0
                            }
                            if ((inserted and 4095) == 0) {
                                _syncState.value = SyncState.Running(
                                    "Movies",
                                    current = inserted,
                                    step = "movies",
                                    liveDone = true,
                                    liveCount = liveCount,
                                    moviesCount = inserted
                                )
                            }
                        }
                    }
                    for (i in 0 until batchIdx) {
                        stmt.bindLong(1, profileId)
                        stmt.bindString(2, movieStreamIds[i])
                        stmt.bindString(3, movieNames[i])
                        stmt.bindString(4, movieIcons[i])
                        stmt.bindString(5, movieCatIds[i])
                        stmt.bindString(6, movieExts[i])
                        stmt.bindString(7, movieRatings[i])
                        stmt.bindString(8, movieAdded[i])
                        stmt.bindString(9, movieTmdb[i])
                        stmt.bindLong(10, movieNums[i].toLong())
                        stmt.bindString(11, "")
                        stmt.bindLong(12, if (movieAdult[i]) 1L else 0L)
                        stmt.execute()
                    }
                    if (soleProfile) {
                        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_categoryId_streamId` ON `movie_streams` (`profileId`, `categoryId`, `streamId`)")
                        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_name` ON `movie_streams` (`profileId`, `name`)")
                    }
                } finally {
                    stmtBatch.close()
                    stmt.close()
                }
            }
            if (cats.isNotEmpty()) {
                prefs.saveCategoryDefaultOrder(profileId, "movie", cats.map { it.id }.distinct())
            }
            return inserted
        } finally {
            files.forEach { it.delete() }
        }
    }

    private suspend fun syncXtreamSeries(
        profileId: Long,
        c: XtreamClient,
        cats: List<dev.openstream.tv.data.api.XtCategory>,
        mainFile: File,
        liveCount: Int,
        moviesCount: Int
    ): Int {
        _syncState.value = SyncState.Running(
            "Series",
            step = "series",
            liveDone = true,
            moviesDone = true,
            liveCount = liveCount,
            moviesCount = moviesCount
        )
        val files = ArrayList<File>()
        try {
            files.add(mainFile)
            val validMain = XtreamClient.isJsonArrayFile(mainFile)
            val mainEmpty = !validMain || (XtreamClient.openJsonArrayReader(mainFile)?.use { !it.hasNext() } ?: true)
            if (mainEmpty && cats.isNotEmpty()) {
                mainFile.delete()
                files.clear()
                for (cat in cats) {
                    val f = try {
                        c.downloadActionToFile("get_series", mapOf("category_id" to cat.id))
                    } catch (_: Exception) {
                        continue
                    }
                    if (XtreamClient.isJsonArrayFile(f)) files.add(f) else f.delete()
                }
            }
            if (!validMain && files.isEmpty()) return db.seriesDao().count(profileId)
            var inserted = 0
            db.withTransaction {
                val prevPrefs = db.seriesDao().categories(profileId).associateBy { it.categoryId }
                val catEntities = cats.mapIndexed { i, cat ->
                    val prev = prevPrefs[cat.id]
                    SeriesCategoryEntity(
                        profileId = profileId,
                        categoryId = cat.id,
                        name = cat.name,
                        position = prev?.position ?: i,
                        hidden = prev?.hidden ?: false,
                        restricted = isAdultName(cat.name)
                    )
                }
                val sqlDb = db.openHelper.writableDatabase
                val soleProfile = !hasOtherProfileRows(sqlDb, "series_streams", profileId)
                if (soleProfile) {
                    sqlDb.execSQL("DELETE FROM series_streams")
                    sqlDb.execSQL("DROP INDEX IF EXISTS `index_series_streams_profileId_categoryId_seriesId`")
                    sqlDb.execSQL("DROP INDEX IF EXISTS `index_series_streams_profileId_name`")
                } else {
                    db.seriesDao().clearStreams(profileId)
                }
                db.seriesDao().clearCategories(profileId)
                chunked(catEntities, 300) { db.seriesDao().insertCategories(it) }
                val stmt = sqlDb.compileStatement(
                    "INSERT INTO series_streams (profileId, seriesId, name, cover, categoryId, plot, `cast`, director, genre, releaseDate, lastModified, rating, backdrop, youtubeTrailer, episodeRunTime, tmdbId, num, url, isAdult) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
                )
                val stmtBatch = sqlDb.compileStatement(
                    "INSERT INTO series_streams (profileId, seriesId, name, cover, categoryId, plot, `cast`, director, genre, releaseDate, lastModified, rating, backdrop, youtubeTrailer, episodeRunTime, tmdbId, num, url, isAdult) VALUES $SERIES_BATCH_PLACEHOLDERS"
                )
                val serIds = Array(INSERT_BATCH_SIZE) { "" }
                val serNames = Array(INSERT_BATCH_SIZE) { "" }
                val serCovers = Array(INSERT_BATCH_SIZE) { "" }
                val serCatIds = Array(INSERT_BATCH_SIZE) { "" }
                val serPlots = Array(INSERT_BATCH_SIZE) { "" }
                val serCasts = Array(INSERT_BATCH_SIZE) { "" }
                val serDirectors = Array(INSERT_BATCH_SIZE) { "" }
                val serGenres = Array(INSERT_BATCH_SIZE) { "" }
                val serReleases = Array(INSERT_BATCH_SIZE) { "" }
                val serLastMod = Array(INSERT_BATCH_SIZE) { "" }
                val serRatings = Array(INSERT_BATCH_SIZE) { "" }
                val serBackdrops = Array(INSERT_BATCH_SIZE) { "" }
                val serTrailers = Array(INSERT_BATCH_SIZE) { "" }
                val serRuntimes = Array(INSERT_BATCH_SIZE) { "" }
                val serTmdb = Array(INSERT_BATCH_SIZE) { "" }
                val serNums = IntArray(INSERT_BATCH_SIZE)
                val serAdult = BooleanArray(INSERT_BATCH_SIZE)
                var batchIdx = 0
                try {
                    for (f in files) {
                        XtreamJsonScanner.scanSeriesArray(f) { seriesId, name, cover, categoryId, plot, cast, director, genre, releaseDate, lastModified, rating, backdrop, youtubeTrailer, episodeRunTime, tmdbId, num, isAdult ->
                            val b = batchIdx * SERIES_COLS
                            val adultFlag = isAdult || isAdultName(name)
                            stmtBatch.bindLong(b + 1, profileId)
                            stmtBatch.bindString(b + 2, seriesId)
                            stmtBatch.bindString(b + 3, name)
                            stmtBatch.bindString(b + 4, cover)
                            stmtBatch.bindString(b + 5, categoryId)
                            stmtBatch.bindString(b + 6, plot)
                            stmtBatch.bindString(b + 7, cast)
                            stmtBatch.bindString(b + 8, director)
                            stmtBatch.bindString(b + 9, genre)
                            stmtBatch.bindString(b + 10, releaseDate)
                            stmtBatch.bindString(b + 11, lastModified)
                            stmtBatch.bindString(b + 12, rating)
                            stmtBatch.bindString(b + 13, backdrop)
                            stmtBatch.bindString(b + 14, youtubeTrailer)
                            stmtBatch.bindString(b + 15, episodeRunTime)
                            stmtBatch.bindString(b + 16, tmdbId)
                            stmtBatch.bindLong(b + 17, num.toLong())
                            stmtBatch.bindString(b + 18, "")
                            stmtBatch.bindLong(b + 19, if (adultFlag) 1L else 0L)
                            serIds[batchIdx] = seriesId
                            serNames[batchIdx] = name
                            serCovers[batchIdx] = cover
                            serCatIds[batchIdx] = categoryId
                            serPlots[batchIdx] = plot
                            serCasts[batchIdx] = cast
                            serDirectors[batchIdx] = director
                            serGenres[batchIdx] = genre
                            serReleases[batchIdx] = releaseDate
                            serLastMod[batchIdx] = lastModified
                            serRatings[batchIdx] = rating
                            serBackdrops[batchIdx] = backdrop
                            serTrailers[batchIdx] = youtubeTrailer
                            serRuntimes[batchIdx] = episodeRunTime
                            serTmdb[batchIdx] = tmdbId
                            serNums[batchIdx] = num
                            serAdult[batchIdx] = adultFlag
                            batchIdx++
                            inserted++
                            if (batchIdx == INSERT_BATCH_SIZE) {
                                stmtBatch.execute()
                                batchIdx = 0
                            }
                            if ((inserted and 4095) == 0) {
                                _syncState.value = SyncState.Running(
                                    "Series",
                                    current = inserted,
                                    step = "series",
                                    liveDone = true,
                                    moviesDone = true,
                                    liveCount = liveCount,
                                    moviesCount = moviesCount,
                                    seriesCount = inserted
                                )
                            }
                        }
                    }
                    for (i in 0 until batchIdx) {
                        stmt.bindLong(1, profileId)
                        stmt.bindString(2, serIds[i])
                        stmt.bindString(3, serNames[i])
                        stmt.bindString(4, serCovers[i])
                        stmt.bindString(5, serCatIds[i])
                        stmt.bindString(6, serPlots[i])
                        stmt.bindString(7, serCasts[i])
                        stmt.bindString(8, serDirectors[i])
                        stmt.bindString(9, serGenres[i])
                        stmt.bindString(10, serReleases[i])
                        stmt.bindString(11, serLastMod[i])
                        stmt.bindString(12, serRatings[i])
                        stmt.bindString(13, serBackdrops[i])
                        stmt.bindString(14, serTrailers[i])
                        stmt.bindString(15, serRuntimes[i])
                        stmt.bindString(16, serTmdb[i])
                        stmt.bindLong(17, serNums[i].toLong())
                        stmt.bindString(18, "")
                        stmt.bindLong(19, if (serAdult[i]) 1L else 0L)
                        stmt.execute()
                    }
                    if (soleProfile) {
                        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_categoryId_seriesId` ON `series_streams` (`profileId`, `categoryId`, `seriesId`)")
                        sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_name` ON `series_streams` (`profileId`, `name`)")
                    }
                } finally {
                    stmtBatch.close()
                    stmt.close()
                }
            }
            if (cats.isNotEmpty()) {
                prefs.saveCategoryDefaultOrder(profileId, "series", cats.map { it.id }.distinct())
            }
            return inserted
        } finally {
            files.forEach { it.delete() }
        }
    }

    private suspend fun syncM3u(profile: ProfileEntity): Triple<Int, Int, Int> {
        _syncState.value = SyncState.Running("Reading playlist")
        val cached = File(m3uDir, "profile_${profile.id}.m3u")
        if (!cached.exists()) {
            val tmp = File(m3uDir, "tmp_sync_${profile.id}_${System.nanoTime()}.m3u")
            try {
                downloadToFile(profile.m3uUrl, tmp)
                if (!tmp.renameTo(cached)) {
                    tmp.copyTo(cached, overwrite = true)
                    tmp.delete()
                }
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }

        val liveGroups = LinkedHashSet<String>()
        val movieGroups = LinkedHashSet<String>()
        val seriesGroups = LinkedHashSet<String>()
        var liveCount = 0
        var movieCount = 0
        var seriesCount = 0

        db.withTransaction {
            val sqlDb = db.openHelper.writableDatabase
            val liveSole = !hasOtherProfileRows(sqlDb, "live_streams", profile.id)
            val movieSole = !hasOtherProfileRows(sqlDb, "movie_streams", profile.id)
            val seriesSole = !hasOtherProfileRows(sqlDb, "series_streams", profile.id)

            if (liveSole) {
                sqlDb.execSQL("DELETE FROM live_streams")
                sqlDb.execSQL("DROP INDEX IF EXISTS `index_live_streams_profileId_categoryId_streamId`")
                sqlDb.execSQL("DROP INDEX IF EXISTS `index_live_streams_profileId_name`")
            } else {
                db.liveDao().clearStreams(profile.id)
            }
            if (movieSole) {
                sqlDb.execSQL("DELETE FROM movie_streams")
                sqlDb.execSQL("DROP INDEX IF EXISTS `index_movie_streams_profileId_categoryId_streamId`")
                sqlDb.execSQL("DROP INDEX IF EXISTS `index_movie_streams_profileId_name`")
            } else {
                db.movieDao().clearStreams(profile.id)
            }
            if (seriesSole) {
                sqlDb.execSQL("DELETE FROM series_streams")
                sqlDb.execSQL("DROP INDEX IF EXISTS `index_series_streams_profileId_categoryId_seriesId`")
                sqlDb.execSQL("DROP INDEX IF EXISTS `index_series_streams_profileId_name`")
            } else {
                db.seriesDao().clearStreams(profile.id)
            }
            db.liveDao().clearCategories(profile.id)
            db.movieDao().clearCategories(profile.id)
            db.seriesDao().clearCategories(profile.id)
            db.episodeDao().clearAll(profile.id)

            val liveStmt = sqlDb.compileStatement(
                "INSERT INTO live_streams (profileId, streamId, name, icon, epgChannelId, categoryId, num, tvArchive, tvArchiveDuration, added, url, isAdult, position, drmType, drmKey, manifestType, userAgent, referer) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
            )
            val liveBatch = sqlDb.compileStatement(
                "INSERT INTO live_streams (profileId, streamId, name, icon, epgChannelId, categoryId, num, tvArchive, tvArchiveDuration, added, url, isAdult, position, drmType, drmKey, manifestType, userAgent, referer) VALUES $LIVE_BATCH_PLACEHOLDERS"
            )
            val movieStmt = sqlDb.compileStatement(
                "INSERT INTO movie_streams (profileId, streamId, name, icon, categoryId, containerExtension, rating, added, tmdbId, num, url, isAdult) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)"
            )
            val movieBatch = sqlDb.compileStatement(
                "INSERT INTO movie_streams (profileId, streamId, name, icon, categoryId, containerExtension, rating, added, tmdbId, num, url, isAdult) VALUES $MOVIE_BATCH_PLACEHOLDERS"
            )
            val seriesStmt = sqlDb.compileStatement(
                "INSERT INTO series_streams (profileId, seriesId, name, cover, categoryId, plot, `cast`, director, genre, releaseDate, lastModified, rating, backdrop, youtubeTrailer, episodeRunTime, tmdbId, num, url, isAdult) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
            )
            val seriesBatch = sqlDb.compileStatement(
                "INSERT INTO series_streams (profileId, seriesId, name, cover, categoryId, plot, `cast`, director, genre, releaseDate, lastModified, rating, backdrop, youtubeTrailer, episodeRunTime, tmdbId, num, url, isAdult) VALUES $SERIES_BATCH_PLACEHOLDERS"
            )
            val epStmt = sqlDb.compileStatement(
                "INSERT INTO episodes (profileId, seriesId, season, episode, episodeId, title, containerExtension, durationSecs, plot, icon, rating, url) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)"
            )

            // Fixed 50-slot ring buffers for tail flushing (matches syncXtream memory profile).
            val liveTailIds = Array(INSERT_BATCH_SIZE) { "" }
            val liveTailNames = Array(INSERT_BATCH_SIZE) { "" }
            val liveTailIcons = Array(INSERT_BATCH_SIZE) { "" }
            val liveTailEpg = Array(INSERT_BATCH_SIZE) { "" }
            val liveTailCats = Array(INSERT_BATCH_SIZE) { "" }
            val liveTailUrls = Array(INSERT_BATCH_SIZE) { "" }
            val liveTailAdult = BooleanArray(INSERT_BATCH_SIZE)
            val liveTailPos = IntArray(INSERT_BATCH_SIZE)
            val liveTailDrmType = Array(INSERT_BATCH_SIZE) { "" }
            val liveTailDrmKey = Array(INSERT_BATCH_SIZE) { "" }
            val liveTailManifest = Array(INSERT_BATCH_SIZE) { "" }
            val liveTailUa = Array(INSERT_BATCH_SIZE) { "" }
            val liveTailRef = Array(INSERT_BATCH_SIZE) { "" }

            val movTailIds = Array(INSERT_BATCH_SIZE) { "" }
            val movTailNames = Array(INSERT_BATCH_SIZE) { "" }
            val movTailIcons = Array(INSERT_BATCH_SIZE) { "" }
            val movTailCats = Array(INSERT_BATCH_SIZE) { "" }
            val movTailExts = Array(INSERT_BATCH_SIZE) { "" }
            val movTailUrls = Array(INSERT_BATCH_SIZE) { "" }
            val movTailAdult = BooleanArray(INSERT_BATCH_SIZE)
            val movTailNum = IntArray(INSERT_BATCH_SIZE)

            val serTailIds = Array(INSERT_BATCH_SIZE) { "" }
            val serTailNames = Array(INSERT_BATCH_SIZE) { "" }
            val serTailCovers = Array(INSERT_BATCH_SIZE) { "" }
            val serTailCats = Array(INSERT_BATCH_SIZE) { "" }
            val serTailUrls = Array(INSERT_BATCH_SIZE) { "" }
            val serTailAdult = BooleanArray(INSERT_BATCH_SIZE)
            val serTailNum = IntArray(INSERT_BATCH_SIZE)

            val seenLiveIds = HashSet<String>()
            val seenSeriesIds = HashSet<String>()
            var liveIdx = 0
            var movIdx = 0
            var serIdx = 0

            try {
                cached.inputStream().use { input ->
                    M3uParser.parseStream(input) { e ->
                        when (e.kind) {
                            "live" -> {
                                liveGroups.add(e.group)
                                val baseId = "m3u:${e.url.hashCode()}"
                                val uniqueId = if (seenLiveIds.add(baseId)) baseId else "${baseId}_$liveCount"
                                val catId = "m3u:${e.group}"
                                val adult = isAdultName(e.name) || isAdultName(e.group)
                                val b = liveIdx * LIVE_COLS
                                liveBatch.bindLong(b + 1, profile.id)
                                liveBatch.bindString(b + 2, uniqueId)
                                liveBatch.bindString(b + 3, e.name)
                                liveBatch.bindString(b + 4, e.logo)
                                liveBatch.bindString(b + 5, e.tvgId)
                                liveBatch.bindString(b + 6, catId)
                                liveBatch.bindLong(b + 7, (liveCount + 1).toLong())
                                liveBatch.bindLong(b + 8, 0L)
                                liveBatch.bindLong(b + 9, 0L)
                                liveBatch.bindString(b + 10, "")
                                liveBatch.bindString(b + 11, e.url)
                                liveBatch.bindLong(b + 12, if (adult) 1L else 0L)
                                liveBatch.bindLong(b + 13, liveCount.toLong())
                                liveBatch.bindString(b + 14, e.drmType)
                                liveBatch.bindString(b + 15, e.drmKey)
                                liveBatch.bindString(b + 16, e.manifestType)
                                liveBatch.bindString(b + 17, e.userAgent)
                                liveBatch.bindString(b + 18, e.referer)
                                liveTailIds[liveIdx] = uniqueId
                                liveTailNames[liveIdx] = e.name
                                liveTailIcons[liveIdx] = e.logo
                                liveTailEpg[liveIdx] = e.tvgId
                                liveTailCats[liveIdx] = catId
                                liveTailUrls[liveIdx] = e.url
                                liveTailAdult[liveIdx] = adult
                                liveTailPos[liveIdx] = liveCount
                                liveTailDrmType[liveIdx] = e.drmType
                                liveTailDrmKey[liveIdx] = e.drmKey
                                liveTailManifest[liveIdx] = e.manifestType
                                liveTailUa[liveIdx] = e.userAgent
                                liveTailRef[liveIdx] = e.referer
                                liveIdx++
                                liveCount++
                                if (liveIdx == INSERT_BATCH_SIZE) {
                                    liveBatch.execute()
                                    liveIdx = 0
                                }
                                if ((liveCount and 4095) == 0) {
                                    _syncState.value = SyncState.Running(
                                        "Live channels",
                                        current = liveCount,
                                        step = "live",
                                        liveCount = liveCount,
                                        moviesCount = movieCount,
                                        seriesCount = seriesCount
                                    )
                                }
                            }
                            "movie" -> {
                                movieGroups.add(e.group)
                                val streamId = "m3u:${e.url.hashCode()}"
                                val catId = "m3u:${e.group}"
                                val ext = e.containerExtension.ifBlank { "mp4" }
                                val adult = isAdultName(e.name) || isAdultName(e.group)
                                val b = movIdx * MOVIE_COLS
                                movieBatch.bindLong(b + 1, profile.id)
                                movieBatch.bindString(b + 2, streamId)
                                movieBatch.bindString(b + 3, e.name)
                                movieBatch.bindString(b + 4, e.logo)
                                movieBatch.bindString(b + 5, catId)
                                movieBatch.bindString(b + 6, ext)
                                movieBatch.bindString(b + 7, "")
                                movieBatch.bindString(b + 8, "")
                                movieBatch.bindString(b + 9, "")
                                movieBatch.bindLong(b + 10, movieCount.toLong())
                                movieBatch.bindString(b + 11, e.url)
                                movieBatch.bindLong(b + 12, if (adult) 1L else 0L)
                                movTailIds[movIdx] = streamId
                                movTailNames[movIdx] = e.name
                                movTailIcons[movIdx] = e.logo
                                movTailCats[movIdx] = catId
                                movTailExts[movIdx] = ext
                                movTailUrls[movIdx] = e.url
                                movTailAdult[movIdx] = adult
                                movTailNum[movIdx] = movieCount
                                movIdx++
                                movieCount++
                                if (movIdx == INSERT_BATCH_SIZE) {
                                    movieBatch.execute()
                                    movIdx = 0
                                }
                            }
                            "series" -> {
                                val parsedEp = M3uParser.parseSeriesEpisode(e.name)
                                val seriesName = parsedEp?.first ?: e.name
                                val seriesId = "m3u:${seriesName.hashCode()}"
                                if (seenSeriesIds.add(seriesId)) {
                                    seriesGroups.add(seriesName)
                                    val catId = "m3u:${e.group}"
                                    val adult = isAdultName(seriesName)
                                    val b = serIdx * SERIES_COLS
                                    seriesBatch.bindLong(b + 1, profile.id)
                                    seriesBatch.bindString(b + 2, seriesId)
                                    seriesBatch.bindString(b + 3, seriesName)
                                    seriesBatch.bindString(b + 4, e.logo)
                                    seriesBatch.bindString(b + 5, catId)
                                    seriesBatch.bindString(b + 6, "")
                                    seriesBatch.bindString(b + 7, "")
                                    seriesBatch.bindString(b + 8, "")
                                    seriesBatch.bindString(b + 9, "")
                                    seriesBatch.bindString(b + 10, "")
                                    seriesBatch.bindString(b + 11, "")
                                    seriesBatch.bindString(b + 12, "")
                                    seriesBatch.bindString(b + 13, "")
                                    seriesBatch.bindString(b + 14, "")
                                    seriesBatch.bindString(b + 15, "")
                                    seriesBatch.bindString(b + 16, "")
                                    seriesBatch.bindLong(b + 17, seriesCount.toLong())
                                    seriesBatch.bindString(b + 18, e.url)
                                    seriesBatch.bindLong(b + 19, if (adult) 1L else 0L)
                                    serTailIds[serIdx] = seriesId
                                    serTailNames[serIdx] = seriesName
                                    serTailCovers[serIdx] = e.logo
                                    serTailCats[serIdx] = catId
                                    serTailUrls[serIdx] = e.url
                                    serTailAdult[serIdx] = adult
                                    serTailNum[serIdx] = seriesCount
                                    serIdx++
                                    seriesCount++
                                    if (serIdx == INSERT_BATCH_SIZE) {
                                        seriesBatch.execute()
                                        serIdx = 0
                                    }
                                }
                                epStmt.bindLong(1, profile.id)
                                epStmt.bindString(2, seriesId)
                                epStmt.bindLong(3, (parsedEp?.second ?: 1).toLong())
                                epStmt.bindLong(4, (parsedEp?.third ?: 0).toLong())
                                epStmt.bindString(5, e.url.hashCode().toString())
                                epStmt.bindString(6, e.name)
                                epStmt.bindString(7, e.containerExtension.ifBlank { "mp4" })
                                epStmt.bindLong(8, 0L)
                                epStmt.bindString(9, "")
                                epStmt.bindString(10, "")
                                epStmt.bindString(11, "")
                                epStmt.bindString(12, e.url)
                                epStmt.execute()
                            }
                        }
                    }
                }
                for (i in 0 until liveIdx) {
                    liveStmt.bindLong(1, profile.id)
                    liveStmt.bindString(2, liveTailIds[i])
                    liveStmt.bindString(3, liveTailNames[i])
                    liveStmt.bindString(4, liveTailIcons[i])
                    liveStmt.bindString(5, liveTailEpg[i])
                    liveStmt.bindString(6, liveTailCats[i])
                    liveStmt.bindLong(7, (liveTailPos[i] + 1).toLong())
                    liveStmt.bindLong(8, 0L)
                    liveStmt.bindLong(9, 0L)
                    liveStmt.bindString(10, "")
                    liveStmt.bindString(11, liveTailUrls[i])
                    liveStmt.bindLong(12, if (liveTailAdult[i]) 1L else 0L)
                    liveStmt.bindLong(13, liveTailPos[i].toLong())
                    liveStmt.bindString(14, liveTailDrmType[i])
                    liveStmt.bindString(15, liveTailDrmKey[i])
                    liveStmt.bindString(16, liveTailManifest[i])
                    liveStmt.bindString(17, liveTailUa[i])
                    liveStmt.bindString(18, liveTailRef[i])
                    liveStmt.execute()
                }
                for (i in 0 until movIdx) {
                    movieStmt.bindLong(1, profile.id)
                    movieStmt.bindString(2, movTailIds[i])
                    movieStmt.bindString(3, movTailNames[i])
                    movieStmt.bindString(4, movTailIcons[i])
                    movieStmt.bindString(5, movTailCats[i])
                    movieStmt.bindString(6, movTailExts[i])
                    movieStmt.bindString(7, "")
                    movieStmt.bindString(8, "")
                    movieStmt.bindString(9, "")
                    movieStmt.bindLong(10, movTailNum[i].toLong())
                    movieStmt.bindString(11, movTailUrls[i])
                    movieStmt.bindLong(12, if (movTailAdult[i]) 1L else 0L)
                    movieStmt.execute()
                }
                for (i in 0 until serIdx) {
                    seriesStmt.bindLong(1, profile.id)
                    seriesStmt.bindString(2, serTailIds[i])
                    seriesStmt.bindString(3, serTailNames[i])
                    seriesStmt.bindString(4, serTailCovers[i])
                    seriesStmt.bindString(5, serTailCats[i])
                    seriesStmt.bindString(6, "")
                    seriesStmt.bindString(7, "")
                    seriesStmt.bindString(8, "")
                    seriesStmt.bindString(9, "")
                    seriesStmt.bindString(10, "")
                    seriesStmt.bindString(11, "")
                    seriesStmt.bindString(12, "")
                    seriesStmt.bindString(13, "")
                    seriesStmt.bindString(14, "")
                    seriesStmt.bindString(15, "")
                    seriesStmt.bindString(16, "")
                    seriesStmt.bindLong(17, serTailNum[i].toLong())
                    seriesStmt.bindString(18, serTailUrls[i])
                    seriesStmt.bindLong(19, if (serTailAdult[i]) 1L else 0L)
                    seriesStmt.execute()
                }
                if (liveSole) {
                    sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_categoryId_streamId` ON `live_streams` (`profileId`, `categoryId`, `streamId`)")
                    sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_name` ON `live_streams` (`profileId`, `name`)")
                }
                if (movieSole) {
                    sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_categoryId_streamId` ON `movie_streams` (`profileId`, `categoryId`, `streamId`)")
                    sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_name` ON `movie_streams` (`profileId`, `name`)")
                }
                if (seriesSole) {
                    sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_categoryId_seriesId` ON `series_streams` (`profileId`, `categoryId`, `seriesId`)")
                    sqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_name` ON `series_streams` (`profileId`, `name`)")
                }
            } finally {
                liveBatch.close()
                liveStmt.close()
                movieBatch.close()
                movieStmt.close()
                seriesBatch.close()
                seriesStmt.close()
                epStmt.close()
            }

            if (liveGroups.isNotEmpty()) {
                val liveCats = liveGroups.mapIndexed { i, g ->
                    LiveCategoryEntity(profileId = profile.id, categoryId = "m3u:$g", name = g, position = i, restricted = isAdultName(g))
                }
                chunked(liveCats, 300) { db.liveDao().insertCategories(it) }
                prefs.saveCategoryDefaultOrder(profile.id, "live", liveCats.map { it.categoryId })
            }
            if (movieGroups.isNotEmpty()) {
                val movieCats = movieGroups.mapIndexed { i, g ->
                    MovieCategoryEntity(profileId = profile.id, categoryId = "m3u:$g", name = g, position = i, restricted = isAdultName(g))
                }
                chunked(movieCats, 300) { db.movieDao().insertCategories(it) }
                prefs.saveCategoryDefaultOrder(profile.id, "movie", movieCats.map { it.categoryId })
            }
            if (seriesGroups.isNotEmpty()) {
                val seriesCats = seriesGroups.mapIndexed { i, g ->
                    SeriesCategoryEntity(profileId = profile.id, categoryId = "m3u:$g", name = g.ifBlank { "Series" }, position = i, restricted = isAdultName(g))
                }
                chunked(seriesCats, 300) { db.seriesDao().insertCategories(it) }
                prefs.saveCategoryDefaultOrder(profile.id, "series", seriesCats.map { it.categoryId })
            }
        }

        return Triple(liveCount, movieCount, seriesCount)
    }

    // -----------------------------------------------------------------------
    // EPG
    // -----------------------------------------------------------------------

    suspend fun syncEpg(
        profile: ProfileEntity,
        liveCount: Int = 0,
        moviesCount: Int = 0,
        seriesCount: Int = 0
    ): Int = withContext(Dispatchers.IO) {
        val channels = db.liveDao().epgChannelIds(profile.id).toSet()
        if (channels.isEmpty()) return@withContext 0

        val now = System.currentTimeMillis()
        val from = now - prefs.epgDaysPast * DAY
        val to = now + prefs.epgDaysFuture * DAY

        val url = when {
            prefs.epgUrlOverride.isNotBlank() -> prefs.epgUrlOverride
            profile.epgUrl.isNotBlank() -> profile.epgUrl
            profile.type == "xtream" -> client(profile).epgXmlUrl()
            profile.type == "stalker" -> ""
            else -> return@withContext 0
        }

        _syncState.value = SyncState.Running(
            "EPG",
            step = "epg",
            liveDone = liveCount > 0,
            moviesDone = moviesCount > 0,
            seriesDone = seriesCount > 0,
            liveCount = liveCount,
            moviesCount = moviesCount,
            seriesCount = seriesCount
        )

        if (profile.type == "stalker" && url.isEmpty()) {
            var cleared = false
            var inserted = 0
            var batch = ArrayList<dev.openstream.tv.data.db.EpgEntity>(2000)
            val periodHours = (prefs.epgDaysFuture.coerceAtLeast(1) * 24).coerceAtMost(72)
            try {
                stalkerClient(profile).streamEpgInfo(
                    periodHours = periodHours,
                    allowedChannels = channels,
                    fromUtc = from,
                    toUtc = to
                ) { p ->
                    if (!cleared) {
                        kotlinx.coroutines.runBlocking { db.epgDao().clear(profile.id) }
                        cleared = true
                    }
                    batch.add(
                        dev.openstream.tv.data.db.EpgEntity(
                            profileId = profile.id,
                            channelId = p.channelId,
                            title = p.title,
                            desc = p.desc,
                            startUtc = p.startUtc,
                            endUtc = p.endUtc
                        )
                    )
                    if (batch.size >= 2000) {
                        val copy = batch
                        batch = ArrayList(2000)
                        saveEpgBatch(copy)
                        inserted += copy.size
                    }
                }
            } catch (e: Exception) {
                if (inserted == 0 && batch.isEmpty()) throw e
            }
            if (batch.isNotEmpty()) {
                saveEpgBatch(batch)
                inserted += batch.size
            }
            if (inserted > 0) prefs.lastEpgSyncAt = System.currentTimeMillis()
            return@withContext inserted
        }

        db.epgDao().clear(profile.id)

        var inserted = 0
        var batch = ArrayList<dev.openstream.tv.data.db.EpgEntity>(2000)
        try {
            openStream(url).use { input ->
                XmltvParser.parse(input, channels, from, to) { p ->
                    batch.add(
                        dev.openstream.tv.data.db.EpgEntity(
                            profileId = profile.id,
                            channelId = p.channelId,
                            title = p.title,
                            desc = p.desc,
                            startUtc = p.startUtc,
                            endUtc = p.endUtc
                        )
                    )
                    if (batch.size >= 2000) {
                        val copy = batch
                        batch = ArrayList(2000)
                        // batched insert happens below on this blocking thread pool
                        saveEpgBatch(copy)
                        inserted += copy.size
                    }
                }
            }
        } catch (e: Exception) {
            if (inserted == 0) throw e
        }
        if (batch.isNotEmpty()) {
            saveEpgBatch(batch)
            inserted += batch.size
        }
        prefs.lastEpgSyncAt = System.currentTimeMillis()
        inserted
    }

    private fun saveEpgBatch(batch: List<dev.openstream.tv.data.db.EpgEntity>) {
        // Called from an IO context; runBlocking is acceptable here since the whole sync is
        // executed on Dispatchers.IO.
        kotlinx.coroutines.runBlocking { db.epgDao().insertAll(batch) }
    }

    private fun openStream(url: String): InputStream {
        val customUa = prefs.userAgent.trim()
        val uas = if (customUa.isNotBlank()) listOf(customUa)
            else (listOf(XtreamClient.DEFAULT_USER_AGENT) + XtreamClient.FALLBACK_USER_AGENTS).distinct()
        var lastError: IOException? = null
        for (ua in uas) {
            val req = Request.Builder().url(url)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .build()
            val resp = http.newCall(req).execute()
            if (!resp.isSuccessful) {
                val code = resp.code
                resp.close()
                lastError = IOException("HTTP $code")
                if (code == 403 || code == 404 || code == 406) continue
                throw lastError
            }
            val body = resp.body ?: run {
                resp.close()
                throw IOException("empty body")
            }
            val raw = BufferedInputStream(body.byteStream())
            raw.mark(4)
            val b1 = raw.read()
            val b2 = raw.read()
            raw.reset()
            return if (b1 == 0x1f && b2 == 0x8b) GZIPInputStream(raw) else raw
        }
        throw lastError ?: IOException("HTTP error")
    }

    private fun downloadToFile(url: String, dest: File) {
        openStream(url).use { input ->
            dest.outputStream().buffered(64 * 1024).use { out ->
                input.copyTo(out, bufferSize = 64 * 1024)
            }
        }
    }

    // -----------------------------------------------------------------------
    // Downloads used by other components
    // -----------------------------------------------------------------------

    suspend fun downloadSeriesInfo(profile: ProfileEntity, series: SeriesStreamEntity): List<EpisodeEntity> =
        withContext(Dispatchers.IO) {
            if (profile.type == "m3u") return@withContext db.episodeDao().list(profile.id, series.seriesId)
            if (profile.type == "stalker") {
                val eps = stalkerClient(profile).seriesEpisodes(series.seriesId, series.url)
                val list = eps.map {
                    EpisodeEntity(
                        profileId = profile.id,
                        seriesId = series.seriesId,
                        season = it.season,
                        episode = it.episode,
                        episodeId = it.episodeId,
                        title = it.title.ifBlank { "Episode ${it.episode}" },
                        containerExtension = it.containerExtension,
                        durationSecs = it.durationSecs,
                        plot = it.plot,
                        icon = it.icon,
                        rating = it.rating,
                        url = it.cmd
                    )
                }
                db.episodeDao().clear(profile.id, series.seriesId)
                chunked(list, 300) { db.episodeDao().insertAll(it) }
                return@withContext list
            }
            val info = client(profile).seriesInfo(series.seriesId)
            val list = info.episodes.map {
                EpisodeEntity(
                    profileId = profile.id,
                    seriesId = series.seriesId,
                    season = it.season,
                    episode = it.episode,
                    episodeId = it.episodeId,
                    title = it.title.ifBlank { "Episode ${it.episode}" },
                    containerExtension = it.containerExtension,
                    durationSecs = it.durationSecs,
                    plot = it.plot,
                    icon = it.icon,
                    rating = it.rating
                )
            }
            db.episodeDao().clear(profile.id, series.seriesId)
            chunked(list, 300) { db.episodeDao().insertAll(it) }
            list
        }

    suspend fun downloadVodInfo(profile: ProfileEntity, streamId: String) =
        withContext(Dispatchers.IO) {
            when (profile.type) {
                "m3u" -> null
                "stalker" -> stalkerClient(profile).vodInfo(streamId)
                else -> client(profile).vodInfo(streamId)
            }
        }

    suspend fun shortEpg(profile: ProfileEntity, streamId: String): List<dev.openstream.tv.data.api.XtProgram> =
        withContext(Dispatchers.IO) {
            when (profile.type) {
                "m3u" -> emptyList()
                "stalker" -> stalkerClient(profile).shortEpg(streamId)
                else -> client(profile).shortEpg(streamId)
            }
        }

    suspend fun catchupPrograms(profile: ProfileEntity, streamId: String): List<dev.openstream.tv.data.api.XtProgram> =
        withContext(Dispatchers.IO) {
            when (profile.type) {
                "m3u" -> emptyList()
                "stalker" -> stalkerClient(profile).shortEpg(streamId, limit = 24)
                else -> client(profile).simpleDataTable(streamId)
            }
        }

    companion object {
        const val DAY = 24 * 60 * 60 * 1000L

        // 50 * 19 = 950 bind parameters, staying under SQLite's legacy 999 variable limit (API 21-29).
        private const val INSERT_BATCH_SIZE = 50
        private const val LIVE_COLS = 18
        private const val MOVIE_COLS = 12
        private const val SERIES_COLS = 19

        private fun placeholders(cols: Int): String {
            val row = "(" + (1..cols).joinToString(",") { "?" } + ")"
            return (1..INSERT_BATCH_SIZE).joinToString(",") { row }
        }

        private val LIVE_BATCH_PLACEHOLDERS = placeholders(LIVE_COLS)
        private val MOVIE_BATCH_PLACEHOLDERS = placeholders(MOVIE_COLS)
        private val SERIES_BATCH_PLACEHOLDERS = placeholders(SERIES_COLS)

        private fun hasOtherProfileRows(
            sqlDb: androidx.sqlite.db.SupportSQLiteDatabase,
            table: String,
            profileId: Long
        ): Boolean {
            val hasOtherProfile = sqlDb.query("SELECT 1 FROM `profiles` WHERE id != ? LIMIT 1", arrayOf(profileId)).use {
                it.moveToFirst()
            }
            if (!hasOtherProfile) return false
            return sqlDb.query("SELECT 1 FROM `$table` WHERE profileId != ? LIMIT 1", arrayOf(profileId)).use {
                it.moveToFirst()
            }
        }

        private val ADULT_KEYWORDS = arrayOf("adult", "xxx", "18+", "porn", "erotic", "for adults", "+18", "x-rated", "sexy")

        fun isAdultName(name: String): Boolean {
            for (kw in ADULT_KEYWORDS) {
                if (name.indexOf(kw, ignoreCase = true) >= 0) return true
            }
            return false
        }

        suspend fun <T> chunked(items: List<T>, size: Int, block: suspend (List<T>) -> Unit) {
            var i = 0
            while (i < items.size) {
                val end = minOf(i + size, items.size)
                block(items.subList(i, end))
                i = end
            }
        }
    }
}
