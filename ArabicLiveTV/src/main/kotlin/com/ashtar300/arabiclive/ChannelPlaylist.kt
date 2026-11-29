package com.ashtar300.arabiclive

import java.util.Locale

/** One stream of a channel, as one `#EXTINF` entry of an M3U playlist describes it. */
data class ChannelStream(
    val label: String,
    val url: String,
    val quality: Int?,
    val referrer: String?,
    val userAgent: String?,
)

/** A channel: every playlist entry with the same `tvg-id` (before its `@feed`). */
data class Channel(
    val key: String,
    val name: String,
    val logo: String?,
    val category: String,
    val country: String,
    val streams: List<ChannelStream>,
)

/** Reads iptv-org M3U playlists. Pure: no network, so it can be tested on its own. */
object ChannelPlaylist {
    private val attribute = Regex("""([a-z-]+)="([^"]*)"""")
    private val qualityTag = Regex("""\((\d{3,4})p\)""")
    private val bracketTags = Regex("""\s*\[[^\]]*]""")

    /** The channels of [text], in playlist order; entries without an address are skipped. */
    fun parse(text: String): List<Channel> {
        val byKey = LinkedHashMap<String, MutableList<Pair<Map<String, String>, ChannelStream>>>()
        var pending: Map<String, String>? = null
        var title = ""
        val options = HashMap<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF") -> {
                    pending = attribute.findAll(line.substringBefore(",")).associate { it.groupValues[1] to it.groupValues[2] }
                    title = line.substringAfterLast(",", "").trim()
                    options.clear()
                }
                line.startsWith("#EXTVLCOPT:") -> {
                    val option = line.removePrefix("#EXTVLCOPT:")
                    options[option.substringBefore("=")] = option.substringAfter("=")
                }
                line.isNotEmpty() && !line.startsWith("#") && pending != null -> {
                    val attributes = pending
                    val stream = ChannelStream(
                        label = title,
                        url = line,
                        quality = qualityTag.find(title)?.groupValues?.get(1)?.toIntOrNull(),
                        referrer = attributes["http-referrer"]?.ifBlank { null } ?: options["http-referrer"],
                        userAgent = attributes["http-user-agent"]?.ifBlank { null } ?: options["http-user-agent"],
                    )
                    val key = channelKey(attributes["tvg-id"], title)
                    byKey.getOrPut(key) { mutableListOf() }.add(attributes to stream)
                    pending = null
                }
            }
        }
        return byKey.map { (key, entries) -> toChannel(key, entries) }
    }

    private fun toChannel(key: String, entries: List<Pair<Map<String, String>, ChannelStream>>): Channel {
        val first = entries.first().first
        return Channel(
            key = key,
            name = cleanName(entries.first().second.label),
            logo = entries.firstNotNullOfOrNull { it.first["tvg-logo"]?.ifBlank { null } },
            category = first["group-title"]?.substringBefore(";")?.ifBlank { null } ?: "Undefined",
            country = countryOf(key),
            streams = entries.map { it.second },
        )
    }

    /** `2MMonde.ma@HD` -> `2MMonde.ma`; an entry without an id is keyed by its cleaned name. */
    private fun channelKey(tvgId: String?, title: String): String =
        tvgId?.substringBefore("@")?.ifBlank { null } ?: cleanName(title)

    /** Upper-case country code from `Name.cc`, or empty when the id has none. */
    fun countryOf(key: String): String {
        val code = key.substringAfterLast(".", "")
        return if (code.length == 2 && code.all { it.isLetter() }) code.uppercase(Locale.ROOT) else ""
    }

    /** `2M Monde (360p) [Geo-blocked]` -> `2M Monde`. */
    fun cleanName(title: String): String =
        title.replace(qualityTag, "").replace(bracketTags, "").trim().ifBlank { title }

    /** Row title for a country code: Arabic name with the English one, e.g. `السعودية · Saudi Arabia`. */
    fun countryTitle(code: String): String {
        if (code.isEmpty()) return "قنوات أخرى · Other channels"
        val locale = Locale("", code)
        val english = locale.getDisplayCountry(Locale.ENGLISH).ifBlank { code }
        val arabic = locale.getDisplayCountry(Locale("ar"))
        return if (arabic.isBlank() || arabic == english) english else "$arabic · $english"
    }
}
