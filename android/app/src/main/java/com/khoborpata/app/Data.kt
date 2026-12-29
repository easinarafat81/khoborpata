package com.khoborpata.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * পত্রিকা/প্রকাশনা। health fieldগুলো backend `/api/sources`-এর health থেকে আসে;
 * পুরোনো JSON/seed-এ না থাকলে নিরাপদ default: healthOk=null (অজানা — ব্যর্থ নয়),
 * itemCount=-1 (অজানা), lastSuccessAt=""। UI যেন "অজানা"কে "মৃত" না ভাবে।
 */
data class Source(
    val id: String, val name: String, val type: String, val enabled: Boolean,
    val own: Boolean = false,
    val healthOk: Boolean? = null,
    val lastSuccessAt: String = "",
    val itemCount: Int = -1,
    val healthError: String = ""
)

/** অটোমেটিক সামারি: "এক নজরে" লেখা + bullet; limited = সীমিত তথ্যের ভিত্তিতে */
data class AutoSummary(
    val text: String, val bullets: List<String>, val limited: Boolean, val method: String,
    // যৌথ সামারি হলে কোন কোন পত্রিকার তথ্য মেশানো হয়েছে (v1.5.0)
    val jointSources: List<String> = emptyList()
)
data class Story(
    val id: String, val sourceId: String, val sourceName: String, val title: String,
    val summary: String, val imageUrl: String, val url: String, val publishedAt: String,
    val category: String, val district: String, val own: Boolean, val bodyText: String,
    val autoSummary: AutoSummary? = null
) {
    val epochMs: Long get() = parseTime(publishedAt)
}
data class Cluster(
    val id: String, val title: String, val storyIds: List<String>, val firstAt: String, val latestAt: String,
    val autoSummary: AutoSummary? = null
)
/**
 * categoryCounts: বিভাগের বাংলা নাম -> backend-এর মোট খবরের সংখ্যা
 * (home-এর `categories[].count`; হাতে থাকা ~৪৯ খবরের উপসেট নয়)।
 * পুরোনো JSON/seed-এ categories না থাকলে খালি map — UI তখন feed থেকে গুনবে।
 */
data class Feed(
    val generatedAt: String, val configVersion: Int, val sources: List<Source>,
    val stories: List<Story>, val clusters: List<Cluster>, val breakingId: String = "",
    val categoryCounts: Map<String, Int> = emptyMap()
)

/** ISO তারিখ -> epoch ms; ভুল/খালি হলে ০ (কাঁচা লেখা কখনো UI-তে যাবে না)। */
fun parseTime(s: String): Long {
    val v = s.trim()
    if (v.isEmpty()) return 0L
    return try {
        OffsetDateTime.parse(v).toInstant().toEpochMilli()
    } catch (e: Exception) {
        try { java.time.Instant.parse(v).toEpochMilli() } catch (e2: Exception) { 0L }
    }
}

/** ভবিষ্যতের তারিখ (ঘড়ির ফারাক/ভুল data) এখনকার সময়ে আটকে দেওয়া হয়। */
private fun clampToNow(ms: Long, nowMs: Long): Long = if (ms > nowMs) nowMs else ms

/**
 * পূর্ণ তারিখ বাংলায়: "২৯ ডিসেম্বর, দুপুর ১:৪৭" (অন্য বছর হলে বছরসহ)।
 * ভুল/খালি তারিখে "সময় জানা নেই" — আগের মতো কাঁচা ISO লেখা নয় (audit ৪০)।
 */
fun formatTime(s: String, nowMs: Long = System.currentTimeMillis()): String {
    val parsed = parseTime(s); if (parsed <= 0L) return "সময় জানা নেই"
    val ms = clampToNow(parsed, nowMs)
    val zone = java.time.ZoneId.of("Asia/Dhaka")
    val dt = java.time.Instant.ofEpochMilli(ms).atZone(zone)
    val nowYear = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).year
    val months = arrayOf("জানুয়ারি","ফেব্রুয়ারি","মার্চ","এপ্রিল","মে","জুন","জুলাই","আগস্ট","সেপ্টেম্বর","অক্টোবর","নভেম্বর","ডিসেম্বর")
    val h = dt.hour
    val period = when {
        h < 5 -> "রাত"; h < 12 -> "সকাল"; h < 15 -> "দুপুর"
        h < 18 -> "বিকেল"; h < 20 -> "সন্ধ্যা"; else -> "রাত"
    }
    val h12 = if (h % 12 == 0) 12 else h % 12
    val year = if (dt.year != nowYear) " ${bnDigits(dt.year)}" else ""
    return "${bnDigits(dt.dayOfMonth)} ${months[dt.monthValue - 1]}$year, $period ${bnDigits(h12)}:${bnDigits(dt.minute).padStart(2, '০')}"
}

/**
 * আপেক্ষিক সময়: "এইমাত্র" / "৫ মিনিট আগে" / "২ ঘণ্টা আগে" / "৩ দিন আগে";
 * ৭ দিনের পুরোনো হলে পূর্ণ তারিখ। ভবিষ্যতের তারিখে "এইমাত্র",
 * ভুল তারিখে "সময় জানা নেই" (audit ৪০)।
 */
fun relativeTime(s: String, nowMs: Long = System.currentTimeMillis()): String {
    val ms = parseTime(s); if (ms <= 0L) return "সময় জানা নেই"
    val diffMin = (nowMs - clampToNow(ms, nowMs)) / 60_000L
    return when {
        diffMin < 1 -> "এইমাত্র"
        diffMin < 60 -> "${bnDigits(diffMin.toInt())} মিনিট আগে"
        diffMin < 60 * 24 -> "${bnDigits((diffMin / 60).toInt())} ঘণ্টা আগে"
        diffMin < 60 * 24 * 7 -> "${bnDigits((diffMin / (60 * 24)).toInt())} দিন আগে"
        else -> formatTime(s, nowMs)
    }
}

/** কার্ড/article-এর জন্য: "২ ঘণ্টা আগে · ২৯ ডিসেম্বর, দুপুর ১:৪৭"। */
fun timeLabel(s: String, nowMs: Long = System.currentTimeMillis()): String {
    if (parseTime(s) <= 0L) return "সময় জানা নেই"
    val rel = relativeTime(s, nowMs)
    val full = formatTime(s, nowMs)
    return if (rel == full) full else "$rel · $full"
}

object FeedParser {
    /** autoSummary না থাকলে/ভাঙা হলে null — পুরোনো seed/API-তেও অ্যাপ চলবে */
    fun parseAutoSummary(o: JSONObject): AutoSummary? {
        val a = o.optJSONObject("autoSummary") ?: return null
        val text = if (a.isNull("text")) "" else a.optString("text")
        val bullets = mutableListOf<String>()
        val ba = a.optJSONArray("bullets")
        if (ba != null) for (i in 0 until ba.length()) {
            val b = ba.optString(i).trim()
            if (b.isNotEmpty()) bullets += b
        }
        if (text.isBlank() && bullets.isEmpty()) return null
        val joint = mutableListOf<String>()
        val ja = a.optJSONArray("jointSources")
        if (ja != null) for (i in 0 until ja.length()) {
            val n = ja.optString(i).trim()
            if (n.isNotEmpty()) joint += n
        }
        return AutoSummary(text, bullets, a.optBoolean("limited", false),
            a.optString("method", "extractive"), joint)
    }

    /** একটা source object; health nested (`health:{...}`) বা flat — দুটোই চলবে। */
    fun parseSource(s: JSONObject): Source {
        fun str(o: JSONObject, key: String) = if (o.isNull(key)) "" else o.optString(key)
        val health = s.optJSONObject("health")
        val type = str(s, "type").ifEmpty { "external" }
        val healthOk: Boolean? = when {
            health != null && health.has("ok") && !health.isNull("ok") -> health.optBoolean("ok")
            s.has("healthOk") && !s.isNull("healthOk") -> s.optBoolean("healthOk")
            else -> null // অজানা — ব্যর্থ বলে ধরা হবে না
        }
        val itemCount = when {
            health != null && health.has("itemCount") && !health.isNull("itemCount") ->
                health.optInt("itemCount", -1)
            s.has("itemCount") && !s.isNull("itemCount") -> s.optInt("itemCount", -1)
            else -> -1
        }
        return Source(
            id = str(s, "id"), name = str(s, "name"), type = type,
            enabled = s.optBoolean("enabled", true),
            own = s.optBoolean("own", false) || type == "own",
            healthOk = healthOk,
            lastSuccessAt = health?.let { str(it, "lastSuccessAt") }
                ?.ifEmpty { str(s, "lastSuccessAt") } ?: str(s, "lastSuccessAt"),
            itemCount = itemCount.coerceAtLeast(-1),
            healthError = health?.let { str(it, "error") } ?: str(s, "healthError")
        )
    }

    /** home-এর `categories:[{id,name,count}]` -> বাংলা নাম অনুযায়ী count। */
    fun parseCategoryCounts(o: JSONObject): Map<String, Int> {
        val ca = o.optJSONArray("categories") ?: return emptyMap()
        val counts = mutableMapOf<String, Int>()
        for (i in 0 until ca.length()) {
            val c = ca.optJSONObject(i) ?: continue
            if (!c.has("count") || c.isNull("count")) continue
            val id = if (c.isNull("id")) "" else c.optString("id")
            val name = if (c.isNull("name")) "" else c.optString("name")
            // Story.category ও CATEGORIES দুটোই বাংলা নাম — key-ও বাংলা,
            // যাতে UI সরাসরি feed.categoryCounts["জাতীয়"] পড়তে পারে।
            val key = when {
                id.isNotBlank() -> categoryBn(id)
                name.isNotBlank() -> name.trim()
                else -> continue
            }
            val n = c.optInt("count", 0).coerceAtLeast(0)
            counts[key] = (counts[key] ?: 0) + n
        }
        return counts
    }

    private fun parseStory(s: JSONObject): Story? {
        fun str(key: String) = if (s.isNull(key)) "" else s.optString(key)
        if (str("id").isBlank()) return null // id ছাড়া খবর bookmark/cluster-এ মিলবে না
        return Story(
            str("id"), str("sourceId"), str("sourceName"), str("title"),
            str("summary"), str("imageUrl"), str("url"), str("publishedAt"),
            categoryBn(str("category")), str("district"), s.optBoolean("own"), str("bodyText"),
            parseAutoSummary(s)
        )
    }

    fun parse(json: String): Feed {
        val o = JSONObject(json)
        val sources = mutableListOf<Source>()
        val sa = o.optJSONArray("sources")
        if (sa != null) for (i in 0 until sa.length()) {
            // ভাঙা element-এ পুরো feed ফেলে দেওয়া নয় — শুধু ওইটা বাদ
            val s = sa.optJSONObject(i) ?: continue
            if (s.optString("id").isBlank()) continue
            sources += parseSource(s)
        }
        val stories = mutableListOf<Story>()
        // /api/home-এর পুরোনো schema-তে stories ছিল না (latest/ownLatest/breaking) —
        // সেটাও মেনে নেওয়া হয়, নইলে সফল response-ও ফেলে দিয়ে "অফলাইন" দেখাত।
        // /api/story/:id দেয় {story:{...}} — সেটাও এখানেই খোলা হয় (আগে Api
        // পুরো wrapper-টাকেই story ভেবে id/bodyText খালি পেত, own লেখা আসত না)।
        // /api/story-র sameEvent/related-ও story হিসেবে আসে — আর্টিকেল
        // পাতায় সম্পর্কিত খবর backend থেকেই (শুধু home উপসেট নয়)
        val storyArrays = listOfNotNull(
            o.optJSONObject("story")?.let { JSONArray().put(it) },
            o.optJSONArray("stories"), o.optJSONArray("latest"), o.optJSONArray("ownLatest"),
            o.optJSONArray("sameEvent"), o.optJSONArray("related"))
        val seenIds = mutableSetOf<String>()
        for (ta in storyArrays) for (i in 0 until ta.length()) {
            val s = ta.optJSONObject(i) ?: continue
            val story = parseStory(s) ?: continue
            if (seenIds.add(story.id)) stories += story
        }
        o.optJSONObject("breaking")?.let { b ->
            parseStory(b)?.let { if (seenIds.add(it.id)) stories += it }
        }
        if (sources.isEmpty()) {
            val seenSrc = mutableSetOf<String>()
            for (st in stories) if (st.sourceId.isNotEmpty() && seenSrc.add(st.sourceId))
                sources += Source(st.sourceId, st.sourceName, if (st.own) "own" else "external", true, own = st.own)
        }
        val clusters = mutableListOf<Cluster>()
        val ca = o.optJSONArray("clusters")
        if (ca != null) for (i in 0 until ca.length()) {
            val c = ca.optJSONObject(i) ?: continue
            if (c.optString("id").isBlank()) continue
            val ids = mutableListOf<String>()
            val ia = c.optJSONArray("storyIds")
            if (ia != null) for (j in 0 until ia.length()) {
                val id = ia.optString(j)
                if (id.isNotBlank()) ids += id
            }
            clusters += Cluster(c.optString("id"), c.optString("title"), ids, c.optString("firstAt"), c.optString("latestAt"), parseAutoSummary(c))
        }
        return Feed(
            o.optString("generatedAt"), o.optInt("configVersion", 1), sources, stories, clusters,
            if (o.isNull("breakingId")) "" else o.optString("breakingId"),
            parseCategoryCounts(o)
        )
    }
}

object NewsLogic {
    /** block করা source/keyword বাদ; disabled source-ও বাদ */
    fun visible(feed: Feed, blockedSources: Set<String>, blockedKeywords: Set<String>): List<Story> {
        val disabled = feed.sources.filter { !it.enabled }.map { it.id }.toSet()
        val kws = blockedKeywords.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        // epoch একবারই হিসাব (comparator-এ বারবার তারিখ parse নয়)
        return feed.stories.filter { st ->
            st.sourceId !in blockedSources && st.sourceId !in disabled &&
                kws.none { kw -> (st.title + " " + st.summary).lowercase(Locale.ROOT).contains(kw) }
        }.map { it to it.epochMs }.sortedByDescending { it.second }.map { it.first }
    }

    fun search(stories: List<Story>, query: String): List<Story> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return stories
        return stories.filter {
            (it.title + " " + it.summary + " " + it.sourceName + " " + it.category + " " + it.district)
                .lowercase(Locale.ROOT).contains(q)
        }
    }

    /**
     * তোমার জন্য: follow মিল + নতুনত্ব, দুটোই বয়সে ক্ষয় হয় (audit ৩৯)।
     * আগে ক্ষয় ছিল না বলে ৩ দিনের পুরোনো followed খবর টাটকা খবরের ওপরে উঠত।
     */
    fun forYou(
        stories: List<Story>, followTopics: Set<String>, followDistricts: Set<String>,
        followSources: Set<String>, nowMs: Long = System.currentTimeMillis()
    ): List<Story> =
        stories.map { Triple(it, scoreAt(it, followTopics, followDistricts, followSources, nowMs), it.epochMs) }
            .sortedWith(compareByDescending<Triple<Story, Double, Long>> { it.second }.thenByDescending { it.third })
            .map { it.first }

    /**
     * score = নতুনত্ব (সর্বোচ্চ ৪, অর্ধায়ু ১২ ঘণ্টা) + follow পয়েন্ট (জেলা ৪,
     * বিষয় ৩, পত্রিকা ২; অর্ধায়ু ৩৬ ঘণ্টা — follow প্রাসঙ্গিকতা ধীরে কমে)।
     * ফলে টাটকা সাধারণ খবর (~৪) ৩ দিনের পুরোনো জেলা-follow খবরকে (~১.১)
     * ছাড়িয়ে যায়, কিন্তু ৬ ঘণ্টার জেলা-follow খবর (~৬.৪) সবার ওপরে থাকে।
     * তারিখ অজানা হলে বয়স ৭২ ঘণ্টা ধরা হয়; ভবিষ্যতের তারিখে বয়স ০।
     * নিজের সাইটের পোস্টে বাড়তি সুবিধা নয় — সবার সঙ্গে সমানভাবে মিশবে।
     */
    fun scoreAt(st: Story, topics: Set<String>, districts: Set<String>, sources: Set<String>, nowMs: Long): Double {
        var follow = 0.0
        if (st.category in topics) follow += 3.0
        if (st.district.isNotEmpty() && st.district in districts) follow += 4.0
        if (st.sourceId in sources) follow += 2.0
        val epoch = st.epochMs
        val ageHours = if (epoch <= 0L) 72.0
            else ((nowMs - epoch).coerceAtLeast(0L) / 3_600_000.0)
        val freshness = 4.0 * 0.5.pow(ageHours / 12.0)
        return freshness + follow * 0.5.pow(ageHours / 36.0)
    }

    /** পুরোনো Int score (সামঞ্জস্যের জন্য); নতুন কোড scoreAt/forYou ব্যবহার করবে। */
    fun score(st: Story, topics: Set<String>, districts: Set<String>, sources: Set<String>): Int =
        scoreAt(st, topics, districts, sources, System.currentTimeMillis()).roundToInt()

    fun whyShown(st: Story, topics: Set<String>, districts: Set<String>, sources: Set<String>): String = when {
        st.district.isNotEmpty() && st.district in districts -> "আপনি ${st.district} অনুসরণ করেন"
        st.category in topics -> "আপনি ‘${st.category}’ বিষয় অনুসরণ করেন"
        st.sourceId in sources -> "আপনি ${st.sourceName} অনুসরণ করেন"
        st.own -> "নিজের প্রকাশনা থেকে"
        else -> "সর্বশেষ খবর থেকে"
    }

    fun clusterStories(feed: Feed, cluster: Cluster, visibleIds: Set<String>): List<Story> {
        val byId = feed.stories.associateBy { it.id }
        return cluster.storyIds.mapNotNull { byId[it] }.filter { it.id in visibleIds }.sortedBy { it.epochMs }
    }

    fun clusterForStory(feed: Feed, storyId: String): Cluster? =
        feed.clusters.firstOrNull { storyId in it.storyIds && it.storyIds.size > 1 }

    /** তুলনা সাজানো: "time" = আগে থেকে পরে; "follow" = follow করা source আগে */
    fun sortCompare(stories: List<Story>, mode: String, followSources: Set<String>): List<Story> =
        if (mode == "follow") stories.sortedWith(compareByDescending<Story> { it.sourceId in followSources }.thenBy { it.epochMs })
        else stories.sortedBy { it.epochMs }

    /** মিল: সব headline-এ থাকা শব্দ; পার্থক্য: প্রতিটি headline-এর আলাদা শব্দ */
    fun commonWords(stories: List<Story>): List<String> {
        if (stories.size < 2) return emptyList()
        val sets = stories.map { words(it.title).toSet() }
        return sets.reduce { a, b -> a.intersect(b) }.filter { it.length >= 2 }.sorted()
    }

    fun uniqueWords(story: Story, others: List<Story>): List<String> {
        val otherWords = others.flatMap { words(it.title) }.toSet()
        return words(story.title).filter { it.length >= 2 && it !in otherWords }.distinct()
    }

    fun words(text: String): List<String> =
        text.replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s-]"), " ").split(Regex("\\s+")).map { it.trim('-') }.filter { it.isNotEmpty() }
}

val CATEGORIES = listOf(
    "জাতীয়", "রাজনীতি", "অর্থনীতি ও ব্যবসা", "আমদানি-রপ্তানি ও কাস্টমস", "আন্তর্জাতিক",
    "জেলা", "খেলা", "বিনোদন", "প্রযুক্তি", "শিক্ষা", "চাকরি", "স্বাস্থ্য", "ধর্ম", "ইতিহাস ও ফিচার", "ভিডিও"
)

val DISTRICTS64 = listOf(
    "ঢাকা","গাজীপুর","নারায়ণগঞ্জ","টাঙ্গাইল","কিশোরগঞ্জ","মানিকগঞ্জ","মুন্সীগঞ্জ","নরসিংদী","ফরিদপুর","গোপালগঞ্জ","মাদারীপুর","রাজবাড়ী","শরীয়তপুর",
    "চট্টগ্রাম","কক্সবাজার","কুমিল্লা","ফেনী","ব্রাহ্মণবাড়িয়া","রাঙ্গামাটি","নোয়াখালী","চাঁদপুর","লক্ষ্মীপুর","খাগড়াছড়ি","বান্দরবান",
    "খুলনা","যশোর","সাতক্ষীরা","বাগেরহাট","নড়াইল","চুয়াডাঙ্গা","কুষ্টিয়া","মাগুরা","ঝিনাইদহ","মেহেরপুর",
    "রাজশাহী","বগুড়া","পাবনা","সিরাজগঞ্জ","নাটোর","জয়পুরহাট","চাঁপাইনবাবগঞ্জ","নওগাঁ",
    "রংপুর","দিনাজপুর","গাইবান্ধা","কুড়িগ্রাম","লালমনিরহাট","নীলফামারী","পঞ্চগড়","ঠাকুরগাঁও",
    "বরিশাল","পটুয়াখালী","ভোলা","পিরোজপুর","বরগুনা","ঝালকাঠি",
    "সিলেট","মৌলভীবাজার","হবিগঞ্জ","সুনামগঞ্জ",
    "ময়মনসিংহ","জামালপুর","নেত্রকোণা","শেরপুর"
)

/** Backend category slug -> বাংলা নাম (seed/API দুটোতেই একই; বাংলা নাম এলে যেমন আছে) */
fun categoryBn(slug: String): String = when (slug.trim().lowercase(Locale.ROOT)) {
    "national" -> "জাতীয়"; "politics" -> "রাজনীতি"; "economy" -> "অর্থনীতি ও ব্যবসা"
    "trade-customs", "import-export-customs", "customs", "trade" -> "আমদানি-রপ্তানি ও কাস্টমস"
    "international" -> "আন্তর্জাতিক"; "district" -> "জেলা"; "sports" -> "খেলা"
    "entertainment" -> "বিনোদন"; "technology" -> "প্রযুক্তি"; "education" -> "শিক্ষা"
    "jobs" -> "চাকরি"; "health" -> "স্বাস্থ্য"; "religion" -> "ধর্ম"
    "history-feature", "history", "feature" -> "ইতিহাস ও ফিচার"; "video" -> "ভিডিও"
    else -> slug.trim()
}

/** বাংলা সংখ্যা (সব পাতায় একই) */
fun bnDigits(n: Int): String = bnDigits(n.toLong())
fun bnDigits(n: Long): String {
    val bn = arrayOf("০", "১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯")
    return n.toString().map { if (it.isDigit()) bn[it - '0'] else it }.joinToString("")
}

/** "সর্বশেষ হালনাগাদ" লেখা — now প্যারামিটার থাকায় unit test করা যায়। */
fun lastUpdatedLabel(epochMs: Long, nowMs: Long): String {
    if (epochMs <= 0L) return "এখনো হালনাগাদ হয়নি"
    val diffMin = ((nowMs - epochMs) / 60000L).coerceAtLeast(0L)
    return when {
        diffMin < 1 -> "এইমাত্র হালনাগাদ"
        diffMin < 60 -> "${bnDigits(diffMin.toInt())} মিনিট আগে হালনাগাদ"
        diffMin < 60 * 24 -> "${bnDigits((diffMin / 60).toInt())} ঘণ্টা আগে হালনাগাদ"
        else -> "${bnDigits((diffMin / (60 * 24)).toInt())} দিন আগে হালনাগাদ"
    }
}

/** অটো refresh বিরতি ও নতুন-খবর শনাক্তকরণ (pure logic, unit-tested)। */
object RefreshLogic {
    val optionsMinutes = listOf(5, 15, 30, 0) // ০ = বন্ধ

    fun label(minutes: Int): String = when (minutes) {
        0 -> "বন্ধ"
        else -> "${bnDigits(minutes)} মিনিট"
    }

    /** পরের auto refresh-এর delay (ms); বন্ধ থাকলে -১। */
    fun nextDelayMs(minutes: Int): Long =
        if (minutes <= 0) -1L else minutes * 60_000L

    /** সেটিংসের মান বৈধ তালিকায় না থাকলে default ১৫। */
    fun sanitize(minutes: Int): Int = if (minutes in optionsMinutes) minutes else 15

    /** নতুন feed-এ আগের feed-এ না-থাকা খবরের সংখ্যা। */
    fun newStoryCount(oldIds: Set<String>, newFeed: Feed): Int =
        newFeed.stories.count { it.id !in oldIds }

    /** অটো refresh-এ নতুন খবর এলে pill দেখাবে কিনা (config বদলালে সরাসরি sync, pill নয়)। */
    fun shouldShowPill(oldIds: Set<String>, newFeed: Feed, configChanged: Boolean): Boolean =
        !configChanged && newStoryCount(oldIds, newFeed) > 0
}

/**
 * Refresh অবস্থা (audit ২৬): আগে চালুর পর cache টাটকা থাকলেও প্রথম fetch
 * শেষ না হওয়া পর্যন্ত "অফলাইন তথ্য" লেখা থাকত — ভুল নির্দেশ। এখন তিন
 * অবস্থা আলাদা: হালনাগাদ হচ্ছে / সফল / অফলাইন (+ শুরুর IDLE)।
 * Api.refreshStatus এই অবস্থা প্রকাশ করে; UI refreshStatusLabel দেখাবে।
 */
enum class RefreshState { IDLE, REFRESHING, SUCCESS, OFFLINE }

data class RefreshStatus(
    val state: RefreshState = RefreshState.IDLE,
    /** সর্বশেষ সফল যাচাইয়ের সময় (epoch ms, 304-ও সফল); ০ = এখনো হয়নি */
    val lastSuccessAtMs: Long = 0L,
    /** সর্বশেষ চেষ্টা শুরুর সময় (epoch ms) */
    val lastAttemptAtMs: Long = 0L,
    /** feed-এর generatedAt (epoch ms) — fetch সময় নয়, খবরের তৈরি সময় */
    val generatedAtMs: Long = 0L,
    /** শেষ সফল যাচাইয়ে server 304 দিয়েছিল কিনা (বিষয়বস্তু বদলায়নি) */
    val notModified: Boolean = false
)

/** অবস্থার সৎ বাংলা লেখা — ধীর নেটেও ব্যবহারকারী বুঝবে এখন কী হচ্ছে। */
fun refreshStatusLabel(status: RefreshStatus, nowMs: Long = System.currentTimeMillis()): String {
    val last = lastUpdatedLabel(status.lastSuccessAtMs, nowMs)
    return when (status.state) {
        RefreshState.REFRESHING ->
            if (status.lastSuccessAtMs > 0) "হালনাগাদ হচ্ছে… · $last"
            else "হালনাগাদ হচ্ছে…"
        RefreshState.SUCCESS -> "সর্বশেষ হালনাগাদ: $last"
        RefreshState.OFFLINE ->
            if (status.lastSuccessAtMs > 0) "অফলাইন — সংরক্ষিত খবর দেখাচ্ছে · $last"
            else "অফলাইন — সংযোগ পেলে হালনাগাদ হবে"
        RefreshState.IDLE ->
            if (status.lastSuccessAtMs > 0) "সংরক্ষিত খবর · $last"
            else "খবর লোড হচ্ছে…"
    }
}

/**
 * Process death-এর পর UI অবস্থা ফেরত (audit ৩৬): navigation stack, tab,
 * filter, search, scroll। Prefs.saveUiState/loadUiState সংরক্ষণ করে;
 * MainActivity প্রতিটি navigation/filter বদলে save করে, onCreate-তে
 * (savedInstanceState থাকলে বা prefs-এ থাকলে) restore করে।
 * stack-এর প্রতিটি entry UiStateCodec.screenToken দিয়ে তৈরি opaque token।
 */
data class SavedUiState(
    val stack: List<String> = emptyList(),
    val tab: String = "home",
    val latestCat: String = "সব",
    val latestSource: String = "সব",
    val compareSort: String = "time",
    val searchQuery: String = "",
    val scrollPositions: Map<String, Int> = emptyMap()
)

object UiStateCodec {
    /** Screen token: kind + key + title (JSON, তাই title-এ ":" থাকলেও ভাঙে না)। */
    fun screenToken(kind: String, key: String = "", title: String = ""): String =
        JSONObject().put("k", kind).put("key", key).put("t", title).toString()

    /** token -> (kind, key, title); ভাঙা token হলে null (ওই entry বাদ যাবে)। */
    fun parseScreenToken(token: String): Triple<String, String, String>? = try {
        val o = JSONObject(token)
        val kind = o.optString("k")
        if (kind.isBlank()) null else Triple(kind, o.optString("key"), o.optString("t"))
    } catch (e: Exception) { null }

    fun encode(state: SavedUiState): String {
        val scroll = JSONObject()
        state.scrollPositions.entries.take(30).forEach { scroll.put(it.key, it.value) }
        return JSONObject()
            .put("stack", JSONArray(state.stack.takeLast(20)))
            .put("tab", state.tab)
            .put("latestCat", state.latestCat)
            .put("latestSource", state.latestSource)
            .put("compareSort", state.compareSort)
            .put("searchQuery", state.searchQuery.take(200))
            .put("scroll", scroll)
            .toString()
    }

    /** ভাঙা/পুরোনো JSON হলে null — অ্যাপ home থেকে শুরু হবে, crash নয়। */
    fun decode(json: String?): SavedUiState? {
        if (json.isNullOrBlank()) return null
        return try {
            val o = JSONObject(json)
            val stack = mutableListOf<String>()
            val sa = o.optJSONArray("stack")
            if (sa != null) for (i in 0 until sa.length()) {
                val token = sa.optString(i)
                if (parseScreenToken(token) != null) stack += token
            }
            val scroll = mutableMapOf<String, Int>()
            val so = o.optJSONObject("scroll")
            if (so != null) {
                val keys = so.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    scroll[k] = so.optInt(k, 0).coerceAtLeast(0)
                }
            }
            SavedUiState(
                stack = stack.takeLast(20),
                tab = o.optString("tab", "home").ifBlank { "home" },
                latestCat = o.optString("latestCat", "সব").ifBlank { "সব" },
                latestSource = o.optString("latestSource", "সব").ifBlank { "সব" },
                compareSort = o.optString("compareSort", "time").ifBlank { "time" },
                searchQuery = o.optString("searchQuery", "").take(200),
                scrollPositions = scroll
            )
        } catch (e: Exception) { null }
    }
}

/** পত্রিকা অনুযায়ী accent রঙের index — sourceId থেকে স্থির hash (pure)। */
fun sourceAccentIndex(sourceId: String, paletteSize: Int): Int {
    if (paletteSize <= 0) return 0
    var h = 0
    for (c in sourceId) h = h * 31 + c.code
    return ((h % paletteSize) + paletteSize) % paletteSize
}

/** Backend `/api/app-update` manifest: {versionCode, versionName, apkUrl, notes, mandatory} */
data class AppUpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val notes: String,
    val mandatory: Boolean
)

/**
 * Update manifest-এর নমনীয় parse + version তুলনা (pure logic, unit-tested)।
 * ভুল/অসম্পূর্ণ manifest হলে null — বানানো update কখনো দেখানো হবে না।
 * APK URL শুধু https হলেই গ্রহণ (install-এর নিরাপত্তা)।
 */
object AppUpdateLogic {
    fun parse(json: String): AppUpdateManifest? {
        val o = try { JSONObject(json) } catch (e: Exception) { return null }
        val code = when {
            o.has("versionCode") && !o.isNull("versionCode") ->
                o.optString("versionCode").trim().toIntOrNull() ?: o.optInt("versionCode", 0)
            else -> 0
        }
        val name = o.optString("versionName").trim()
        val url = listOf("apkUrl", "downloadUrl", "url")
            .map { o.optString(it).trim() }.firstOrNull { it.isNotEmpty() } ?: ""
        if (url.isEmpty() || !url.startsWith("https://", ignoreCase = true)) return null
        if (code <= 0 && name.isEmpty()) return null
        val notes = when {
            o.optJSONArray("notes") != null -> {
                val arr = o.optJSONArray("notes")!!
                (0 until arr.length()).map { arr.optString(it).trim() }
                    .filter { it.isNotEmpty() }.joinToString("\n") { "• $it" }
            }
            else -> o.optString("notes").trim()
        }
        val mandatory = when {
            o.optBoolean("mandatory", false) -> true
            else -> o.optString("mandatory").trim().lowercase(Locale.ROOT) in setOf("true", "yes", "1")
        }
        return AppUpdateManifest(code, name, url, notes, mandatory)
    }

    /** versionCode থাকলে সেটাই প্রধান; না থাকলে versionName তুলনা। */
    fun isNewer(manifest: AppUpdateManifest, currentCode: Int, currentName: String): Boolean {
        if (manifest.versionCode > 0) return manifest.versionCode > currentCode
        if (manifest.versionName.isEmpty()) return false
        return compareVersionNames(manifest.versionName, currentName) > 0
    }

    /** "1.10.0" > "1.9.9" ধরনের সংখ্যাভিত্তিক তুলনা; suffix (-mvp ইত্যাদি) উপেক্ষা। */
    fun compareVersionNames(a: String, b: String): Int {
        fun parts(v: String) = v.substringBefore('-').split('.')
            .map { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        val pa = parts(a); val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }; val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }
}
