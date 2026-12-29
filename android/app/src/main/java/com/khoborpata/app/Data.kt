package com.khoborpata.app

import org.json.JSONObject
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class Source(val id: String, val name: String, val type: String, val enabled: Boolean)

/** অটোমেটিক সামারি: "এক নজরে" লেখা + bullet; limited = সীমিত তথ্যের ভিত্তিতে */
data class AutoSummary(val text: String, val bullets: List<String>, val limited: Boolean, val method: String)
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
data class Feed(val generatedAt: String, val configVersion: Int, val sources: List<Source>, val stories: List<Story>, val clusters: List<Cluster>, val breakingId: String = "")

fun parseTime(s: String): Long = try {
    OffsetDateTime.parse(s).toInstant().toEpochMilli()
} catch (e: Exception) {
    try { java.time.Instant.parse(s).toEpochMilli() } catch (e2: Exception) { 0L }
}

fun formatTime(s: String): String {
    val ms = parseTime(s); if (ms == 0L) return s
    val dt = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.of("Asia/Dhaka"))
    val bn = arrayOf("০","১","২","৩","৪","৫","৬","৭","৮","৯")
    fun b(n: Int) = n.toString().map { if (it.isDigit()) bn[it - '0'] else it }.joinToString("")
    val months = arrayOf("জানুয়ারি","ফেব্রুয়ারি","মার্চ","এপ্রিল","মে","জুন","জুলাই","আগস্ট","সেপ্টেম্বর","অক্টোবর","নভেম্বর","ডিসেম্বর")
    val h = dt.hour; val period = when { h < 6 -> "রাত"; h < 12 -> "সকাল"; h < 16 -> "দুপুর"; h < 19 -> "বিকেল"; else -> "রাত" }
    val h12 = if (h % 12 == 0) 12 else h % 12
    return "${b(dt.dayOfMonth)} ${months[dt.monthValue - 1]}, $period ${b(h12)}:${b(dt.minute).padStart(2, '০')}"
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
        return AutoSummary(text, bullets, a.optBoolean("limited", false), a.optString("method", "extractive"))
    }

    fun parse(json: String): Feed {
        val o = JSONObject(json)
        val sources = mutableListOf<Source>()
        val sa = o.optJSONArray("sources")
        if (sa != null) for (i in 0 until sa.length()) {
            val s = sa.getJSONObject(i)
            sources += Source(s.optString("id"), s.optString("name"), s.optString("type", "external"), s.optBoolean("enabled", true))
        }
        val stories = mutableListOf<Story>()
        // /api/home-এর পুরোনো schema-তে stories ছিল না (latest/ownLatest/breaking) —
        // সেটাও মেনে নেওয়া হয়, নইলে সফল response-ও ফেলে দিয়ে "অফলাইন" দেখাত।
        val storyArrays = listOfNotNull(
            o.optJSONArray("stories"), o.optJSONArray("latest"), o.optJSONArray("ownLatest"))
        val seenIds = mutableSetOf<String>()
        for (ta in storyArrays) for (i in 0 until ta.length()) {
            val s = ta.getJSONObject(i)
            if (!seenIds.add(s.optString("id"))) continue
            fun str(key: String) = if (s.isNull(key)) "" else s.optString(key)
            stories += Story(
                str("id"), str("sourceId"), str("sourceName"), str("title"),
                str("summary"), str("imageUrl"), str("url"), str("publishedAt"),
                categoryBn(str("category")), str("district"), s.optBoolean("own"), str("bodyText"),
                parseAutoSummary(s)
            )
        }
        o.optJSONObject("breaking")?.let { b ->
            if (seenIds.add(b.optString("id"))) {
                fun bstr(key: String) = if (b.isNull(key)) "" else b.optString(key)
                stories += Story(
                    bstr("id"), bstr("sourceId"), bstr("sourceName"), bstr("title"),
                    bstr("summary"), bstr("imageUrl"), bstr("url"), bstr("publishedAt"),
                    categoryBn(bstr("category")), bstr("district"), b.optBoolean("own"),
                    bstr("bodyText"), parseAutoSummary(b))
            }
        }
        if (sources.isEmpty()) {
            val seenSrc = mutableSetOf<String>()
            for (st in stories) if (st.sourceId.isNotEmpty() && seenSrc.add(st.sourceId))
                sources += Source(st.sourceId, st.sourceName, if (st.own) "own" else "external", true)
        }
        val clusters = mutableListOf<Cluster>()
        val ca = o.optJSONArray("clusters")
        if (ca != null) for (i in 0 until ca.length()) {
            val c = ca.getJSONObject(i)
            val ids = mutableListOf<String>()
            val ia = c.optJSONArray("storyIds")
            if (ia != null) for (j in 0 until ia.length()) ids += ia.optString(j)
            clusters += Cluster(c.optString("id"), c.optString("title"), ids, c.optString("firstAt"), c.optString("latestAt"), parseAutoSummary(c))
        }
        return Feed(o.optString("generatedAt"), o.optInt("configVersion", 1), sources, stories, clusters, if (o.isNull("breakingId")) "" else o.optString("breakingId"))
    }
}

object NewsLogic {
    /** block করা source/keyword বাদ; disabled source-ও বাদ */
    fun visible(feed: Feed, blockedSources: Set<String>, blockedKeywords: Set<String>): List<Story> {
        val disabled = feed.sources.filter { !it.enabled }.map { it.id }.toSet()
        val kws = blockedKeywords.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        return feed.stories.filter { st ->
            st.sourceId !in blockedSources && st.sourceId !in disabled &&
                kws.none { kw -> (st.title + " " + st.summary).lowercase(Locale.ROOT).contains(kw) }
        }.sortedByDescending { it.epochMs }
    }

    fun search(stories: List<Story>, query: String): List<Story> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return stories
        return stories.filter {
            (it.title + " " + it.summary + " " + it.sourceName + " " + it.category + " " + it.district)
                .lowercase(Locale.ROOT).contains(q)
        }
    }

    /** তোমার জন্য: follow মিললে এগিয়ে, তারপর নতুনত্ব */
    fun forYou(stories: List<Story>, followTopics: Set<String>, followDistricts: Set<String>, followSources: Set<String>): List<Story> =
        stories.sortedWith(compareByDescending<Story> { score(it, followTopics, followDistricts, followSources) }.thenByDescending { it.epochMs })

    fun score(st: Story, topics: Set<String>, districts: Set<String>, sources: Set<String>): Int {
        var s = 0
        if (st.category in topics) s += 3
        if (st.district.isNotEmpty() && st.district in districts) s += 4
        if (st.sourceId in sources) s += 2
        // নিজের সাইটের পোস্টে বাড়তি সুবিধা নয় — সবার সঙ্গে সমানভাবে মিশবে
        return s
    }

    fun whyShown(st: Story, topics: Set<String>, districts: Set<String>, sources: Set<String>): String = when {
        st.district.isNotEmpty() && st.district in districts -> "তুমি ${st.district} follow করো"
        st.category in topics -> "তুমি ‘${st.category}’ বিষয় follow করো"
        st.sourceId in sources -> "তুমি ${st.sourceName} follow করো"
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

/** Backend category slug -> বাংলা নাম (seed/API দুটোতেই একই) */
fun categoryBn(slug: String): String = when (slug) {
    "national" -> "জাতীয়"; "politics" -> "রাজনীতি"; "economy" -> "অর্থনীতি ও ব্যবসা"
    "trade-customs", "import-export-customs", "customs", "trade" -> "আমদানি-রপ্তানি ও কাস্টমস"
    "international" -> "আন্তর্জাতিক"; "district" -> "জেলা"; "sports" -> "খেলা"
    "entertainment" -> "বিনোদন"; "technology" -> "প্রযুক্তি"; "education" -> "শিক্ষা"
    "jobs" -> "চাকরি"; "health" -> "স্বাস্থ্য"; "religion" -> "ধর্ম"
    "history-feature", "history", "feature" -> "ইতিহাস ও ফিচার"; "video" -> "ভিডিও"
    else -> slug
}

/** বাংলা সংখ্যা (সব পাতায় একই) */
fun bnDigits(n: Int): String {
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
