package com.khoborpata.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/**
 * Backend live: BuildConfig.API_BASE_URL = khoborpata-api Worker।
 * পথ: GET /api/home -> Feed JSON। ব্যর্থ হলে cache, তারপর assets/seed.json।
 *
 * Refresh অবস্থা (audit ২৬): [refreshStatus] সবসময় সৎ অবস্থা বলে —
 * হালনাগাদ হচ্ছে / সফল / অফলাইন। UI [refreshStatusLabel] দেখাবে এবং
 * চাইলে [addRefreshListener] দিয়ে বদল শুনবে (callback main thread-এ)।
 * /api/home-এ ETag If-None-Match পাঠানো হয়: বিষয়বস্তু না বদলালে server
 * 304 দেয়, পুরো body ধীর নেটে আবার নামে না।
 */
/** শুরুর feed কোথা থেকে এলো — সৎ "অফলাইন তথ্য" নির্দেশের জন্য। */
enum class FeedOrigin { CACHE, SEED }
data class InitialFeed(val feed: Feed, val origin: FeedOrigin, val cachedAt: Long)

object Api {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<(RefreshStatus) -> Unit>()

    @Volatile
    var refreshStatus: RefreshStatus = RefreshStatus()
        private set

    private fun publish(status: RefreshStatus) {
        refreshStatus = status
        val copy = synchronized(listeners) { listeners.toList() }
        if (copy.isNotEmpty()) main.post { copy.forEach { runCatching { it(status) } } }
    }

    /** অবস্থা বদল শোনা (main thread callback); পাতা বন্ধ হলে remove করতে হবে। */
    fun addRefreshListener(listener: (RefreshStatus) -> Unit) {
        synchronized(listeners) { listeners += listener }
    }
    fun removeRefreshListener(listener: (RefreshStatus) -> Unit) {
        synchronized(listeners) { listeners -= listener }
    }

    fun loadInitial(context: Context, prefs: Prefs): Feed = loadInitialWithOrigin(context, prefs).feed

    fun loadInitialWithOrigin(context: Context, prefs: Prefs): InitialFeed {
        prefs.cachedFeed()?.let { json ->
            runCatching {
                val feed = FeedParser.parse(json)
                // cache থেকে শুরু: "অফলাইন" নয়, IDLE — যাচাই এখনো হয়নি
                publish(
                    RefreshStatus(
                        state = RefreshState.IDLE,
                        lastSuccessAtMs = prefs.lastFeedAt.takeIf { it > 0 } ?: prefs.cachedFeedAt(),
                        generatedAtMs = parseTime(feed.generatedAt)
                            .takeIf { it > 0 } ?: prefs.feedGeneratedAtMs
                    )
                )
                return InitialFeed(feed, FeedOrigin.CACHE, prefs.cachedFeedAt())
            }
        }
        val seed = loadSeed(context)
        publish(
            RefreshStatus(
                state = RefreshState.IDLE,
                generatedAtMs = parseTime(seed.generatedAt)
            )
        )
        return InitialFeed(seed, FeedOrigin.SEED, 0L)
    }

    /** Backend deploy হয়েছে কিনা (API_BASE_URL বসানো আছে কিনা)। */
    fun isConfigured(): Boolean = BuildConfig.API_BASE_URL.trim().isNotEmpty()

    private data class HttpResult(val body: String?, val etag: String, val notModified: Boolean)

    // ধীর নেটের জন্য (Easin-এর ফোনে 2.5KB/s দেখা গেছে): লম্বা timeout,
    // gzip (home ~82KB -> ~17KB), ETag 304, আর শুধু নেট/5xx-এ একবার retry
    // (404-এর মতো উত্তরে retry করে সময় নষ্ট নয়)। উত্তরের আকারেও সীমা —
    // অস্বাভাবিক বড় body memory-তে তোলা হবে না।
    private fun getText(path: String, etag: String? = null, maxBytes: Int = 4_194_304): HttpResult? {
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
                if (!etag.isNullOrEmpty()) conn.setRequestProperty("If-None-Match", etag)
                when (val code = conn.responseCode) {
                    200 -> {
                        val raw = conn.inputStream
                        val stream = if (conn.contentEncoding?.contains("gzip", true) == true)
                            GZIPInputStream(raw) else raw
                        val body = readLimited(stream, maxBytes) ?: return null
                        return HttpResult(body, conn.getHeaderField("ETag") ?: "", false)
                    }
                    304 -> return HttpResult(null, etag ?: "", true)
                    in 500..599, 429 -> {
                        // নিচে একবার retry
                        if (attempt == 1) return null
                    }
                    else -> return null // 4xx: retry-তে লাভ নেই
                }
            } catch (e: Exception) {
                if (attempt == 1) return null
            } finally { conn?.disconnect() }
            try { Thread.sleep(800) } catch (e: Exception) { }
        }
        return null
    }

    /** সীমা ছাড়ালে null — পুরো stream memory-তে নয়, টুকরো টুকরো পড়া। */
    private fun readLimited(stream: java.io.InputStream, maxBytes: Int): String? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        stream.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
        }
        return out.toString("UTF-8")
    }

    fun loadSeed(context: Context): Feed {
        val json = context.assets.open("seed.json").bufferedReader().use { it.readText() }
        return FeedParser.parse(json)
    }

    private val homeFetchInFlight = AtomicBoolean(false)

    /**
     * background thread থেকে ডাকতে হবে। সফল হলে Feed (304 হলে cache-এর
     * feed-ই, কারণ বিষয়বস্তু বদলায়নি), নইলে null (cache/seed fallback চলবে)।
     * অবস্থা [refreshStatus]-এ প্রকাশ হয়: শুরুতে REFRESHING, শেষে
     * SUCCESS/OFFLINE। একসঙ্গে দুটো home fetch চলবে না — দ্বিতীয়টা null
     * ফেরত দেবে কিন্তু অবস্থা OFFLINE করবে না (প্রথমটা চলমান)।
     * Feed-এর configVersion বদলালে সেটাই admin পরিবর্তন sync-এর সংকেত।
     */
    fun fetchHome(prefs: Prefs): Feed? {
        if (!homeFetchInFlight.compareAndSet(false, true)) return null
        val before = refreshStatus
        publish(
            before.copy(
                state = RefreshState.REFRESHING,
                lastAttemptAtMs = System.currentTimeMillis(),
                notModified = false
            )
        )
        try {
            val result = getText("/api/home", etag = prefs.homeEtag.ifEmpty { null })
            if (result == null) {
                publish(refreshStatus.copy(state = RefreshState.OFFLINE, notModified = false))
                return null
            }
            if (result.notModified) {
                val cached = prefs.cachedFeed()?.let { runCatching { FeedParser.parse(it) }.getOrNull() }
                if (cached != null && cached.stories.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    prefs.lastFeedAt = now
                    publish(
                        RefreshStatus(
                            state = RefreshState.SUCCESS,
                            lastSuccessAtMs = now,
                            lastAttemptAtMs = refreshStatus.lastAttemptAtMs,
                            generatedAtMs = parseTime(cached.generatedAt)
                                .takeIf { it > 0 } ?: prefs.feedGeneratedAtMs,
                            notModified = true
                        )
                    )
                    return cached
                }
                // ETag আছে কিন্তু cache নেই — ETag মুছে একবার শর্তহীন চেষ্টা
                prefs.homeEtag = ""
                val retry = getText("/api/home") ?: run {
                    publish(refreshStatus.copy(state = RefreshState.OFFLINE, notModified = false))
                    return null
                }
                return acceptHome(prefs, retry)
            }
            return acceptHome(prefs, result)
        } finally {
            homeFetchInFlight.set(false)
        }
    }

    private fun acceptHome(prefs: Prefs, result: HttpResult): Feed? {
        val body = result.body ?: run {
            publish(refreshStatus.copy(state = RefreshState.OFFLINE, notModified = false))
            return null
        }
        return try {
            val feed = FeedParser.parse(body)
            if (feed.stories.isEmpty()) {
                publish(refreshStatus.copy(state = RefreshState.OFFLINE, notModified = false))
                null
            } else {
                val now = System.currentTimeMillis()
                prefs.cacheFeed(body, result.etag.ifEmpty { null }, feed.generatedAt.ifEmpty { null })
                prefs.lastFeedAt = now
                publish(
                    RefreshStatus(
                        state = RefreshState.SUCCESS,
                        lastSuccessAtMs = now,
                        lastAttemptAtMs = refreshStatus.lastAttemptAtMs,
                        generatedAtMs = parseTime(feed.generatedAt),
                        notModified = false
                    )
                )
                feed
            }
        } catch (e: Exception) {
            publish(refreshStatus.copy(state = RefreshState.OFFLINE, notModified = false))
            null
        }
    }

    /** একক খবরের পুরো তথ্য (নিজের সাইটের bodyTextসহ) — background thread। */
    fun fetchStory(id: String): Story? {
        if (id.isBlank()) return null
        val body = getText("/api/story/" + java.net.URLEncoder.encode(id, "UTF-8"))?.body
            ?: return null
        return try {
            // backend দেয় {story:{...}, clusterId, sameEvent} — parser খোলে
            FeedParser.parse(body).stories.firstOrNull()
        } catch (e: Exception) { null }
    }

    /** আর্টিকেল detail-এর সব খবর (মূল + sameEvent + related) — background thread। */
    fun fetchStoryDetail(id: String): List<Story> {
        if (id.isBlank()) return emptyList()
        val body = getText("/api/story/" + java.net.URLEncoder.encode(id, "UTF-8"))?.body
            ?: return emptyList()
        return try { FeedParser.parse(body).stories } catch (e: Exception) { emptyList() }
    }

    /** তালিকা route (/api/latest, /api/search) থেকে খবর — background thread। */
    fun fetchStories(path: String): List<Story> {
        if (!path.startsWith("/api/")) return emptyList()
        val body = getText(path)?.body ?: return emptyList()
        return try { FeedParser.parse(body).stories } catch (e: Exception) { emptyList() }
    }

    /**
     * অ্যাপ update manifest: GET /api/app-update ->
     * {versionCode, versionName, apkUrl, notes, mandatory}।
     * না পেলে/ভুল হলে null — নীরব ব্যর্থতা, বানানো update নয়।
     */
    fun fetchUpdateManifest(): AppUpdateManifest? {
        val body = getText("/api/app-update")?.body ?: return null
        return AppUpdateLogic.parse(body)
    }

    /**
     * APK download (background thread): cacheDir/updates/-এ, progress callbackসহ।
     * সফল হলে File, ব্যর্থ/বাতিল হলে null (আংশিক ফাইল মুছে ফেলা হয়)।
     * শুধু https; আকারের সীমা ও ZIP (PK) চিহ্ন যাচাই — ভাঙা/ভুল ফাইল
     * install-এর দিকে যাবে না (signature যাচাই Android নিজে করে)।
     */
    fun downloadApk(
        context: Context, manifest: AppUpdateManifest,
        isCancelled: () -> Boolean, onProgress: (percent: Int, doneBytes: Long, totalBytes: Long) -> Unit
    ): File? {
        if (!manifest.apkUrl.startsWith("https://", ignoreCase = true)) return null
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
            if (total > MAX_APK_BYTES) return null
            var done = 0L
            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelled()) return null
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > MAX_APK_BYTES) return null
                        output.write(buf, 0, n)
                        onProgress(if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1, done, total)
                    }
                }
            }
            val looksLikeZip = outFile.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }
            if (done <= 0L || (total > 0 && done < total) || !looksLikeZip) null
            else { success = true; outFile }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
            if (!success) outFile?.delete() // ব্যর্থ/বাতিল হলে আংশিক ফাইল রাখা হবে না
        }
    }

    private const val MAX_APK_BYTES = 100L * 1024 * 1024
}

/**
 * ছবির cache (audit ২৭): memory LRU + disk cache + stream decode + আকার সীমা।
 * আগে MainActivity পুরো ছবি readBytes() দিয়ে memory-তে তুলত, disk cache
 * ছিল না বলে render হলেই আবার download হতে পারত।
 *
 * MainActivity-র loadImage বদলে এভাবে ডাকতে হবে:
 * ```
 * ImageCache.load(this, url, maxWidthPx = dp(720)) { bmp ->
 *     if (bmp != null && box.parent != null) box.addView(ImageView(this).apply {
 *         setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP
 *         layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
 *         contentDescription = "খবরের ছবি"
 *     })
 * }
 * ```
 * callback main thread-এ; ব্যর্থ হলে null (placeholder-ই থাকবে)।
 * শুধু https ছবি (cleartext বন্ধ) — http হলে সঙ্গে সঙ্গে null।
 */
object ImageCache {
    private const val MAX_DOWNLOAD_BYTES = 4L * 1024 * 1024   // এক ছবি সর্বোচ্চ ৪MB
    private const val MAX_DISK_BYTES = 24L * 1024 * 1024      // disk cache মোট ২৪MB
    private const val MAX_MEMORY_BYTES = 16L * 1024 * 1024    // memory cache মোট ১৬MB
    private const val MAX_ENTRIES = 24

    private val main = Handler(Looper.getMainLooper())
    private val memory = object : LinkedHashMap<String, Bitmap>(MAX_ENTRIES, 0.75f, true) {}
    private var memoryBytes = 0L
    private val inFlight = mutableMapOf<String, MutableList<(Bitmap?) -> Unit>>()

    /** memory cache-এ থাকলে সঙ্গে সঙ্গে (UI thread থেকে ডাকা যায়)। */
    fun cached(url: String): Bitmap? = synchronized(memory) { memory[url] }

    fun load(context: Context, url: String, maxWidthPx: Int = 1080, onResult: (Bitmap?) -> Unit) {
        cached(url)?.let { onResult(it); return }
        if (!url.startsWith("https://", ignoreCase = true)) { onResult(null); return }
        val appContext = context.applicationContext
        val first = synchronized(inFlight) {
            val waiters = inFlight.getOrPut(url) { mutableListOf() }
            waiters += onResult
            waiters.size == 1
        }
        if (!first) return // একই ছবি ইতিমধ্যে নামছে — ফল সবাই পাবে
        thread {
            val bmp = loadBlocking(appContext, url, maxWidthPx)
            val waiters = synchronized(inFlight) { inFlight.remove(url) } ?: emptyList()
            main.post { waiters.forEach { runCatching { it(bmp) } } }
        }
    }

    /** background thread-এর জন্য সরাসরি load (disk -> network -> decode)। */
    fun loadBlocking(context: Context, url: String, maxWidthPx: Int = 1080): Bitmap? {
        cached(url)?.let { return it }
        if (!url.startsWith("https://", ignoreCase = true)) return null
        val file = cacheFile(context, url)
        if (file.exists() && file.length() in 1..MAX_DOWNLOAD_BYTES) {
            decodeSampled(file, maxWidthPx)?.let { bmp ->
                file.setLastModified(System.currentTimeMillis())
                putMemory(url, bmp)
                return bmp
            }
            file.delete() // ভাঙা cache ফাইল
        }
        if (!downloadToFile(url, file)) return null
        pruneDisk(context)
        val bmp = decodeSampled(file, maxWidthPx)
        if (bmp == null) { file.delete(); return null }
        putMemory(url, bmp)
        return bmp
    }

    /** memory + disk দুটোই মোছা (logout-এ তথ্য মোছার সঙ্গে)। */
    fun clear(context: Context) {
        synchronized(memory) { memory.clear(); memoryBytes = 0L }
        thread { runCatching { cacheDir(context).deleteRecursively() } }
    }

    private fun putMemory(url: String, bmp: Bitmap) {
        synchronized(memory) {
            memory.put(url, bmp)?.let { memoryBytes -= it.byteCount }
            memoryBytes += bmp.byteCount
            val it = memory.entries.iterator()
            while ((memory.size > MAX_ENTRIES || memoryBytes > MAX_MEMORY_BYTES) && it.hasNext()) {
                val eldest = it.next()
                memoryBytes -= eldest.value.byteCount
                it.remove()
            }
        }
    }

    private fun cacheDir(context: Context): File =
        File(context.cacheDir, "image-cache").apply { mkdirs() }

    private fun cacheFile(context: Context, url: String): File {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(cacheDir(context), "$hash.img")
    }

    /** stream করে ফাইলে নামানো, সীমা ছাড়ালে বাতিল — memory-তে পুরো ছবি নয়। */
    private fun downloadToFile(url: String, dest: File): Boolean {
        var conn: HttpURLConnection? = null
        val tmp = File(dest.parentFile, dest.name + ".part")
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000; conn.readTimeout = 20000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Khoborpata/${BuildConfig.VERSION_NAME} (Android)")
            conn.setRequestProperty("Accept", "image/*")
            if (conn.responseCode !in 200..299) return false
            if (conn.contentLengthLong > MAX_DOWNLOAD_BYTES) return false
            var done = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > MAX_DOWNLOAD_BYTES) return false
                        output.write(buf, 0, n)
                    }
                }
            }
            if (done <= 0L) false else tmp.renameTo(dest) || run {
                tmp.copyTo(dest, overwrite = true); tmp.delete(); true
            }
        } catch (e: Exception) {
            false
        } finally {
            conn?.disconnect()
            if (tmp.exists()) tmp.delete()
        }
    }

    /**
     * ফাইল থেকে sampled decode: আগে মাপ (bounds), তারপর দরকারি sample-এ
     * আসল ছবি — বড় ছবিও প্রস্থ/উচ্চতা সীমার মধ্যে থাকে, RAM বাঁচে।
     */
    private fun decodeSampled(file: File, maxWidthPx: Int): Bitmap? {
        val maxW = maxWidthPx.coerceIn(64, 2160)
        val maxH = maxW * 2
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (bounds.outWidth > 12000 || bounds.outHeight > 12000) return null
        var sample = 1
        while (bounds.outWidth / sample > maxW || bounds.outHeight / sample > maxH) sample *= 2
        return try {
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /** disk cache ২৪MB ছাড়ালে সবচেয়ে পুরোনো ফাইল আগে মোছা। */
    private fun pruneDisk(context: Context) {
        runCatching {
            val files = cacheDir(context).listFiles()
                ?.filter { it.isFile && it.name.endsWith(".img") }
                ?.sortedBy { it.lastModified() } ?: return
            var total = files.sumOf { it.length() }
            for (f in files) {
                if (total <= MAX_DISK_BYTES) break
                total -= f.length()
                f.delete()
            }
        }
    }
}
