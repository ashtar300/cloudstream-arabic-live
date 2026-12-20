package com.ashtar300.arabiclive

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonToken
import java.util.Locale

/** One stream of a channel, as one `#EXTINF` entry of an M3U playlist or iptv-org API describes it. */
data class ChannelStream(
    val label: String,
    val url: String,
    val quality: Int?,
    val referrer: String?,
    val userAgent: String?,
    val feedId: String? = null,
)

/** A channel: every playlist entry with the same `tvg-id` (before its `@feed`). */
data class Channel(
    val key: String,
    val name: String,
    val logo: String?,
    /** iptv-org categories (`group-title`, split on `;`), e.g. `News`; at least one. */
    val categories: List<String>,
    val country: String,
    val streams: List<ChannelStream>,
    /** The playlist's notes that hold for every stream of the channel, e.g. `Geo-blocked`, `Not 24/7`. */
    val notes: List<String> = emptyList(),
)

/** Reads iptv-org M3U playlists and stream mirrors. Pure: no network, so it can be tested on its own. */
object ChannelPlaylist {
    private val attribute = Regex("""([a-z-]+)="([^"]*)"""")
    private val qualityTag = Regex("""\((\d{3,4})[pi]\)""")
    private val qualityValue = Regex("""^(\d{3,4})[pi]$""")
    private val bracketTags = Regex("""\s*\[[^\]]*]""")
    private val bracketNote = Regex("""\[([^\]]+)]""")
    private val freeTvSymbols = Regex("""\s*[ⓈⓎⒼ]+""")
    private val arabicWords = Regex("""[\u0600-\u06FF]+""")
    private val nonAlnum = Regex("""[^a-z0-9]""")
    private val trailingCopyNumber = Regex("""\s+#\d+$""")
    private val ipHostUrl = Regex("""^https?://\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?(?:/|$)""", RegexOption.IGNORE_CASE)
    private val jsonFactory = JsonFactory()

    /** The channels of [text], in playlist order; entries without an address are skipped. */
    fun parse(text: String): List<Channel> = parse(listOf(text))

    /**
     * The channels across [texts], in playlist order, deduplicated by channel key and stream URL.
     * Entries without an address are skipped.
     */
    fun parse(texts: List<String>): List<Channel> {
        val byKey = LinkedHashMap<String, MutableList<Pair<Map<String, String>, ChannelStream>>>()
        val seenUrlsByKey = HashMap<String, MutableSet<String>>()
        for (text in texts) {
            var pending: Map<String, String>? = null
            var title = ""
            val options = HashMap<String, String>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                when {
                    line.startsWith("#EXTINF") -> {
                        val (head, name) = splitExtinf(line)
                        pending = attribute.findAll(head).associate { it.groupValues[1] to it.groupValues[2] }
                        title = name.trim()
                        options.clear()
                    }
                    line.startsWith("#EXTVLCOPT:") -> {
                        val option = line.removePrefix("#EXTVLCOPT:")
                        options[option.substringBefore("=")] = option.substringAfter("=")
                    }
                    line.isNotEmpty() && !line.startsWith("#") && pending != null -> {
                        val attributes = pending
                        val tvgId = attributes["tvg-id"]?.ifBlank { null }
                        val key = channelKey(tvgId, title)
                        val seenUrls = seenUrlsByKey.getOrPut(key) { HashSet() }
                        if (seenUrls.add(line)) {
                            val stream = ChannelStream(
                                label = title,
                                url = line,
                                quality = qualityTag.find(title)?.groupValues?.get(1)?.toIntOrNull(),
                                referrer = attributes["http-referrer"]?.ifBlank { null } ?: options["http-referrer"],
                                userAgent = attributes["http-user-agent"]?.ifBlank { null } ?: options["http-user-agent"],
                                feedId = tvgId,
                            )
                            byKey.getOrPut(key) { mutableListOf() }.add(attributes to stream)
                        }
                        pending = null
                    }
                }
            }
        }
        return byKey.map { (key, entries) -> toChannel(key, entries) }
    }

    /**
     * Enriches [channels] with additional mirror streams from iptv-org's `api/streams.json`,
     * matching exact `channel@feed` IDs so non-Arabic feeds of multilingual channels are excluded.
     * Existing playlist streams stay first; added mirrors are deduplicated by URL and ordered by
     * availability (non-geo-blocked, 24/7) and quality.
     */
    fun mergeApiStreams(channels: List<Channel>, streamsJson: String): List<Channel> {
        if (channels.isEmpty() || streamsJson.isBlank()) return channels

        val feedIdToKey = HashMap<String, String>()
        for (channel in channels) {
            for (stream in channel.streams) {
                val feedId = stream.feedId
                if (!feedId.isNullOrBlank()) feedIdToKey[feedId] = channel.key
            }
        }
        if (feedIdToKey.isEmpty()) return channels

        val extraByKey = HashMap<String, MutableList<ApiStreamCandidate>>()
        jsonFactory.createParser(streamsJson).use { parser ->
            if (parser.nextToken() != JsonToken.START_ARRAY) return channels
            while (parser.nextToken() == JsonToken.START_OBJECT) {
                var channelId: String? = null
                var feed: String? = null
                var title: String? = null
                var url: String? = null
                var quality: String? = null
                var referrer: String? = null
                var userAgent: String? = null
                val labels = ArrayList<String>(2)

                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    val field = parser.currentName
                    val valueToken = parser.nextToken()
                    when (field) {
                        "channel" -> channelId = if (valueToken == JsonToken.VALUE_STRING) parser.text else null
                        "feed" -> feed = if (valueToken == JsonToken.VALUE_STRING) parser.text else null
                        "title" -> title = if (valueToken == JsonToken.VALUE_STRING) parser.text else null
                        "url" -> url = if (valueToken == JsonToken.VALUE_STRING) parser.text else null
                        "quality" -> quality = if (valueToken == JsonToken.VALUE_STRING) parser.text else null
                        "referrer" -> referrer = if (valueToken == JsonToken.VALUE_STRING) parser.text else null
                        "user_agent" -> userAgent = if (valueToken == JsonToken.VALUE_STRING) parser.text else null
                        "labels" -> {
                            if (valueToken == JsonToken.START_ARRAY) {
                                while (parser.nextToken() != JsonToken.END_ARRAY) {
                                    if (parser.currentToken == JsonToken.VALUE_STRING) {
                                        parser.text.trim().takeIf { it.isNotEmpty() }?.let(labels::add)
                                    } else {
                                        parser.skipChildren()
                                    }
                                }
                            } else {
                                parser.skipChildren()
                            }
                        }
                        else -> parser.skipChildren()
                    }
                }

                val streamUrl = url?.trim()
                if (channelId.isNullOrBlank() || feed.isNullOrBlank() || streamUrl.isNullOrBlank()) continue
                val feedId = "$channelId@$feed"
                val key = feedIdToKey[feedId] ?: continue

                val baseTitle = title?.trim().orEmpty()
                val label = formatApiLabel(baseTitle, quality, labels)
                val parsedQuality = quality?.let { qualityValue.matchEntire(it.trim())?.groupValues?.get(1)?.toIntOrNull() }
                    ?: qualityTag.find(label)?.groupValues?.get(1)?.toIntOrNull()
                val isGeoBlocked = labels.any { it.equals("Geo-blocked", ignoreCase = true) }
                val isNot247 = labels.any { it.equals("Not 24/7", ignoreCase = true) }

                extraByKey.getOrPut(key) { mutableListOf() }.add(
                    ApiStreamCandidate(
                        stream = ChannelStream(
                            label = label,
                            url = streamUrl,
                            quality = parsedQuality,
                            referrer = referrer?.ifBlank { null },
                            userAgent = userAgent?.ifBlank { null },
                            feedId = feedId,
                        ),
                        isGeoBlocked = isGeoBlocked,
                        isNot247 = isNot247,
                    ),
                )
            }
        }

        if (extraByKey.isEmpty()) return channels

        return channels.map { channel ->
            val candidates = extraByKey[channel.key] ?: return@map channel
            val seenUrls = channel.streams.mapTo(HashSet()) { it.url }
            val added = candidates
                .filter { seenUrls.add(it.stream.url) }
                .sortedWith(
                    compareBy<ApiStreamCandidate> { it.isGeoBlocked }
                        .thenBy { it.isNot247 }
                        .thenByDescending { it.stream.quality ?: 0 },
                )
                .map { candidate ->
                    val label = candidate.stream.label.ifBlank { channel.name }
                    if (label == candidate.stream.label) candidate.stream else candidate.stream.copy(label = label)
                }
            if (added.isEmpty()) return@map channel
            val combined = channel.streams + added
            channel.copy(
                streams = disambiguateLabels(combined),
                notes = commonNotes(combined.map { it.label }),
            )
        }
    }

    private class ApiStreamCandidate(
        val stream: ChannelStream,
        val isGeoBlocked: Boolean,
        val isNot247: Boolean,
    )

    private fun formatApiLabel(title: String, quality: String?, labels: List<String>): String {
        val parts = ArrayList<String>(2 + labels.size)
        if (title.isNotEmpty()) parts.add(title)
        val cleanQuality = quality?.trim().orEmpty()
        if (cleanQuality.isNotEmpty() && !title.contains("($cleanQuality)")) {
            parts.add("($cleanQuality)")
        }
        for (note in labels) {
            if (!title.contains("[$note]")) parts.add("[$note]")
        }
        return parts.joinToString(" ")
    }

    /**
     * Merges curated Arabic playlists from `Free-TV/IPTV` into [channels] without repeating channels
     * or stream URLs.
     *
     * Entries that match an existing channel (by case-insensitive `tvg-id`, exact stream URL, or
     * normalized name) are appended as backup mirror streams only when their URL is new. Unmatched
     * Arabic channels (such as channels missing from iptv-org like MBC Action, MBC 2, Abu Dhabi /
     * Dubai channels) are added once with inferred categories and sorted alphabetically with the rest.
     * Non-direct YouTube links and non-Arabic channels from Free-TV country lists are skipped.
     */
    fun mergeFreeTvPlaylists(channels: List<Channel>, playlistTexts: List<String>): List<Channel> {
        if (playlistTexts.isEmpty()) return channels

        val result = channels.toMutableList()
        val indexByKeyLower = HashMap<String, Int>(result.size * 2)
        val indexByUrl = HashMap<String, Int>(result.size * 2)
        val indexByName = HashMap<String, Int>(result.size * 2)

        fun registerChannel(idx: Int, channel: Channel) {
            indexByKeyLower[channel.key.lowercase(Locale.ROOT)] = idx
            for (s in channel.streams) indexByUrl[s.url] = idx
            for (norm in normalizedNameVariants(channel.name)) {
                indexByName.putIfAbsent(norm, idx)
            }
        }

        result.forEachIndexed(::registerChannel)

        val entries = parseRawEntries(playlistTexts)
        for (entry in entries) {
            val url = entry.url
            if (isUnsupportedStreamUrl(url) || entry.rawTitle.contains('Ⓨ')) continue

            val baseId = entry.tvgId?.substringBefore("@")?.trim()?.ifBlank { null }
            val aliasedId = baseId?.let { FREE_TV_KEY_ALIASES[it.lowercase(Locale.ROOT)] } ?: baseId
            val cleanedTitle = cleanFreeTvTitle(entry.rawTitle)
            if (cleanedTitle.isBlank()) continue
            val isGeoBlocked = entry.rawTitle.contains('Ⓖ')

            val existingIdx = findExistingChannelIndex(
                aliasedId = aliasedId,
                url = url,
                rawTitle = entry.rawTitle,
                cleanedTitle = cleanedTitle,
                indexByKeyLower = indexByKeyLower,
                indexByUrl = indexByUrl,
                indexByName = indexByName,
            )

            if (existingIdx != null) {
                val existing = result[existingIdx]
                if (existing.streams.any { it.url == url }) continue
                val streamLabel = buildFreeTvStreamLabel(cleanedTitle, isGeoBlocked)
                val added = ChannelStream(
                    label = streamLabel,
                    url = url,
                    quality = qualityTag.find(entry.rawTitle)?.groupValues?.get(1)?.toIntOrNull(),
                    referrer = entry.referrer,
                    userAgent = entry.userAgent,
                    feedId = entry.tvgId,
                )
                val combined = existing.streams + added
                val updated = existing.copy(
                    logo = existing.logo ?: entry.logo,
                    streams = disambiguateLabels(combined),
                    notes = commonNotes(combined.map { it.label }),
                )
                result[existingIdx] = updated
                indexByUrl[url] = existingIdx
                continue
            }

            if (isNonArabicFreeTvChannel(aliasedId, cleanedTitle)) continue

            val country = aliasedId?.let(::countryOf)?.ifBlank { null }
                ?: entry.country?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 }
                ?: ""
            val key = uniqueFreeTvKey(aliasedId, cleanedTitle, country, indexByKeyLower)
            val categories = inferFreeTvCategories(key, cleanedTitle, entry.groupTitle)
            val streamLabel = buildFreeTvStreamLabel(cleanedTitle, isGeoBlocked)
            val stream = ChannelStream(
                label = streamLabel,
                url = url,
                quality = qualityTag.find(entry.rawTitle)?.groupValues?.get(1)?.toIntOrNull(),
                referrer = entry.referrer,
                userAgent = entry.userAgent,
                feedId = entry.tvgId,
            )
            val newChannel = Channel(
                key = key,
                name = cleanedTitle,
                logo = entry.logo,
                categories = categories,
                country = country,
                streams = listOf(stream),
                notes = commonNotes(listOf(streamLabel)),
            )
            val newIdx = result.size
            result.add(newChannel)
            registerChannel(newIdx, newChannel)
        }

        return result.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    private data class RawM3uEntry(
        val tvgId: String?,
        val logo: String?,
        val groupTitle: String?,
        val country: String?,
        val referrer: String?,
        val userAgent: String?,
        val rawTitle: String,
        val url: String,
    )

    private fun parseRawEntries(texts: List<String>): List<RawM3uEntry> {
        val out = ArrayList<RawM3uEntry>()
        for (text in texts) {
            var pending: Map<String, String>? = null
            var title = ""
            val options = HashMap<String, String>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                when {
                    line.startsWith("#EXTINF") -> {
                        val (head, name) = splitExtinf(line)
                        pending = attribute.findAll(head).associate { it.groupValues[1] to it.groupValues[2] }
                        title = name.trim()
                        options.clear()
                    }
                    line.startsWith("#EXTVLCOPT:") -> {
                        val option = line.removePrefix("#EXTVLCOPT:")
                        options[option.substringBefore("=")] = option.substringAfter("=")
                    }
                    line.isNotEmpty() && !line.startsWith("#") && pending != null -> {
                        val attrs = pending
                        out.add(
                            RawM3uEntry(
                                tvgId = attrs["tvg-id"]?.ifBlank { null },
                                logo = attrs["tvg-logo"]?.ifBlank { null },
                                groupTitle = attrs["group-title"]?.ifBlank { null },
                                country = attrs["tvg-country"]?.ifBlank { null },
                                referrer = attrs["http-referrer"]?.ifBlank { null } ?: options["http-referrer"],
                                userAgent = attrs["http-user-agent"]?.ifBlank { null } ?: options["http-user-agent"],
                                rawTitle = title,
                                url = line,
                            ),
                        )
                        pending = null
                    }
                }
            }
        }
        return out
    }

    private fun isUnsupportedStreamUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return lower.contains("youtube.com/") || lower.contains("youtu.be/")
    }

    private fun cleanFreeTvTitle(rawTitle: String): String {
        val stripped = rawTitle
            .replace(freeTvSymbols, "")
            .replace(qualityTag, "")
            .replace(bracketTags, "")
            .replace(arabicWords, "")
            .trim()
        return stripped.ifBlank { cleanName(rawTitle.replace(freeTvSymbols, "")) }
    }

    private fun buildFreeTvStreamLabel(cleanedTitle: String, isGeoBlocked: Boolean): String =
        if (isGeoBlocked && !cleanedTitle.contains("[Geo-blocked]")) "$cleanedTitle [Geo-blocked]" else cleanedTitle

    private fun normalizedNameVariants(name: String): List<String> {
        val variants = LinkedHashSet<String>()
        fun addNormalized(raw: String) {
            val base = raw.lowercase(Locale.ROOT)
                .replace(Regex("""\btelevision\b"""), "tv")
                .replace(Regex("""\bchannel\b"""), "")
                .replace(nonAlnum, "")
            if (base.isEmpty()) return
            variants.add(base)
            if (base.endsWith("iya")) variants.add(base.dropLast(3) + "ia")
            if (base.endsWith("tv") && base.length > 4) variants.add(base.dropLast(2))
        }
        val withoutSymbols = name.replace(freeTvSymbols, "").replace(qualityTag, "").replace(bracketTags, "")
        addNormalized(withoutSymbols.replace(arabicWords, ""))
        if (withoutSymbols.contains("العربية")) {
            addNormalized(withoutSymbols.replace("العربية", " arabic ").replace(arabicWords, ""))
        }
        return variants.toList()
    }

    private fun findExistingChannelIndex(
        aliasedId: String?,
        url: String,
        rawTitle: String,
        cleanedTitle: String,
        indexByKeyLower: Map<String, Int>,
        indexByUrl: Map<String, Int>,
        indexByName: Map<String, Int>,
    ): Int? {
        // Check exact URL first (catches rebranded channels like Wanasah -> MBC Mood).
        indexByUrl[url]?.let { return it }
        // Check normalized names before tvg-id collision (handles Free-TV's duplicate AbuDhabiSports2.ae ID).
        val titleNorms = normalizedNameVariants(rawTitle) + normalizedNameVariants(cleanedTitle)
        if (aliasedId != null) {
            val byId = indexByKeyLower[aliasedId.lowercase(Locale.ROOT)]
            if (byId != null) {
                // Only merge by ID if it isn't a known Free-TV duplicate-ID typo for a different numbered channel.
                val idTailDigit = aliasedId.substringBeforeLast(".").lastOrNull()?.takeIf { it.isDigit() }
                val nameTailDigit = cleanedTitle.lastOrNull()?.takeIf { it.isDigit() }
                if (idTailDigit == null || nameTailDigit == null || idTailDigit == nameTailDigit) {
                    return byId
                }
            }
        }
        for (norm in titleNorms) {
            indexByName[norm]?.let { return it }
        }
        return null
    }

    private fun uniqueFreeTvKey(
        aliasedId: String?,
        cleanedTitle: String,
        country: String,
        indexByKeyLower: Map<String, Int>,
    ): String {
        val candidate = if (aliasedId != null && !indexByKeyLower.containsKey(aliasedId.lowercase(Locale.ROOT))) {
            // Fix Free-TV's typo where "Abu Dhabi Sports 1" carries tvg-id "AbuDhabiSports2.ae".
            val idTailDigit = aliasedId.substringBeforeLast(".").lastOrNull()?.takeIf { it.isDigit() }
            val nameTailDigit = cleanedTitle.lastOrNull()?.takeIf { it.isDigit() }
            if (idTailDigit != null && nameTailDigit != null && idTailDigit != nameTailDigit) null else aliasedId
        } else {
            null
        }
        if (candidate != null) return candidate

        val slug = cleanedTitle.replace(Regex("""[^A-Za-z0-9]"""), "").ifBlank { "Channel" }
        val base = if (country.isNotEmpty()) "$slug.${country.lowercase(Locale.ROOT)}" else slug
        if (!indexByKeyLower.containsKey(base.lowercase(Locale.ROOT))) return base
        var n = 2
        while (indexByKeyLower.containsKey("${base}_$n".lowercase(Locale.ROOT))) n++
        return "${base}_$n"
    }

    private fun isNonArabicFreeTvChannel(aliasedId: String?, cleanedTitle: String): Boolean {
        if (aliasedId != null && aliasedId.lowercase(Locale.ROOT) in FREE_TV_EXCLUDED_IDS) return true
        val lower = cleanedTitle.lowercase(Locale.ROOT)
        return Regex("""\b(english|persia|persian|kurdish|turkmen|turkmeneli|french)\b""").containsMatchIn(lower)
    }

    private fun inferFreeTvCategories(key: String, name: String, groupTitle: String?): List<String> {
        FREE_TV_CHANNEL_CATEGORIES[key.lowercase(Locale.ROOT)]?.let { return it }
        val group = groupTitle?.trim().orEmpty()
        if (group.contains("News", ignoreCase = true)) return listOf(NEWS)
        if (group.contains("Documentar", ignoreCase = true)) return listOf("Documentary")
        val lower = name.lowercase(Locale.ROOT)
        return when {
            Regex("""\b(sport|sports|racing)\b""").containsMatchIn(lower) -> listOf(SPORTS)
            Regex("""\b(news|al\s*ghad|al\s*aan|al-?hurra|falestinona)\b""").containsMatchIn(lower) -> listOf(NEWS)
            Regex("""\b(quran|qur'an|sunnah|noor\s+dubai|noursat|coptic|aghapy|aliman)\b""").containsMatchIn(lower) -> listOf(RELIGIOUS)
            Regex("""\b(mbc\s*2|movies|cinema)\b""").containsMatchIn(lower) -> listOf("Movies")
            Regex("""\b(mbc\s*action|drama|variety)\b""").containsMatchIn(lower) -> listOf(ENTERTAINMENT)
            Regex("""\b(music|tarab|aghani|mood|wanasah)\b""").containsMatchIn(lower) -> listOf("Music")
            Regex("""\b(zaman|classic)\b""").containsMatchIn(lower) -> listOf("Classic")
            Regex("""\b(cartoon|kids|spacetoon|mbc\s*3)\b""").containsMatchIn(lower) -> listOf("Kids")
            Regex("""\b(national\s+geographic|documentary)\b""").containsMatchIn(lower) -> listOf("Documentary")
            else -> listOf(GENERAL)
        }
    }

    /** Known Free-TV/IPTV IDs that map to an existing iptv-org canonical channel key. */
    private val FREE_TV_KEY_ALIASES = mapOf(
        "dwarabic.de" to "DW.de",
        "wanasah.ae" to "MBCMood.sa",
        "mbcmasr1.eg" to "MBCMasr.eg",
        "mbcmax.ae" to "MBCMax.sa",
        "rotanacinema.eg" to "RotanaCinemaEgypt.eg",
        "aljazeerachannel.qa" to "AlJazeera.qa",
        "aljazeerachannel2.qa" to "AlJazeera2.qa",
        "mtv.lb" to "MTVLebanon.lb",
        "alrafidaintv.iq" to "AlRafidainTV.tr",
    )

    /** Non-Arabic channels present in Free-TV country playlists. */
    private val FREE_TV_EXCLUDED_IDS = setOf(
        "hudatv.eg",
        "noursatenglish.lb",
        "mbcpersia.ae",
        "turkmenelitv.iq",
    )

    /** Explicit iptv-org-compatible categories for known Free-TV channels. */
    private val FREE_TV_CHANNEL_CATEGORIES = mapOf(
        "mbc2.ae" to listOf("Movies"),
        "mbcaction.ae" to listOf(ENTERTAINMENT),
        "baynounahtv.ae" to listOf("Culture"),
        "alaantv.ae" to listOf(NEWS),
        "nationalgeographicabudhabi.ae" to listOf("Documentary"),
        "noordubai.ae" to listOf(RELIGIOUS),
        "dubaizaman.ae" to listOf("Classic"),
        "dijlahtarab.iq" to listOf("Music"),
    )

    /**
     * Reorders streams within each multi-stream channel so working official/HTTPS mirrors appear
     * ahead of broken third-party relays (such as `omxx.net`), raw-IP HTTP links, and geo-blocked
     * feeds, while keeping every stream available as a fallback.
     */
    fun prioritizeStreams(channels: List<Channel>): List<Channel> =
        channels.map { channel ->
            if (channel.streams.size <= 1) return@map channel
            val ordered = channel.streams
                .sortedWith(
                    compareBy<ChannelStream> { isDeprioritizedHost(it.url) }
                        .thenBy { it.label.contains("[Geo-blocked]", ignoreCase = true) }
                        .thenBy { !it.url.startsWith("https://", ignoreCase = true) }
                        .thenBy { ipHostUrl.containsMatchIn(it.url) }
                        .thenBy { it.label.contains("[Not 24/7]", ignoreCase = true) }
                        .thenByDescending { it.quality ?: 0 },
                )
                .map { stream ->
                    val baseLabel = stream.label.replace(trailingCopyNumber, "")
                    if (baseLabel == stream.label) stream else stream.copy(label = baseLabel)
                }
            channel.copy(streams = disambiguateLabels(ordered))
        }

    private fun isDeprioritizedHost(url: String): Boolean {
        val host = url.substringAfter("://", "").substringBefore("/").substringBefore(":").lowercase(Locale.ROOT)
        return DEPRIORITIZED_HOST_SUFFIXES.any { suffix -> host == suffix || host.endsWith(".$suffix") }
    }

    /** Third-party relay hosts known to return 403/fail frequently; pushed after working mirrors. */
    private val DEPRIORITIZED_HOST_SUFFIXES = listOf("omxx.net")

    /** Numbers duplicate stream labels within one channel (`Label`, `Label #2`, `Label #3`…). */
    fun disambiguateLabels(streams: List<ChannelStream>): List<ChannelStream> {
        if (streams.size <= 1) return streams
        val used = HashSet<String>(streams.size)
        return streams.map { stream ->
            if (used.add(stream.label)) {
                stream
            } else {
                var n = 2
                var candidate = "${stream.label} #$n"
                while (!used.add(candidate)) {
                    n++
                    candidate = "${stream.label} #$n"
                }
                stream.copy(label = candidate)
            }
        }
    }

    /**
     * `#EXTINF:-1 a="x, y",Name, the channel` -> (`#EXTINF:-1 a="x, y"`, `Name, the channel`): split at
     * the first comma outside quotes. Attribute values may hold commas (a browser user agent's
     * `(KHTML, like Gecko)`), and so may the name.
     */
    fun splitExtinf(line: String): Pair<String, String> {
        var quoted = false
        line.forEachIndexed { index, char ->
            if (char == '"') quoted = !quoted
            if (char == ',' && !quoted) return line.substring(0, index) to line.substring(index + 1)
        }
        return line to ""
    }

    private fun toChannel(key: String, entries: List<Pair<Map<String, String>, ChannelStream>>): Channel {
        val rawStreams = entries.map { it.second }
        val mergedCategories = entries
            .flatMap { categoriesOf(it.first["group-title"]) }
            .distinct()
            .let { cats -> if (cats.size > 1) cats.filterNot { it == UNDEFINED } else cats }
            .ifEmpty { listOf(UNDEFINED) }
        return Channel(
            key = key,
            name = cleanName(rawStreams.first().label),
            logo = entries.firstNotNullOfOrNull { it.first["tvg-logo"]?.ifBlank { null } },
            categories = mergedCategories,
            country = countryOf(key),
            streams = disambiguateLabels(rawStreams),
            notes = commonNotes(rawStreams.map { it.label }),
        )
    }

    /** `Name (720p) [Geo-blocked]` -> `Geo-blocked`: the notes every one of [labels] carries. */
    fun commonNotes(labels: List<String>): List<String> {
        val perLabel = labels.map { label -> bracketNote.findAll(label).map { it.groupValues[1].trim() }.toSet() }
        val shared = perLabel.reduceOrNull { kept, next -> kept intersect next } ?: emptySet()
        return shared.filter { it.isNotEmpty() }.sorted()
    }

    /** `Business;News` -> `[Business, News]`; nothing usable -> `[Undefined]`. */
    fun categoriesOf(groupTitle: String?): List<String> =
        groupTitle.orEmpty().split(";").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            .ifEmpty { listOf(UNDEFINED) }

    /**
     * The home rows: one per [HOME_GROUPS] entry that has channels, in that order. Each channel
     * appears in exactly one row ([primaryHomeGroup]), eliminating repetition across rows.
     */
    fun categoryRows(channels: List<Channel>): List<Pair<String, List<Channel>>> {
        val grouped = channels.groupBy(::primaryHomeGroup)
        return HOME_GROUPS.mapNotNull { group ->
            grouped[group]?.takeIf { it.isNotEmpty() }?.let { group to it }
        }
    }

    /** The single most specific home group for [channel], with [GENERAL] as the fallback. */
    fun primaryHomeGroup(channel: Channel): String {
        val groups = homeGroups(channel)
        return HOME_GROUP_PRIORITY.firstOrNull { it in groups } ?: GENERAL
    }

    /** The home groups of [channel]: its categories folded by [homeGroupOf], each once. */
    fun homeGroups(channel: Channel): List<String> = channel.categories.map(::homeGroupOf).distinct()

    /**
     * The home group a category belongs to: a [HOME_GROUPS] category is its own group, the others
     * fold into the nearest one ([FOLDED]), and anything else (Undefined, a new category) is General.
     */
    fun homeGroupOf(category: String): String =
        if (category in HOME_GROUPS) category else FOLDED[category] ?: GENERAL

    /**
     * A category's name in the plugin's language: Arabic when [lang] is Arabic (`ar`, `ar-EG`…),
     * otherwise iptv-org's English name. An unknown category keeps its English name.
     */
    fun categoryTitle(category: String, lang: String): String {
        val english = if (category == UNDEFINED) "Other" else category
        val isArabic = lang.lowercase(Locale.ROOT).let { it == "ar" || it.startsWith("ar-") || it.startsWith("ar_") }
        return if (isArabic) ARABIC_CATEGORIES[category] ?: english else english
    }

    /** Every name a category is known by (Arabic and English), for search. */
    fun categoryNames(category: String): List<String> =
        listOfNotNull(categoryTitle(category, "en"), ARABIC_CATEGORIES[category])

    private const val UNDEFINED = "Undefined"
    private const val GENERAL = "General"
    private const val NEWS = "News"
    private const val ENTERTAINMENT = "Entertainment"
    private const val SPORTS = "Sports"
    private const val RELIGIOUS = "Religious"

    /** The home rows, in this order: أخبار, عام, ترفيه, رياضة, دين. */
    val HOME_GROUPS = listOf(NEWS, GENERAL, ENTERTAINMENT, SPORTS, RELIGIOUS)

    /** Specificity order when a channel belongs to multiple home groups; [GENERAL] is last. */
    private val HOME_GROUP_PRIORITY = listOf(NEWS, SPORTS, RELIGIOUS, ENTERTAINMENT, GENERAL)

    /** iptv-org's other categories and the home group each folds into. */
    private val FOLDED = mapOf(
        "Business" to NEWS,
        "Legislative" to NEWS,
        "Weather" to NEWS,
        "Movies" to ENTERTAINMENT,
        "Series" to ENTERTAINMENT,
        "Music" to ENTERTAINMENT,
        "Kids" to ENTERTAINMENT,
        "Animation" to ENTERTAINMENT,
        "Comedy" to ENTERTAINMENT,
        "Family" to ENTERTAINMENT,
        "Classic" to ENTERTAINMENT,
        "Cooking" to ENTERTAINMENT,
        "Lifestyle" to ENTERTAINMENT,
        "Travel" to ENTERTAINMENT,
        "Outdoor" to ENTERTAINMENT,
        "Relax" to ENTERTAINMENT,
        "Shop" to ENTERTAINMENT,
        "Auto" to ENTERTAINMENT,
        "Interactive" to ENTERTAINMENT,
        "Woman" to ENTERTAINMENT,
        "Documentary" to GENERAL,
        "Education" to GENERAL,
        "Culture" to GENERAL,
        "Science" to GENERAL,
        "Public" to GENERAL,
    )

    /** iptv-org's categories in Arabic. */
    private val ARABIC_CATEGORIES = mapOf(
        "News" to "أخبار",
        "General" to "عام",
        "Entertainment" to "ترفيه",
        "Series" to "مسلسلات",
        "Movies" to "أفلام",
        "Sports" to "رياضة",
        "Religious" to "دين",
        "Kids" to "أطفال",
        "Documentary" to "وثائقي",
        "Music" to "موسيقى",
        "Animation" to "رسوم متحركة",
        "Business" to "اقتصاد",
        "Classic" to "كلاسيكي",
        "Comedy" to "كوميديا",
        "Cooking" to "طبخ",
        "Culture" to "ثقافة",
        "Education" to "تعليم",
        "Family" to "عائلة",
        "Legislative" to "برلمان",
        "Lifestyle" to "أسلوب حياة",
        "Outdoor" to "الهواء الطلق",
        "Relax" to "استرخاء",
        "Science" to "علوم",
        "Shop" to "تسوق",
        "Travel" to "سفر",
        "Weather" to "طقس",
        "Auto" to "سيارات",
        "Interactive" to "تفاعلي",
        "Public" to "قنوات عمومية",
        "Woman" to "المرأة",
        UNDEFINED to "أخرى",
    )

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
