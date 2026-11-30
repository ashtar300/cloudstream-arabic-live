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
    /** iptv-org categories (`group-title`, split on `;`), e.g. `News`; at least one. */
    val categories: List<String>,
    val country: String,
    val streams: List<ChannelStream>,
    /** The playlist's notes that hold for every stream of the channel, e.g. `Geo-blocked`, `Not 24/7`. */
    val notes: List<String> = emptyList(),
)

/** Reads iptv-org M3U playlists. Pure: no network, so it can be tested on its own. */
object ChannelPlaylist {
    private val attribute = Regex("""([a-z-]+)="([^"]*)"""")
    private val qualityTag = Regex("""\((\d{3,4})p\)""")
    private val bracketTags = Regex("""\s*\[[^\]]*]""")
    private val bracketNote = Regex("""\[([^\]]+)]""")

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
        val first = entries.first().first
        return Channel(
            key = key,
            name = cleanName(entries.first().second.label),
            logo = entries.firstNotNullOfOrNull { it.first["tvg-logo"]?.ifBlank { null } },
            categories = categoriesOf(first["group-title"]),
            country = countryOf(key),
            streams = entries.map { it.second },
            notes = commonNotes(entries.map { it.second.label }),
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
     * The home rows: one per category, in [categoryRank] order; a channel with several categories
     * is in each of their rows, channels in playlist order.
     */
    fun categoryRows(channels: List<Channel>): List<Pair<String, List<Channel>>> {
        val rows = LinkedHashMap<String, MutableList<Channel>>()
        channels.forEach { channel -> channel.categories.forEach { rows.getOrPut(it) { mutableListOf() }.add(channel) } }
        return rows.entries
            .sortedWith(compareBy<Map.Entry<String, MutableList<Channel>>>({ categoryRank(it.key) }, { it.key.lowercase(Locale.ROOT) }))
            .map { it.key to it.value.toList() }
    }

    /** Where a category's row goes: the [CATEGORY_ORDER] ones first, then the rest A–Z, `Undefined` last. */
    fun categoryRank(category: String): Int = when {
        category == UNDEFINED -> CATEGORY_ORDER.size + 1
        else -> CATEGORY_ORDER.indexOf(category).let { if (it < 0) CATEGORY_ORDER.size else it }
    }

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

    /** The usual TV order of the main categories. */
    private val CATEGORY_ORDER = listOf(
        "News", "General", "Entertainment", "Series", "Movies", "Sports",
        "Religious", "Kids", "Documentary", "Music",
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
