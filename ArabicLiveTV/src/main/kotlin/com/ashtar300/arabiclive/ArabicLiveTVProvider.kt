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
 * Arabic-language live TV from iptv-org's public playlists and stream list
 * (https://github.com/iptv-org/iptv) plus Free-TV/IPTV's curated Arabic country/topic playlists
 * (https://github.com/Free-TV/IPTV); nothing is hosted here.
 * Combines iptv-org's Arabic playlists (`ara`, `arb`, `arz`, `pga`), enriches each channel's Arabic
 * feeds with all mirror streams from `api/streams.json`, and merges Free-TV/IPTV without duplicating
 * channels or stream URLs. The home page has five rows (News, General, Entertainment, Sports,
 * Religious, named in the plugin's language); each channel appears in exactly one row to avoid
 * repetition, while search matches all of its categories.
 */
class ArabicLiveTVProvider : MainAPI() {
    override var mainUrl = "https://iptv-org.github.io"
    override var name = "Arabic Live TV"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Live)
    override val mainPage = mainPageOf(PRIMARY_PLAYLIST to "Arabic Live TV")

    /** The parsed playlist and when it was read; replaced whole, so readers never see half of it. */
    private class Snapshot(val channels: List<Channel>, val readAtMs: Long)

    @Volatile
    private var snapshot = Snapshot(emptyList(), 0L)

    /**
     * The Arabic playlists' channels enriched with backup/mirror streams, downloaded at most once per
     * [REFRESH_MS]; an older copy is kept if a refresh fails. Two calls at the same moment may both
     * download it, which is harmless.
     */
    private suspend fun channels(): List<Channel> {
        val current = snapshot
        val now = System.currentTimeMillis()
        if (current.channels.isNotEmpty() && now - current.readAtMs <= REFRESH_MS) return current.channels
        val fresh = runCatching { fetchChannels() }.getOrNull()
        if (fresh.isNullOrEmpty()) return current.channels
        snapshot = Snapshot(fresh, now)
        return fresh
    }

    private suspend fun fetchChannels(): List<Channel> {
        val texts = PLAYLISTS.mapNotNull { url ->
            runCatching { app.get(url, timeout = 30L).takeIf { it.isSuccessful }?.text }.getOrNull()
        }.filter { it.isNotBlank() }
        val base = if (texts.isEmpty()) emptyList() else ChannelPlaylist.parse(texts)
        val streamsJson = if (base.isEmpty()) null else runCatching {
            app.get(STREAMS_API, timeout = 30L).takeIf { it.isSuccessful }?.text
        }.getOrNull()
        val enriched = if (streamsJson.isNullOrBlank()) base
        else runCatching { ChannelPlaylist.mergeApiStreams(base, streamsJson) }.getOrDefault(base)

        val freeTvTexts = FREE_TV_PLAYLISTS.mapNotNull { url ->
            runCatching { app.get(url, timeout = 20L).takeIf { it.isSuccessful }?.text }.getOrNull()
        }.filter { it.isNotBlank() }
        val combined = if (freeTvTexts.isEmpty()) enriched.sortedBy { it.name.lowercase() }
        else runCatching { ChannelPlaylist.mergeFreeTvPlaylists(enriched, freeTvTexts) }.getOrDefault(enriched)
        return ChannelPlaylist.prioritizeStreams(combined)
    }

    private fun channelUrl(channel: Channel) = "$PRIMARY_PLAYLIST#${channel.key}"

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
        const val PRIMARY_PLAYLIST = "https://iptv-org.github.io/iptv/languages/ara.m3u"
        val PLAYLISTS = listOf(
            PRIMARY_PLAYLIST,
            "https://iptv-org.github.io/iptv/languages/arb.m3u",
            "https://iptv-org.github.io/iptv/languages/arz.m3u",
            "https://iptv-org.github.io/iptv/languages/pga.m3u",
        )
        const val STREAMS_API = "https://iptv-org.github.io/api/streams.json"
        const val FREE_TV_BASE = "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlists"
        val FREE_TV_PLAYLISTS = listOf(
            "$FREE_TV_BASE/playlist_egypt.m3u8",
            "$FREE_TV_BASE/playlist_iraq.m3u8",
            "$FREE_TV_BASE/playlist_lebanon.m3u8",
            "$FREE_TV_BASE/playlist_qatar.m3u8",
            "$FREE_TV_BASE/playlist_saudi_arabia.m3u8",
            "$FREE_TV_BASE/playlist_united_arab_emirates.m3u8",
            "$FREE_TV_BASE/playlist_zz_news_ar.m3u8",
            "$FREE_TV_BASE/playlist_zz_documentaries_ar.m3u8",
        )
        const val REFRESH_MS = 30 * 60 * 1000L
    }
}
