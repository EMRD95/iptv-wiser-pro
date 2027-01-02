package dev.openstream.tv.ui.live

import androidx.sqlite.db.SimpleSQLiteQuery
import dev.openstream.tv.data.db.AppDatabase
import dev.openstream.tv.data.db.CategoryCount
import dev.openstream.tv.data.db.LiveStreamEntity

/**
 * Pure SQLite-indexed EPG + Parental filter helper shared by LiveFragment, EpgActivity, and
 * PlayerActivity (including uniform random surfing and vertical scroll). Runs in constant O(1)
 * memory even on 50k+ channels:
 * - When XMLTV rows exist in `epg`, requires an actual matching program via `EXISTS(...)`.
 * - Before XMLTV has been synced, falls back to `epgChannelId != ''` so the filter stays useful.
 * - When [blockedCats] is non-null (parental control enabled), excludes `isAdult = 1`, categories
 *   flagged `restricted = 1` in `live_categories`, and any IDs in [blockedCats].
 */
object LiveEpgFilter {

    suspend fun requirePrograms(db: AppDatabase, profileId: Long, epgOnly: Boolean): Boolean? {
        if (!epgOnly) return null
        return db.liveDao().hasEpgData(profileId) > 0
    }

    suspend fun count(db: AppDatabase, profileId: Long, epgOnly: Boolean, blockedCats: List<String>? = null): Int {
        val dao = db.liveDao()
        val req = requirePrograms(db, profileId, epgOnly)
        return if (blockedCats != null) {
            when (req) {
                null -> dao.countFiltered(profileId, blockedCats)
                true -> dao.countWithEpgFiltered(profileId, blockedCats)
                false -> dao.countWithEpgIdFiltered(profileId, blockedCats)
            }
        } else {
            when (req) {
                null -> dao.count(profileId)
                true -> dao.countWithEpg(profileId)
                false -> dao.countWithEpgId(profileId)
            }
        }
    }

    suspend fun categoryCounts(db: AppDatabase, profileId: Long, epgOnly: Boolean, blockedCats: List<String>? = null): List<CategoryCount> {
        val dao = db.liveDao()
        val req = requirePrograms(db, profileId, epgOnly)
        return if (blockedCats != null) {
            when (req) {
                null -> dao.categoryCountsFiltered(profileId, blockedCats)
                true -> dao.categoryCountsWithEpgFiltered(profileId, blockedCats)
                false -> dao.categoryCountsWithEpgIdFiltered(profileId, blockedCats)
            }
        } else {
            when (req) {
                null -> dao.categoryCounts(profileId)
                true -> dao.categoryCountsWithEpg(profileId)
                false -> dao.categoryCountsWithEpgId(profileId)
            }
        }
    }

    suspend fun streams(db: AppDatabase, profileId: Long, categoryId: String, epgOnly: Boolean, blockedCats: List<String>? = null): List<LiveStreamEntity> {
        val dao = db.liveDao()
        val req = requirePrograms(db, profileId, epgOnly)
        return if (blockedCats != null) {
            when (req) {
                null -> dao.streamsFiltered(profileId, categoryId, blockedCats)
                true -> dao.streamsWithEpgFiltered(profileId, categoryId, blockedCats)
                false -> dao.streamsWithEpgIdFiltered(profileId, categoryId, blockedCats)
            }
        } else {
            when (req) {
                null -> dao.streams(profileId, categoryId)
                true -> dao.streamsWithEpg(profileId, categoryId)
                false -> dao.streamsWithEpgId(profileId, categoryId)
            }
        }
    }

    const val SORT_DEFAULT = "default"
    const val SORT_NAME = "name"
    const val SORT_NUMBER = "number"

    private fun normalizeSort(sort: String): String = when (sort) {
        SORT_NAME, SORT_NUMBER -> sort
        else -> SORT_DEFAULT
    }

    private fun orderByClause(sort: String): String = when (normalizeSort(sort)) {
        SORT_NAME -> "s.name COLLATE NOCASE ASC, s.position ASC"
        SORT_NUMBER -> "CASE WHEN s.num > 0 THEN s.num ELSE 2147483647 END ASC, s.name COLLATE NOCASE ASC"
        else -> "s.position ASC, s.name COLLATE NOCASE ASC"
    }

    private fun buildSortedQuery(
        profileId: Long,
        categoryId: String?,
        searchQuery: String?,
        limit: Int,
        offset: Int,
        req: Boolean?,
        blockedCats: List<String>?,
        sort: String
    ): SimpleSQLiteQuery {
        val args = ArrayList<Any>()
        val sql = StringBuilder("SELECT s.* FROM live_streams s WHERE s.profileId = ?")
        args.add(profileId)
        if (!categoryId.isNullOrEmpty()) {
            sql.append(" AND s.categoryId = ?")
            args.add(categoryId)
        }
        if (!searchQuery.isNullOrEmpty()) {
            sql.append(" AND s.name LIKE '%' || ? || '%'")
            args.add(searchQuery)
        }
        if (blockedCats != null) {
            sql.append(" AND s.isAdult = 0")
            if (blockedCats.isNotEmpty()) {
                sql.append(" AND s.categoryId NOT IN (")
                sql.append(blockedCats.joinToString(",") { "?" })
                sql.append(')')
                args.addAll(blockedCats)
            }
            sql.append(" AND NOT EXISTS (SELECT 1 FROM live_categories pc WHERE pc.profileId = s.profileId AND pc.categoryId = s.categoryId AND pc.restricted = 1)")
        }
        when (req) {
            true -> sql.append(" AND s.epgChannelId != '' AND EXISTS (SELECT 1 FROM epg e WHERE e.profileId = s.profileId AND e.channelId = s.epgChannelId)")
            false -> sql.append(" AND s.epgChannelId != ''")
            null -> Unit
        }
        sql.append(" ORDER BY ").append(orderByClause(sort))
        sql.append(" LIMIT ? OFFSET ?")
        args.add(limit)
        args.add(offset)
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }

    suspend fun streamsPage(
        db: AppDatabase,
        profileId: Long,
        categoryId: String,
        limit: Int,
        offset: Int,
        epgOnly: Boolean,
        blockedCats: List<String>? = null,
        sort: String = SORT_DEFAULT
    ): List<LiveStreamEntity> {
        val dao = db.liveDao()
        val req = requirePrograms(db, profileId, epgOnly)
        if (normalizeSort(sort) != SORT_DEFAULT) {
            return dao.streamsRaw(buildSortedQuery(profileId, categoryId, null, limit, offset, req, blockedCats, sort))
        }
        return if (blockedCats != null) {
            when (req) {
                null -> dao.streamsPageFiltered(profileId, categoryId, limit, offset, blockedCats)
                true -> dao.streamsPageWithEpgFiltered(profileId, categoryId, limit, offset, blockedCats)
                false -> dao.streamsPageWithEpgIdFiltered(profileId, categoryId, limit, offset, blockedCats)
            }
        } else {
            when (req) {
                null -> dao.streamsPage(profileId, categoryId, limit, offset)
                true -> dao.streamsPageWithEpg(profileId, categoryId, limit, offset)
                false -> dao.streamsPageWithEpgId(profileId, categoryId, limit, offset)
            }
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

    suspend fun search(
        db: AppDatabase,
        profileId: Long,
        query: String,
        epgOnly: Boolean,
        blockedCats: List<String>? = null,
        sort: String = SORT_DEFAULT
    ): List<LiveStreamEntity> {
        val dao = db.liveDao()
        val req = requirePrograms(db, profileId, epgOnly)
        if (normalizeSort(sort) != SORT_DEFAULT) {
            return dao.streamsRaw(buildSortedQuery(profileId, null, query, 250, 0, req, blockedCats, sort))
        }
        return if (blockedCats != null) {
            when (req) {
                null -> dao.searchFiltered(profileId, query, blockedCats)
                true -> dao.searchWithEpgFiltered(profileId, query, blockedCats)
                false -> dao.searchWithEpgIdFiltered(profileId, query, blockedCats)
            }
        } else {
            when (req) {
                null -> dao.search(profileId, query)
                true -> dao.searchWithEpg(profileId, query)
                false -> dao.searchWithEpgId(profileId, query)
            }
        }
    }

    suspend fun streamAtOffset(db: AppDatabase, profileId: Long, offset: Int, epgOnly: Boolean, blockedCats: List<String>? = null): LiveStreamEntity? {
        val dao = db.liveDao()
        val req = requirePrograms(db, profileId, epgOnly)
        return if (blockedCats != null) {
            when (req) {
                null -> dao.streamAtOffsetFiltered(profileId, offset, blockedCats)
                true -> dao.streamAtOffsetWithEpgFiltered(profileId, offset, blockedCats)
                false -> dao.streamAtOffsetWithEpgIdFiltered(profileId, offset, blockedCats)
            }
        } else {
            when (req) {
                null -> dao.streamAtOffset(profileId, offset)
                true -> dao.streamAtOffsetWithEpg(profileId, offset)
                false -> dao.streamAtOffsetWithEpgId(profileId, offset)
            }
        }
    }

    suspend fun streamOffset(db: AppDatabase, profileId: Long, stream: LiveStreamEntity, epgOnly: Boolean, blockedCats: List<String>? = null): Int {
        if (stream.id <= 0L) return 0
        val dao = db.liveDao()
        val req = requirePrograms(db, profileId, epgOnly)
        return if (blockedCats != null) {
            when (req) {
                null -> dao.streamOffsetFiltered(profileId, stream.id, blockedCats)
                true -> dao.streamOffsetWithEpgFiltered(profileId, stream.id, blockedCats)
                false -> dao.streamOffsetWithEpgIdFiltered(profileId, stream.id, blockedCats)
            }
        } else {
            when (req) {
                null -> dao.streamOffset(profileId, stream.id)
                true -> dao.streamOffsetWithEpg(profileId, stream.id)
                false -> dao.streamOffsetWithEpgId(profileId, stream.id)
            }
        }
    }

    suspend fun randomStream(db: AppDatabase, profileId: Long, epgOnly: Boolean, blockedCats: List<String>? = null): LiveStreamEntity? {
        val dao = db.liveDao()
        val req = requirePrograms(db, profileId, epgOnly)
        return if (blockedCats != null) {
            when (req) {
                null -> dao.randomStreamFiltered(profileId, blockedCats)
                true -> dao.randomStreamWithEpgFiltered(profileId, blockedCats)
                false -> dao.randomStreamWithEpgIdFiltered(profileId, blockedCats)
            }
        } else {
            when (req) {
                null -> dao.randomStream(profileId)
                true -> dao.randomStreamWithEpg(profileId)
                false -> dao.randomStreamWithEpgId(profileId)
            }
        }
    }

    suspend fun randomStreamInCategory(
        db: AppDatabase,
        profileId: Long,
        categoryId: String,
        epgOnly: Boolean,
        blockedCats: List<String>? = null
    ): LiveStreamEntity? {
        val dao = db.liveDao()
        val req = requirePrograms(db, profileId, epgOnly)
        return if (blockedCats != null) {
            when (req) {
                null -> dao.randomStreamInCategoryFiltered(profileId, categoryId, blockedCats)
                true -> dao.randomStreamInCategoryWithEpgFiltered(profileId, categoryId, blockedCats)
                false -> dao.randomStreamInCategoryWithEpgIdFiltered(profileId, categoryId, blockedCats)
            }
        } else {
            when (req) {
                null -> dao.randomStreamInCategory(profileId, categoryId)
                true -> dao.randomStreamInCategoryWithEpg(profileId, categoryId)
                false -> dao.randomStreamInCategoryWithEpgId(profileId, categoryId)
            }
        }
    }
}
