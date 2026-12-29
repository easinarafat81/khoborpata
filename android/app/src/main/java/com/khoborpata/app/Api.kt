package com.khoborpata.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Backend live: BuildConfig.API_BASE_URL = khoborpata-api Worker।
 * পথ: GET /api/home -> seed.json-এর একই schema-র Feed JSON।
 * ব্যর্থ হলে cache, তারপর assets/seed.json fallback।
 */
/** শুরুর feed কোথা থেকে এলো — সৎ "অফলাইন তথ্য" নির্দেশের জন্য। */
enum class FeedOrigin { CACHE, SEED }
data class InitialFeed(val feed: Feed, val origin: FeedOrigin, val cachedAt: Long)

object Api {
    fun loadInitial(context: Context, prefs: Prefs): Feed = loadInitialWithOrigin(context, prefs).feed

    fun loadInitialWithOrigin(context: Context, prefs: Prefs): InitialFeed {
        prefs.cachedFeed()?.let { json ->
            runCatching { return InitialFeed(FeedParser.parse(json), FeedOrigin.CACHE, prefs.cachedFeedAt()) }
        }
        return InitialFeed(loadSeed(context), FeedOrigin.SEED, 0L)
    }

    /** Backend deploy হয়েছে কিনা (API_BASE_URL বসানো আছে কিনা)। */
    fun isConfigured(): Boolean = BuildConfig.API_BASE_URL.trim().isNotEmpty()

    // ধীর নেটের জন্য (Easin-এর ফোনে 2.5KB/s দেখা গেছে): লম্বা timeout,
    // gzip (home ~82KB -> ~17KB) আর একবার retry।
    private fun getText(path: String): String? {
        val base = BuildConfig.API_BASE_URL.trim()
        if (base.isEmpty()) return null
        repeat(2) { attempt ->
            var conn: HttpURLConnection? = null
            try {
                conn = URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection
                conn.connectTimeout = 20000; conn.readTimeout = 30000
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("Accept-Encoding", "gzip")
                conn.setRequestProperty("User-Agent", "Khoborpata/${BuildConfig.VERSION_NAME} (Android)")
                if (conn.responseCode == 200) {
                    val raw = conn.inputStream
                    val stream = if (conn.contentEncoding?.contains("gzip", true) == true)
                        GZIPInputStream(raw) else raw
                    return stream.bufferedReader().use { it.readText() }
                }
            } catch (e: Exception) {
                // নিচে retry / null
            } finally { conn?.disconnect() }
            if (attempt == 0) try { Thread.sleep(800) } catch (e: Exception) { }
        }
        return null
    }

    fun loadSeed(context: Context): Feed {
        val json = context.assets.open("seed.json").bufferedReader().use { it.readText() }
        return FeedParser.parse(json)
    }

    /**
     * background thread থেকে ডাকতে হবে। সফল হলে Feed, নইলে null (cache/seed fallback চলবে)।
     * Feed-এর configVersion বদলালে সেটাই admin পরিবর্তন sync-এর সংকেত (MainActivity দেখে)।
     */
    fun fetchHome(prefs: Prefs): Feed? {
        val body = getText("/api/home") ?: return null
        return try {
            val feed = FeedParser.parse(body)
            if (feed.stories.isEmpty()) null else {
                prefs.cacheFeed(body)
                prefs.lastFeedAt = System.currentTimeMillis()
                feed
            }
        } catch (e: Exception) { null }
    }

    /**
     * অ্যাপ update manifest: GET /api/app-update ->
     * {versionCode, versionName, apkUrl, notes, mandatory}।
     * না পেলে/ভুল হলে null — নীরব ব্যর্থতা, বানানো update নয়।
     */
    /** একক খবরের পুরো তথ্য (নিজের সাইটের bodyTextসহ) — background thread। */
    fun fetchStory(id: String): Story? {
        val body = getText("/api/story/" + java.net.URLEncoder.encode(id, "UTF-8")) ?: return null
        return try {
            val feed = FeedParser.parse("{\"stories\":[" + body + "]}")
            feed.stories.firstOrNull()
        } catch (e: Exception) { null }
    }

    /** তালিকা route (/api/latest, /api/search) থেকে খবর — background thread। */
    fun fetchStories(path: String): List<Story> {
        val body = getText(path) ?: return emptyList()
        return try { FeedParser.parse(body).stories } catch (e: Exception) { emptyList() }
    }

    fun fetchUpdateManifest(): AppUpdateManifest? {
        val body = getText("/api/app-update") ?: return null
        return AppUpdateLogic.parse(body)
    }

    /**
     * APK download (background thread): cacheDir/updates/-এ, progress callbackসহ।
     * সফল হলে File, ব্যর্থ/বাতিল হলে null (আংশিক ফাইল মুছে ফেলা হয়)।
     */
    fun downloadApk(
        context: Context, manifest: AppUpdateManifest,
        isCancelled: () -> Boolean, onProgress: (percent: Int, doneBytes: Long, totalBytes: Long) -> Unit
    ): File? {
        var conn: HttpURLConnection? = null
        var outFile: File? = null
        var success = false
        return try {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val name = "khoborpata-${manifest.versionCode.takeIf { it > 0 } ?: manifest.versionName}.apk"
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            outFile = File(dir, name)
            conn = URL(manifest.apkUrl).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000; conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Khoborpata/${BuildConfig.VERSION_NAME} (Android)")
            if (conn.responseCode !in 200..299) return null
            val total = conn.contentLengthLong
            var done = 0L
            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelled()) return null
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n); done += n
                        onProgress(if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1, done, total)
                    }
                }
            }
            if (done <= 0L || (total > 0 && done < total)) null else { success = true; outFile }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
            if (!success) outFile?.delete() // ব্যর্থ/বাতিল হলে আংশিক ফাইল রাখা হবে না
        }
    }
}
