package dev.openstream.tv.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// ---------------------------------------------------------------------------
// Entities
// ---------------------------------------------------------------------------

/** A saved account: either an Xtream Codes login ("xtream") or a playlist ("m3u"). */
@Entity(tableName = "profiles")
data class ProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val type: String = "xtream",
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val m3uUrl: String = "",
    val epgUrl: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val status: String = "",
    val expDate: Long = 0L,
    val isTrial: Boolean = false,
    val activeCons: String = "",
    val maxConnections: String = "",
    val allowedFormats: String = "m3u8,ts",
    val lastSyncAt: Long = 0L,
    val serverTimezone: String = "",
    val userAgent: String = ""
)

@Entity(tableName = "live_categories", indices = [Index(value = ["profileId", "categoryId"], unique = true)])
data class LiveCategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val categoryId: String,
    val name: String,
    val position: Int = 0,
    val hidden: Boolean = false,
    val restricted: Boolean = false
)

@Entity(
    tableName = "live_streams",
    indices = [
        Index("profileId", "categoryId", "streamId"),
        Index("profileId", "name"),
        Index("profileId", "streamId")
    ]
)
data class LiveStreamEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val streamId: String,
    val name: String,
    val icon: String = "",
    val epgChannelId: String = "",
    val categoryId: String = "",
    val num: Int = 0,
    val tvArchive: Boolean = false,
    val tvArchiveDuration: Int = 0,
    val added: String = "",
    val url: String = "",
    val isAdult: Boolean = false,
    val position: Int = 0,
    val drmType: String = "",
    val drmKey: String = "",
    val manifestType: String = "",
    val userAgent: String = "",
    val referer: String = ""
)

@Entity(tableName = "movie_categories", indices = [Index(value = ["profileId", "categoryId"], unique = true)])
data class MovieCategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val categoryId: String,
    val name: String,
    val position: Int = 0,
    val hidden: Boolean = false,
    val restricted: Boolean = false
)

@Entity(
    tableName = "movie_streams",
    indices = [
        Index("profileId", "categoryId", "streamId"),
        Index("profileId", "name"),
        Index("profileId", "streamId"),
        Index("profileId", "added", "id")
    ]
)
data class MovieStreamEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val streamId: String,
    val name: String,
    val icon: String = "",
    val categoryId: String = "",
    val containerExtension: String = "mp4",
    val rating: String = "",
    val added: String = "",
    val tmdbId: String = "",
    val num: Int = 0,
    val url: String = "",
    val isAdult: Boolean = false
)

@Entity(tableName = "series_categories", indices = [Index("profileId", "categoryId")])
data class SeriesCategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val categoryId: String,
    val name: String,
    val position: Int = 0,
    val hidden: Boolean = false,
    val restricted: Boolean = false
)

@Entity(
    tableName = "series_streams",
    indices = [
        Index("profileId", "categoryId", "seriesId"),
        Index("profileId", "name"),
        Index("profileId", "seriesId"),
        Index("profileId", "lastModified", "id")
    ]
)
data class SeriesStreamEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val seriesId: String,
    val name: String,
    val cover: String = "",
    val categoryId: String = "",
    val plot: String = "",
    val cast: String = "",
    val director: String = "",
    val genre: String = "",
    val releaseDate: String = "",
    val lastModified: String = "",
    val rating: String = "",
    val backdrop: String = "",
    val youtubeTrailer: String = "",
    val episodeRunTime: String = "",
    val tmdbId: String = "",
    val num: Int = 0,
    val url: String = "",
    val isAdult: Boolean = false
)

@Entity(tableName = "episodes", indices = [Index("profileId", "seriesId", "season", "episode")])
data class EpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val seriesId: String,
    val season: Int,
    val episode: Int,
    val episodeId: String,
    val title: String = "",
    val containerExtension: String = "mp4",
    val durationSecs: Int = 0,
    val plot: String = "",
    val icon: String = "",
    val rating: String = "",
    val url: String = ""
)

@Entity(tableName = "favorites", indices = [Index(value = ["profileId", "kind", "streamId"], unique = true)])
data class FavoriteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val kind: String, // live | movie | series
    val streamId: String,
    val name: String = "",
    val icon: String = "",
    val categoryId: String = "",
    val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "recent_live", indices = [Index(value = ["profileId", "streamId"], unique = true)])
data class RecentLiveEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val streamId: String,
    val name: String = "",
    val icon: String = "",
    val categoryId: String = "",
    val watchedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "continue_watching", indices = [Index(value = ["profileId", "kind", "streamId"], unique = true)])
data class ContinueWatchingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val kind: String, // movie | episode
    val streamId: String, // movie stream id or episode id
    val seriesId: String = "",
    val season: Int = 0,
    val episode: Int = 0,
    val title: String = "",
    val subtitle: String = "",
    val poster: String = "",
    val categoryId: String = "",
    val containerExtension: String = "mp4",
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val updatedAt: Long = System.currentTimeMillis(),
    val completed: Boolean = false
)

@Entity(tableName = "epg", indices = [Index("profileId", "channelId", "startUtc")])
data class EpgEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val channelId: String,
    val title: String,
    val desc: String = "",
    val startUtc: Long,
    val endUtc: Long
)

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val channelId: String = "",
    val streamId: String = "",
    val channelName: String = "",
    val programTitle: String = "",
    val startUtc: Long,
    val minutesBefore: Int = 5,
    val createdAt: Long = System.currentTimeMillis(),
    val triggered: Boolean = false
)

@Entity(tableName = "search_history", indices = [Index("profileId", "query")])
data class SearchHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: Long,
    val query: String,
    val lastUsed: Long = System.currentTimeMillis()
)

@Entity(tableName = "meta")
data class MetaEntity(
    @PrimaryKey val key: String,
    val value: String
)

/** Cached TMDB responses (resolved metadata, search payloads). */
@Entity(tableName = "tmdb_cache")
data class TmdbCacheEntity(
    @PrimaryKey val cacheKey: String,
    val json: String,
    val updatedAt: Long
)

// ---------------------------------------------------------------------------
// DAOs
// ---------------------------------------------------------------------------

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY id ASC")
    fun observeAll(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles ORDER BY id ASC")
    suspend fun all(): List<ProfileEntity>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun byId(id: Long): ProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(profile: ProfileEntity): Long

    @androidx.room.Update
    suspend fun update(profile: ProfileEntity)

    @Query("UPDATE profiles SET status = :status, expDate = :expDate, isTrial = :trial, activeCons = :activeCons, maxConnections = :maxConnections, allowedFormats = :formats, serverTimezone = :timezone, username = :username, password = :password, serverUrl = :serverUrl WHERE id = :id")
    suspend fun updateAccount(id: Long, status: String, expDate: Long, trial: Boolean, activeCons: String, maxConnections: String, formats: String, timezone: String, username: String, password: String, serverUrl: String)

    @Query("UPDATE profiles SET lastSyncAt = :ts WHERE id = :id")
    suspend fun setLastSync(id: Long, ts: Long)

    @Query("UPDATE profiles SET epgUrl = :url WHERE id = :id")
    suspend fun setEpgUrl(id: Long, url: String)

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun delete(id: Long)
}

/** Lightweight projection returned by SQL GROUP BY category count queries. */
data class CategoryCount(
    val categoryId: String,
    val cnt: Int
)

@Dao
interface LiveDao {
    @Query("SELECT * FROM live_categories WHERE profileId = :profileId ORDER BY position ASC, name COLLATE NOCASE ASC")
    fun observeCategories(profileId: Long): Flow<List<LiveCategoryEntity>>

    @Query("SELECT * FROM live_categories WHERE profileId = :profileId ORDER BY position ASC, name COLLATE NOCASE ASC")
    suspend fun categories(profileId: Long): List<LiveCategoryEntity>

    @Query("SELECT categoryId, COUNT(*) AS cnt FROM live_streams WHERE profileId = :profileId GROUP BY categoryId")
    suspend fun categoryCounts(profileId: Long): List<CategoryCount>

    @Query("SELECT * FROM live_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY position ASC, name COLLATE NOCASE ASC")
    fun observeStreams(profileId: Long, categoryId: String): Flow<List<LiveStreamEntity>>

    @Query("SELECT * FROM live_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY position ASC, name COLLATE NOCASE ASC")
    suspend fun streams(profileId: Long, categoryId: String): List<LiveStreamEntity>

    @Query("SELECT * FROM live_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY position ASC, name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun streamsPage(profileId: Long, categoryId: String, limit: Int, offset: Int): List<LiveStreamEntity>

    @Query(
        "SELECT s.* FROM live_streams s " +
            "LEFT JOIN live_categories c ON s.profileId = c.profileId AND s.categoryId = c.categoryId " +
            "WHERE s.profileId = :profileId " +
            "ORDER BY COALESCE(c.position, 999999) ASC, s.position ASC, s.name COLLATE NOCASE ASC " +
            "LIMIT :limit OFFSET :offset"
    )
    suspend fun streamsSortedByCategoryPage(profileId: Long, limit: Int, offset: Int): List<LiveStreamEntity>

    @Query("SELECT DISTINCT epgChannelId FROM live_streams WHERE profileId = :profileId AND epgChannelId != ''")
    suspend fun epgChannelIds(profileId: Long): List<String>

    @Query("SELECT * FROM live_streams WHERE profileId = :profileId AND name LIKE '%' || :query || '%' ORDER BY name COLLATE NOCASE ASC LIMIT 250")
    suspend fun search(profileId: Long, query: String): List<LiveStreamEntity>

    @Query("SELECT * FROM live_streams WHERE profileId = :profileId AND streamId = :streamId LIMIT 1")
    suspend fun byStreamId(profileId: Long, streamId: String): LiveStreamEntity?

    @Query("SELECT * FROM live_streams WHERE profileId = :profileId AND streamId IN (:streamIds)")
    suspend fun byStreamIds(profileId: Long, streamIds: List<String>): List<LiveStreamEntity>

    @Query("SELECT * FROM live_streams WHERE profileId = :profileId ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStream(profileId: Long): LiveStreamEntity?

    @Query("SELECT * FROM live_streams WHERE profileId = :profileId AND categoryId = :categoryId ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamInCategory(profileId: Long, categoryId: String): LiveStreamEntity?

    @Query("SELECT * FROM live_streams WHERE profileId = :profileId ORDER BY id ASC LIMIT 1 OFFSET :offset")
    suspend fun streamAtOffset(profileId: Long, offset: Int): LiveStreamEntity?

    @Query("SELECT COUNT(*) FROM live_streams WHERE profileId = :profileId AND id < :rowId")
    suspend fun streamOffset(profileId: Long, rowId: Long): Int

    @Query("SELECT COUNT(*) FROM live_streams WHERE profileId = :profileId")
    suspend fun count(profileId: Long): Int

    @Query("SELECT COUNT(*) FROM live_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId)")
    suspend fun countInCategory(profileId: Long, categoryId: String): Int

    // Ultra-fast indexed EPG filtering (leveraging epg(profileId, channelId, startUtc) semi-join).
    @Query("SELECT EXISTS(SELECT 1 FROM epg WHERE profileId = :profileId)")
    suspend fun hasEpgData(profileId: Long): Int

    @Query("SELECT categoryId, COUNT(*) AS cnt FROM live_streams s WHERE s.profileId = :profileId AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) GROUP BY s.categoryId")
    suspend fun categoryCountsWithEpg(profileId: Long): List<CategoryCount>

    @Query("SELECT categoryId, COUNT(*) AS cnt FROM live_streams s WHERE s.profileId = :profileId AND s.epgChannelId != '' GROUP BY s.categoryId")
    suspend fun categoryCountsWithEpgId(profileId: Long): List<CategoryCount>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND (:categoryId = '' OR s.categoryId = :categoryId) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY s.position ASC, s.name COLLATE NOCASE ASC")
    suspend fun streamsWithEpg(profileId: Long, categoryId: String): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND (:categoryId = '' OR s.categoryId = :categoryId) AND s.epgChannelId != '' ORDER BY s.position ASC, s.name COLLATE NOCASE ASC")
    suspend fun streamsWithEpgId(profileId: Long, categoryId: String): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND (:categoryId = '' OR s.categoryId = :categoryId) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY s.position ASC, s.name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun streamsPageWithEpg(profileId: Long, categoryId: String, limit: Int, offset: Int): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND (:categoryId = '' OR s.categoryId = :categoryId) AND s.epgChannelId != '' ORDER BY s.position ASC, s.name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun streamsPageWithEpgId(profileId: Long, categoryId: String, limit: Int, offset: Int): List<LiveStreamEntity>

    @Query(
        "SELECT s.* FROM live_streams s " +
            "LEFT JOIN live_categories c ON s.profileId = c.profileId AND s.categoryId = c.categoryId " +
            "WHERE s.profileId = :profileId AND s.epgChannelId != '' " +
            "AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) " +
            "ORDER BY COALESCE(c.position, 999999) ASC, s.position ASC, s.name COLLATE NOCASE ASC " +
            "LIMIT :limit OFFSET :offset"
    )
    suspend fun streamsSortedByCategoryPageWithEpg(profileId: Long, limit: Int, offset: Int): List<LiveStreamEntity>

    @Query(
        "SELECT s.* FROM live_streams s " +
            "LEFT JOIN live_categories c ON s.profileId = c.profileId AND s.categoryId = c.categoryId " +
            "WHERE s.profileId = :profileId AND s.epgChannelId != '' " +
            "ORDER BY COALESCE(c.position, 999999) ASC, s.position ASC, s.name COLLATE NOCASE ASC " +
            "LIMIT :limit OFFSET :offset"
    )
    suspend fun streamsSortedByCategoryPageWithEpgId(profileId: Long, limit: Int, offset: Int): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.name LIKE '%' || :query || '%' AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY s.name COLLATE NOCASE ASC LIMIT 250")
    suspend fun searchWithEpg(profileId: Long, query: String): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.name LIKE '%' || :query || '%' AND s.epgChannelId != '' ORDER BY s.name COLLATE NOCASE ASC LIMIT 250")
    suspend fun searchWithEpgId(profileId: Long, query: String): List<LiveStreamEntity>

    @Query("SELECT COUNT(*) FROM live_streams s WHERE s.profileId = :profileId AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId)")
    suspend fun countWithEpg(profileId: Long): Int

    @Query("SELECT COUNT(*) FROM live_streams s WHERE s.profileId = :profileId AND s.epgChannelId != ''")
    suspend fun countWithEpgId(profileId: Long): Int

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY s.id ASC LIMIT 1 OFFSET :offset")
    suspend fun streamAtOffsetWithEpg(profileId: Long, offset: Int): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.epgChannelId != '' ORDER BY s.id ASC LIMIT 1 OFFSET :offset")
    suspend fun streamAtOffsetWithEpgId(profileId: Long, offset: Int): LiveStreamEntity?

    @Query("SELECT COUNT(*) FROM live_streams s WHERE s.profileId = :profileId AND s.id < :rowId AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId)")
    suspend fun streamOffsetWithEpg(profileId: Long, rowId: Long): Int

    @Query("SELECT COUNT(*) FROM live_streams s WHERE s.profileId = :profileId AND s.id < :rowId AND s.epgChannelId != ''")
    suspend fun streamOffsetWithEpgId(profileId: Long, rowId: Long): Int

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamWithEpg(profileId: Long): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.epgChannelId != '' ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamWithEpgId(profileId: Long): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.categoryId = :categoryId AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamInCategoryWithEpg(profileId: Long, categoryId: String): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.categoryId = :categoryId AND s.epgChannelId != '' ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamInCategoryWithEpgId(profileId: Long, categoryId: String): LiveStreamEntity?

    // Parental-filtered live queries (constant O(1) memory even on 300k+ channels).
    @Query("SELECT categoryId, COUNT(*) AS cnt FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) GROUP BY s.categoryId")
    suspend fun categoryCountsFiltered(profileId: Long, blocked: List<String>): List<CategoryCount>

    @Query("SELECT categoryId, COUNT(*) AS cnt FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) GROUP BY s.categoryId")
    suspend fun categoryCountsWithEpgFiltered(profileId: Long, blocked: List<String>): List<CategoryCount>

    @Query("SELECT categoryId, COUNT(*) AS cnt FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' GROUP BY s.categoryId")
    suspend fun categoryCountsWithEpgIdFiltered(profileId: Long, blocked: List<String>): List<CategoryCount>

    @Query("SELECT COUNT(*) FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1)")
    suspend fun countFiltered(profileId: Long, blocked: List<String>): Int

    @Query("SELECT COUNT(*) FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId)")
    suspend fun countWithEpgFiltered(profileId: Long, blocked: List<String>): Int

    @Query("SELECT COUNT(*) FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != ''")
    suspend fun countWithEpgIdFiltered(profileId: Long, blocked: List<String>): Int

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND (:categoryId = '' OR s.categoryId = :categoryId) AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) ORDER BY s.position ASC, s.name COLLATE NOCASE ASC")
    suspend fun streamsFiltered(profileId: Long, categoryId: String, blocked: List<String>): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND (:categoryId = '' OR s.categoryId = :categoryId) AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY s.position ASC, s.name COLLATE NOCASE ASC")
    suspend fun streamsWithEpgFiltered(profileId: Long, categoryId: String, blocked: List<String>): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND (:categoryId = '' OR s.categoryId = :categoryId) AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' ORDER BY s.position ASC, s.name COLLATE NOCASE ASC")
    suspend fun streamsWithEpgIdFiltered(profileId: Long, categoryId: String, blocked: List<String>): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND (:categoryId = '' OR s.categoryId = :categoryId) AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) ORDER BY s.position ASC, s.name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun streamsPageFiltered(profileId: Long, categoryId: String, limit: Int, offset: Int, blocked: List<String>): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND (:categoryId = '' OR s.categoryId = :categoryId) AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY s.position ASC, s.name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun streamsPageWithEpgFiltered(profileId: Long, categoryId: String, limit: Int, offset: Int, blocked: List<String>): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND (:categoryId = '' OR s.categoryId = :categoryId) AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' ORDER BY s.position ASC, s.name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun streamsPageWithEpgIdFiltered(profileId: Long, categoryId: String, limit: Int, offset: Int, blocked: List<String>): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.name LIKE '%' || :query || '%' AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) ORDER BY s.name COLLATE NOCASE ASC LIMIT 250")
    suspend fun searchFiltered(profileId: Long, query: String, blocked: List<String>): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.name LIKE '%' || :query || '%' AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY s.name COLLATE NOCASE ASC LIMIT 250")
    suspend fun searchWithEpgFiltered(profileId: Long, query: String, blocked: List<String>): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.name LIKE '%' || :query || '%' AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' ORDER BY s.name COLLATE NOCASE ASC LIMIT 250")
    suspend fun searchWithEpgIdFiltered(profileId: Long, query: String, blocked: List<String>): List<LiveStreamEntity>

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) ORDER BY s.id ASC LIMIT 1 OFFSET :offset")
    suspend fun streamAtOffsetFiltered(profileId: Long, offset: Int, blocked: List<String>): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY s.id ASC LIMIT 1 OFFSET :offset")
    suspend fun streamAtOffsetWithEpgFiltered(profileId: Long, offset: Int, blocked: List<String>): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' ORDER BY s.id ASC LIMIT 1 OFFSET :offset")
    suspend fun streamAtOffsetWithEpgIdFiltered(profileId: Long, offset: Int, blocked: List<String>): LiveStreamEntity?

    @Query("SELECT COUNT(*) FROM live_streams s WHERE s.profileId = :profileId AND s.id < :rowId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1)")
    suspend fun streamOffsetFiltered(profileId: Long, rowId: Long, blocked: List<String>): Int

    @Query("SELECT COUNT(*) FROM live_streams s WHERE s.profileId = :profileId AND s.id < :rowId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId)")
    suspend fun streamOffsetWithEpgFiltered(profileId: Long, rowId: Long, blocked: List<String>): Int

    @Query("SELECT COUNT(*) FROM live_streams s WHERE s.profileId = :profileId AND s.id < :rowId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != ''")
    suspend fun streamOffsetWithEpgIdFiltered(profileId: Long, rowId: Long, blocked: List<String>): Int

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamFiltered(profileId: Long, blocked: List<String>): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamWithEpgFiltered(profileId: Long, blocked: List<String>): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamWithEpgIdFiltered(profileId: Long, blocked: List<String>): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.categoryId = :categoryId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamInCategoryFiltered(profileId: Long, categoryId: String, blocked: List<String>): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.categoryId = :categoryId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId) ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamInCategoryWithEpgFiltered(profileId: Long, categoryId: String, blocked: List<String>): LiveStreamEntity?

    @Query("SELECT s.* FROM live_streams s WHERE s.profileId = :profileId AND s.categoryId = :categoryId AND s.isAdult = 0 AND s.categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1) AND s.epgChannelId != '' ORDER BY RANDOM() LIMIT 1")
    suspend fun randomStreamInCategoryWithEpgIdFiltered(profileId: Long, categoryId: String, blocked: List<String>): LiveStreamEntity?

    @Query("DELETE FROM live_streams WHERE profileId = :profileId")
    suspend fun clearStreams(profileId: Long)

    @Query("DELETE FROM live_categories WHERE profileId = :profileId")
    suspend fun clearCategories(profileId: Long)

    @Query("UPDATE live_categories SET hidden = :hidden WHERE profileId = :profileId AND categoryId = :categoryId")
    suspend fun setHidden(profileId: Long, categoryId: String, hidden: Boolean)

    @Query("UPDATE live_categories SET position = :position WHERE profileId = :profileId AND categoryId = :categoryId")
    suspend fun setPosition(profileId: Long, categoryId: String, position: Int)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategories(items: List<LiveCategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertStreams(items: List<LiveStreamEntity>)

    @androidx.room.RawQuery
    suspend fun streamsRaw(query: androidx.sqlite.db.SupportSQLiteQuery): List<LiveStreamEntity>
}

@Dao
interface MovieDao {
    @Query("SELECT * FROM movie_categories WHERE profileId = :profileId ORDER BY position ASC, name COLLATE NOCASE ASC")
    fun observeCategories(profileId: Long): Flow<List<MovieCategoryEntity>>

    @Query("SELECT * FROM movie_categories WHERE profileId = :profileId ORDER BY position ASC, name COLLATE NOCASE ASC")
    suspend fun categories(profileId: Long): List<MovieCategoryEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY name COLLATE NOCASE ASC")
    fun observeStreams(profileId: Long, categoryId: String): Flow<List<MovieStreamEntity>>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY name COLLATE NOCASE ASC")
    suspend fun streams(profileId: Long, categoryId: String): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND categoryId = :categoryId ORDER BY added DESC, id DESC LIMIT :limit")
    suspend fun recent(profileId: Long, categoryId: String, limit: Int): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId ORDER BY added DESC, id DESC LIMIT :limit")
    suspend fun recentAll(profileId: Long, limit: Int): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND name LIKE '%' || :query || '%' ORDER BY name COLLATE NOCASE ASC LIMIT 250")
    suspend fun search(profileId: Long, query: String): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND streamId = :streamId LIMIT 1")
    suspend fun byStreamId(profileId: Long, streamId: String): MovieStreamEntity?

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND streamId IN (:streamIds)")
    suspend fun byStreamIds(profileId: Long, streamIds: List<String>): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND isAdult = 0 ORDER BY added DESC, id DESC LIMIT :limit")
    suspend fun recentAllNonAdult(profileId: Long, limit: Int): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND isAdult = 0 AND categoryId NOT IN (:blocked) ORDER BY added DESC, id DESC LIMIT :limit")
    suspend fun recentAllExcludingCategories(profileId: Long, limit: Int, blocked: List<String>): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND isAdult = 0 ORDER BY added DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun recentAllNonAdultPage(profileId: Long, limit: Int, offset: Int): List<MovieStreamEntity>

    @Query("SELECT categoryId, COUNT(*) AS cnt FROM movie_streams WHERE profileId = :profileId GROUP BY categoryId")
    suspend fun categoryCounts(profileId: Long): List<CategoryCount>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun pageByName(profileId: Long, categoryId: String, limit: Int, offset: Int): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY CAST(NULLIF(rating, '') AS REAL) DESC, name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun pageByRating(profileId: Long, categoryId: String, limit: Int, offset: Int): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY added DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun pageByAdded(profileId: Long, categoryId: String, limit: Int, offset: Int): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId ORDER BY CAST(NULLIF(rating, '') AS REAL) DESC, added DESC, id DESC LIMIT :limit")
    suspend fun topFeatured(profileId: Long, limit: Int): List<MovieStreamEntity>

    // Parental-filtered movie queries.
    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM movie_categories pc WHERE pc.profileId = movie_streams.profileId AND pc.categoryId = movie_streams.categoryId AND pc.restricted = 1) ORDER BY added DESC, id DESC LIMIT :limit")
    suspend fun recentAllFiltered(profileId: Long, limit: Int, blocked: List<String>): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM movie_categories pc WHERE pc.profileId = movie_streams.profileId AND pc.categoryId = movie_streams.categoryId AND pc.restricted = 1) AND name LIKE '%' || :query || '%' ORDER BY name COLLATE NOCASE ASC LIMIT 250")
    suspend fun searchFiltered(profileId: Long, query: String, blocked: List<String>): List<MovieStreamEntity>

    @Query("SELECT categoryId, COUNT(*) AS cnt FROM movie_streams WHERE profileId = :profileId AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM movie_categories pc WHERE pc.profileId = movie_streams.profileId AND pc.categoryId = movie_streams.categoryId AND pc.restricted = 1) GROUP BY categoryId")
    suspend fun categoryCountsFiltered(profileId: Long, blocked: List<String>): List<CategoryCount>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM movie_categories pc WHERE pc.profileId = movie_streams.profileId AND pc.categoryId = movie_streams.categoryId AND pc.restricted = 1) ORDER BY name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun pageByNameFiltered(profileId: Long, categoryId: String, limit: Int, offset: Int, blocked: List<String>): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM movie_categories pc WHERE pc.profileId = movie_streams.profileId AND pc.categoryId = movie_streams.categoryId AND pc.restricted = 1) ORDER BY CAST(NULLIF(rating, '') AS REAL) DESC, name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun pageByRatingFiltered(profileId: Long, categoryId: String, limit: Int, offset: Int, blocked: List<String>): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM movie_categories pc WHERE pc.profileId = movie_streams.profileId AND pc.categoryId = movie_streams.categoryId AND pc.restricted = 1) ORDER BY added DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun pageByAddedFiltered(profileId: Long, categoryId: String, limit: Int, offset: Int, blocked: List<String>): List<MovieStreamEntity>

    @Query("SELECT * FROM movie_streams WHERE profileId = :profileId AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM movie_categories pc WHERE pc.profileId = movie_streams.profileId AND pc.categoryId = movie_streams.categoryId AND pc.restricted = 1) ORDER BY CAST(NULLIF(rating, '') AS REAL) DESC, added DESC, id DESC LIMIT :limit")
    suspend fun topFeaturedFiltered(profileId: Long, limit: Int, blocked: List<String>): List<MovieStreamEntity>

    @Query("SELECT COUNT(*) FROM movie_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM movie_categories pc WHERE pc.profileId = movie_streams.profileId AND pc.categoryId = movie_streams.categoryId AND pc.restricted = 1)")
    suspend fun countInCategoryFiltered(profileId: Long, categoryId: String, blocked: List<String>): Int

    @Query("SELECT COUNT(*) FROM movie_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId)")
    suspend fun countInCategory(profileId: Long, categoryId: String): Int

    @Query("SELECT COUNT(*) FROM movie_streams WHERE profileId = :profileId")
    suspend fun count(profileId: Long): Int

    @Query("DELETE FROM movie_streams WHERE profileId = :profileId")
    suspend fun clearStreams(profileId: Long)

    @Query("DELETE FROM movie_categories WHERE profileId = :profileId")
    suspend fun clearCategories(profileId: Long)

    @Query("UPDATE movie_categories SET hidden = :hidden WHERE profileId = :profileId AND categoryId = :categoryId")
    suspend fun setHidden(profileId: Long, categoryId: String, hidden: Boolean)

    @Query("UPDATE movie_categories SET position = :position WHERE profileId = :profileId AND categoryId = :categoryId")
    suspend fun setPosition(profileId: Long, categoryId: String, position: Int)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategories(items: List<MovieCategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertStreams(items: List<MovieStreamEntity>)
}

@Dao
interface SeriesDao {
    @Query("SELECT * FROM series_categories WHERE profileId = :profileId ORDER BY position ASC, name COLLATE NOCASE ASC")
    fun observeCategories(profileId: Long): Flow<List<SeriesCategoryEntity>>

    @Query("SELECT * FROM series_categories WHERE profileId = :profileId ORDER BY position ASC, name COLLATE NOCASE ASC")
    suspend fun categories(profileId: Long): List<SeriesCategoryEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY name COLLATE NOCASE ASC")
    fun observeStreams(profileId: Long, categoryId: String): Flow<List<SeriesStreamEntity>>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY name COLLATE NOCASE ASC")
    suspend fun streams(profileId: Long, categoryId: String): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND categoryId = :categoryId ORDER BY lastModified DESC, id DESC LIMIT :limit")
    suspend fun recent(profileId: Long, categoryId: String, limit: Int): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId ORDER BY lastModified DESC, id DESC LIMIT :limit")
    suspend fun recentAll(profileId: Long, limit: Int): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND name LIKE '%' || :query || '%' ORDER BY name COLLATE NOCASE ASC LIMIT 250")
    suspend fun search(profileId: Long, query: String): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND seriesId = :seriesId LIMIT 1")
    suspend fun bySeriesId(profileId: Long, seriesId: String): SeriesStreamEntity?

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND seriesId IN (:seriesIds)")
    suspend fun bySeriesIds(profileId: Long, seriesIds: List<String>): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND isAdult = 0 ORDER BY lastModified DESC, id DESC LIMIT :limit")
    suspend fun recentAllNonAdult(profileId: Long, limit: Int): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND isAdult = 0 AND categoryId NOT IN (:blocked) ORDER BY lastModified DESC, id DESC LIMIT :limit")
    suspend fun recentAllExcludingCategories(profileId: Long, limit: Int, blocked: List<String>): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND isAdult = 0 ORDER BY lastModified DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun recentAllNonAdultPage(profileId: Long, limit: Int, offset: Int): List<SeriesStreamEntity>

    @Query("SELECT categoryId, COUNT(*) AS cnt FROM series_streams WHERE profileId = :profileId GROUP BY categoryId")
    suspend fun categoryCounts(profileId: Long): List<CategoryCount>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun pageByName(profileId: Long, categoryId: String, limit: Int, offset: Int): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY CAST(NULLIF(rating, '') AS REAL) DESC, name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun pageByRating(profileId: Long, categoryId: String, limit: Int, offset: Int): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) ORDER BY lastModified DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun pageByAdded(profileId: Long, categoryId: String, limit: Int, offset: Int): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId ORDER BY CAST(NULLIF(rating, '') AS REAL) DESC, lastModified DESC, id DESC LIMIT :limit")
    suspend fun topFeatured(profileId: Long, limit: Int): List<SeriesStreamEntity>

    // Parental-filtered series queries.
    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM series_categories pc WHERE pc.profileId = series_streams.profileId AND pc.categoryId = series_streams.categoryId AND pc.restricted = 1) ORDER BY lastModified DESC, id DESC LIMIT :limit")
    suspend fun recentAllFiltered(profileId: Long, limit: Int, blocked: List<String>): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM series_categories pc WHERE pc.profileId = series_streams.profileId AND pc.categoryId = series_streams.categoryId AND pc.restricted = 1) AND name LIKE '%' || :query || '%' ORDER BY name COLLATE NOCASE ASC LIMIT 250")
    suspend fun searchFiltered(profileId: Long, query: String, blocked: List<String>): List<SeriesStreamEntity>

    @Query("SELECT categoryId, COUNT(*) AS cnt FROM series_streams WHERE profileId = :profileId AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM series_categories pc WHERE pc.profileId = series_streams.profileId AND pc.categoryId = series_streams.categoryId AND pc.restricted = 1) GROUP BY categoryId")
    suspend fun categoryCountsFiltered(profileId: Long, blocked: List<String>): List<CategoryCount>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM series_categories pc WHERE pc.profileId = series_streams.profileId AND pc.categoryId = series_streams.categoryId AND pc.restricted = 1) ORDER BY name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun pageByNameFiltered(profileId: Long, categoryId: String, limit: Int, offset: Int, blocked: List<String>): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM series_categories pc WHERE pc.profileId = series_streams.profileId AND pc.categoryId = series_streams.categoryId AND pc.restricted = 1) ORDER BY CAST(NULLIF(rating, '') AS REAL) DESC, name COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun pageByRatingFiltered(profileId: Long, categoryId: String, limit: Int, offset: Int, blocked: List<String>): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM series_categories pc WHERE pc.profileId = series_streams.profileId AND pc.categoryId = series_streams.categoryId AND pc.restricted = 1) ORDER BY lastModified DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun pageByAddedFiltered(profileId: Long, categoryId: String, limit: Int, offset: Int, blocked: List<String>): List<SeriesStreamEntity>

    @Query("SELECT * FROM series_streams WHERE profileId = :profileId AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM series_categories pc WHERE pc.profileId = series_streams.profileId AND pc.categoryId = series_streams.categoryId AND pc.restricted = 1) ORDER BY CAST(NULLIF(rating, '') AS REAL) DESC, lastModified DESC, id DESC LIMIT :limit")
    suspend fun topFeaturedFiltered(profileId: Long, limit: Int, blocked: List<String>): List<SeriesStreamEntity>

    @Query("SELECT COUNT(*) FROM series_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId) AND isAdult = 0 AND categoryId NOT IN (:blocked) AND NOT EXISTS (SELECT 1 FROM series_categories pc WHERE pc.profileId = series_streams.profileId AND pc.categoryId = series_streams.categoryId AND pc.restricted = 1)")
    suspend fun countInCategoryFiltered(profileId: Long, categoryId: String, blocked: List<String>): Int

    @Query("SELECT COUNT(*) FROM series_streams WHERE profileId = :profileId AND (:categoryId = '' OR categoryId = :categoryId)")
    suspend fun countInCategory(profileId: Long, categoryId: String): Int

    @Query("SELECT COUNT(*) FROM series_streams WHERE profileId = :profileId")
    suspend fun count(profileId: Long): Int

    @Query("DELETE FROM series_streams WHERE profileId = :profileId")
    suspend fun clearStreams(profileId: Long)

    @Query("DELETE FROM series_categories WHERE profileId = :profileId")
    suspend fun clearCategories(profileId: Long)

    @Query("UPDATE series_categories SET hidden = :hidden WHERE profileId = :profileId AND categoryId = :categoryId")
    suspend fun setHidden(profileId: Long, categoryId: String, hidden: Boolean)

    @Query("UPDATE series_categories SET position = :position WHERE profileId = :profileId AND categoryId = :categoryId")
    suspend fun setPosition(profileId: Long, categoryId: String, position: Int)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategories(items: List<SeriesCategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertStreams(items: List<SeriesStreamEntity>)
}

@Dao
interface EpisodeDao {
    @Query("SELECT * FROM episodes WHERE profileId = :profileId AND seriesId = :seriesId ORDER BY season ASC, episode ASC")
    fun observe(profileId: Long, seriesId: String): Flow<List<EpisodeEntity>>

    @Query("SELECT * FROM episodes WHERE profileId = :profileId AND seriesId = :seriesId ORDER BY season ASC, episode ASC")
    suspend fun list(profileId: Long, seriesId: String): List<EpisodeEntity>

    @Query("SELECT COUNT(*) FROM episodes WHERE profileId = :profileId AND seriesId = :seriesId")
    suspend fun count(profileId: Long, seriesId: String): Int

    @Query("SELECT * FROM episodes WHERE profileId = :profileId AND episodeId = :episodeId LIMIT 1")
    suspend fun byEpisodeId(profileId: Long, episodeId: String): EpisodeEntity?

    @Query("SELECT * FROM episodes WHERE profileId = :profileId AND seriesId = :seriesId AND season = :season AND episode = :episode LIMIT 1")
    suspend fun byPosition(profileId: Long, seriesId: String, season: Int, episode: Int): EpisodeEntity?

    @Query("SELECT * FROM episodes WHERE profileId = :profileId AND seriesId = :seriesId AND (season > :season OR (season = :season AND episode > :episode)) ORDER BY season ASC, episode ASC LIMIT 1")
    suspend fun nextEpisode(profileId: Long, seriesId: String, season: Int, episode: Int): EpisodeEntity?

    @Query("DELETE FROM episodes WHERE profileId = :profileId AND seriesId = :seriesId")
    suspend fun clear(profileId: Long, seriesId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<EpisodeEntity>)

    @Query("DELETE FROM episodes WHERE profileId = :profileId")
    suspend fun clearAll(profileId: Long)
}

@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites WHERE profileId = :profileId ORDER BY addedAt DESC")
    fun observe(profileId: Long): Flow<List<FavoriteEntity>>

    @Query("SELECT * FROM favorites WHERE profileId = :profileId AND kind = :kind ORDER BY addedAt DESC")
    fun observeKind(profileId: Long, kind: String): Flow<List<FavoriteEntity>>

    @Query("SELECT * FROM favorites WHERE profileId = :profileId ORDER BY addedAt DESC")
    suspend fun all(profileId: Long): List<FavoriteEntity>

    @Query("SELECT * FROM favorites WHERE profileId = :profileId AND kind = :kind ORDER BY addedAt DESC")
    suspend fun list(profileId: Long, kind: String): List<FavoriteEntity>

    @Query("SELECT COUNT(*) FROM favorites WHERE profileId = :profileId AND kind = :kind AND streamId = :streamId")
    suspend fun isFavorite(profileId: Long, kind: String, streamId: String): Int

    @Query("SELECT streamId FROM favorites WHERE profileId = :profileId AND kind = :kind")
    suspend fun ids(profileId: Long, kind: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE profileId = :profileId AND kind = :kind AND streamId = :streamId")
    suspend fun delete(profileId: Long, kind: String, streamId: String)

    @Query("DELETE FROM favorites WHERE profileId = :profileId")
    suspend fun clear(profileId: Long)
}

@Dao
interface RecentLiveDao {
    @Query("SELECT * FROM recent_live WHERE profileId = :profileId ORDER BY watchedAt DESC LIMIT :limit")
    fun observe(profileId: Long, limit: Int): Flow<List<RecentLiveEntity>>

    @Query("SELECT * FROM recent_live WHERE profileId = :profileId ORDER BY watchedAt DESC LIMIT :limit")
    suspend fun list(profileId: Long, limit: Int): List<RecentLiveEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: RecentLiveEntity)

    @Query("DELETE FROM recent_live WHERE profileId = :profileId AND streamId = :streamId")
    suspend fun delete(profileId: Long, streamId: String)

    @Query("DELETE FROM recent_live WHERE profileId = :profileId")
    suspend fun clear(profileId: Long)
}

@Dao
interface ContinueDao {
    @Query("SELECT * FROM continue_watching WHERE profileId = :profileId AND (positionMs > 0 OR completed = 1) ORDER BY updatedAt DESC LIMIT :limit")
    fun observe(profileId: Long, limit: Int): Flow<List<ContinueWatchingEntity>>

    @Query("SELECT * FROM continue_watching WHERE profileId = :profileId AND (positionMs > 0 OR completed = 1) ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun list(profileId: Long, limit: Int): List<ContinueWatchingEntity>

    @Query("SELECT * FROM continue_watching WHERE profileId = :profileId AND kind = :kind AND streamId = :streamId LIMIT 1")
    suspend fun find(profileId: Long, kind: String, streamId: String): ContinueWatchingEntity?

    @Query("SELECT * FROM continue_watching WHERE profileId = :profileId AND kind = 'movie' ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun recentMovies(profileId: Long, limit: Int): List<ContinueWatchingEntity>

    @Query("SELECT * FROM continue_watching WHERE profileId = :profileId AND kind = 'episode' AND seriesId = :seriesId ORDER BY updatedAt DESC LIMIT 1")
    suspend fun latestForSeries(profileId: Long, seriesId: String): ContinueWatchingEntity?

    @Query("SELECT * FROM continue_watching WHERE profileId = :profileId AND kind = 'episode' AND seriesId = :seriesId ORDER BY updatedAt DESC")
    suspend fun listForSeries(profileId: Long, seriesId: String): List<ContinueWatchingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: ContinueWatchingEntity)

    @Query("DELETE FROM continue_watching WHERE profileId = :profileId AND kind = :kind AND streamId = :streamId")
    suspend fun delete(profileId: Long, kind: String, streamId: String)

    @Query("DELETE FROM continue_watching WHERE profileId = :profileId")
    suspend fun clear(profileId: Long)
}

@Dao
interface EpgDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(items: List<EpgEntity>)

    @Query("DELETE FROM epg WHERE profileId = :profileId")
    suspend fun clear(profileId: Long)

    @Query("SELECT * FROM epg WHERE profileId = :profileId AND channelId = :channelId AND endUtc > :fromUtc ORDER BY startUtc ASC")
    suspend fun forChannel(profileId: Long, channelId: String, fromUtc: Long): List<EpgEntity>

    @Query("SELECT * FROM epg WHERE profileId = :profileId AND endUtc > :fromUtc AND startUtc < :toUtc ORDER BY startUtc ASC")
    suspend fun window(profileId: Long, fromUtc: Long, toUtc: Long): List<EpgEntity>

    @Query("SELECT * FROM epg WHERE profileId = :profileId AND endUtc > :fromUtc AND startUtc < :toUtc ORDER BY startUtc ASC")
    fun observeWindow(profileId: Long, fromUtc: Long, toUtc: Long): Flow<List<EpgEntity>>

    @Query("SELECT * FROM epg WHERE profileId = :profileId AND channelId = :channelId AND startUtc <= :atUtc AND endUtc > :atUtc ORDER BY startUtc DESC LIMIT 1")
    suspend fun at(profileId: Long, channelId: String, atUtc: Long): EpgEntity?

    @Query("SELECT * FROM epg WHERE profileId = :profileId AND channelId = :channelId AND startUtc > :atUtc ORDER BY startUtc ASC LIMIT 1")
    suspend fun next(profileId: Long, channelId: String, atUtc: Long): EpgEntity?

    @Query("SELECT * FROM epg WHERE profileId = :profileId AND (title LIKE '%' || :query || '%' OR desc LIKE '%' || :query || '%') AND endUtc > :nowUtc ORDER BY startUtc ASC LIMIT 200")
    suspend fun search(profileId: Long, query: String, nowUtc: Long): List<EpgEntity>

    @Query("SELECT COUNT(*) FROM epg WHERE profileId = :profileId")
    suspend fun count(profileId: Long): Int

    @Query("SELECT DISTINCT channelId FROM epg WHERE profileId = :profileId")
    suspend fun channelIds(profileId: Long): List<String>
}

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders WHERE profileId = :profileId ORDER BY startUtc ASC")
    fun observe(profileId: Long): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE profileId = :profileId ORDER BY startUtc ASC")
    suspend fun list(profileId: Long): List<ReminderEntity>

    @Query("SELECT * FROM reminders ORDER BY startUtc ASC")
    suspend fun all(): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE profileId = :profileId AND channelId = :channelId AND programTitle = :title AND startUtc = :startUtc LIMIT 1")
    suspend fun find(profileId: Long, channelId: String, title: String, startUtc: Long): ReminderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: ReminderEntity): Long

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM reminders WHERE profileId = :profileId")
    suspend fun clear(profileId: Long)
}

@Dao
interface SearchDao {
    @Query("SELECT * FROM search_history WHERE profileId = :profileId ORDER BY lastUsed DESC LIMIT 20")
    fun observe(profileId: Long): Flow<List<SearchHistoryEntity>>

    @Query("SELECT * FROM search_history WHERE profileId = :profileId AND query = :query LIMIT 1")
    suspend fun find(profileId: Long, query: String): SearchHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE profileId = :profileId AND query = :query")
    suspend fun delete(profileId: Long, query: String)

    @Query("DELETE FROM search_history WHERE profileId = :profileId")
    suspend fun clear(profileId: Long)
}

@Dao
interface TmdbDao {
    @Query("SELECT * FROM tmdb_cache WHERE cacheKey = :key LIMIT 1")
    suspend fun get(key: String): TmdbCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(item: TmdbCacheEntity)

    @Query("DELETE FROM tmdb_cache WHERE cacheKey LIKE :prefix || '%'")
    suspend fun clearPrefix(prefix: String)

    @Query("DELETE FROM tmdb_cache")
    suspend fun clearAll()
}

@Dao
interface MetaDao {
    @Query("SELECT value FROM meta WHERE key = :key LIMIT 1")
    suspend fun get(key: String): String?

    @Upsert
    suspend fun put(item: MetaEntity)
}

// ---------------------------------------------------------------------------
// Database
// ---------------------------------------------------------------------------

@Database(
    entities = [
        ProfileEntity::class, LiveCategoryEntity::class, LiveStreamEntity::class,
        MovieCategoryEntity::class, MovieStreamEntity::class,
        SeriesCategoryEntity::class, SeriesStreamEntity::class, EpisodeEntity::class,
        FavoriteEntity::class, RecentLiveEntity::class, ContinueWatchingEntity::class,
        EpgEntity::class, ReminderEntity::class, SearchHistoryEntity::class, MetaEntity::class,
        TmdbCacheEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
    abstract fun liveDao(): LiveDao
    abstract fun movieDao(): MovieDao
    abstract fun seriesDao(): SeriesDao
    abstract fun episodeDao(): EpisodeDao
    abstract fun favoriteDao(): FavoriteDao
    abstract fun recentLiveDao(): RecentLiveDao
    abstract fun continueDao(): ContinueDao
    abstract fun epgDao(): EpgDao
    abstract fun reminderDao(): ReminderDao
    abstract fun searchDao(): SearchDao
    abstract fun metaDao(): MetaDao
    abstract fun tmdbDao(): TmdbDao

    suspend fun clearContent(profileId: Long) {
        liveDao().clearStreams(profileId)
        liveDao().clearCategories(profileId)
        movieDao().clearStreams(profileId)
        movieDao().clearCategories(profileId)
        seriesDao().clearStreams(profileId)
        seriesDao().clearCategories(profileId)
        episodeDao().clearAll(profileId)
    }
}
