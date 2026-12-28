package dev.openstream.tv.ui

import android.content.Context
import android.content.Intent
import dev.openstream.tv.data.db.EpisodeEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.data.db.MovieStreamEntity
import dev.openstream.tv.data.db.SeriesStreamEntity
import dev.openstream.tv.ui.details.DetailsActivity
import dev.openstream.tv.ui.epg.EpgActivity
import dev.openstream.tv.ui.multiscreen.MultiScreenActivity
import dev.openstream.tv.ui.player.PlayerActivity
import dev.openstream.tv.ui.settings.SettingsActivity

/** Central place for the app's navigation intents. */
object Nav {

    fun playLive(
        ctx: Context,
        profileId: Long,
        stream: LiveStreamEntity,
        resumeMs: Long = 0,
        randomMode: Boolean = false,
        randomScopeAll: Boolean = false,
        startPortrait: Boolean = false
    ) {
        ctx.startActivity(
            PlayerActivity.intent(
                ctx = ctx,
                kind = PlayerActivity.KIND_LIVE,
                profileId = profileId,
                streamId = stream.streamId,
                title = stream.name,
                icon = stream.icon,
                categoryId = stream.categoryId,
                epgChannelId = stream.epgChannelId,
                resumeMs = resumeMs,
                url = stream.url,
                randomMode = randomMode,
                randomScopeAll = randomScopeAll,
                startPortrait = startPortrait
            )
        )
    }

    fun playLiveById(
        ctx: Context,
        profileId: Long,
        streamId: String,
        categoryId: String = "",
        epgChannelId: String = "",
        title: String = "",
        icon: String = ""
    ) {
        ctx.startActivity(
            PlayerActivity.intent(
                ctx = ctx,
                kind = PlayerActivity.KIND_LIVE,
                profileId = profileId,
                streamId = streamId,
                title = title,
                icon = icon,
                categoryId = categoryId,
                epgChannelId = epgChannelId
            )
        )
    }

    fun playMovie(ctx: Context, profileId: Long, movie: MovieStreamEntity, resumeMs: Long = 0) {
        ctx.startActivity(
            PlayerActivity.intent(
                ctx = ctx,
                kind = PlayerActivity.KIND_MOVIE,
                profileId = profileId,
                streamId = movie.streamId,
                title = movie.name,
                icon = movie.icon,
                categoryId = movie.categoryId,
                resumeMs = resumeMs,
                url = movie.url
            )
        )
    }

    fun playEpisode(
        ctx: Context,
        profileId: Long,
        series: SeriesStreamEntity?,
        ep: EpisodeEntity,
        resumeMs: Long = 0
    ) {
        ctx.startActivity(
            PlayerActivity.intent(
                ctx = ctx,
                kind = PlayerActivity.KIND_EPISODE,
                profileId = profileId,
                streamId = ep.episodeId,
                title = ep.title,
                subtitle = series?.name ?: "",
                icon = ep.icon.ifBlank { series?.cover ?: "" },
                seriesId = ep.seriesId,
                season = ep.season,
                episode = ep.episode,
                resumeMs = resumeMs,
                url = ep.url
            )
        )
    }

    fun details(ctx: Context, kind: String, id: String) {
        ctx.startActivity(
            Intent(ctx, DetailsActivity::class.java)
                .putExtra(DetailsActivity.EXTRA_KIND, kind)
                .putExtra(DetailsActivity.EXTRA_ID, id)
        )
    }

    fun epg(ctx: Context, profileId: Long, channelId: String = "", streamId: String = "") {
        ctx.startActivity(
            Intent(ctx, EpgActivity::class.java)
                .putExtra(EpgActivity.EXTRA_PROFILE_ID, profileId)
                .putExtra(EpgActivity.EXTRA_CHANNEL_ID, channelId)
                .putExtra(EpgActivity.EXTRA_STREAM_ID, streamId)
        )
    }

    fun multiScreen(ctx: Context) {
        ctx.startActivity(Intent(ctx, MultiScreenActivity::class.java))
    }

    fun settings(ctx: Context, section: Int = 0) {
        ctx.startActivity(
            Intent(ctx, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_SECTION, section)
        )
    }
}
