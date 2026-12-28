package dev.openstream.tv.data.repo

import android.content.Context
import androidx.room.withTransaction
import dev.openstream.tv.data.api.AccountInfo
import dev.openstream.tv.data.api.M3uParser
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
import dev.openstream.tv.data.prefs.AppPrefs
import kotlinx.coroutines.Dispatchers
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

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val m3uDir: File
        get() = File(context.filesDir, "playlists").apply { mkdirs() }

    // -----------------------------------------------------------------------
    // Profile helpers
    // -----------------------------------------------------------------------

    fun client(profile: ProfileEntity): XtreamClient =
        XtreamClient(
            profile.serverUrl,
            profile.username,
            profile.password,
            uaFor(profile),
            cacheDir = File(context.cacheDir, "xtream_sync")
        ).withAllowedFormats(profile.allowedFormats)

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
        if (activeProfileId.value == profileId) {
            val next = db.profileDao().all().firstOrNull()
            setActiveProfile(next?.id ?: 0L)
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

    suspend fun importM3uText(
        name: String,
        content: String,
        sourceLabel: String,
        epgUrl: String = ""
    ): Result<ProfileEntity> = withContext(Dispatchers.IO) {
        try {
            val parsed = M3uParser.parse(content)
            if (parsed.entries.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("empty_playlist"))
            }
            val profileId = db.profileDao().insert(
                ProfileEntity(
                    name = name.ifBlank { "M3U playlist" },
                    type = "m3u",
                    m3uUrl = sourceLabel,
                    epgUrl = epgUrl.ifBlank { parsed.epgUrl },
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
        try {
            val text = downloadText(url)
            importM3uText(name.ifBlank { hostOf(url) }, text, url, epgUrl)
        } catch (e: Exception) {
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
            val result = if (profile.type == "xtream") syncXtream(profile, skipAuth) else syncM3u(profile)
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

        // ---- Live ----
        _syncState.value = SyncState.Running("Live categories", step = "live")
        val liveCats = c.liveCategories()
        val liveCount = syncXtreamLive(profile.id, c, liveCats)

        // ---- Movies ----
        _syncState.value = SyncState.Running(
            "Movie categories",
            step = "movies",
            liveDone = true,
            liveCount = liveCount
        )
        val movieCats = c.vodCategories()
        val moviesCount = syncXtreamMovies(profile.id, c, movieCats, liveCount)

        // ---- Series ----
        _syncState.value = SyncState.Running(
            "Series categories",
            step = "series",
            liveDone = true,
            moviesDone = true,
            liveCount = liveCount,
            moviesCount = moviesCount
        )
        val seriesCats = c.seriesCategories()
        val seriesCount = syncXtreamSeries(profile.id, c, seriesCats, liveCount, moviesCount)

        return Triple(liveCount, moviesCount, seriesCount)
    }

    private suspend fun syncXtreamLive(
        profileId: Long,
        c: XtreamClient,
        cats: List<dev.openstream.tv.data.api.XtCategory>
    ): Int {
        _syncState.value = SyncState.Running("Live channels", step = "live")
        val files = ArrayList<File>()
        try {
            val mainFile = c.downloadActionToFile("get_live_streams") { bytes ->
                _syncState.value = SyncState.Running("Live channels", step = "live", bytesRead = bytes)
            }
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
                db.liveDao().clearStreams(profileId)
                db.liveDao().clearCategories(profileId)
                chunked(catEntities, 300) { db.liveDao().insertCategories(it) }
                for (f in files) {
                    val reader = XtreamClient.openJsonArrayReader(f) ?: continue
                    reader.use { r ->
                        while (true) {
                            val batch = XtreamClient.readLiveBatch(r, XtreamClient.STREAM_BATCH_SIZE)
                            if (batch.isEmpty()) break
                            val basePos = inserted
                            val entities = batch.mapIndexed { i, s ->
                                LiveStreamEntity(
                                    profileId = profileId,
                                    streamId = s.streamId,
                                    name = s.name,
                                    icon = s.icon,
                                    epgChannelId = s.epgChannelId,
                                    categoryId = s.categoryId,
                                    num = s.num,
                                    tvArchive = s.tvArchive,
                                    tvArchiveDuration = s.tvArchiveDuration,
                                    added = s.added,
                                    isAdult = s.isAdult || isAdultName(s.name),
                                    position = basePos + i
                                )
                            }
                            db.liveDao().insertStreams(entities)
                            inserted += entities.size
                            if (inserted % 2000 < XtreamClient.STREAM_BATCH_SIZE) {
                                _syncState.value = SyncState.Running(
                                    "Live channels",
                                    current = inserted,
                                    step = "live",
                                    liveCount = inserted
                                )
                            }
                        }
                    }
                }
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
        liveCount: Int
    ): Int {
        _syncState.value = SyncState.Running("Movies", step = "movies", liveDone = true, liveCount = liveCount)
        val files = ArrayList<File>()
        try {
            val mainFile = c.downloadActionToFile("get_vod_streams") { bytes ->
                _syncState.value = SyncState.Running(
                    "Movies",
                    step = "movies",
                    liveDone = true,
                    liveCount = liveCount,
                    bytesRead = bytes
                )
            }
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
                db.movieDao().clearStreams(profileId)
                db.movieDao().clearCategories(profileId)
                chunked(catEntities, 300) { db.movieDao().insertCategories(it) }
                for (f in files) {
                    val reader = XtreamClient.openJsonArrayReader(f) ?: continue
                    reader.use { r ->
                        while (true) {
                            val batch = XtreamClient.readMovieBatch(r, XtreamClient.STREAM_BATCH_SIZE)
                            if (batch.isEmpty()) break
                            val entities = batch.map { s ->
                                MovieStreamEntity(
                                    profileId = profileId,
                                    streamId = s.streamId,
                                    name = s.name,
                                    icon = s.icon,
                                    categoryId = s.categoryId,
                                    containerExtension = s.containerExtension,
                                    rating = s.rating,
                                    added = s.added,
                                    tmdbId = s.tmdbId,
                                    num = s.num,
                                    isAdult = s.isAdult || isAdultName(s.name)
                                )
                            }
                            db.movieDao().insertStreams(entities)
                            inserted += entities.size
                            if (inserted % 2000 < XtreamClient.STREAM_BATCH_SIZE) {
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
                }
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
            val mainFile = c.downloadActionToFile("get_series") { bytes ->
                _syncState.value = SyncState.Running(
                    "Series",
                    step = "series",
                    liveDone = true,
                    moviesDone = true,
                    liveCount = liveCount,
                    moviesCount = moviesCount,
                    bytesRead = bytes
                )
            }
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
                db.seriesDao().clearStreams(profileId)
                db.seriesDao().clearCategories(profileId)
                chunked(catEntities, 300) { db.seriesDao().insertCategories(it) }
                for (f in files) {
                    val reader = XtreamClient.openJsonArrayReader(f) ?: continue
                    reader.use { r ->
                        while (true) {
                            val batch = XtreamClient.readSeriesBatch(r, XtreamClient.STREAM_BATCH_SIZE)
                            if (batch.isEmpty()) break
                            val entities = batch.map { s ->
                                SeriesStreamEntity(
                                    profileId = profileId,
                                    seriesId = s.seriesId,
                                    name = s.name,
                                    cover = s.cover,
                                    categoryId = s.categoryId,
                                    plot = s.plot,
                                    cast = s.cast,
                                    director = s.director,
                                    genre = s.genre,
                                    releaseDate = s.releaseDate,
                                    lastModified = s.lastModified,
                                    rating = s.rating,
                                    backdrop = s.backdrop,
                                    youtubeTrailer = s.youtubeTrailer,
                                    episodeRunTime = s.episodeRunTime,
                                    tmdbId = s.tmdbId,
                                    num = s.num,
                                    isAdult = s.isAdult || isAdultName(s.name)
                                )
                            }
                            db.seriesDao().insertStreams(entities)
                            inserted += entities.size
                            if (inserted % 2000 < XtreamClient.STREAM_BATCH_SIZE) {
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
                }
            }
            return inserted
        } finally {
            files.forEach { it.delete() }
        }
    }

    private suspend fun syncM3u(profile: ProfileEntity): Triple<Int, Int, Int> {
        _syncState.value = SyncState.Running("Reading playlist")
        val text = File(m3uDir, "profile_${profile.id}.m3u").let {
            if (it.exists()) it.readText() else downloadText(profile.m3uUrl)
        }
        val parsed = M3uParser.parse(text)

        val liveEntries = parsed.entries.filter { it.kind == "live" }
        val movieEntries = parsed.entries.filter { it.kind == "movie" }
        val seriesEntries = parsed.entries.filter { it.kind == "series" }

        db.liveDao().clearStreams(profile.id)
        db.liveDao().clearCategories(profile.id)
        db.movieDao().clearStreams(profile.id)
        db.movieDao().clearCategories(profile.id)
        db.seriesDao().clearStreams(profile.id)
        db.seriesDao().clearCategories(profile.id)

        _syncState.value = SyncState.Running("Live channels")
        val liveGroups = liveEntries.groupBy { it.group }
        val liveCats = liveGroups.keys.mapIndexed { i, g ->
            LiveCategoryEntity(profileId = profile.id, categoryId = "m3u:$g", name = g, position = i, restricted = isAdultName(g))
        }
        db.liveDao().insertCategories(liveCats)
        val liveStreams = ArrayList<LiveStreamEntity>(liveEntries.size)
        liveEntries.forEachIndexed { i, e ->
            liveStreams.add(
                LiveStreamEntity(
                    profileId = profile.id,
                    streamId = "m3u:${e.url.hashCode()}",
                    name = e.name,
                    icon = e.logo,
                    epgChannelId = e.tvgId,
                    categoryId = "m3u:${e.group}",
                    num = i + 1,
                    url = e.url,
                    isAdult = isAdultName(e.name) || isAdultName(e.group),
                    position = i
                )
            )
        }
        chunked(liveStreams, 400) { db.liveDao().insertStreams(it) }

        _syncState.value = SyncState.Running("Movies")
        val movieGroups = movieEntries.groupBy { it.group }
        val movieCats = movieGroups.keys.mapIndexed { i, g ->
            MovieCategoryEntity(profileId = profile.id, categoryId = "m3u:$g", name = g, position = i, restricted = isAdultName(g))
        }
        db.movieDao().insertCategories(movieCats)
        val movies = ArrayList<MovieStreamEntity>(movieEntries.size)
        movieEntries.forEachIndexed { i, e ->
            movies.add(
                MovieStreamEntity(
                    profileId = profile.id,
                    streamId = "m3u:${e.url.hashCode()}",
                    name = e.name,
                    icon = e.logo,
                    categoryId = "m3u:${e.group}",
                    containerExtension = e.containerExtension.ifBlank { "mp4" },
                    num = i,
                    url = e.url,
                    isAdult = isAdultName(e.name) || isAdultName(e.group)
                )
            )
        }
        chunked(movies, 400) { db.movieDao().insertStreams(it) }

        _syncState.value = SyncState.Running("Series")
        val seriesGroups = seriesEntries.groupBy { M3uParser.parseSeriesEpisode(it.name)?.first ?: it.name }
        val seriesCats = seriesGroups.keys.mapIndexed { i, g ->
            SeriesCategoryEntity(profileId = profile.id, categoryId = "m3u:$g", name = g.ifBlank { "Series" }, position = i, restricted = isAdultName(g))
        }
        db.seriesDao().insertCategories(seriesCats)
        val seriesList = ArrayList<SeriesStreamEntity>()
        val episodes = ArrayList<EpisodeEntity>()
        var idx = 0
        for ((seriesName, eps) in seriesGroups) {
            val first = eps.firstOrNull() ?: continue
            val pe = eps.firstNotNullOfOrNull { M3uParser.parseSeriesEpisode(it.name) }
            val seriesId = "m3u:${seriesName.hashCode()}"
            seriesList.add(
                SeriesStreamEntity(
                    profileId = profile.id,
                    seriesId = seriesId,
                    name = seriesName,
                    cover = first.logo,
                    categoryId = "m3u:${first.group}",
                    plot = "",
                    num = idx,
                    url = first.url,
                    isAdult = isAdultName(seriesName)
                )
            )
            for (e in eps) {
                val parsedEp = M3uParser.parseSeriesEpisode(e.name)
                episodes.add(
                    EpisodeEntity(
                        profileId = profile.id,
                        seriesId = seriesId,
                        season = parsedEp?.second ?: 1,
                        episode = parsedEp?.third ?: 0,
                        episodeId = e.url.hashCode().toString(),
                        title = e.name,
                        containerExtension = e.containerExtension.ifBlank { "mp4" },
                        url = e.url
                    )
                )
            }
            idx++
        }
        chunked(seriesList, 400) { db.seriesDao().insertStreams(it) }
        chunked(episodes, 400) { db.episodeDao().insertAll(it) }

        return Triple(liveEntries.size, movieEntries.size, seriesList.size)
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

        val url = when {
            prefs.epgUrlOverride.isNotBlank() -> prefs.epgUrlOverride
            profile.epgUrl.isNotBlank() -> profile.epgUrl
            profile.type == "xtream" -> client(profile).epgXmlUrl()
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
        val now = System.currentTimeMillis()
        val from = now - prefs.epgDaysPast * DAY
        val to = now + prefs.epgDaysFuture * DAY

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

    private fun downloadText(url: String): String {
        val customUa = prefs.userAgent.trim()
        val uas = if (customUa.isNotBlank()) listOf(customUa)
            else (listOf(XtreamClient.DEFAULT_USER_AGENT) + XtreamClient.FALLBACK_USER_AGENTS).distinct()
        var lastError: IOException? = null
        for (ua in uas) {
            val req = Request.Builder().url(url)
                .header("User-Agent", ua)
                .header("Accept", "*/*")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    lastError = IOException("HTTP ${resp.code}")
                    if (resp.code == 403 || resp.code == 404 || resp.code == 406) return@use
                    throw lastError!!
                }
                return resp.body?.string() ?: ""
            }
        }
        throw lastError ?: IOException("HTTP error")
    }

    // -----------------------------------------------------------------------
    // Downloads used by other components
    // -----------------------------------------------------------------------

    suspend fun downloadSeriesInfo(profile: ProfileEntity, series: SeriesStreamEntity): List<EpisodeEntity> =
        withContext(Dispatchers.IO) {
            if (profile.type == "m3u") return@withContext db.episodeDao().list(profile.id, series.seriesId)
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
            if (profile.type == "m3u") null else client(profile).vodInfo(streamId)
        }

    suspend fun shortEpg(profile: ProfileEntity, streamId: String): List<dev.openstream.tv.data.api.XtProgram> =
        withContext(Dispatchers.IO) {
            if (profile.type == "m3u") emptyList() else client(profile).shortEpg(streamId)
        }

    suspend fun catchupPrograms(profile: ProfileEntity, streamId: String): List<dev.openstream.tv.data.api.XtProgram> =
        withContext(Dispatchers.IO) {
            if (profile.type == "m3u") emptyList() else client(profile).simpleDataTable(streamId)
        }

    companion object {
        const val DAY = 24 * 60 * 60 * 1000L

        fun isAdultName(name: String): Boolean {
            val t = name.lowercase()
            return listOf("adult", "xxx", "18+", "porn", "erotic", "for adults", "+18", "x-rated", "sexy").any { t.contains(it) }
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
