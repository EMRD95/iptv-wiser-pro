package dev.openstream.tv

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.work.Configuration
import dev.openstream.tv.data.db.AppDatabase
import dev.openstream.tv.data.prefs.AppPrefs
import dev.openstream.tv.data.repo.ContentRepository
import dev.openstream.tv.data.repo.TmdbRepository
import dev.openstream.tv.notifications.NotificationHelper
import dev.openstream.tv.work.BackgroundRefresh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    val prefs = AppPrefs(context)
    val db: AppDatabase = Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "openstream.db")
        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
        .build()
    val repo = ContentRepository(context.applicationContext, db, prefs)
    val tmdb: TmdbRepository by lazy { TmdbRepository(context.applicationContext, db, prefs) }

    internal companion object {
        /** v2 adds the TMDB response cache. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `tmdb_cache` (" +
                        "`cacheKey` TEXT NOT NULL, `json` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`cacheKey`))"
                )
            }
        }

        /** v3 adds optional #KODIPROP DRM and HTTP header fields to live_streams. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `live_streams` ADD COLUMN `drmType` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `live_streams` ADD COLUMN `drmKey` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `live_streams` ADD COLUMN `manifestType` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `live_streams` ADD COLUMN `userAgent` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `live_streams` ADD COLUMN `referer` TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v4 adds persistent completion tracking to continue_watching. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `continue_watching` ADD COLUMN `completed` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v5 adds stream lookup and recent-sort indexes so parental filtering and Home avoid full table scans. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_live_streams_profileId_streamId` ON `live_streams` (`profileId`, `streamId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_streamId` ON `movie_streams` (`profileId`, `streamId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_streams_profileId_added_id` ON `movie_streams` (`profileId`, `added`, `id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_seriesId` ON `series_streams` (`profileId`, `seriesId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_streams_profileId_lastModified_id` ON `series_streams` (`profileId`, `lastModified`, `id`)")
            }
        }
    }
}

class OpenStreamApp : Application(), Configuration.Provider {
    lateinit var container: AppContainer
        private set

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        applyAppLanguage()
        // Defer non-critical startup IPC and WorkManager DB initialization off the launch window.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            delay(1500)
            NotificationHelper.ensureChannel(this@OpenStreamApp)
            try {
                BackgroundRefresh.schedule(this@OpenStreamApp)
            } catch (_: Exception) {
                // WorkManager may not be initialised in restricted environments.
            }
            dev.openstream.tv.notifications.ReminderScheduler.rescheduleAll(this@OpenStreamApp)
        }
    }
}

fun OpenStreamApp.applyAppLanguage() {
    val tag = container.prefs.appLanguage
    if (tag.isNotBlank()) {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
    }
}

val Context.container: AppContainer
    get() = (applicationContext as OpenStreamApp).container
