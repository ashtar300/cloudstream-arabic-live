package com.ashtar300.arabiclive

import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newLiveSearchResponse
import com.lagradost.cloudstream3.newLiveStreamLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

/**
 * Arabic-language live TV from iptv-org's public playlist
 * (https://github.com/iptv-org/iptv: links to streams made public by their owners; nothing is hosted here).
 * The home page has five rows (News, General, Entertainment, Sports, Religious, named in the
 * plugin's language); iptv-org's other categories fold into them (Movies -> Entertainment…), and a
 * channel with several categories is in each of their rows. Each channel's streams (its feeds and mirrors)
 * are its links.
 */
class ArabicLiveTVProvider : MainAPI() {
    override var mainUrl = "https://iptv-org.github.io"
    override var name = "Arabic Live TV"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Live)
    override val mainPage = mainPageOf(PLAYLIST to "Arabic Live TV")

    /** The parsed playlist and when it was read; replaced whole, so readers never see half of it. */
    private class Snapshot(val channels: List<Channel>, val readAtMs: Long)

    @Volatile
    private var snapshot = Snapshot(emptyList(), 0L)

    /**
     * The playlist's channels, downloaded at most once per [REFRESH_MS]; an older copy is kept if a
     * refresh fails. Two calls at the same moment may both download it, which is harmless.
     */
    private suspend fun channels(): List<Channel> {
        val current = snapshot
        val now = System.currentTimeMillis()
        if (current.channels.isNotEmpty() && now - current.readAtMs <= REFRESH_MS) return current.channels
        val fresh = runCatching { ChannelPlaylist.parse(app.get(PLAYLIST, timeout = 30L).text) }.getOrNull()
        if (fresh.isNullOrEmpty()) return current.channels
        snapshot = Snapshot(fresh, now)
        return fresh
    }

    private fun channelUrl(channel: Channel) = "$PLAYLIST#${channel.key}"

    private fun toSearchResponse(channel: Channel): SearchResponse =
        newLiveSearchResponse(channel.name, channelUrl(channel), TvType.Live) {
            posterUrl = channel.logo
            lang = "ar"
        }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val rows = ChannelPlaylist.categoryRows(channels())
            // Channel logos are wide: horizontal images show them whole (official app and desktop alike).
            .map { (category, list) ->
                HomePageList(ChannelPlaylist.categoryTitle(category, lang), list.map(::toSearchResponse), isHorizontalImages = true)
            }
        return newHomePageResponse(rows, false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val words = query.trim().lowercase()
        if (words.isEmpty()) return emptyList()
        return channels()
            .filter { channel -> searchTexts(channel).any { it.lowercase().contains(words) } }
            .map(::toSearchResponse)
    }

    /** What a search looks in: the name, the country and every category in Arabic and English. */
    private fun searchTexts(channel: Channel): List<String> =
        listOf(channel.name, ChannelPlaylist.countryTitle(channel.country)) +
            (channel.categories + ChannelPlaylist.homeGroups(channel)).distinct().flatMap(ChannelPlaylist::categoryNames)

    override suspend fun load(url: String): LoadResponse? {
        val key = url.substringAfter("#", "")
        val channel = channels().firstOrNull { it.key == key } ?: return null
        val categories = channel.categories.map { ChannelPlaylist.categoryTitle(it, lang) }
        return newLiveStreamLoadResponse(channel.name, url, channel.key) {
            posterUrl = channel.logo
            plot = (
                listOf(
                    ChannelPlaylist.countryTitle(channel.country),
                    categories.joinToString(" / "),
                    "${channel.streams.size} stream(s)",
                ) + channel.notes
            ).joinToString(" · ")
            tags = categories + ChannelPlaylist.countryTitle(channel.country)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val channel = channels().firstOrNull { it.key == data } ?: return false
        channel.streams.forEach { stream ->
            val type = if (stream.url.substringBefore("?").endsWith(".mpd")) ExtractorLinkType.DASH
            else if (stream.url.substringBefore("?").endsWith(".mp4")) ExtractorLinkType.VIDEO
            else ExtractorLinkType.M3U8
            callback(
                newExtractorLink(name, stream.label, stream.url, type) {
                    referer = stream.referrer ?: ""
                    quality = stream.quality ?: Qualities.Unknown.value
                    stream.userAgent?.let { headers = mapOf("User-Agent" to it) }
                },
            )
        }
        return channel.streams.isNotEmpty()
    }

    private companion object {
        const val PLAYLIST = "https://iptv-org.github.io/iptv/languages/ara.m3u"
        const val REFRESH_MS = 30 * 60 * 1000L
    }
}
