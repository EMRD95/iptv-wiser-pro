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
        prefs.saveCategoryDefaultOrder(profile.id, "live", liveCats.map { it.categoryId })
        val liveStreams = ArrayList<LiveStreamEntity>(liveEntries.size)
        val seenLiveIds = HashSet<String>(liveEntries.size)
        liveEntries.forEachIndexed { i, e ->
            val baseId = "m3u:${e.url.hashCode()}"
            val uniqueId = if (seenLiveIds.add(baseId)) baseId else "${baseId}_$i"
            liveStreams.add(
                LiveStreamEntity(
                    profileId = profile.id,
                    streamId = uniqueId,
                    name = e.name,
                    icon = e.logo,
                    epgChannelId = e.tvgId,
                    categoryId = "m3u:${e.group}",
                    num = i + 1,
                    url = e.url,
                    isAdult = isAdultName(e.name) || isAdultName(e.group),
                    position = i,
                    drmType = e.drmType,
                    drmKey = e.drmKey,
                    manifestType = e.manifestType,
                    userAgent = e.userAgent,
                    referer = e.referer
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
        prefs.saveCategoryDefaultOrder(profile.id, "movie", movieCats.map { it.categoryId })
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
        prefs.saveCategoryDefaultOrder(profile.id, "series", seriesCats.map { it.categoryId })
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
