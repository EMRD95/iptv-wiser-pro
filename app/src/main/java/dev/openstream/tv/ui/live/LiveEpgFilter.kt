package dev.openstream.tv.ui.live

import dev.openstream.tv.data.db.AppDatabase
import dev.openstream.tv.data.db.CategoryCount
import dev.openstream.tv.data.db.LiveStreamEntity

/**
 * Pure SQLite-indexed EPG filter helper shared by LiveFragment and PlayerActivity (including
 * uniform random surfing and vertical scroll). Runs in constant O(1) memory even on 50k+ channels:
 * - When XMLTV rows exist in `epg`, requires an actual matching program via `EXISTS(...)`.
 * - Before XMLTV has been synced, falls back to `epgChannelId != ''` so the filter stays useful.
 */
object LiveEpgFilter {

    suspend fun requirePrograms(db: AppDatabase, profileId: Long, epgOnly: Boolean): Boolean? {
        if (!epgOnly) return null
        return db.liveDao().hasEpgData(profileId) > 0
    }

    suspend fun count(db: AppDatabase, profileId: Long, epgOnly: Boolean): Int {
        val dao = db.liveDao()
        return when (requirePrograms(db, profileId, epgOnly)) {
            null -> dao.count(profileId)
            true -> dao.countWithEpg(profileId)
            false -> dao.countWithEpgId(profileId)
        }
    }

    suspend fun categoryCounts(db: AppDatabase, profileId: Long, epgOnly: Boolean): List<CategoryCount> {
        val dao = db.liveDao()
        return when (requirePrograms(db, profileId, epgOnly)) {
            null -> dao.categoryCounts(profileId)
            true -> dao.categoryCountsWithEpg(profileId)
            false -> dao.categoryCountsWithEpgId(profileId)
        }
    }

    suspend fun streams(db: AppDatabase, profileId: Long, categoryId: String, epgOnly: Boolean): List<LiveStreamEntity> {
        val dao = db.liveDao()
        return when (requirePrograms(db, profileId, epgOnly)) {
            null -> dao.streams(profileId, categoryId)
            true -> dao.streamsWithEpg(profileId, categoryId)
            false -> dao.streamsWithEpgId(profileId, categoryId)
        }
    }

    suspend fun streamsPage(
        db: AppDatabase,
        profileId: Long,
        categoryId: String,
        limit: Int,
        offset: Int,
        epgOnly: Boolean
    ): List<LiveStreamEntity> {
        val dao = db.liveDao()
        return when (requirePrograms(db, profileId, epgOnly)) {
            null -> dao.streamsPage(profileId, categoryId, limit, offset)
            true -> dao.streamsPageWithEpg(profileId, categoryId, limit, offset)
            false -> dao.streamsPageWithEpgId(profileId, categoryId, limit, offset)
        }
    }

    suspend fun streamsSortedByCategoryPage(
        db: AppDatabase,
        profileId: Long,
        limit: Int,
        offset: Int,
        epgOnly: Boolean
    ): List<LiveStreamEntity> {
        val dao = db.liveDao()
        return when (requirePrograms(db, profileId, epgOnly)) {
            null -> dao.streamsSortedByCategoryPage(profileId, limit, offset)
            true -> dao.streamsSortedByCategoryPageWithEpg(profileId, limit, offset)
            false -> dao.streamsSortedByCategoryPageWithEpgId(profileId, limit, offset)
        }
    }

    suspend fun search(db: AppDatabase, profileId: Long, query: String, epgOnly: Boolean): List<LiveStreamEntity> {
        val dao = db.liveDao()
        return when (requirePrograms(db, profileId, epgOnly)) {
            null -> dao.search(profileId, query)
            true -> dao.searchWithEpg(profileId, query)
            false -> dao.searchWithEpgId(profileId, query)
        }
    }

    suspend fun streamAtOffset(db: AppDatabase, profileId: Long, offset: Int, epgOnly: Boolean): LiveStreamEntity? {
        val dao = db.liveDao()
        return when (requirePrograms(db, profileId, epgOnly)) {
            null -> dao.streamAtOffset(profileId, offset)
            true -> dao.streamAtOffsetWithEpg(profileId, offset)
            false -> dao.streamAtOffsetWithEpgId(profileId, offset)
        }
    }

    suspend fun streamOffset(db: AppDatabase, profileId: Long, stream: LiveStreamEntity, epgOnly: Boolean): Int {
        if (stream.id <= 0L) return 0
        val dao = db.liveDao()
        return when (requirePrograms(db, profileId, epgOnly)) {
            null -> dao.streamOffset(profileId, stream.id)
            true -> dao.streamOffsetWithEpg(profileId, stream.id)
            false -> dao.streamOffsetWithEpgId(profileId, stream.id)
        }
    }

    suspend fun randomStream(db: AppDatabase, profileId: Long, epgOnly: Boolean): LiveStreamEntity? {
        val dao = db.liveDao()
        return when (requirePrograms(db, profileId, epgOnly)) {
            null -> dao.randomStream(profileId)
            true -> dao.randomStreamWithEpg(profileId)
            false -> dao.randomStreamWithEpgId(profileId)
        }
    }

    suspend fun randomStreamInCategory(
        db: AppDatabase,
        profileId: Long,
        categoryId: String,
        epgOnly: Boolean
    ): LiveStreamEntity? {
        val dao = db.liveDao()
        return when (requirePrograms(db, profileId, epgOnly)) {
            null -> dao.randomStreamInCategory(profileId, categoryId)
            true -> dao.randomStreamInCategoryWithEpg(profileId, categoryId)
            false -> dao.randomStreamInCategoryWithEpgId(profileId, categoryId)
        }
    }
}
