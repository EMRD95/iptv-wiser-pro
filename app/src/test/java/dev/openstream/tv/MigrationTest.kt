package dev.openstream.tv

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import dev.openstream.tv.data.db.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MigrationTest {

    @Test
    fun migration2To3PreservesProfilesFavoritesAndStreams() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbName = "migration_2_3_test.db"
        ctx.deleteDatabase(dbName)

        // Create a real v2 SQLite database with user profile, category, stream, favorite, and recent rows.
        val callback = object : SupportSQLiteOpenHelper.Callback(2) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `profiles` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, " +
                        "`serverUrl` TEXT NOT NULL, `username` TEXT NOT NULL, `password` TEXT NOT NULL, `m3uUrl` TEXT NOT NULL, " +
                        "`epgUrl` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `status` TEXT NOT NULL, " +
                        "`expDate` INTEGER NOT NULL, `isTrial` INTEGER NOT NULL, `activeCons` TEXT NOT NULL, " +
                        "`maxConnections` TEXT NOT NULL, `allowedFormats` TEXT NOT NULL, `lastSyncAt` INTEGER NOT NULL, " +
                        "`serverTimezone` TEXT NOT NULL, `userAgent` TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `live_categories` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, " +
                        "`categoryId` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                        "`hidden` INTEGER NOT NULL, `restricted` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_live_categories_profileId_categoryId` ON `live_categories` (`profileId`, `categoryId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `live_streams` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, " +
                        "`streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, " +
                        "`epgChannelId` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `num` INTEGER NOT NULL, " +
                        "`tvArchive` INTEGER NOT NULL, `tvArchiveDuration` INTEGER NOT NULL, `added` TEXT NOT NULL, " +
                        "`url` TEXT NOT NULL, `isAdult` INTEGER NOT NULL, `position` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_categoryId_streamId` ON `live_streams` (`profileId`, `categoryId`, `streamId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_name` ON `live_streams` (`profileId`, `name`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `favorites` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, " +
                        "`kind` TEXT NOT NULL, `streamId` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`icon` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_favorites_profileId_kind_streamId` ON `favorites` (`profileId`, `kind`, `streamId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recent_live` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, " +
                        "`streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, " +
                        "`categoryId` TEXT NOT NULL, `watchedAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_recent_live_profileId_streamId` ON `recent_live` (`profileId`, `streamId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `movie_categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `categoryId` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, `restricted` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_movie_categories_profileId_categoryId` ON `movie_categories` (`profileId`, `categoryId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `movie_streams` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `containerExtension` TEXT NOT NULL, `rating` TEXT NOT NULL, `added` TEXT NOT NULL, `tmdbId` TEXT NOT NULL, `num` INTEGER NOT NULL, `url` TEXT NOT NULL, `isAdult` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_categoryId_streamId` ON `movie_streams` (`profileId`, `categoryId`, `streamId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_name` ON `movie_streams` (`profileId`, `name`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `series_categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `categoryId` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, `restricted` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_categories_profileId_categoryId` ON `series_categories` (`profileId`, `categoryId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `series_streams` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `seriesId` TEXT NOT NULL, `name` TEXT NOT NULL, `cover` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `plot` TEXT NOT NULL, `cast` TEXT NOT NULL, `director` TEXT NOT NULL, `genre` TEXT NOT NULL, `releaseDate` TEXT NOT NULL, `lastModified` TEXT NOT NULL, `rating` TEXT NOT NULL, `backdrop` TEXT NOT NULL, `youtubeTrailer` TEXT NOT NULL, `episodeRunTime` TEXT NOT NULL, `tmdbId` TEXT NOT NULL, `num` INTEGER NOT NULL, `url` TEXT NOT NULL, `isAdult` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_categoryId_seriesId` ON `series_streams` (`profileId`, `categoryId`, `seriesId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_name` ON `series_streams` (`profileId`, `name`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `episodes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `seriesId` TEXT NOT NULL, `season` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `episodeId` TEXT NOT NULL, `title` TEXT NOT NULL, `containerExtension` TEXT NOT NULL, `durationSecs` INTEGER NOT NULL, `plot` TEXT NOT NULL, `icon` TEXT NOT NULL, `rating` TEXT NOT NULL, `url` TEXT NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_profileId_seriesId_season_episode` ON `episodes` (`profileId`, `seriesId`, `season`, `episode`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `continue_watching` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `kind` TEXT NOT NULL, `streamId` TEXT NOT NULL, `seriesId` TEXT NOT NULL, `season` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `title` TEXT NOT NULL, `subtitle` TEXT NOT NULL, `poster` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `containerExtension` TEXT NOT NULL, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_continue_watching_profileId_kind_streamId` ON `continue_watching` (`profileId`, `kind`, `streamId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `epg` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `channelId` TEXT NOT NULL, `title` TEXT NOT NULL, `desc` TEXT NOT NULL, `startUtc` INTEGER NOT NULL, `endUtc` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_profileId_channelId_startUtc` ON `epg` (`profileId`, `channelId`, `startUtc`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `reminders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `channelId` TEXT NOT NULL, `streamId` TEXT NOT NULL, `channelName` TEXT NOT NULL, `programTitle` TEXT NOT NULL, `startUtc` INTEGER NOT NULL, `minutesBefore` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `triggered` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `search_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `query` TEXT NOT NULL, `lastUsed` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_search_history_profileId_query` ON `search_history` (`profileId`, `query`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `meta` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `tmdb_cache` (`cacheKey` TEXT NOT NULL, `json` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`cacheKey`))")

                db.execSQL(
                    "INSERT INTO `profiles` (`id`,`name`,`type`,`serverUrl`,`username`,`password`,`m3uUrl`,`epgUrl`,`createdAt`,`status`,`expDate`,`isTrial`,`activeCons`,`maxConnections`,`allowedFormats`,`lastSyncAt`,`serverTimezone`,`userAgent`) " +
                        "VALUES (1,'My Provider','m3u','','','','http://example.com/list.m3u','',1000,'Active',0,0,'0','1','m3u8,ts',5000,'UTC','')"
                )
                db.execSQL("INSERT INTO `live_categories` (`profileId`,`categoryId`,`name`,`position`,`hidden`,`restricted`) VALUES (1,'cat1','News',0,1,0)")
                db.execSQL("INSERT INTO `live_streams` (`profileId`,`streamId`,`name`,`icon`,`epgChannelId`,`categoryId`,`num`,`tvArchive`,`tvArchiveDuration`,`added`,`url`,`isAdult`,`position`) VALUES (1,'s1','Channel One','','epg1','cat1',1,0,0,'','http://example.com/ch1.ts',0,0)")
                db.execSQL("INSERT INTO `favorites` (`profileId`,`kind`,`streamId`,`name`,`icon`,`categoryId`,`addedAt`) VALUES (1,'live','s1','Channel One','','cat1',2000)")
                db.execSQL("INSERT INTO `recent_live` (`profileId`,`streamId`,`name`,`icon`,`categoryId`,`watchedAt`) VALUES (1,'s1','Channel One','','cat1',3000)")
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(dbName).callback(callback).build()
        )
        helper.writableDatabase.close()

        // Reopen with Room v5 using all production migrations.
        val db = Room.databaseBuilder(ctx, AppDatabase::class.java, dbName)
            .addMigrations(AppContainer.MIGRATION_1_2, AppContainer.MIGRATION_2_3, AppContainer.MIGRATION_3_4, AppContainer.MIGRATION_4_5)
            .allowMainThreadQueries()
            .build()
        try {
            val profile = db.profileDao().byId(1L)
            assertEquals("My Provider", profile?.name)
            assertEquals("http://example.com/list.m3u", profile?.m3uUrl)
            assertEquals(5000L, profile?.lastSyncAt)

            val cats = db.liveDao().categories(1L)
            assertEquals(1, cats.size)
            assertTrue(cats[0].hidden)

            val stream = db.liveDao().byStreamId(1L, "s1")
            assertEquals("Channel One", stream?.name)
            assertEquals("", stream?.drmType)
            assertEquals("", stream?.drmKey)
            assertEquals("", stream?.manifestType)
            assertEquals("", stream?.userAgent)
            assertEquals("", stream?.referer)

            assertEquals(1, db.favoriteDao().isFavorite(1L, "live", "s1"))
        } finally {
            db.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun migration3To4AddsCompletedColumnToContinueWatching() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbName = "migration_3_4_test.db"
        ctx.deleteDatabase(dbName)

        val callback = object : SupportSQLiteOpenHelper.Callback(3) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `profiles` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, " +
                        "`serverUrl` TEXT NOT NULL, `username` TEXT NOT NULL, `password` TEXT NOT NULL, `m3uUrl` TEXT NOT NULL, " +
                        "`epgUrl` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `status` TEXT NOT NULL, " +
                        "`expDate` INTEGER NOT NULL, `isTrial` INTEGER NOT NULL, `activeCons` TEXT NOT NULL, " +
                        "`maxConnections` TEXT NOT NULL, `allowedFormats` TEXT NOT NULL, `lastSyncAt` INTEGER NOT NULL, " +
                        "`serverTimezone` TEXT NOT NULL, `userAgent` TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `live_categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `categoryId` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, `restricted` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_live_categories_profileId_categoryId` ON `live_categories` (`profileId`, `categoryId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `live_streams` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `epgChannelId` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `num` INTEGER NOT NULL, `tvArchive` INTEGER NOT NULL, `tvArchiveDuration` INTEGER NOT NULL, `added` TEXT NOT NULL, `url` TEXT NOT NULL, `isAdult` INTEGER NOT NULL, `position` INTEGER NOT NULL, `drmType` TEXT NOT NULL, `drmKey` TEXT NOT NULL, `manifestType` TEXT NOT NULL, `userAgent` TEXT NOT NULL, `referer` TEXT NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_categoryId_streamId` ON `live_streams` (`profileId`, `categoryId`, `streamId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_name` ON `live_streams` (`profileId`, `name`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `favorites` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `kind` TEXT NOT NULL, `streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_favorites_profileId_kind_streamId` ON `favorites` (`profileId`, `kind`, `streamId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recent_live` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `watchedAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_recent_live_profileId_streamId` ON `recent_live` (`profileId`, `streamId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `movie_categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `categoryId` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, `restricted` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_movie_categories_profileId_categoryId` ON `movie_categories` (`profileId`, `categoryId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `movie_streams` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `containerExtension` TEXT NOT NULL, `rating` TEXT NOT NULL, `added` TEXT NOT NULL, `tmdbId` TEXT NOT NULL, `num` INTEGER NOT NULL, `url` TEXT NOT NULL, `isAdult` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_categoryId_streamId` ON `movie_streams` (`profileId`, `categoryId`, `streamId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_name` ON `movie_streams` (`profileId`, `name`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `series_categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `categoryId` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, `restricted` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_categories_profileId_categoryId` ON `series_categories` (`profileId`, `categoryId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `series_streams` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `seriesId` TEXT NOT NULL, `name` TEXT NOT NULL, `cover` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `plot` TEXT NOT NULL, `cast` TEXT NOT NULL, `director` TEXT NOT NULL, `genre` TEXT NOT NULL, `releaseDate` TEXT NOT NULL, `lastModified` TEXT NOT NULL, `rating` TEXT NOT NULL, `backdrop` TEXT NOT NULL, `youtubeTrailer` TEXT NOT NULL, `episodeRunTime` TEXT NOT NULL, `tmdbId` TEXT NOT NULL, `num` INTEGER NOT NULL, `url` TEXT NOT NULL, `isAdult` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_categoryId_seriesId` ON `series_streams` (`profileId`, `categoryId`, `seriesId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_name` ON `series_streams` (`profileId`, `name`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `episodes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `seriesId` TEXT NOT NULL, `season` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `episodeId` TEXT NOT NULL, `title` TEXT NOT NULL, `containerExtension` TEXT NOT NULL, `durationSecs` INTEGER NOT NULL, `plot` TEXT NOT NULL, `icon` TEXT NOT NULL, `rating` TEXT NOT NULL, `url` TEXT NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_profileId_seriesId_season_episode` ON `episodes` (`profileId`, `seriesId`, `season`, `episode`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `continue_watching` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `kind` TEXT NOT NULL, `streamId` TEXT NOT NULL, `seriesId` TEXT NOT NULL, `season` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `title` TEXT NOT NULL, `subtitle` TEXT NOT NULL, `poster` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `containerExtension` TEXT NOT NULL, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_continue_watching_profileId_kind_streamId` ON `continue_watching` (`profileId`, `kind`, `streamId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `epg` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `channelId` TEXT NOT NULL, `title` TEXT NOT NULL, `desc` TEXT NOT NULL, `startUtc` INTEGER NOT NULL, `endUtc` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_profileId_channelId_startUtc` ON `epg` (`profileId`, `channelId`, `startUtc`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `reminders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `channelId` TEXT NOT NULL, `streamId` TEXT NOT NULL, `channelName` TEXT NOT NULL, `programTitle` TEXT NOT NULL, `startUtc` INTEGER NOT NULL, `minutesBefore` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `triggered` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `search_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `query` TEXT NOT NULL, `lastUsed` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_search_history_profileId_query` ON `search_history` (`profileId`, `query`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `meta` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `tmdb_cache` (`cacheKey` TEXT NOT NULL, `json` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`cacheKey`))")

                db.execSQL(
                    "INSERT INTO `continue_watching` (`profileId`,`kind`,`streamId`,`seriesId`,`season`,`episode`,`title`,`subtitle`,`poster`,`categoryId`,`containerExtension`,`positionMs`,`durationMs`,`updatedAt`) " +
                        "VALUES (1,'episode','ep2','ser1',1,2,'Second','My Show','','','mp4',120000,2400000,9000)"
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(dbName).callback(callback).build()
        )
        helper.writableDatabase.close()

        val db = Room.databaseBuilder(ctx, AppDatabase::class.java, dbName)
            .addMigrations(AppContainer.MIGRATION_1_2, AppContainer.MIGRATION_2_3, AppContainer.MIGRATION_3_4, AppContainer.MIGRATION_4_5)
            .allowMainThreadQueries()
            .build()
        try {
            val saved = db.continueDao().find(1L, "episode", "ep2")
            assertEquals("ser1", saved?.seriesId)
            assertEquals(120000L, saved?.positionMs)
            assertEquals(false, saved?.completed)

            val list = db.continueDao().listForSeries(1L, "ser1")
            assertEquals(1, list.size)
            assertEquals("ep2", list[0].streamId)
        } finally {
            db.close()
            ctx.deleteDatabase(dbName)
        }
    }

    @Test
    fun migration4To5AddsLookupAndRecentIndexesAndPreservesData() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dbName = "migration_4_5_test.db"
        ctx.deleteDatabase(dbName)

        val callback = object : SupportSQLiteOpenHelper.Callback(4) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `profiles` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `serverUrl` TEXT NOT NULL, `username` TEXT NOT NULL, `password` TEXT NOT NULL, `m3uUrl` TEXT NOT NULL, `epgUrl` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `status` TEXT NOT NULL, `expDate` INTEGER NOT NULL, `isTrial` INTEGER NOT NULL, `activeCons` TEXT NOT NULL, `maxConnections` TEXT NOT NULL, `allowedFormats` TEXT NOT NULL, `lastSyncAt` INTEGER NOT NULL, `serverTimezone` TEXT NOT NULL, `userAgent` TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `live_categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `categoryId` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, `restricted` INTEGER NOT NULL)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_live_categories_profileId_categoryId` ON `live_categories` (`profileId`, `categoryId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `live_streams` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `epgChannelId` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `num` INTEGER NOT NULL, `tvArchive` INTEGER NOT NULL, `tvArchiveDuration` INTEGER NOT NULL, `added` TEXT NOT NULL, `url` TEXT NOT NULL, `isAdult` INTEGER NOT NULL, `position` INTEGER NOT NULL, `drmType` TEXT NOT NULL, `drmKey` TEXT NOT NULL, `manifestType` TEXT NOT NULL, `userAgent` TEXT NOT NULL, `referer` TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_categoryId_streamId` ON `live_streams` (`profileId`, `categoryId`, `streamId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_name` ON `live_streams` (`profileId`, `name`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `favorites` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `kind` TEXT NOT NULL, `streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `addedAt` INTEGER NOT NULL)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_favorites_profileId_kind_streamId` ON `favorites` (`profileId`, `kind`, `streamId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `recent_live` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `watchedAt` INTEGER NOT NULL)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_recent_live_profileId_streamId` ON `recent_live` (`profileId`, `streamId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `movie_categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `categoryId` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, `restricted` INTEGER NOT NULL)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_movie_categories_profileId_categoryId` ON `movie_categories` (`profileId`, `categoryId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `movie_streams` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `streamId` TEXT NOT NULL, `name` TEXT NOT NULL, `icon` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `containerExtension` TEXT NOT NULL, `rating` TEXT NOT NULL, `added` TEXT NOT NULL, `tmdbId` TEXT NOT NULL, `num` INTEGER NOT NULL, `url` TEXT NOT NULL, `isAdult` INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_categoryId_streamId` ON `movie_streams` (`profileId`, `categoryId`, `streamId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_name` ON `movie_streams` (`profileId`, `name`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `series_categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `categoryId` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, `restricted` INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_categories_profileId_categoryId` ON `series_categories` (`profileId`, `categoryId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `series_streams` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `seriesId` TEXT NOT NULL, `name` TEXT NOT NULL, `cover` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `plot` TEXT NOT NULL, `cast` TEXT NOT NULL, `director` TEXT NOT NULL, `genre` TEXT NOT NULL, `releaseDate` TEXT NOT NULL, `lastModified` TEXT NOT NULL, `rating` TEXT NOT NULL, `backdrop` TEXT NOT NULL, `youtubeTrailer` TEXT NOT NULL, `episodeRunTime` TEXT NOT NULL, `tmdbId` TEXT NOT NULL, `num` INTEGER NOT NULL, `url` TEXT NOT NULL, `isAdult` INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_categoryId_seriesId` ON `series_streams` (`profileId`, `categoryId`, `seriesId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_name` ON `series_streams` (`profileId`, `name`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `episodes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `seriesId` TEXT NOT NULL, `season` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `episodeId` TEXT NOT NULL, `title` TEXT NOT NULL, `containerExtension` TEXT NOT NULL, `durationSecs` INTEGER NOT NULL, `plot` TEXT NOT NULL, `icon` TEXT NOT NULL, `rating` TEXT NOT NULL, `url` TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_profileId_seriesId_season_episode` ON `episodes` (`profileId`, `seriesId`, `season`, `episode`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `continue_watching` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `kind` TEXT NOT NULL, `streamId` TEXT NOT NULL, `seriesId` TEXT NOT NULL, `season` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `title` TEXT NOT NULL, `subtitle` TEXT NOT NULL, `poster` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `containerExtension` TEXT NOT NULL, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `completed` INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_continue_watching_profileId_kind_streamId` ON `continue_watching` (`profileId`, `kind`, `streamId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `epg` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `channelId` TEXT NOT NULL, `title` TEXT NOT NULL, `desc` TEXT NOT NULL, `startUtc` INTEGER NOT NULL, `endUtc` INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_profileId_channelId_startUtc` ON `epg` (`profileId`, `channelId`, `startUtc`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `reminders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `channelId` TEXT NOT NULL, `streamId` TEXT NOT NULL, `channelName` TEXT NOT NULL, `programTitle` TEXT NOT NULL, `startUtc` INTEGER NOT NULL, `minutesBefore` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `triggered` INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `search_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `profileId` INTEGER NOT NULL, `query` TEXT NOT NULL, `lastUsed` INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_search_history_profileId_query` ON `search_history` (`profileId`, `query`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `meta` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `tmdb_cache` (`cacheKey` TEXT NOT NULL, `json` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`cacheKey`))")
                db.execSQL("INSERT INTO `movie_streams` (`profileId`,`streamId`,`name`,`icon`,`categoryId`,`containerExtension`,`rating`,`added`,`tmdbId`,`num`,`url`,`isAdult`) VALUES (1,'m1','Film','','mc1','mp4','7.0','12345','',1,'',0)")
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(dbName).callback(callback).build()
        )
        helper.writableDatabase.close()

        val db = Room.databaseBuilder(ctx, AppDatabase::class.java, dbName)
            .addMigrations(AppContainer.MIGRATION_1_2, AppContainer.MIGRATION_2_3, AppContainer.MIGRATION_3_4, AppContainer.MIGRATION_4_5)
            .allowMainThreadQueries()
            .build()
        try {
            assertEquals("Film", db.movieDao().byStreamId(1L, "m1")?.name)
            val idxNames = HashSet<String>()
            db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type='index'").use { cur ->
                while (cur.moveToNext()) idxNames.add(cur.getString(0))
            }
            assertTrue(idxNames.contains("index_live_streams_profileId_streamId"))
            assertTrue(idxNames.contains("index_movie_streams_profileId_streamId"))
            assertTrue(idxNames.contains("index_movie_streams_profileId_added_id"))
            assertTrue(idxNames.contains("index_series_streams_profileId_seriesId"))
            assertTrue(idxNames.contains("index_series_streams_profileId_lastModified_id"))
        } finally {
            db.close()
            ctx.deleteDatabase(dbName)
        }
    }
}
