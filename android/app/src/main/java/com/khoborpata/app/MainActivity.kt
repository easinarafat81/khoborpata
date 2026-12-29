package com.khoborpata.app

import android.app.Activity
import android.app.DownloadManager
import android.content.Intent
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.io.File
import kotlin.concurrent.thread

sealed class Screen {
    object Onboarding : Screen()
    data class Tab(val name: String) : Screen()
    object Search : Screen()
    data class Article(val storyId: String) : Screen()
    data class Compare(val clusterId: String) : Screen()
    data class ListPage(val title: String, val kind: String, val key: String) : Screen()
    object SourcesManage : Screen()
    object KeywordsManage : Screen()
    object About : Screen()
    /** In-app browser: মূল পত্রিকার আসল পাতা WebView-তে, অপরিবর্তিত */
    data class Browser(val url: String, val sourceName: String) : Screen()
}

class MainActivity : Activity() {
    companion object {
        val TAB_NAMES = setOf("home", "latest", "cats", "saved", "my")
        val LIST_KINDS = setOf("category", "district", "source")
    }

    lateinit var prefs: Prefs
    lateinit var feed: Feed
    lateinit var auth: GoogleAuthGateway
    var stack = mutableListOf<Screen>()
    var currentTab = "home"
    lateinit var root: FrameLayout
    var drawerOpen = false
    var sheetView: View? = null
    var webView: WebView? = null
    var pendingSnackbar: String? = null
    private val handler = Handler(Looper.getMainLooper())

    // --- অটো আপডেট / refresh অবস্থা ---
    var feedOrigin: FeedOrigin = FeedOrigin.SEED
    var lastOfflineSnackbarAt = 0L
    var pendingFeed: Feed? = null
    var pendingNewCount = 0
    var isRefreshing = false
    var showSkeleton = false
    var pullLayout: PullRefreshLayout? = null
    var appBarInner: LinearLayout? = null
    var appBarLogo: View? = null
    var appBarSubtitle: TextView? = null
    var collapsedDp = -1
    var currentScroll: ScrollView? = null
    val scrollPositions = mutableMapOf<String, Int>()
    val fetchedKeys = mutableSetOf<String>()
    @Volatile var updateDownloadCancelled = false
    var pendingInstallFile: File? = null
    private val autoRefreshRunnable = Runnable {
        refreshFromApi(mode = RefreshMode.AUTO)
        scheduleAutoRefresh()
    }
    // ছবির cache এখন ImageCache-এ (Api.kt) — নিজের map নয় (audit ২৭)
    // In-app browser-এর চলমান অবস্থা: render-এ WebView পুনর্ব্যবহারের জন্য
    var browserScreenUrl: String = ""   // যে URL-এর জন্য WebView তৈরি
    var browserUrl: String = ""         // navigation-এর পর বর্তমান URL
    var browserErrorBox: LinearLayout? = null
    var browserDomainText: TextView? = null
    var browserError: Triple<String, String, String>? = null // শিরোনাম, বার্তা, ব্যর্থ URL
    private val refreshListener: (RefreshStatus) -> Unit = { status -> onRefreshStatusChanged(status) }
    private var uiStateSaveRunnable: Runnable? = null

    var latestCat = "সব"; var latestSource = "সব"
    var compareSort = "time"
    var searchQuery = ""
    var onboardStep = 0
    var onboardDistrictQuery = ""
    // edge-to-edge insets (px) + মাপা bar উচ্চতা — বড় ফন্টেও padding ঠিক থাকবে
    var insetTop = 0; var insetBottom = 0; var insetLeft = 0; var insetRight = 0
    var measuredAppBarPx = 0; var measuredNavPx = 0; var measuredBrowserBarPx = 0
    private var snackbarDismiss: Runnable? = null
    private var searchDebounce: Runnable? = null
    private var sheetDismissible = true
    private var sheetOnUserDismiss: (() -> Unit)? = null
    private var searchFocusPending = false
    val tmpDistricts = mutableSetOf<String>(); val tmpTopics = mutableSetOf<String>(); val tmpSources = mutableSetOf<String>()

    val systemDark: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    /** "system" হলে ফোনের dark mode অনুসরণ; নইলে বাছাই করা থিম। */
    val effectiveTheme: String
        get() = if (prefs.theme == "system") (if (systemDark) "dark" else "light") else prefs.theme
    val t: ColorTokens get() = Themes.of(prefs.theme, systemDark)
    val ui: Ui get() = Ui(this, t, prefs.fontScale)
    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    fun visible() = NewsLogic.visible(feed, prefs.blockedSources, prefs.blockedKeywords)
    fun story(id: String) = feed.stories.firstOrNull { it.id == id }

    /**
     * আপেক্ষিক সময় ("২ ঘণ্টা আগে") — Data.kt-র formatTime না ছুঁয়ে নিজের helper।
     * ভুল/খালি তারিখে কাঁচা ISO নয়; ভবিষ্যতের তারিখে "এইমাত্র" (ঘড়ির ফারাক সুরক্ষা)।
     */
    fun relativeTime(iso: String, nowMs: Long = System.currentTimeMillis()): String {
        val ms = parseTime(iso)
        if (ms <= 0L) return "সময় জানা নেই"
        val diff = nowMs - ms
        if (diff < 60_000L) return "এইমাত্র"
        val min = diff / 60_000L
        if (min < 60) return bnNum(min.toInt()) + " মিনিট আগে"
        val hours = min / 60
        if (hours < 24) return bnNum(hours.toInt()) + " ঘণ্টা আগে"
        val days = hours / 24
        if (days < 7) return bnNum(days.toInt()) + " দিন আগে"
        return formatTime(iso)
    }

    /** পূর্ণ তারিখ নিরাপদে — ভুল তারিখে কাঁচা লেখা UI-তে নয়। */
    fun safeFullTime(iso: String): String =
        if (parseTime(iso) <= 0L) "সময় জানা নেই" else formatTime(iso)

    // ---- backend count/health (Data.kt-র Feed.categoryCounts / Source health) ----
    /** বিভাগের মোট খবর: backend count থাকলে সেটা, নইলে হাতে থাকা feed থেকে হিসাব। */
    fun categoryCount(cat: String): Int =
        feed.categoryCounts[cat] ?: visible().count { it.category == cat }

    fun sourceHealthOk(src: Source): Boolean? = src.healthOk
    fun sourceLastSuccessAt(src: Source): String = src.lastSuccessAt
    /** itemCount -১ = অজানা (পুরোনো data) — তখন feed থেকে গোনা হয়। */
    fun sourceItemCount(src: Source): Int? = src.itemCount.takeIf { it >= 0 }

    /** পত্রিকার অবস্থা-লেখা: বন্ধ/মৃত/শূন্য হলে সৎ নির্দেশ, নইলে খবরের সংখ্যা। */
    fun sourceStatusText(src: Source): String {
        if (!src.enabled) return "এখন পাওয়া যাচ্ছে না — শীঘ্রই আসতে পারে"
        val items = sourceItemCount(src)
        val inFeed = visible().count { it.sourceId == src.id }
        return when {
            src.healthOk == false -> "এই মুহূর্তে খবর আসছে না — পরে আবার চেষ্টা হবে"
            items != null && items == 0 && inFeed == 0 -> "এখনো কোনো খবর আসেনি"
            items != null && items > 0 -> bnNum(items) + "টি খবর"
            inFeed > 0 -> bnNum(inFeed) + "টি খবর"
            else -> "এখনো কোনো খবর আসেনি"
        }
    }
    /** অজানা health (null/-১) মৃত নয় — শুধু নিশ্চিত ব্যর্থ/বন্ধ/শূন্যই মৃত। */
    fun sourceIsDead(src: Source): Boolean =
        !src.enabled || src.healthOk == false ||
            (src.itemCount == 0 && visible().none { it.sourceId == src.id })

    enum class RefreshMode { STARTUP, MANUAL, PULL, AUTO }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        // নতুন ব্যবহারকারীর default: ফোনের dark/light অনুসরণ (পুরোনোদের বাছাই অটুট)
        if (!prefs.onboarded && prefs.theme == "light") prefs.theme = "system"
        auth = GoogleAuthGateway(this)
        prefs.refreshMinutes = RefreshLogic.sanitize(prefs.refreshMinutes)
        val initial = Api.loadInitialWithOrigin(this, prefs)
        feed = initial.feed
        feedOrigin = initial.origin
        if (prefs.configVersion == 0) prefs.configVersion = feed.configVersion
        root = FrameLayout(this)
        setContentView(root)
        // Android 15 edge-to-edge: system bar-এর insets ধরে padding (render-এ ব্যবহার)
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = if (Build.VERSION.SDK_INT >= 30)
                insets.getInsets(WindowInsets.Type.systemBars())
            else @Suppress("DEPRECATION") android.graphics.Insets.of(
                insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            val changed = bars.top != insetTop || bars.bottom != insetBottom ||
                bars.left != insetLeft || bars.right != insetRight
            insetTop = bars.top; insetBottom = bars.bottom
            insetLeft = bars.left; insetRight = bars.right
            if (changed && ::feed.isInitialized) render()
            insets
        }
        root.requestApplyInsets()
        // Process death-এর পর আগের পাতা/tab/filter/search/scroll ফেরত (audit ৩৬)
        if (!prefs.onboarded) stack.add(Screen.Onboarding) else restoreUiState()
        Api.addRefreshListener(refreshListener)
        render()
        refreshFromApi(mode = RefreshMode.STARTUP)
        checkForUpdate(manual = false)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        auth.handleActivityResult(requestCode, resultCode, data)
    }

    override fun onResume() {
        super.onResume()
        scheduleAutoRefresh()
        // Unknown-sources অনুমতি দিয়ে ফিরে এলে install চালিয়ে যাওয়ার সুযোগ
        pendingInstallFile?.let { file ->
            if (file.exists() && canInstallPackages()) {
                pendingInstallFile = null
                showInfoDialog("আপডেট বসান", "অনুমতি দেওয়া হয়েছে। এখন নতুন সংস্করণ বসানো যাবে।",
                    "বসান") { launchInstall(file) }
            }
        }
    }

    override fun onPause() {
        handler.removeCallbacks(autoRefreshRunnable) // background-এ timer বন্ধ, leak নয়
        // process death-এর আগে scrollসহ অবস্থা সংরক্ষণ (audit ৩৬)
        if (::prefs.isInitialized) {
            stack.lastOrNull()?.let { scr ->
                currentScroll?.let { scrollPositions[screenKey(scr)] = it.scrollY }
            }
            saveUiState()
        }
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoRefreshRunnable)
        uiStateSaveRunnable?.let { handler.removeCallbacks(it) }
        Api.removeRefreshListener(refreshListener)
        destroyWebView()
        super.onDestroy()
    }

    /** অ্যাপ খোলা থাকলেই বিরতি অনুযায়ী auto refresh (সেটিংস: ৫/১৫/৩০ মিনিট/বন্ধ)। */
    fun scheduleAutoRefresh() {
        handler.removeCallbacks(autoRefreshRunnable)
        val delay = RefreshLogic.nextDelayMs(prefs.refreshMinutes)
        if (delay > 0) handler.postDelayed(autoRefreshRunnable, delay)
    }

    fun refreshFromApi(showToast: Boolean) =
        refreshFromApi(mode = if (showToast) RefreshMode.MANUAL else RefreshMode.STARTUP)

    fun refreshFromApi(mode: RefreshMode) {
        if (isRefreshing) {
            pullLayout?.setRefreshing(false)
            if (mode == RefreshMode.MANUAL) snackbar("হালনাগাদ চলছে… একটু অপেক্ষা করুন")
            return
        }
        isRefreshing = true
        if (mode == RefreshMode.MANUAL && stack.lastOrNull() is Screen.Tab) {
            showSkeleton = true; render()
        }
        val oldIds = feed.stories.map { it.id }.toSet()
        val oldConfig = prefs.configVersion
        thread {
            val fresh = Api.fetchHome(prefs)
            runOnUiThread {
                isRefreshing = false
                showSkeleton = false
                pullLayout?.setRefreshing(false)
                if (fresh != null) {
                    val configChanged = fresh.configVersion != oldConfig
                    prefs.configVersion = fresh.configVersion
                    when {
                        // Admin config বদলেছে: সঙ্গে সঙ্গে sync (source/বিভাগ তালিকা হালনাগাদ)
                        configChanged -> {
                            feed = fresh; pendingFeed = null
                            if (stack.lastOrNull() !is Screen.Browser) render()
                            snackbar("সার্ভারের পরিবর্তন হালনাগাদ হয়েছে")
                        }
                        // অটো refresh-এ নতুন খবর: পর্দা না নাড়িয়ে pill
                        mode == RefreshMode.AUTO && RefreshLogic.shouldShowPill(oldIds, fresh, false) -> {
                            pendingFeed = fresh
                            pendingNewCount = RefreshLogic.newStoryCount(oldIds, fresh)
                            if (stack.lastOrNull() !is Screen.Browser) render()
                        }
                        else -> {
                            feed = fresh; pendingFeed = null
                            if (stack.lastOrNull() !is Screen.Browser) render()
                            if (mode == RefreshMode.MANUAL || mode == RefreshMode.PULL) {
                                val n = RefreshLogic.newStoryCount(oldIds, fresh)
                                snackbar(if (n > 0) "নতুন খবর এসেছে (${bnNum(n)}টি)" else "খবর হালনাগাদ আছে")
                            }
                        }
                    }
                } else {
                    // API না পেলে seed/cache-ই চলবে — সৎ নির্দেশ, ভুল "নেট নেই" নয়
                    if (mode == RefreshMode.MANUAL || mode == RefreshMode.PULL) {
                        render()
                        // অফলাইন বার্তা ১০ মিনিটে একবারের বেশি নয় — বিরক্তি নয়,
                        // অবস্থা feedStatusRow-তেই সবসময় দেখা যায়
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastOfflineSnackbarAt > 10 * 60 * 1000L) {
                            lastOfflineSnackbarAt = nowMs
                            snackbar(if (!Api.isConfigured())
                            "অফলাইন তথ্য দেখাচ্ছে — সংযোগ পেলে হালনাগাদ হবে"
                            else "অফলাইন তথ্য দেখাচ্ছে — সর্বশেষ সংরক্ষিত খবর")
                        }
                    } else if (mode == RefreshMode.STARTUP && stack.lastOrNull() !is Screen.Browser) {
                        render()
                    }
                }
            }
        }
    }

    /** "নতুন খবর এসেছে" pill চাপলে pending feed বসিয়ে ওপরে (render-এ scroll শুরুতে)। */
    fun applyPendingFeed() {
        pendingFeed?.let { feed = it }
        pendingFeed = null; pendingNewCount = 0
        render()
        snackbar("নতুন খবর দেখাচ্ছে")
    }

    /** সৎ হালনাগাদ-অবস্থা Api.refreshStatus থেকে (audit ২৬) — cache থাকলেই "অফলাইন" নয়। */
    fun feedStatusText(): String = refreshStatusLabel(Api.refreshStatus)

    fun refreshDotColor(status: RefreshStatus): Int = when (status.state) {
        RefreshState.SUCCESS -> t.tertiary
        RefreshState.REFRESHING -> t.primary
        RefreshState.OFFLINE -> t.error
        RefreshState.IDLE -> t.secondary
    }

    /** অবস্থা বদলালে শুধু status সারি হালনাগাদ — পুরো render নয়, পড়া/scroll নাড়াবে না। */
    fun onRefreshStatusChanged(status: RefreshStatus) {
        if (!::root.isInitialized) return
        root.findViewWithTag<TextView>("feedStatusText")?.text = refreshStatusLabel(status)
        root.findViewWithTag<View>("feedStatusDot")?.background = ui.circle(refreshDotColor(status))
    }

    // ---------- অ্যাপ update ----------
    fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()

    fun checkForUpdate(manual: Boolean) {
        if (!Api.isConfigured()) {
            if (manual) snackbar("আপডেট যাচাই করা যায়নি — নেট সংযোগ দেখুন")
            return
        }
        thread {
            val manifest = Api.fetchUpdateManifest()
            runOnUiThread {
                when {
                    manifest == null -> if (manual) snackbar("আপডেট যাচাই করা যায়নি — পরে আবার চেষ্টা করুন")
                    AppUpdateLogic.isNewer(manifest, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME) -> {
                        if (manual || manifest.mandatory ||
                            prefs.promptedUpdateCode != manifest.versionCode) {
                            prefs.promptedUpdateCode = manifest.versionCode
                            showUpdateDialog(manifest)
                        }
                    }
                    else -> if (manual) snackbar("সর্বশেষ সংস্করণই চলছে (${BuildConfig.VERSION_NAME})")
                }
            }
        }
    }

    fun showUpdateDialog(manifest: AppUpdateManifest) {
        val u = ui
        val col = u.vbox()
        col.addView(u.bodyMedium(
            "নতুন সংস্করণ ${manifest.versionName.ifEmpty { bnNum(manifest.versionCode) }} পাওয়া গেছে। " +
            "বর্তমান সংস্করণ ${BuildConfig.VERSION_NAME}।", t.onSurfaceVariant))
        if (manifest.notes.isNotBlank()) {
            col.addView(u.titleSmall("কী নতুন").apply { layoutParams = u.lp(top = Space.lg, bottom = Space.sm) })
            col.addView(u.bodyMedium(manifest.notes, t.onSurfaceVariant))
        }
        if (manifest.mandatory) col.addView(u.bodyMedium(
            "এই আপডেটটি জরুরি — পুরোনো সংস্করণে কিছু সুবিধা বন্ধ থাকতে পারে।", t.error
        ).apply { layoutParams = u.lp(top = Space.md) })
        col.addView(u.filledButton("আপডেট করুন", "refresh") {
            closeSheet(); downloadUpdate(manifest)
        }.apply { layoutParams = u.lp(top = Space.lg) })
        if (!manifest.mandatory) col.addView(u.textButton("পরে") { closeSheet() })
        showSheet("অ্যাপ আপডেট", col, dismissible = !manifest.mandatory)
    }

    fun downloadUpdate(manifest: AppUpdateManifest) {
        val u = ui
        updateDownloadCancelled = false
        val col = u.vbox()
        val status = u.bodyMedium("নামানো শুরু হচ্ছে…", t.onSurfaceVariant)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0
            progressTintList = ColorStateList.valueOf(t.primary)
            progressBackgroundTintList = ColorStateList.valueOf(t.surfaceContainerHigh)
            layoutParams = u.lp(top = Space.md, bottom = Space.md)
            minimumHeight = dp(8)
        }
        col.addView(status); col.addView(bar)
        col.addView(u.outlinedButton("বাতিল করুন", "close") {
            updateDownloadCancelled = true; closeSheet(); snackbar("নামানো বাতিল হয়েছে")
        })
        showSheet("আপডেট নামানো হচ্ছে", col, onUserDismiss = {
            updateDownloadCancelled = true; snackbar("নামানো বাতিল হয়েছে")
        })
        thread {
            val file = Api.downloadApk(this, manifest, { updateDownloadCancelled }) { percent, done, total ->
                runOnUiThread {
                    if (percent >= 0) {
                        bar.progress = percent
                        status.text = "নামানো হচ্ছে… ${bnNum(percent)}% " +
                            "(${bnNum((done / 1024).toInt())} KB / ${bnNum((total / 1024).toInt())} KB)"
                    } else {
                        status.text = "নামানো হচ্ছে… ${bnNum((done / 1024).toInt())} KB"
                    }
                }
            }
            runOnUiThread {
                if (updateDownloadCancelled) return@runOnUiThread
                closeSheet()
                if (file == null || !file.exists() || file.length() <= 0) {
                    snackbar("নামানো ব্যর্থ হয়েছে — পরে আবার চেষ্টা করুন")
                } else if (!canInstallPackages()) {
                    pendingInstallFile = file
                    showInfoDialog("বসানোর অনুমতি লাগবে",
                        "খবরপাতা থেকে আপডেট বসাতে ফোনের সেটিংসে " +
                        "‘অজানা অ্যাপ বসানোর অনুমতি’ চালু করতে হবে। অনুমতি দিয়ে ফিরে এলেই বসানো এগিয়ে যাবে।",
                        "সেটিংসে যান") {
                        try {
                            startActivity(Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:$packageName")))
                        } catch (e: Exception) { snackbar("সেটিংস খোলা যায়নি") }
                    }
                } else launchInstall(file)
            }
        }
    }

    fun launchInstall(file: File) {
        try {
            val uri = ApkProvider.uriFor(file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            snackbar("বসানো শুরু করা যায়নি")
        }
    }

    /** Bornomala-তে custom dialog (AlertDialog-এর default ফন্ট এড়াতে sheet ব্যবহার)। */
    fun showInfoDialog(title: String, message: String, button: String, onButton: () -> Unit) {
        val u = ui
        val col = u.vbox()
        col.addView(u.bodyMedium(message, t.onSurfaceVariant))
        col.addView(u.filledButton(button) { closeSheet(); onButton() }
            .apply { layoutParams = u.lp(top = Space.lg) })
        col.addView(u.textButton("বন্ধ করুন") { closeSheet() })
        showSheet(title, col)
    }

    // ---------- process death: UI অবস্থা (audit ৩৬) ----------
    private fun screenToken(screen: Screen): String = when (screen) {
        is Screen.Onboarding -> UiStateCodec.screenToken("onboarding")
        is Screen.Tab -> UiStateCodec.screenToken("tab", screen.name)
        is Screen.Search -> UiStateCodec.screenToken("search")
        is Screen.Article -> UiStateCodec.screenToken("article", screen.storyId)
        is Screen.Compare -> UiStateCodec.screenToken("compare", screen.clusterId)
        is Screen.ListPage -> UiStateCodec.screenToken(
            "list", screen.kind + "\u0001" + screen.key, screen.title)
        is Screen.SourcesManage -> UiStateCodec.screenToken("sources")
        is Screen.KeywordsManage -> UiStateCodec.screenToken("keywords")
        is Screen.About -> UiStateCodec.screenToken("about")
        // browser-এ বর্তমান পাতার URL-ই সংরক্ষণ — ফিরলে সেই পাতাতেই যাবে
        is Screen.Browser -> UiStateCodec.screenToken(
            "browser", browserUrl.ifEmpty { screen.url }, screen.sourceName)
    }

    /** token -> Screen; অজানা kind/অবৈধ key হলে null (ওই entry বাদ)। */
    private fun screenFromToken(token: String): Screen? {
        val (kind, key, title) = UiStateCodec.parseScreenToken(token) ?: return null
        return when (kind) {
            "tab" -> if (key in TAB_NAMES) Screen.Tab(key) else null
            "search" -> Screen.Search
            "article" -> if (key.isNotBlank()) Screen.Article(key) else null
            "compare" -> if (key.isNotBlank()) Screen.Compare(key) else null
            "list" -> {
                val parts = key.split("\u0001", limit = 2)
                if (parts.size == 2 && parts[0] in LIST_KINDS && parts[1].isNotBlank())
                    Screen.ListPage(title.ifBlank { parts[1] }, parts[0], parts[1]) else null
            }
            "sources" -> Screen.SourcesManage
            "keywords" -> Screen.KeywordsManage
            "about" -> Screen.About
            "browser" -> {
                val scheme = try { Uri.parse(key).scheme?.lowercase() } catch (e: Exception) { null }
                if (scheme == "http" || scheme == "https")
                    Screen.Browser(key, title.ifBlank { domainOf(key) }) else null
            }
            else -> null // onboarding ও অজানা kind ফেরত আনা হয় না
        }
    }

    fun saveUiState() {
        if (!::prefs.isInitialized || !prefs.onboarded || stack.isEmpty()) return
        prefs.saveUiState(
            SavedUiState(
                stack = stack.map { screenToken(it) },
                tab = currentTab,
                latestCat = latestCat,
                latestSource = latestSource,
                compareSort = compareSort,
                searchQuery = searchQuery,
                scrollPositions = scrollPositions.toMap()
            )
        )
    }

    /** search লেখার সময় প্রতি অক্ষরে নয় — থামলে সংরক্ষণ। */
    fun scheduleUiStateSave() {
        uiStateSaveRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable { saveUiState() }
        uiStateSaveRunnable = runnable
        handler.postDelayed(runnable, 600)
    }

    fun restoreUiState() {
        val saved = prefs.loadUiState()
        if (saved == null) { stack.add(Screen.Tab("home")); return }
        currentTab = if (saved.tab in TAB_NAMES) saved.tab else "home"
        latestCat = saved.latestCat
        latestSource = saved.latestSource
        compareSort = if (saved.compareSort == "follow") "follow" else "time"
        searchQuery = saved.searchQuery
        scrollPositions.clear(); scrollPositions.putAll(saved.scrollPositions)
        val restored = saved.stack.mapNotNull { screenFromToken(it) }.toMutableList()
        if (restored.isEmpty()) restored.add(Screen.Tab(currentTab))
        // তলায় tab না থাকলে back-এর গন্তব্য থাকে না — tab বসিয়ে দেওয়া
        if (restored.first() !is Screen.Tab) restored.add(0, Screen.Tab(currentTab))
        // tab entry আর currentTab একই রাখা (bottom nav-এর নির্বাচন)
        val tabIndex = restored.indexOfLast { it is Screen.Tab }
        if (tabIndex >= 0 && restored.size == 1) currentTab = (restored[tabIndex] as Screen.Tab).name
        stack = restored
    }

    // ---------- navigation ----------
    fun go(screen: Screen) {
        if (stack.lastOrNull() is Screen.Browser && screen !is Screen.Browser) destroyWebView()
        stack.add(screen); render(forward = true)
    }

    /** বাড়তি খবর feed-এ মেশানো (id ধরে dedupe, নতুন তথ্য জেতে)। */
    fun mergeStories(extra: List<Story>) {
        if (extra.isEmpty()) return
        val byId = feed.stories.associateBy { it.id }.toMutableMap()
        extra.forEach { byId[it.id] = it }
        feed = feed.copy(stories = byId.values.sortedByDescending { it.epochMs })
    }

    /** পাতা অনুযায়ী backend route থেকে বাড়তি খবর (একবারই, background-এ)। */
    fun fetchMoreOnce(key: String, path: String) {
        if (!Api.isConfigured() || key in fetchedKeys) return
        fetchedKeys += key
        thread {
            val extra = Api.fetchStories(path)
            if (extra.isNotEmpty()) runOnUiThread { mergeStories(extra); render() }
        }
    }

    fun goTab(name: String) {
        destroyWebView()
        currentTab = name; stack = mutableListOf(Screen.Tab(name)); drawerOpen = false; render()
    }

    fun back() {
        when {
            sheetView != null -> if (sheetDismissible) userCloseSheet()
            stack.lastOrNull() is Screen.Onboarding && onboardStep > 0 -> {
                onboardStep--; render(forward = false)
            }
            drawerOpen -> { drawerOpen = false; render() }
            stack.lastOrNull() is Screen.Browser && webView?.canGoBack() == true -> webView?.goBack()
            stack.size > 1 -> {
                if (stack.last() is Screen.Browser) destroyWebView()
                stack.removeAt(stack.lastIndex); render(forward = false)
            }
            stack.firstOrNull() is Screen.Tab && currentTab != "home" -> goTab("home")
            else -> super.onBackPressed()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = back()

    fun destroyWebView() {
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.webChromeClient = null
            wv.webViewClient = WebViewClient()
            wv.setDownloadListener(null)
            wv.clearHistory()
            wv.destroy()
        }
        webView = null
        browserScreenUrl = ""; browserUrl = ""
        browserErrorBox = null; browserDomainText = null; browserError = null
    }

    // ---------- snackbar ----------
    fun snackbar(msg: String, actionLabel: String? = null, action: (() -> Unit)? = null) {
        if (!::root.isInitialized) { pendingSnackbar = msg; return }
        showSnackbar(msg, actionLabel, action)
    }

    private fun showSnackbar(msg: String, actionLabel: String? = null, action: (() -> Unit)? = null) {
        val u = ui
        snackbarDismiss?.let { handler.removeCallbacks(it) }
        // আগের snackbar সরাও
        for (i in root.childCount - 1 downTo 0) {
            if (root.getChildAt(i).tag == "snackbar") root.removeViewAt(i)
        }
        val isBrowser = stack.lastOrNull() is Screen.Browser
        val isOnboarding = stack.lastOrNull() is Screen.Onboarding
        // nav-এর প্রকৃত মাপা উচ্চতা + system inset-এর ওপরে — label ঢাকবে না
        val navPx = if (isBrowser || isOnboarding) 0
            else if (measuredNavPx > 0) measuredNavPx else dp(84) + insetBottom
        val bottomPx = navPx + dp(Space.md) + if (isBrowser || isOnboarding) insetBottom else 0
        val bar = u.hbox().apply {
            tag = "snackbar"
            background = u.shape(t.inverseSurface, Shape.sm)
            elevation = u.dpF(6f)
            setPadding(dp(Space.lg), dp(Space.sm), dp(Space.sm), dp(Space.sm))
            minimumHeight = dp(48)
            contentDescription = msg
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
            ).apply { setMargins(dp(Space.lg) + insetLeft, 0, dp(Space.lg) + insetRight, bottomPx) }
        }
        bar.addView(u.bodyMedium(msg, t.inverseOnSurface).apply {
            layoutParams = u.lp(w = 0, weight = 1f); maxLines = 3
        })
        fun dismiss() {
            snackbarDismiss?.let { handler.removeCallbacks(it) }
            if (bar.parent != null) bar.animate().alpha(0f).translationY(dp(16).toFloat()).setDuration(180)
                .withEndAction { root.removeView(bar) }.start()
        }
        if (actionLabel != null && action != null) {
            bar.addView(u.textButton(actionLabel, null, t.inverseOnSurface) {
                dismiss(); action()
            })
        }
        bar.addView(u.iconButton("close", t.inverseOnSurface, null, "বার্তা বন্ধ করুন") { dismiss() })
        // পাশে swipe করে সরানো যায়
        var downX = 0f; var downY = 0f
        bar.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    if (kotlin.math.abs(dx) > kotlin.math.abs(event.rawY - downY)) {
                        v.translationX = dx
                        v.alpha = (1f - kotlin.math.abs(dx) / (v.width.coerceAtLeast(1) * 0.6f)).coerceIn(0.2f, 1f)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = event.rawX - downX
                    if (kotlin.math.abs(dx) > dp(72)) {
                        snackbarDismiss?.let { handler.removeCallbacks(it) }
                        v.animate().translationX(if (dx > 0) v.width.toFloat() else -v.width.toFloat())
                            .alpha(0f).setDuration(180).withEndAction { root.removeView(bar) }.start()
                    } else {
                        v.animate().translationX(0f).alpha(1f).setDuration(160).start()
                    }
                    true
                }
                else -> false
            }
        }
        root.addView(bar)
        bar.announceForAccessibility(msg)
        bar.translationY = dp(24).toFloat(); bar.alpha = 0f
        bar.animate().translationY(0f).alpha(1f).setDuration(220).start()
        val dismissRunnable = Runnable { dismiss() }
        snackbarDismiss = dismissRunnable
        handler.postDelayed(dismissRunnable, if (actionLabel != null) 6000 else 4000)
    }

    // ---------- bottom sheet ----------
    fun showSheet(title: String, content: LinearLayout, dismissible: Boolean = true,
                  onUserDismiss: (() -> Unit)? = null) {
        closeSheet()
        sheetDismissible = dismissible
        sheetOnUserDismiss = onUserDismiss
        val u = ui
        val wrap = FrameLayout(this).apply { tag = "sheet" }
        val scrim = View(this).apply {
            setBackgroundColor(Color.argb(140, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            alpha = 0f
            setOnClickListener { if (sheetDismissible) userCloseSheet() }
        }
        wrap.addView(scrim)
        val sheet = u.vbox().apply {
            background = GradientDrawable().apply {
                setColor(t.surface)
                cornerRadii = floatArrayOf(
                    dp(Shape.xl).toFloat(), dp(Shape.xl).toFloat(), dp(Shape.xl).toFloat(), dp(Shape.xl).toFloat(),
                    0f, 0f, 0f, 0f
                )
            }
            elevation = u.dpF(8f)
            setPadding(dp(Space.xxl), dp(Space.md), dp(Space.xxl), dp(Space.xxl) + insetBottom)
            val sheetW = minOf(resources.displayMetrics.widthPixels, dp(560))
            layoutParams = FrameLayout.LayoutParams(
                sheetW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        sheet.addView(View(this).apply {
            background = u.shape(t.outline, Shape.full)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(Space.lg)
            }
        })
        sheet.addView(u.titleLarge(title).apply { layoutParams = u.lp(bottom = Space.lg) })
        // লম্বা sheet ছোট পর্দা/বড় ফন্টে scroll হবে, ওপরে আটকে যাবে না
        val sheetScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(content)
        }
        sheet.addView(sheetScroll)
        sheet.post {
            val maxH = (resources.displayMetrics.heightPixels * 0.85f).toInt()
            if (sheet.height > maxH) {
                sheet.layoutParams = (sheet.layoutParams as FrameLayout.LayoutParams).apply { height = maxH }
                sheetScroll.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                sheet.requestLayout()
            }
        }
        wrap.addView(sheet)
        root.addView(wrap)
        sheetView = wrap
        scrim.animate().alpha(1f).setDuration(200).start()
        sheet.translationY = dp(320).toFloat()
        sheet.animate().translationY(0f).setDuration(260).start()
    }

    fun closeSheet() {
        sheetView?.let { root.removeView(it) }
        sheetView = null
        sheetDismissible = true
        sheetOnUserDismiss = null
    }

    /** ব্যবহারকারী নিজে sheet বন্ধ করলে (scrim/back) — download বাতিলের মতো কাজ এখানে। */
    fun userCloseSheet() {
        val cb = sheetOnUserDismiss
        closeSheet()
        cb?.invoke()
    }

    fun sheetOption(iconName: String, label: String, sub: String, selected: Boolean, onClick: () -> Unit): LinearLayout {
        val u = ui
        val row = u.hbox().apply {
            minimumHeight = dp(56)
            setPadding(dp(Space.md), dp(Space.sm), dp(Space.md), dp(Space.sm))
            background = if (selected) u.rippleBg(t.primaryContainer, Shape.md, t.primary)
                         else u.rippleBg(Color.TRANSPARENT, Shape.md, t.primary)
            isClickable = true; isFocusable = true
            u.markButton(this, label + if (sub.isNotEmpty()) " — $sub" else "", selected)
            layoutParams = u.lp(bottom = Space.sm)
            setOnClickListener { onClick() }
        }
        row.addView(u.icon(iconName, if (selected) t.onPrimaryContainer else t.onSurfaceVariant, 24).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(Space.lg) }
        })
        val texts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
        texts.addView(u.titleSmall(label, if (selected) t.onPrimaryContainer else t.onSurface))
        if (sub.isNotEmpty()) texts.addView(u.bodySmall(sub))
        row.addView(texts)
        if (selected) row.addView(u.icon("check", t.onPrimaryContainer, 22))
        return row
    }

    fun themeSheet() {
        val u = ui
        val col = u.vbox()
        listOf(
            Triple("system", "contrast", "ফোনের সঙ্গে মিলিয়ে"),
            Triple("light", "sun", "লাইট"), Triple("dark", "moon", "ডার্ক"), Triple("sepia", "contrast", "সেপিয়া")
        ).forEach { (key, icon, label) ->
            col.addView(sheetOption(icon, label,
                if (key == "system") "ফোন গাঢ় মোডে থাকলে অ্যাপও গাঢ় হবে" else "", prefs.theme == key) {
                prefs.theme = key; closeSheet(); render(); snackbar("থিম: $label")
            })
        }
        showSheet("থিম বাছাই করুন", col)
    }

    // ---------- shell ----------
    fun screenKey(screen: Screen): String = when (screen) {
        is Screen.Tab -> "tab:" + screen.name
        is Screen.Article -> "article:" + screen.storyId
        is Screen.Compare -> "compare:" + screen.clusterId
        is Screen.ListPage -> "list:" + screen.kind + ":" + screen.key
        is Screen.Browser -> "browser"
        is Screen.Onboarding -> "onboarding"
        else -> screen.javaClass.simpleName
    }

    fun render(forward: Boolean? = null) {
        // আগের পাতার scroll অবস্থান ধরে রাখা — bookmark/follow-এ ওপরে লাফ নয়
        val prevScreen = stack.lastOrNull()
        if (prevScreen != null) currentScroll?.let { scrollPositions[screenKey(prevScreen)] = it.scrollY }
        closeSheet()
        root.removeAllViews()
        root.setBackgroundColor(t.background)
        // থিম অনুযায়ী window/status/nav রঙ; nav রঙ bottom nav-এর পটভূমির সঙ্গে একই
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(t.background))
        window.statusBarColor = t.surface
        window.navigationBarColor = t.surface
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            if (t.isDark()) 0
            else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

        val screen = stack.lastOrNull() ?: Screen.Tab("home")
        val isOnboarding = screen is Screen.Onboarding
        val isBrowser = screen is Screen.Browser
        val u = ui
        collapsedDp = -1

        // Glass কাঠামো: content পুরো পর্দা জুড়ে, top/bottom bar translucent overlay —
        // scroll-এ পেছনের content হালকা দেখা যায়, লেখার contrast অক্ষত।
        val shell = FrameLayout(this)
        val content = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        // বড় পর্দায় (tablet/landscape) content মাঝখানে সর্বোচ্চ ৭২০dp — লম্বা লাইন নয়
        fun centerMaxWidth(child: View): FrameLayout {
            val maxW = dp(720)
            val screenW = resources.displayMetrics.widthPixels
            val holder = FrameLayout(this)
            val w = if (screenW > maxW) maxW else ViewGroup.LayoutParams.MATCH_PARENT
            holder.addView(child, FrameLayout.LayoutParams(
                w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.TOP))
            return holder
        }
        if (isBrowser) {
            val browserTop = if (measuredBrowserBarPx > 0) measuredBrowserBarPx else dp(68) + insetTop
            content.setPadding(insetLeft, browserTop, insetRight, insetBottom)
            content.addView(browserView(screen as Screen.Browser))
            pullLayout = null
        } else {
            val scroll = ScrollView(this).apply {
                setBackgroundColor(t.background)
                isFillViewport = true
                // bar-এর প্রকৃত মাপা উচ্চতা অনুযায়ী padding — বড় ফন্টে কার্ড ঢাকবে না
                val topPad = if (isOnboarding) insetTop
                    else if (measuredAppBarPx > 0) measuredAppBarPx + dp(Space.sm) else dp(68) + insetTop
                val bottomPad = if (isOnboarding) insetBottom + dp(96)
                    else (if (measuredNavPx > 0) measuredNavPx + dp(Space.md) else dp(100) + insetBottom) +
                        // আর্টিকেলে sticky action bar-এর জায়গা
                        if (screen is Screen.Article) dp(64) else 0
                setPadding(insetLeft, topPad, insetRight, bottomPad)
                clipToPadding = false
                setOnScrollChangeListener { _, _, scrollY, _, _ -> onContentScrolled(scrollY) }
            }
            val body = when {
                showSkeleton && screen is Screen.Tab -> skeletonView()
                else -> when (screen) {
                    is Screen.Onboarding -> onboardingView()
                    is Screen.Tab -> when (screen.name) {
                        "latest" -> latestView(); "cats" -> catsView(); "saved" -> savedView(); "my" -> myView(); else -> homeView()
                    }
                    is Screen.Search -> searchView()
                    is Screen.Article -> articleView(screen.storyId)
                    is Screen.Compare -> compareView(screen.clusterId)
                    is Screen.ListPage -> listPageView(screen)
                    is Screen.SourcesManage -> sourcesManageView()
                    is Screen.KeywordsManage -> keywordsView()
                    is Screen.About -> aboutView()
                    is Screen.Browser -> u.vbox()
                }
            }
            scroll.addView(centerMaxWidth(body).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            currentScroll = scroll
            val restoreY = if (forward == true) 0 else scrollPositions[screenKey(screen)] ?: 0
            if (restoreY > 0) scroll.post { scroll.scrollTo(0, restoreY) }
            if (isOnboarding) {
                content.addView(scroll)
                pullLayout = null
            } else {
                val pull = PullRefreshLayout(this, u).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    onRefresh = { refreshFromApi(mode = RefreshMode.PULL) }
                }
                pull.addView(scroll, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                pull.attachIndicator()
                pull.topInsetPx = if (measuredAppBarPx > 0) measuredAppBarPx else dp(64) + insetTop
                if (isRefreshing) pull.setRefreshing(true)
                pullLayout = pull
                content.addView(pull)
            }
        }
        shell.addView(content)
        var topBarView: View? = null
        var navView: View? = null
        when {
            isBrowser -> { val b = browserBar(screen as Screen.Browser); topBarView = b; shell.addView(b.apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
            }) }
            !isOnboarding -> { val b = appBar(screen); topBarView = b; shell.addView(b.apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
            }) }
        }
        if (!isOnboarding && !isBrowser) { val n = bottomNav(); navView = n; shell.addView(n.apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        }) }
        // আর্টিকেলে sticky action bar: সংরক্ষণ/শেয়ার/তুলনা সবসময় নাগালে,
        // bottom nav-এর ঠিক ওপরে (v1.5.0)
        if (screen is Screen.Article) {
            story(screen.storyId)?.let { st ->
                val bar = articleActionBar(st)
                shell.addView(bar.apply {
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM).apply {
                        bottomMargin = if (measuredNavPx > 0) measuredNavPx else dp(76) + insetBottom
                    }
                })
            }
        }
        // bar মেপে padding ঠিক করা: প্রথম মাপ/বড় বদলে একবার re-render (loop নয়)
        topBarView?.post {
            val h = topBarView.height
            if (h > 0) {
                if (isBrowser) {
                    if (kotlin.math.abs(h - measuredBrowserBarPx) > dp(2)) {
                        measuredBrowserBarPx = h; render()
                    }
                } else {
                    val changed = kotlin.math.abs(h - measuredAppBarPx) > dp(2)
                    measuredAppBarPx = h
                    pullLayout?.topInsetPx = h
                    if (changed) render()
                }
            }
        }
        navView?.post {
            val h = navView.height
            if (h > 0 && kotlin.math.abs(h - measuredNavPx) > dp(2)) {
                measuredNavPx = h; render()
            }
        }
        if (isOnboarding) {
            // মূল কাজ নিচে, বুড়ো আঙুলের নাগালে — লম্বা তালিকা scroll করে বোতাম খুঁজতে নয়
            val bar = u.hbox().apply {
                background = u.glassBackground(topBar = false)
                u.applySoftShadow(this, 4f)
                setPadding(dp(Space.lg) + insetLeft, dp(Space.md), dp(Space.lg) + insetRight,
                    dp(Space.md) + insetBottom)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
            }
            if (onboardStep > 0) bar.addView(u.outlinedButton("আগের ধাপ", "back") {
                onboardStep--; render(forward = false)
            }.apply { layoutParams = u.lp(end = Space.sm) })
            bar.addView(u.textButton("এড়িয়ে যান") { finishOnboarding() })
            bar.addView(View(this).apply { layoutParams = u.lp(w = 0, weight = 1f) })
            bar.addView(u.filledButton(
                when (onboardStep) { 0 -> "পরের ধাপ"; 1 -> "পরের ধাপ"; else -> "শুরু করুন" },
                if (onboardStep < 2) "chevron" else null
            ) {
                if (onboardStep < 2) { onboardStep++; render(forward = true) } else finishOnboarding()
            })
            shell.addView(bar)
        }
        root.addView(shell, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // নতুন খবরের pill (অটো refresh-এ)
        if (pendingFeed != null && !isOnboarding && !isBrowser) {
            val pill = u.hbox().apply {
                gravity = Gravity.CENTER
                background = u.cardBackground(t.primary, Shape.full, null, t.onPrimary)
                u.applySoftShadow(this, 6f)
                setPadding(dp(Space.lg), dp(Space.sm), dp(Space.lg), dp(Space.sm))
                minimumHeight = dp(48)
                isClickable = true; isFocusable = true
                u.markButton(this, "নতুন খবর দেখুন")
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply { topMargin = (if (measuredAppBarPx > 0) measuredAppBarPx else dp(64) + insetTop) + dp(Space.md) }
                setOnClickListener { applyPendingFeed() }
            }
            pill.addView(u.icon("refresh", t.onPrimary, 18).apply {
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(Space.sm) }
            })
            pill.addView(u.labelLarge(
                "নতুন খবর এসেছে" + if (pendingNewCount > 0) " (${bnNum(pendingNewCount)}টি)" else "",
                t.onPrimary))
            root.addView(pill)
            if (u.animationsEnabled) {
                pill.alpha = 0f; pill.translationY = -dp(16).toFloat()
                pill.animate().alpha(1f).translationY(0f).setDuration(240).start()
            }
        }

        if (drawerOpen && !isOnboarding && !isBrowser) root.addView(drawerView())

        // পর্দা বদলে fade/slide (system animation বন্ধ থাকলে নয়)
        if (forward != null && u.animationsEnabled) {
            content.alpha = 0f
            content.translationX = dp(if (forward) 28 else -28).toFloat()
            content.animate().alpha(1f).translationX(0f).setDuration(220).start()
        }
        if (searchFocusPending && screen is Screen.Search) {
            searchFocusPending = false
            root.post {
                root.findViewWithTag<View>("searchInput")?.let { input ->
                    input.requestFocus()
                    val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                        as android.view.inputmethod.InputMethodManager
                    imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
        pendingSnackbar?.let { pendingSnackbar = null; showSnackbar(it) }
        saveUiState()
    }

    /** Scroll-এ header সংকোচন: subtitle মিলিয়ে যায়, logo ছোট হয়, bar পাতলা হয়। */
    fun onContentScrolled(scrollY: Int) {
        val bar = appBarInner ?: return
        val collapse = (scrollY / resources.displayMetrics.density).toInt().coerceIn(0, 56)
        if (collapse == collapsedDp) return
        collapsedDp = collapse
        val f = collapse / 56f
        bar.minimumHeight = dp(64 - (12 * f).toInt())
        val vPad = dp((8 - 6 * f).toInt().coerceAtLeast(2))
        bar.setPadding(dp(Space.sm), vPad, dp(Space.sm), vPad)
        appBarSubtitle?.let { sub ->
            sub.alpha = 1f - f
            sub.visibility = if (f > 0.85f) View.GONE else View.VISIBLE
        }
        appBarLogo?.let { logo ->
            val scale = 1f - 0.18f * f
            logo.scaleX = scale; logo.scaleY = scale
        }
    }

    /** Loading অবস্থা: shimmer skeleton (hero + কার্ড)। */
    fun skeletonView(): LinearLayout {
        val u = ui
        val col = pageCol()
        col.addView(u.labelMedium("খবর হালনাগাদ হচ্ছে…", t.primary).apply {
            layoutParams = u.lp(bottom = Space.md)
        })
        col.addView(u.skeletonCard(hero = true))
        repeat(3) { col.addView(u.skeletonCard()) }
        return col
    }

    /** হোম/সর্বশেষের ওপরে হালনাগাদ অবস্থা: সময় + অফলাইন নির্দেশ + refresh। */
    fun feedStatusRow(): LinearLayout {
        val u = ui
        val row = u.hbox().apply {
            background = u.cardBackground(t.surfaceContainerLow, Shape.full, t.outlineVariant, null)
            setPadding(dp(Space.lg), dp(4), dp(Space.sm), dp(4))
            minimumHeight = dp(48)
            layoutParams = u.lp(bottom = Space.md)
        }
        row.addView(u.accentDot(refreshDotColor(Api.refreshStatus)).apply { tag = "feedStatusDot" })
        row.addView(u.bodySmall(feedStatusText()).apply {
            tag = "feedStatusText"; layoutParams = u.lp(w = 0, weight = 1f)
        })
        row.addView(u.textButton("হালনাগাদ", "refresh") { refreshFromApi(mode = RefreshMode.MANUAL) })
        return row
    }

    fun appBar(screen: Screen): LinearLayout {
        val u = ui
        val wrap = u.vbox().apply {
            background = u.glassBackground(topBar = true)
            u.applySoftShadow(this, 3f)
        }
        val bar = u.hbox().apply {
            setPadding(dp(Space.sm) + insetLeft, dp(Space.sm) + insetTop, dp(Space.sm) + insetRight, dp(Space.sm))
            minimumHeight = dp(64) + insetTop
        }
        val showBack = stack.size > 1
        bar.addView(u.iconButton(if (showBack) "back" else "menu", t.onSurface, null,
            if (showBack) "পেছনে" else "মেনু") {
            if (showBack) back() else { drawerOpen = true; render() }
        })
        val logoBox = u.hbox().apply {
            layoutParams = u.lp(w = 0, weight = 1f)
            minimumHeight = dp(48)
            setPadding(dp(Space.sm), 0, dp(Space.sm), 0)
            background = u.rippleBg(Color.TRANSPARENT, Shape.md, t.primary)
            isClickable = true; isFocusable = true
            u.markButton(this, "খবরপাতা — হোমে যান")
            setOnClickListener { if (stack.size == 1 && stack.firstOrNull() is Screen.Tab) {
                if (currentTab == "home") currentScroll?.smoothScrollTo(0, 0) else goTab("home")
            } else goTab("home") }
        }
        val logo = u.logoMark(40)
        appBarLogo = logo
        logoBox.addView(logo)
        val titles = u.vbox().apply {
            setPadding(dp(Space.md), 0, 0, 0)
            layoutParams = u.lp(w = 0, weight = 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        titles.addView(u.titleLarge("খবরপাতা").apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val subtitle = u.bodySmall(screenSubtitle(screen)).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        appBarSubtitle = subtitle
        titles.addView(subtitle)
        logoBox.addView(titles)
        bar.addView(logoBox)
        bar.addView(u.iconButton("refresh", t.onSurfaceVariant, null, "খবর হালনাগাদ করুন") { refreshFromApi(mode = RefreshMode.MANUAL) })
        bar.addView(u.iconButton(
            when (effectiveTheme) { "dark" -> "sun"; "sepia" -> "contrast"; else -> "moon" },
            t.onSurfaceVariant, null, "থিম বাছাই করুন"
        ) { themeSheet() })
        // খোঁজার পাতায় থাকলে আইকন চাপে লেখার ঘরে focus (মৃত বোতাম নয়)
        bar.addView(u.iconButton("search", t.onSurfaceVariant, null,
            if (screen is Screen.Search) "খোঁজার ঘরে যান" else "খুঁজুন") {
            if (screen is Screen.Search) {
                root.findViewWithTag<View>("searchInput")?.let { input ->
                    input.requestFocus()
                    val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                        as android.view.inputmethod.InputMethodManager
                    imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                }
            } else { searchFocusPending = true; go(Screen.Search) }
        })
        appBarInner = bar
        wrap.addView(bar)
        return wrap
    }

    fun screenSubtitle(screen: Screen): String = when (screen) {
        is Screen.Tab -> when (screen.name) {
            "latest" -> "সর্বশেষ খবর"; "cats" -> "বিভাগ · জেলা · পত্রিকা"
            "saved" -> "সংরক্ষিত ও ইতিহাস"; "my" -> "আমার পাতা ও সেটিংস"
            else -> "সব পত্রিকার খবর এক জায়গায়"
        }
        is Screen.Article -> "খবরের পাতা"
        is Screen.Compare -> "একই খবর, সব পত্রিকা"
        is Screen.Search -> "খুঁজুন"
        is Screen.ListPage -> screen.title
        is Screen.SourcesManage -> "পত্রিকা অনুসরণ / বন্ধ"
        is Screen.KeywordsManage -> "শব্দ বন্ধ করা"
        is Screen.About -> "অ্যাপ সম্পর্কে ও গোপনীয়তা"
        else -> "খবরপাতা"
    }

    fun bottomNav(): LinearLayout {
        val u = ui
        val wrap = u.vbox().apply {
            background = u.glassBackground(topBar = false)
            u.applySoftShadow(this, 4f)
        }
        val nav = u.hbox().apply {
            setPadding(dp(Space.sm) + insetLeft, dp(Space.sm), dp(Space.sm) + insetRight, dp(Space.md) + insetBottom)
        }
        val tabs = listOf(
            Triple("home", "home", "হোম"), Triple("latest", "clock", "সর্বশেষ"),
            Triple("cats", "grid", "বিভাগ"), Triple("saved", "bookmark", "সংরক্ষিত"),
            Triple("my", "person", "আমার")
        )
        tabs.forEach { (name, icon, label) ->
            val on = currentTab == name && stack.firstOrNull() is Screen.Tab
            val tab = u.vbox().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                minimumHeight = dp(56)
                setPadding(0, dp(4), 0, dp(2))
                layoutParams = u.lp(w = 0, weight = 1f)
                background = u.rippleBg(Color.TRANSPARENT, Shape.md, t.primary)
                isClickable = true; isFocusable = true
                u.markButton(this, label + " পাতা", on)
                u.addPressFeedback(this)
                setOnClickListener { goTab(name) }
            }
            val indicator = FrameLayout(this).apply {
                background = if (on) u.cardBackground(t.primaryContainer, Shape.full, t.outlineVariant, null) else null
                layoutParams = LinearLayout.LayoutParams(dp(56), dp(32)).apply { gravity = Gravity.CENTER_HORIZONTAL }
                addView(u.icon(if (on && name == "saved") "bookmarkFilled" else icon,
                    if (on) t.onPrimaryContainer else t.onSurfaceVariant, 24).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
                })
            }
            tab.addView(indicator)
            tab.addView(u.labelMedium(label, if (on) t.onSurface else t.onSurfaceVariant).apply {
                gravity = Gravity.CENTER
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = u.lp(top = 2)
            })
            nav.addView(tab)
        }
        wrap.addView(nav)
        return wrap
    }

    fun drawerView(): FrameLayout {
        val u = ui
        val wrap = FrameLayout(this)
        val scrim = View(this).apply {
            setBackgroundColor(Color.argb(140, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            alpha = 0f
            setOnClickListener { drawerOpen = false; render() }
        }
        wrap.addView(scrim)
        val panelW = minOf(dp(312), (resources.displayMetrics.widthPixels * 0.85f).toInt())
        val panel = ScrollView(this).apply {
            setBackgroundColor(t.surface)
            elevation = u.dpF(8f)
            layoutParams = FrameLayout.LayoutParams(panelW, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START)
        }
        val col = u.vbox()
        // header: primaryContainer
        val header = u.vbox().apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(blendColor(t.primaryContainer, t.surface, 0.35f), t.primaryContainer)
            )
            setPadding(dp(Space.xl) + insetLeft, dp(Space.xxl) + insetTop, dp(Space.xl), dp(Space.xl))
        }
        header.addView(u.logoMark(48))
        header.addView(u.titleLarge("খবরপাতা", t.onPrimaryContainer).apply { layoutParams = u.lp(top = Space.md) })
        header.addView(u.bodyMedium(
            if (prefs.userName.isNotEmpty()) prefs.userName else "অতিথি হিসেবে পড়ছেন",
            t.onPrimaryContainer
        ))
        col.addView(header)

        val body = u.vbox().apply { setPadding(dp(Space.md) + insetLeft, dp(Space.md), dp(Space.md), dp(Space.xxl) + insetBottom) }
        fun item(icon: String, label: String, selected: Boolean = false, action: () -> Unit) {
            val row = u.hbox().apply {
                minimumHeight = dp(52)
                setPadding(dp(Space.md), dp(Space.sm), dp(Space.md), dp(Space.sm))
                background = if (selected) u.rippleBg(t.primaryContainer, Shape.full, t.primary)
                             else u.rippleBg(Color.TRANSPARENT, Shape.full, t.primary)
                isClickable = true; isFocusable = true
                u.markButton(this, label, selected)
                setOnClickListener { drawerOpen = false; action() }
            }
            row.addView(u.icon(icon, if (selected) t.onPrimaryContainer else t.onSurfaceVariant, 24).apply {
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(Space.lg) }
            })
            row.addView(u.labelLarge(label, if (selected) t.onPrimaryContainer else t.onSurface).apply {
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            body.addView(row)
        }
        fun groupHead(label: String) {
            body.addView(u.labelMedium(label, t.primary).apply {
                setPadding(dp(Space.md), dp(Space.lg), dp(Space.md), dp(Space.sm))
            })
        }
        item("home", "হোম", currentTab == "home") { goTab("home") }
        item("clock", "সর্বশেষ", currentTab == "latest") { goTab("latest") }
        item("bookmark", "সংরক্ষিত", currentTab == "saved") { goTab("saved") }
        groupHead("বিভাগ")
        CATEGORIES.forEach { cat -> item("tag", cat) { go(Screen.ListPage(cat, "category", cat)) } }
        groupHead("আমার জেলা")
        if (prefs.followDistricts.isEmpty()) item("location", "জেলা বাছাই করুন") { goTab("cats") }
        else prefs.followDistricts.toList().forEach { d -> item("location", d) { go(Screen.ListPage(d + " জেলার খবর", "district", d)) } }
        item("grid", "সব জেলা দেখুন") { goTab("cats") }
        groupHead("পত্রিকা")
        feed.sources.forEach { s ->
            item("newspaper", s.name + if (s.enabled) "" else " (এখন নেই)") {
                go(Screen.ListPage(s.name, "source", s.id))
            }
        }
        groupHead("আরও")
        item("plus", "পত্রিকা অনুসরণ / বন্ধ") { go(Screen.SourcesManage) }
        item("key", "শব্দ বন্ধ করা") { go(Screen.KeywordsManage) }
        item("settings", "সেটিংস") { goTab("my") }
        item("info", "অ্যাপ সম্পর্কে ও গোপনীয়তা") { go(Screen.About) }
        col.addView(body)
        panel.addView(col)
        wrap.addView(panel)
        scrim.animate().alpha(1f).setDuration(200).start()
        panel.translationX = -panelW.toFloat()
        panel.animate().translationX(0f).setDuration(260).start()
        return wrap
    }

    // ---------- shared story UI ----------
    fun bnNum(n: Int): String {
        val bn = arrayOf("০", "১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯")
        return n.toString().map { if (it.isDigit()) bn[it - '0'] else it }.joinToString("")
    }

    fun imageBox(st: Story, heightDp: Int): FrameLayout {
        val u = ui
        val box = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(t.primaryContainer, t.surfaceContainerHigh)
            ).apply {
                cornerRadius = dp(Shape.md).toFloat()
                setStroke(dp(1), t.outlineVariant)
            }
            clipToOutline = true
            layoutParams = u.lp(h = dp(heightDp), bottom = Space.md)
        }
        val center = u.vbox().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER
            )
        }
        center.addView(u.icon("image", t.onPrimaryContainer, 32).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        })
        center.addView(u.titleSmall(st.sourceName, t.onPrimaryContainer).apply {
            gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.sm)
        })
        box.addView(center)
        box.contentDescription = "ছবি: ${st.title} (${st.sourceName})"
        if (st.imageUrl.isNotEmpty()) loadImage(st.imageUrl, box)
        return box
    }

    /**
     * ছবি শুধু সেটিংসে "ছবি দেখান" চালু থাকলেই এখানে আসে (default বন্ধ)।
     * ImageCache (Api.kt): memory+disk cache, stream decode, আকার সীমা (audit ২৭)।
     */
    fun loadImage(url: String, box: FrameLayout) {
        ImageCache.load(this, url, maxWidthPx = dp(720)) { bmp ->
            // cache-এ থাকলে callback সঙ্গে সঙ্গে আসে, তখন box এখনো পর্দায়
            // বসেনি — তাই parent-পরীক্ষা নয়; পুরোনো box-এ যোগ হলেও ক্ষতি নেই।
            if (bmp != null && box.findViewWithTag<View>("newsImage") == null) {
                val iv = ImageView(this).apply {
                    tag = "newsImage"
                    setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = "খবরের ছবি"
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
                box.addView(iv)
                // cache থেকে সঙ্গে সঙ্গে এলে box পর্দায় বসেনি — তখন fade নয়
                // (detached view-তে animation না চললে ছবি অদৃশ্য থেকে যেত)
                if (ui.animationsEnabled && box.isAttachedToWindow) {
                    iv.alpha = 0f
                    iv.animate().alpha(1f).setDuration(260).start()
                }
            }
        }
    }

    fun bookmarkButton(st: Story): FrameLayout {
        val u = ui
        val saved = st.id in prefs.bookmarks
        return u.iconButton(
            if (saved) "bookmarkFilled" else "bookmark",
            if (saved) t.primary else t.onSurfaceVariant, null,
            if (saved) "সংরক্ষণ থেকে সরান" else "সংরক্ষণ করুন", selected = saved
        ) {
            val added = prefs.toggleBookmark(st.id)
            render()
            snackbar(if (added) "সংরক্ষিত হয়েছে" else "সংরক্ষণ থেকে সরানো হয়েছে", "ফিরিয়ে আনুন") {
                prefs.toggleBookmark(st.id); render()
            }
        }
    }

    fun storyMeta(st: Story): LinearLayout {
        val u = ui
        val meta = u.hbox().apply { layoutParams = u.lp(top = Space.md) }
        meta.addView(u.sourceChip(st.sourceName, st.sourceId).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(Space.sm) }
        })
        meta.addView(u.bodySmall(relativeTime(st.publishedAt)).apply {
            layoutParams = u.lp(w = 0, weight = 1f); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        meta.addView(bookmarkButton(st))
        return meta
    }

    /** Editorial তথ্য-স্তর: বিভাগ label (+ জেলা) -> headline -> সামারি -> divider -> source/সময় */
    fun storyKicker(st: Story): LinearLayout {
        val u = ui
        val row = u.hbox().apply { layoutParams = u.lp(bottom = Space.sm) }
        if (st.category.isNotEmpty()) row.addView(u.categoryLabel(st.category, u.sourceAccent(st.sourceId)))
        if (st.district.isNotEmpty()) {
            row.addView(u.bodySmall(" · " + st.district))
        }
        if (st.own) row.addView(u.infoChip("নিজের প্রকাশনা", t.tertiaryContainer, t.onTertiaryContainer).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(Space.sm) }
        })
        return row
    }

    fun storyCard(st: Story, showWhy: Boolean = false, filled: Boolean = false): LinearLayout {
        val u = ui
        val card = (if (filled) u.filledCard { openArticle(st.id) } else u.outlinedCard { openArticle(st.id) })
            .apply {
                layoutParams = u.lp(bottom = Space.md)
                u.markButton(this, "${st.title} — ${st.sourceName}, ${relativeTime(st.publishedAt)}")
            }
        // ছবি শুধু চালু থাকলে ও URL থাকলে; নইলে typographic কার্ডই premium রূপ
        if (prefs.imagesOn && st.imageUrl.isNotEmpty()) card.addView(imageBox(st, 150))
        card.addView(storyKicker(st))
        card.addView(u.titleMedium(st.title))
        val summary = st.summary.ifBlank { st.autoSummary?.text ?: "" }
        if (summary.isNotEmpty()) {
            card.addView(u.bodyMedium(summary, t.onSurfaceVariant).apply {
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = u.lp(top = Space.sm)
            })
        }
        card.addView(u.divider().apply { layoutParams = u.lp(top = Space.md) })
        card.addView(storyMeta(st))
        if (showWhy) {
            val why = u.hbox().apply { layoutParams = u.lp(top = Space.sm) }
            why.addView(u.icon("info", t.onSurfaceVariant, 16).apply {
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(6) }
            })
            why.addView(u.bodySmall(
                "কেন দেখছেন: " + NewsLogic.whyShown(st, prefs.followTopics, prefs.followDistricts, prefs.followSources)
            ))
            card.addView(why)
        }
        return card
    }

    /** Hero / প্রধান খবর: gradient পটভূমি, বড় typographic headline (ছবি চালু থাকলে ছবিসহ) */
    fun heroCard(st: Story): LinearLayout {
        val u = ui
        val card = u.vbox(Space.xl).apply {
            background = u.cardBackground(
                blendColor(t.primaryContainer, t.surface, 0.25f), Shape.lg, t.outlineVariant, t.primary)
            u.applySoftShadow(this, 3f)
            isClickable = true; isFocusable = true
            u.markButton(this, "প্রধান খবর: ${st.title} — ${st.sourceName}, ${relativeTime(st.publishedAt)}")
            layoutParams = u.lp(bottom = Space.md)
            setOnClickListener { openArticle(st.id) }
            u.addPressFeedback(this)
        }
        if (prefs.imagesOn && st.imageUrl.isNotEmpty()) card.addView(imageBox(st, 210))
        val kicker = u.hbox().apply { layoutParams = u.lp(bottom = Space.md) }
        kicker.addView(u.infoChip("প্রধান খবর", t.secondary, t.onSecondary))
        if (st.category.isNotEmpty()) kicker.addView(u.categoryLabel(st.category, u.sourceAccent(st.sourceId)))
        card.addView(kicker)
        card.addView(u.text(st.title, 25f, t.onSurface, android.graphics.Typeface.BOLD, 1.38f))
        val summary = st.summary.ifBlank { st.autoSummary?.text ?: "" }
        if (summary.isNotEmpty()) {
            card.addView(u.bodyLarge(summary, t.onSurfaceVariant).apply {
                maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = u.lp(top = Space.md)
            })
        }
        card.addView(u.divider().apply { layoutParams = u.lp(top = Space.lg) })
        card.addView(storyMeta(st))
        return card
    }

    /** নম্বরসহ typographic সারি (আলোচিত খবর) */
    fun rankedRow(rank: Int, st: Story, last: Boolean): LinearLayout {
        val u = ui
        val wrap = u.vbox()
        val row = u.hbox().apply {
            minimumHeight = dp(64)
            setPadding(dp(Space.sm), dp(Space.md), dp(Space.sm), dp(Space.md))
            background = u.rippleBg(Color.TRANSPARENT, Shape.md, t.primary)
            isClickable = true; isFocusable = true
            u.markButton(this, "${bnNum(rank)} নম্বর: ${st.title} — ${st.sourceName}")
            setOnClickListener { openArticle(st.id) }
            u.addPressFeedback(this)
        }
        row.addView(u.text(bnNum(rank), 26f, u.sourceAccent(st.sourceId), android.graphics.Typeface.BOLD, 1.2f).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = dp(Space.md) }
        })
        val texts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
        texts.addView(u.titleSmall(st.title).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        texts.addView(u.bodySmall("${st.sourceName} · ${relativeTime(st.publishedAt)}")
            .apply { layoutParams = u.lp(top = 2) })
        row.addView(texts)
        row.addView(bookmarkButton(st))
        wrap.addView(row)
        if (!last) wrap.addView(u.divider(startDp = 56))
        return wrap
    }

    fun chipScroll(items: List<String>, selected: (String) -> Boolean, onClick: (String) -> Unit): HorizontalScrollView {
        val u = ui
        val row = u.hbox()
        items.forEach { row.addView(u.filterChip(it, selected(it)) { onClick(it) }) }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(24))
            addView(row)
        }
    }

    fun chipFlow(items: List<String>, selected: (String) -> Boolean, onClick: (String) -> Unit): FlowLayout {
        val u = ui
        val flow = FlowLayout(this)
        items.forEach { flow.addView(u.filterChip(it, selected(it)) { onClick(it) }) }
        return flow
    }

    fun snapshotJson(st: Story): String = org.json.JSONObject().apply {
        put("id", st.id); put("sourceId", st.sourceId); put("sourceName", st.sourceName)
        put("title", st.title); put("summary", st.summary); put("imageUrl", st.imageUrl)
        put("url", st.url); put("publishedAt", st.publishedAt); put("district", st.district)
        put("own", st.own)
    }.toString()

    fun openArticle(id: String) {
        prefs.addHistory(id)
        story(id)?.let { prefs.saveSnapshot(id, snapshotJson(it)) }
        go(Screen.Article(id))
    }

    /** মূল পত্রিকার পাতা অ্যাপের ভিতরে (in-app browser) — অপরিবর্তিত, বিজ্ঞাপনসহ। */
    fun openInApp(url: String, sourceName: String) {
        val uri = try { Uri.parse(url) } catch (e: Exception) { null }
        if (url.isEmpty() || uri == null || (uri.scheme != "http" && uri.scheme != "https")) {
            snackbar("মূল লিংক পাওয়া যায়নি"); return
        }
        go(Screen.Browser(url, sourceName))
    }

    /** ডিভাইসের ব্রাউজারে খোলা (in-app browser-এর "ব্রাউজারে খুলুন" ও বাইরের link)। */
    fun openExternal(url: String) {
        if (url.isEmpty()) { snackbar("মূল লিংক পাওয়া যায়নি"); return }
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (e: Exception) { snackbar("ব্রাউজার খোলা যায়নি") }
    }

    fun shareStory(st: Story) = shareText(st.title, "${st.title}\n— ${st.sourceName}\n${st.url}")
    fun shareText(subject: String, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, "শেয়ার করুন"))
    }

    fun pageCol(): LinearLayout = ui.vbox().apply {
        setPadding(dp(Space.screenPadding), dp(Space.lg), dp(Space.screenPadding), dp(Space.xxl))
    }

    // ---------- Onboarding ----------
    fun onboardingView(): LinearLayout {
        val u = ui
        val col = ui.vbox().apply {
            setPadding(dp(Space.xxl), dp(Space.xxxl), dp(Space.xxl), dp(Space.xxl))
        }
        // ওপরে এড়িয়ে যাওয়ার পথ সব ধাপে — বাছাই বাধ্যতামূলক নয়
        val topRow = u.hbox()
        topRow.addView(u.logoMark(56))
        topRow.addView(View(this).apply { layoutParams = u.lp(w = 0, weight = 1f) })
        col.addView(topRow)
        col.addView(u.headlineLarge("খবরপাতা").apply { layoutParams = u.lp(top = Space.lg) })
        col.addView(u.bodyLarge("সব গুরুত্বপূর্ণ বাংলা খবর, আপনার জেলা আর পছন্দ অনুযায়ী সাজানো।", t.onSurfaceVariant)
            .apply { layoutParams = u.lp(top = Space.sm, bottom = Space.xxl) })

        val progress = u.hbox().apply { layoutParams = u.lp(bottom = Space.lg) }
        for (i in 0..2) {
            progress.addView(View(this).apply {
                background = u.shape(if (i <= onboardStep) t.primary else t.surfaceContainerHigh, Shape.full)
                layoutParams = LinearLayout.LayoutParams(0, dp(6), 1f).apply { marginEnd = dp(Space.sm) }
                contentDescription = "ধাপ ${bnNum(i + 1)}" + if (i == onboardStep) " (চলমান)" else ""
            })
        }
        col.addView(progress)
        col.addView(u.labelMedium("ধাপ ${bnNum(onboardStep + 1)} / ৩", t.primary))

        when (onboardStep) {
            0 -> {
                col.addView(u.headlineMedium("আপনার জেলা বাছাই করুন").apply { layoutParams = u.lp(top = Space.sm) })
                col.addView(u.bodyMedium("এক বা একাধিক জেলা অনুসরণ করা যাবে। পরে যেকোনো সময় বদলানো যাবে।", t.onSurfaceVariant)
                    .apply { layoutParams = u.lp(top = Space.sm, bottom = Space.md) })
                if (tmpDistricts.isNotEmpty()) col.addView(u.labelMedium(
                    "বাছাই করা: ${tmpDistricts.joinToString(", ")}", t.primary)
                    .apply { layoutParams = u.lp(bottom = Space.md) })
                // ৬৪ জেলায় খোঁজা — scroll করে খুঁজতে হবে না
                val districtBox = u.vbox()
                fun fillDistricts() {
                    districtBox.removeAllViews()
                    val q = onboardDistrictQuery.trim()
                    val list = if (q.isEmpty()) DISTRICTS64 else DISTRICTS64.filter { it.contains(q) }
                    if (list.isEmpty()) districtBox.addView(u.emptyState("search",
                        "এই নামে জেলা নেই", "বানান দেখে আবার লিখুন।"))
                    else districtBox.addView(chipFlow(list, { it in tmpDistricts }) { d ->
                        if (d in tmpDistricts) tmpDistricts.remove(d) else tmpDistricts.add(d); render()
                    })
                }
                col.addView(searchBar("জেলার নাম লিখুন", onboardDistrictQuery) { q ->
                    onboardDistrictQuery = q; fillDistricts()
                }.apply { layoutParams = u.lp(bottom = Space.md) })
                col.addView(districtBox)
                fillDistricts()
                col.addView(u.bodySmall(
                    if (tmpDistricts.isEmpty()) "জেলা না বাছলেও এগিয়ে যাওয়া যাবে — নিচের বোতামে চাপ দিন।"
                    else "বাছাই শেষ হলে নিচের ‘পরের ধাপ’ বোতামে চাপ দিন।")
                    .apply { layoutParams = u.lp(top = Space.lg) })
            }
            1 -> {
                col.addView(u.headlineMedium("কোন বিষয়ে আগ্রহ?").apply { layoutParams = u.lp(top = Space.sm) })
                col.addView(u.bodyMedium("পছন্দের বিষয়ের খবর হোমে আগে আসবে। পরে বদলানো যাবে।", t.onSurfaceVariant)
                    .apply { layoutParams = u.lp(top = Space.sm, bottom = Space.lg) })
                col.addView(chipFlow(CATEGORIES, { it in tmpTopics }) {
                    if (it in tmpTopics) tmpTopics.remove(it) else tmpTopics.add(it); render()
                })
                col.addView(u.bodySmall("বাছাই শেষ হলে নিচের ‘পরের ধাপ’ বোতামে চাপ দিন।")
                    .apply { layoutParams = u.lp(top = Space.lg) })
            }
            else -> {
                col.addView(u.headlineMedium("পছন্দের পত্রিকা").apply { layoutParams = u.lp(top = Space.sm) })
                col.addView(u.bodyMedium("অনুসরণ করা পত্রিকার খবর আগে আসবে। পরে বদলানো যাবে।", t.onSurfaceVariant)
                    .apply { layoutParams = u.lp(top = Space.sm, bottom = Space.lg) })
                feed.sources.forEach { src ->
                    val on = src.id in tmpSources
                    val dead = sourceIsDead(src)
                    val row = u.hbox().apply {
                        minimumHeight = dp(64)
                        setPadding(dp(Space.lg), dp(Space.md), dp(Space.lg), dp(Space.md))
                        background = if (on) u.rippleBg(t.primaryContainer, Shape.lg, t.primary)
                                     else u.rippleBg(t.surface, Shape.lg, t.primary, t.outlineVariant)
                        isClickable = true; isFocusable = true
                        alpha = if (dead && !on) 0.75f else 1f
                        u.markButton(this, src.name + " — " + sourceStatusText(src) +
                            if (on) ", অনুসরণ করা হচ্ছে" else "", on)
                        layoutParams = u.lp(bottom = Space.sm)
                        setOnClickListener {
                            if (dead && src.id !in tmpSources) {
                                snackbar("${src.name}: ${sourceStatusText(src)} — খবর এলে অনুসরণ করা যাবে")
                            } else {
                                if (src.id in tmpSources) tmpSources.remove(src.id) else tmpSources.add(src.id)
                                render()
                            }
                        }
                    }
                    row.addView(u.text(u.initialOf(src.name), Type.titleMedium, t.onPrimary, android.graphics.Typeface.BOLD).apply {
                        gravity = Gravity.CENTER
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 16f)
                        background = u.circle(u.sourceAccent(src.id))
                        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(Space.md) }
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                    val texts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
                    texts.addView(u.titleSmall(src.name))
                    texts.addView(u.bodySmall(sourceStatusText(src),
                        if (dead) t.error else t.onSurfaceVariant))
                    row.addView(texts)
                    if (on) row.addView(u.icon("check", t.onPrimaryContainer, 24))
                    else if (!dead) row.addView(u.icon("plus", t.onSurfaceVariant, 24))
                    col.addView(row)
                }
                col.addView(googleLoginButton(filled = false)
                    .apply { layoutParams = u.lp(top = Space.lg) })
                col.addView(u.bodySmall("অতিথি হিসেবে শুরু করতে নিচের ‘শুরু করুন’ বোতামে চাপ দিন।")
                    .apply { gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.sm) })
                col.addView(u.bodySmall("প্রবেশ ছাড়াই সব মূল সুবিধা চলবে। Google দিয়ে প্রবেশ করলে নাম ও ইমেইল প্রোফাইলে থাকবে।").apply {
                    gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.sm)
                })
            }
        }
        return col
    }

    fun finishOnboarding() {
        prefs.followDistricts = tmpDistricts.toMutableSet()
        prefs.followTopics = tmpTopics.toMutableSet()
        prefs.followSources = tmpSources.toMutableSet()
        prefs.onboarded = true
        onboardDistrictQuery = ""
        goTab("home")
        snackbar("স্বাগতম! আপনার পছন্দ অনুযায়ী খবর সাজানো হয়েছে")
    }

    /** Login বোতাম: চলমান থাকলে নিষ্ক্রিয় + "প্রবেশ চলছে…" (audit ২৪)। */
    fun googleLoginButton(filled: Boolean): LinearLayout {
        val busy = auth.isSignInInFlight()
        val label = if (busy) "প্রবেশ চলছে…" else "Google দিয়ে প্রবেশ করুন"
        val btn = if (filled) ui.filledButton(label, "person") { googleLogin() }
                  else ui.tonalButton(label, "person") { googleLogin() }
        if (busy) btn.apply {
            isEnabled = false; isClickable = false; alpha = 0.55f
            contentDescription = "প্রবেশ চলছে, একটু অপেক্ষা করুন"
        }
        return btn
    }

    fun googleLogin() {
        if (auth.isSignInInFlight()) { snackbar("প্রবেশ চলছে… একটু অপেক্ষা করুন"); return }
        auth.signIn(this) { user, error ->
            if (user != null) {
                prefs.userName = user.name
                prefs.userEmail = user.email
                prefs.firebaseUid = user.firebaseUid
                if (!prefs.onboarded) finishOnboarding() else render()
                snackbar("স্বাগতম, ${user.name}")
            } else {
                render() // বোতাম আবার সক্রিয়
                showInfoDialog("Google দিয়ে প্রবেশ", error ?: "প্রবেশ করা যায়নি।", "ঠিক আছে") {}
            }
        }
        // signIn সত্যিই শুরু হলে loading অবস্থা দেখানো; সঙ্গে সঙ্গে ব্যর্থ হলে
        // callback-এর dialog-ই থাকবে (render তা মুছে দেবে না)
        if (auth.isSignInInFlight()) render()
    }

    /** Logout-এর দুই বিকল্প (audit ২৪): শুধু বের হওয়া, অথবা তথ্যসহ মোছা। */
    fun logoutSheet() {
        val u = ui
        val col = u.vbox()
        col.addView(u.bodyMedium(
            "শুধু বের হয়ে গেলে অনুসরণ, সংরক্ষিত খবর ও ইতিহাস এই ফোনে থেকে যাবে। " +
                "অন্য কেউ এই ফোন ব্যবহার করলে তথ্যসহ মুছে বের হয়ে যান।",
            t.onSurfaceVariant))
        col.addView(u.filledButton("শুধু বের হয়ে যান", "logout") {
            closeSheet(); doLogout(clearData = false)
        }.apply { layoutParams = u.lp(top = Space.lg) })
        col.addView(u.outlinedButton("তথ্যসহ মুছে বের হয়ে যান", "close") {
            closeSheet(); doLogout(clearData = true)
        }.apply { layoutParams = u.lp(top = Space.sm) })
        col.addView(u.textButton("বাতিল") { closeSheet() })
        showSheet("বের হয়ে যান", col)
    }

    fun doLogout(clearData: Boolean) {
        // স্থানীয় পরিচয়/তথ্য সঙ্গে সঙ্গে মোছে; Google sign-out পেছনে শেষ হয়
        auth.logout(prefs, clearData) { }
        if (clearData) {
            tmpDistricts.clear(); tmpTopics.clear(); tmpSources.clear()
            latestCat = "সব"; latestSource = "সব"; searchQuery = ""; compareSort = "time"
            scrollPositions.clear(); pendingFeed = null; pendingNewCount = 0
            currentTab = "home"; drawerOpen = false; onboardStep = 0
            destroyWebView()
            stack = mutableListOf(Screen.Onboarding)
            render()
            snackbar("তথ্যসহ মুছে বের হয়ে গেছেন")
        } else {
            render()
            snackbar("বের হয়ে গেছেন")
        }
    }

    // ---------- Home ----------
    // প্রফেশনাল নিউজপেপার কাঠামো (v1.3.0, Easin-এর নির্দেশ):
    // ব্রেকিং -> সর্বশেষ (সবার উপরে) -> একই খবর slider -> আপনার জন্য (সব
    // সাইট মিশিয়ে, নিজের সাইট আলাদা ব্লক নয়) -> জেলার খবর -> বিভাগভিত্তিক
    // সেকশন -> পত্রিকা অনুযায়ী সারি -> আলোচিত খবর -> নিজের প্রকাশনার
    // বিজ্ঞাপন কার্ড (লেবেলসহ, একটিই)।
    fun homeView(): LinearLayout {
        val u = ui
        val col = pageCol()
        val vis = visible()
        if (vis.isEmpty()) {
            col.addView(u.emptyState("newspaper", "দেখানোর মতো খবর নেই",
                "বন্ধ করা পত্রিকা বা শব্দের কারণে সব খবর লুকানো থাকতে পারে, অথবা এখনো খবর আসেনি।",
                "পত্রিকা অনুসরণ / বন্ধ") { go(Screen.SourcesManage) })
            return col
        }
        val shown = mutableSetOf<String>()

        // ব্রেকিং strip
        val breaking = vis.firstOrNull { it.id == feed.breakingId }
            ?: feed.clusters.firstOrNull()
                ?.let { cl -> NewsLogic.clusterStories(feed, cl, vis.map { it.id }.toSet()).lastOrNull() }
            ?: vis.first()
        val strip = u.hbox().apply {
            background = u.cardBackground(t.secondaryContainer, Shape.lg, t.outlineVariant, t.secondary)
            u.applySoftShadow(this, 2f)
            setPadding(dp(Space.lg), dp(Space.md), dp(Space.md), dp(Space.md))
            minimumHeight = dp(56)
            isClickable = true; isFocusable = true
            setOnClickListener { openArticle(breaking.id) }
        }
        strip.addView(u.icon("zap", t.onSecondaryContainer, 22).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(Space.sm) }
        })
        val isPinnedBreaking = breaking.id == feed.breakingId
        val breakingFresh = System.currentTimeMillis() - breaking.epochMs in 0..(2 * 60 * 60 * 1000L)
        strip.addView(u.infoChip(
            if (isPinnedBreaking || breakingFresh) "ব্রেকিং" else "আলোচিত",
            t.secondary, t.onSecondary))
        strip.addView(u.titleSmall(breaking.title, t.onSecondaryContainer).apply {
            maxLines = 2; layoutParams = u.lp(w = 0, weight = 1f)
        })
        strip.addView(u.icon("chevron", t.onSecondaryContainer, 22))
        u.addPressFeedback(strip)
        u.markButton(strip, (if (isPinnedBreaking || breakingFresh) "ব্রেকিং: " else "আলোচিত খবর: ") + breaking.title)
        col.addView(strip)
        shown += breaking.id
        col.addView(u.spacer(Space.md))
        col.addView(feedStatusRow())

        // ১) সর্বশেষ — সবার উপরে (প্রধান খবর hero + তাজা তালিকা)
        col.addView(u.sectionHead("সর্বশেষ", "সব দেখুন") { goTab("latest") })
        val latest = vis.filter { it.id !in shown }.take(6)
        latest.forEachIndexed { idx, st ->
            col.addView(if (idx == 0) heroCard(st) else storyCard(st))
            shown += st.id
        }

        // ২) একই খবরে একাধিক পত্রিকা — swipe slider
        val clusterItems = feed.clusters.mapNotNull { cl ->
            val items = NewsLogic.clusterStories(feed, cl, vis.map { it.id }.toSet())
            if (items.size > 1) cl to items else null
        }
        if (clusterItems.isNotEmpty()) {
            col.addView(u.sectionHead("একই খবরে একাধিক পত্রিকা"))
            col.addView(clusterSlider(clusterItems))
            // slider-এ দেখানো খবর নিচের সেকশনে আবার নয় (পূর্ণ dedup)
            clusterItems.forEach { (_, items) -> items.take(3).forEach { shown += it.id } }
        }

        // ৩) আপনার জন্য — সব সাইট মিশিয়ে; নিজের পোস্ট সর্বোচ্চ একটি,
        //    সর্বশেষে দেখানো খবর আবার নয়।
        // আপনার জন্য: অনুসরণের মিল + নতুনত্বের ক্ষয় (NewsLogic.forYou) — পুরোনো খবর টাটকার ওপরে নয়
        val forYou = NewsLogic.forYou(vis, prefs.followTopics, prefs.followDistricts, prefs.followSources)
            .filter { it.id !in shown }
        val forYouMixed = run {
            val out = mutableListOf<Story>(); var ownCount = 0
            for (st in forYou) {
                if (st.own && ownCount >= 1) continue
                if (st.own) ownCount++
                out += st
                if (out.size >= 4) break
            }
            out
        }
        if (forYouMixed.isNotEmpty()) {
            col.addView(u.sectionHead("আপনার জন্য", "সব দেখুন") { goTab("latest") })
            forYouMixed.forEach { st -> col.addView(storyCard(st, showWhy = true)); shown += st.id }
        }

        // ৪) জেলার খবর
        val myDistricts = prefs.followDistricts
        col.addView(u.sectionHead(
            if (myDistricts.isEmpty()) "জেলার খবর" else "আপনার জেলার খবর",
            "জেলা বাছাই"
        ) { goTab("cats") })
        if (myDistricts.isNotEmpty()) {
            col.addView(chipScroll(myDistricts.toList(), { true }) { d ->
                go(Screen.ListPage(d + " জেলার খবর", "district", d))
            })
        }
        val districtNews = vis.filter {
            it.id !in shown && it.district.isNotEmpty() &&
                (myDistricts.isEmpty() || it.district in myDistricts)
        }
        if (districtNews.isEmpty()) col.addView(u.emptyState("location", "এই জেলার খবর এখনো আসেনি",
            "নতুন খবর এলে এখানে দেখাবে। অন্য জেলা বাছাই করে দেখতে পারেন।"))
        else districtNews.take(3).forEach { col.addView(storyCard(it)); shown += it.id }

        // ৫) বিভাগভিত্তিক সেকশন — যে বিভাগে খবর আছে, প্রধানগুলো আগে
        val catOrder = listOf("জাতীয়", "রাজনীতি", "খেলা", "আন্তর্জাতিক", "অর্থনীতি ও ব্যবসা",
            "জেলা", "বিনোদন", "প্রযুক্তি", "শিক্ষা", "চাকরি", "স্বাস্থ্য", "ইতিহাস ও ফিচার",
            "আমদানি-রপ্তানি ও কাস্টমস", "ধর্ম", "ভিডিও")
        var catSections = 0
        for (cat in catOrder) {
            if (catSections >= 6) break
            val items = vis.filter { it.category == cat && it.id !in shown }.take(3)
            if (items.size < 2) continue
            col.addView(u.sectionHead(cat, "সব দেখুন") { go(Screen.ListPage(cat, "category", cat)) })
            items.forEach { col.addView(storyCard(it)); shown += it.id }
            catSections++
        }

        // ৬) পত্রিকা অনুযায়ী — সব connect করা সাইটের সারি (নিজেরসহ, একই সারিতে)
        val activeSources = feed.sources
        if (activeSources.isNotEmpty()) {
            col.addView(u.sectionHead("পত্রিকা অনুযায়ী", "সব পত্রিকা") { go(Screen.SourcesManage) })
            val row = u.hbox()
            activeSources.forEach { s ->
                val count = sourceItemCount(s) ?: vis.count { it.sourceId == s.id }
                val cell = u.vbox().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = u.cardBackground(t.surface, Shape.lg, t.outlineVariant, t.primary)
                    u.applySoftShadow(this, 2f)
                    setPadding(dp(Space.md), dp(Space.lg), dp(Space.md), dp(Space.lg))
                    minimumHeight = dp(92)
                    isClickable = true; isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(dp(118), ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { marginEnd = dp(Space.sm) }
                    u.markButton(this, s.name + " — " + sourceStatusText(s))
                    setOnClickListener { go(Screen.ListPage(s.name, "source", s.id)) }
                }
                cell.addView(u.text(u.initialOf(s.name), Type.titleMedium, t.onPrimary, android.graphics.Typeface.BOLD).apply {
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 16f)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    gravity = Gravity.CENTER
                    background = u.circle(u.sourceAccent(s.id))
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(Space.sm)
                    }
                })
                cell.addView(u.titleSmall(s.name).apply {
                    gravity = Gravity.CENTER; maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                cell.addView(u.bodySmall(
                    if (sourceIsDead(s)) sourceStatusText(s) else bnNum(count) + "টি খবর",
                    if (sourceIsDead(s)) t.error else t.onSurfaceVariant
                ).apply { gravity = Gravity.CENTER; maxLines = 2 })
                if (s.type == "own") cell.addView(u.infoChip("নিজের প্রকাশনা", t.tertiaryContainer, t.onTertiaryContainer)
                    .apply { layoutParams = u.lp(top = Space.xs) })
                row.addView(cell)
            }
            col.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = u.lp(bottom = Space.md)
                addView(row)
            })
        }

        // ৭) আলোচিত খবর — একাধিক পত্রিকায় আসা খবর আগে (সম্পাদক বাছেন না, হিসাবটা সৎভাবে বলা)
        val clusterIds = feed.clusters.flatMap { it.storyIds }.toSet()
        val picks = vis.filter { it.id !in shown }.sortedWith(
            compareByDescending<Story> { it.id in clusterIds }.thenByDescending { it.epochMs }
        ).take(3)
        if (picks.isNotEmpty()) {
            col.addView(u.sectionHead("আলোচিত খবর"))
            val rankCard = u.outlinedCard().apply { layoutParams = u.lp(bottom = Space.md) }
            picks.forEachIndexed { idx, st ->
                rankCard.addView(rankedRow(idx + 1, st, idx == picks.lastIndex)); shown += st.id
            }
            col.addView(rankCard)
            col.addView(u.bodySmall("একাধিক পত্রিকায় আসা ও টাটকা খবর আগে — যন্ত্রের হিসাব, সম্পাদকের বাছাই নয়।").apply {
                gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.sm, bottom = Space.md)
            })
        }

        // ৮) নিজের প্রকাশনার বিজ্ঞাপন কার্ড — লেবেলসহ একটিই, আলাদা ব্লক নয়
        vis.firstOrNull { it.own && it.id !in shown }?.let { own ->
            val ad = u.vbox(Space.lg).apply {
                background = u.cardBackground(t.tertiaryContainer, Shape.lg, t.outlineVariant, t.tertiary)
                u.applySoftShadow(this, 2f)
                isClickable = true; isFocusable = true
                layoutParams = u.lp(top = Space.md, bottom = Space.md)
                setOnClickListener { openArticle(own.id) }
                u.addPressFeedback(this)
            }
            u.markButton(ad, "নিজের প্রকাশনা: ${own.title} — ${own.sourceName}")
            val adHead = u.hbox()
            adHead.addView(u.infoChip("নিজের প্রকাশনা", t.tertiary, t.onTertiary))
            adHead.addView(u.bodySmall(own.sourceName))
            ad.addView(adHead)
            ad.addView(u.titleMedium(own.title).apply { layoutParams = u.lp(top = Space.md) })
            val adSummary = own.autoSummary?.text?.ifBlank { own.summary } ?: own.summary
            if (adSummary.isNotEmpty()) ad.addView(u.bodyMedium(adSummary, t.onSurfaceVariant).apply {
                maxLines = 2; layoutParams = u.lp(top = Space.sm)
            })
            col.addView(ad)
        }
        return col
    }

    /** একই খবরের cluster slider: swipe-এ পরের cluster, dot indicator + সংখ্যা। */
    fun clusterSlider(clusterItems: List<Pair<Cluster, List<Story>>>): LinearLayout {
        val u = ui
        val wrap = u.vbox().apply { layoutParams = u.lp(bottom = Space.md) }
        val screenW = resources.displayMetrics.widthPixels
        val pageW = screenW - dp(Space.screenPadding * 2) - dp(28) // পাশে পরের কার্ডের আভাস
        val row = u.hbox()
        clusterItems.forEachIndexed { idx, (cl, items) ->
            val card = u.filledCard().apply {
                layoutParams = LinearLayout.LayoutParams(pageW, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { if (idx < clusterItems.lastIndex) marginEnd = dp(Space.md) }
            }
            val head = u.hbox()
            head.addView(u.icon("compare", t.primary, 22).apply {
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(Space.sm) }
            })
            head.addView(u.infoChip("${bnNum(items.size)}টি পত্রিকা", t.primaryContainer, t.onPrimaryContainer))
            head.addView(u.bodySmall("${relativeTime(cl.firstAt)} থেকে"))
            card.addView(head)
            card.addView(u.categoryLabel("একই খবর, ভিন্ন পত্রিকা", t.primary).apply {
                layoutParams = u.lp(top = Space.md)
            })
            card.addView(u.titleMedium(cl.title).apply { layoutParams = u.lp(top = Space.sm) })
            cl.autoSummary?.text?.takeIf { it.isNotBlank() }?.let { sum ->
                card.addView(u.bodyMedium(sum, t.onSurfaceVariant).apply {
                    maxLines = 2; layoutParams = u.lp(top = Space.sm)
                })
            }
            // সব পত্রিকার নামের সারি — কারা কারা দিয়েছে এক নজরে
            card.addView(chipScroll(items.map { it.sourceName }, { false }) { name ->
                items.firstOrNull { it.sourceName == name }?.let { openArticle(it.id) }
            }.apply { layoutParams = u.lp(top = Space.md) })
            items.take(3).forEach { st ->
                val r = u.hbox().apply {
                    minimumHeight = dp(48)
                    setPadding(dp(Space.sm), dp(Space.sm), dp(Space.sm), dp(Space.sm))
                    background = u.rippleBg(Color.TRANSPARENT, Shape.md, t.primary)
                    isClickable = true; isFocusable = true
                    u.markButton(this, "${st.title} — ${st.sourceName}")
                    setOnClickListener { openArticle(st.id) }
                }
                r.addView(u.accentDot(u.sourceAccent(st.sourceId)))
                r.addView(u.sourceChip(st.sourceName, st.sourceId))
                r.addView(u.bodyMedium(st.title).apply {
                    maxLines = 2; layoutParams = u.lp(w = 0, weight = 1f)
                })
                card.addView(r)
                card.addView(u.divider())
            }
            if (items.size > 3) card.addView(u.bodySmall(
                "আরও ${bnNum(items.size - 3)}টি পত্রিকা এই খবর দিয়েছে").apply {
                layoutParams = u.lp(top = Space.sm)
            })
            card.addView(u.tonalButton("সব পত্রিকায় তুলনা দেখুন", "compare") { go(Screen.Compare(cl.id)) }
                .apply { layoutParams = u.lp(top = Space.md) })
            row.addView(card)
        }
        val dots = u.hbox().apply {
            gravity = Gravity.CENTER
            layoutParams = u.lp(top = Space.md)
        }
        val counter = u.bodySmall("").apply { gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.xs) }
        fun paintDots(page: Int) {
            dots.removeAllViews()
            clusterItems.indices.forEach { i ->
                dots.addView(View(this).apply {
                    background = u.circle(if (i == page) t.primary else t.outlineVariant)
                    layoutParams = LinearLayout.LayoutParams(dp(if (i == page) 22 else 8), dp(8))
                        .apply { marginEnd = dp(6) }
                })
            }
            counter.text = "${bnNum(page + 1)} / ${bnNum(clusterItems.size)}"
        }
        paintDots(0)
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
            setOnScrollChangeListener { _, x, _, _, _ ->
                val page = ((x + pageW / 2) / (pageW + dp(Space.md))).coerceIn(0, clusterItems.lastIndex)
                paintDots(page)
            }
        }
        wrap.addView(scroller)
        if (clusterItems.size > 1) {
            wrap.addView(dots)
            wrap.addView(counter)
        }
        return wrap
    }

    // ---------- Latest / Cats / Saved / My ----------
    fun latestView(): LinearLayout {
        fetchMoreOnce("latest100", "/api/latest?limit=100")
        val u = ui
        val col = pageCol()
        col.addView(u.headlineMedium("সর্বশেষ খবর").apply { layoutParams = u.lp(bottom = Space.md) })
        col.addView(feedStatusRow())
        col.addView(u.labelMedium("বিভাগ", t.primary).apply { layoutParams = u.lp(bottom = Space.sm) })
        // chip-এ সংখ্যা; শূন্য হলে আগেই জানা যাবে খবর নেই
        val catLabels = listOf("সব") + CATEGORIES.map { cat ->
            val c = categoryCount(cat)
            if (c == 0) "$cat (খবর নেই)" else "$cat (${bnNum(c)})"
        }
        col.addView(chipScroll(catLabels, { label ->
            label == latestCat || label.startsWith("$latestCat (")
        }) { label ->
            latestCat = if (label == "সব") "সব" else CATEGORIES.first { label.startsWith(it) }
            render()
        })
        col.addView(u.labelMedium("পত্রিকা", t.primary).apply { layoutParams = u.lp(top = Space.sm, bottom = Space.sm) })
        val sourceLabels = listOf("সব") + feed.sources.map { src ->
            if (sourceIsDead(src)) "${src.name} (খবর নেই)" else src.name
        }
        col.addView(chipScroll(sourceLabels, { label ->
            label == latestSource || label == "$latestSource (খবর নেই)"
        }) { label ->
            latestSource = label.removeSuffix(" (খবর নেই)"); render()
        })
        if (latestCat != "সব" || latestSource != "সব") {
            col.addView(u.textButton("ছাঁকনি মুছুন", "close") {
                latestCat = "সব"; latestSource = "সব"; render()
            })
        }
        var list = visible()
        if (latestCat != "সব") list = list.filter { it.category == latestCat }
        if (latestSource != "সব") list = list.filter { it.sourceName == latestSource }
        col.addView(u.bodySmall("${bnNum(list.size)}টি খবর").apply { layoutParams = u.lp(top = Space.md, bottom = Space.md) })
        if (list.isEmpty()) col.addView(u.emptyState("sort", "এই ছাঁকনিতে কোনো খবর নেই",
            "এই বিভাগ/পত্রিকায় এখনো খবর আসেনি। অন্য বিভাগ বা পত্রিকা বাছাই করে দেখুন।", "ছাঁকনি মুছুন") {
            latestCat = "সব"; latestSource = "সব"; render()
        })
        else list.forEach { col.addView(storyCard(it)) }
        return col
    }

    fun categoryIcon(cat: String): String = when (cat) {
        "জাতীয়" -> "newspaper"; "রাজনীতি" -> "globe"; "অর্থনীতি ও ব্যবসা" -> "tag"
        "আমদানি-রপ্তানি ও কাস্টমস" -> "compare"; "আন্তর্জাতিক" -> "globe"; "জেলা" -> "location"
        "খেলা" -> "zap"; "বিনোদন" -> "image"; "প্রযুক্তি" -> "settings"; "শিক্ষা" -> "text"
        "চাকরি" -> "person"; "স্বাস্থ্য" -> "plus"; "ধর্ম" -> "info"; "ইতিহাস ও ফিচার" -> "history"
        "ভিডিও" -> "image"; else -> "tag"
    }

    fun catsView(): LinearLayout {
        val u = ui
        val col = pageCol()
        val vis = visible()
        col.addView(u.headlineMedium("বিভাগ").apply { layoutParams = u.lp(bottom = Space.lg) })
        var row = u.hbox(); var n = 0
        CATEGORIES.forEach { cat ->
            if (n == 2) { col.addView(row); row = u.hbox(); n = 0 }
            val count = categoryCount(cat)
            val followed = cat in prefs.followTopics
            val cell = u.vbox().apply {
                background = u.cardBackground(t.surface, Shape.lg, t.outlineVariant, t.primary)
                u.applySoftShadow(this, 2f)
                u.addPressFeedback(this)
                setPadding(dp(Space.lg), dp(Space.lg), dp(Space.lg), dp(Space.lg))
                minimumHeight = dp(104)
                isClickable = true; isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = dp(Space.sm); bottomMargin = dp(Space.sm) }
                setOnClickListener { go(Screen.ListPage(cat, "category", cat)) }
            }
            val iconRow = u.hbox()
            iconRow.addView(FrameLayout(this).apply {
                background = u.circle(t.primaryContainer)
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                addView(u.icon(categoryIcon(cat), t.onPrimaryContainer, 22).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
                })
            })
            if (followed) iconRow.addView(u.infoChip("অনুসরণ", t.tertiaryContainer, t.onTertiaryContainer).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(Space.sm) }
            })
            cell.addView(iconRow)
            u.markButton(cell, cat + if (count == 0) " — এখনো খবর নেই" else " — ${bnNum(count)}টি খবর", followed)
            cell.addView(u.titleSmall(cat).apply {
                layoutParams = u.lp(top = Space.md); maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            cell.addView(u.bodySmall(
                if (count == 0) "এখনো খবর নেই" else "${bnNum(count)}টি খবর",
                if (count == 0) t.error else t.onSurfaceVariant))
            row.addView(cell); n++
        }
        if (n > 0) {
            row.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
            col.addView(row)
        }

        col.addView(u.sectionHead("জেলা (৬৪)"))
        col.addView(u.bodyMedium("জেলায় চাপ দিলে সেই জেলার খবরের পাতা খুলবে; সেখান থেকে অনুসরণও করা যাবে। টিক চিহ্ন মানে অনুসরণ করা জেলা।", t.onSurfaceVariant)
            .apply { layoutParams = u.lp(bottom = Space.md) })
        // অনুসরণ করা জেলা আগে, তারপর বাকি — খুঁজতে সুবিধা
        val orderedDistricts = DISTRICTS64.sortedByDescending { it in prefs.followDistricts }
        col.addView(chipFlow(orderedDistricts, { it in prefs.followDistricts }) { d ->
            go(Screen.ListPage(d + " জেলার খবর", "district", d))
        })

        col.addView(u.sectionHead("পত্রিকা", "অনুসরণ / বন্ধ") { go(Screen.SourcesManage) })
        feed.sources.forEach { s ->
            val r = u.hbox().apply {
                minimumHeight = dp(64)
                setPadding(dp(Space.lg), dp(Space.md), dp(Space.md), dp(Space.md))
                background = u.cardBackground(t.surface, Shape.lg, t.outlineVariant, t.primary)
                u.applySoftShadow(this, 2f)
                u.addPressFeedback(this)
                isClickable = true; isFocusable = true
                u.markButton(this, s.name + " — " + sourceStatusText(s))
                layoutParams = u.lp(bottom = Space.sm)
                setOnClickListener { go(Screen.ListPage(s.name, "source", s.id)) }
            }
            r.addView(u.text(u.initialOf(s.name), Type.titleMedium, t.onPrimary, android.graphics.Typeface.BOLD).apply {
                gravity = Gravity.CENTER
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 18f)
                background = u.circle(u.sourceAccent(s.id))
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(Space.md) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            val texts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
            texts.addView(u.titleSmall(s.name + if (s.type == "own") " (নিজের)" else ""))
            texts.addView(u.bodySmall(sourceStatusText(s),
                if (sourceIsDead(s)) t.error else t.onSurfaceVariant))
            r.addView(texts)
            r.addView(u.icon("chevron", t.onSurfaceVariant, 22))
            col.addView(r)
        }
        return col
    }

    fun savedView(): LinearLayout {
        val u = ui
        val col = pageCol()
        col.addView(u.headlineMedium("সংরক্ষিত").apply { layoutParams = u.lp(bottom = Space.lg) })
        prefs.pruneSnapshots() // bookmark/history-তে নেই এমন পুরোনো snapshot মোছা
        // সবশেষ সংরক্ষণ আগে (orderedBookmarks) — HashSet-এর এলোমেলো ক্রম নয়
        val saved = prefs.orderedBookmarks.mapNotNull { id ->
            story(id) ?: prefs.snapshot(id)?.let { snap ->
                runCatching { FeedParser.parse("{\"stories\":[" + snap + "]}").stories.firstOrNull() }.getOrNull()
            }
        }
        if (saved.isEmpty()) col.addView(u.emptyState("bookmark", "কোনো খবর সংরক্ষিত নেই",
            "খবরের কার্ডে সংরক্ষণ আইকনে চাপ দিলে এখানে জমবে।", "হোমে যান") { goTab("home") })
        else saved.forEach { col.addView(storyCard(it)) }

        col.addView(u.sectionHead("পড়ার ইতিহাস",
            if (prefs.history.isEmpty()) null else "মুছে ফেলুন") {
            prefs.history = emptyList(); render(); snackbar("ইতিহাস মোছা হয়েছে")
        })
        val hist = prefs.history.mapNotNull { id ->
            story(id) ?: prefs.snapshot(id)?.let { snap ->
                runCatching { FeedParser.parse("{\"stories\":[" + snap + "]}").stories.firstOrNull() }.getOrNull()
            }
        }
        if (hist.isEmpty()) col.addView(u.emptyState("history", "এখনো কোনো খবর পড়া হয়নি",
            "যে খবর পড়বেন, তা এখানে ইতিহাসে থাকবে।"))
        else hist.forEach { col.addView(storyCard(it, filled = true)) }
        return col
    }

    /** সেটিংসের এক সারি: leading আইকন + শিরোনাম/ব্যাখ্যা + trailing control */
    fun settingRow(icon: String, title: String, sub: String, control: View, onClick: (() -> Unit)? = null): LinearLayout {
        val u = ui
        val row = u.hbox().apply {
            minimumHeight = dp(64)
            setPadding(dp(Space.lg), dp(Space.md), dp(Space.md), dp(Space.md))
            if (onClick != null) {
                background = u.rippleBg(Color.TRANSPARENT, Shape.md, t.primary)
                isClickable = true; isFocusable = true
                u.markButton(this, title + if (sub.isNotEmpty()) " — $sub" else "")
                setOnClickListener { onClick() }
            }
        }
        row.addView(FrameLayout(this).apply {
            background = u.circle(t.surfaceContainer)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(Space.lg) }
            addView(u.icon(icon, t.onSurfaceVariant, 22).apply {
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            })
        })
        val texts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
        texts.addView(u.titleSmall(title))
        if (sub.isNotEmpty()) texts.addView(u.bodySmall(sub))
        row.addView(texts)
        row.addView(control)
        return row
    }

    fun settingsGroup(rows: List<LinearLayout>): LinearLayout {
        val u = ui
        val card = u.vbox().apply {
            background = u.cardBackground(t.surface, Shape.lg, t.outlineVariant, null)
            u.applySoftShadow(this, 2f)
            layoutParams = u.lp(bottom = Space.md)
        }
        rows.forEachIndexed { idx, r ->
            card.addView(r)
            if (idx < rows.lastIndex) card.addView(u.divider(startDp = 72))
        }
        return card
    }

    fun fontSlider(onDone: () -> Unit): LinearLayout {
        val u = ui
        val wrap = u.vbox()
        val label = u.bodyMedium("আকার: ${bnNum((prefs.fontScale * 100).toInt())}%", t.onSurfaceVariant)
        wrap.addView(label)
        val seek = SeekBar(this).apply {
            max = 55 // 0.85 .. 1.40
            progress = ((prefs.fontScale - 0.85f) * 100).toInt().coerceIn(0, 55)
            progressTintList = ColorStateList.valueOf(t.primary)
            thumbTintList = ColorStateList.valueOf(t.primary)
            progressBackgroundTintList = ColorStateList.valueOf(t.surfaceContainerHigh)
            minimumHeight = dp(48)
            contentDescription = "ফন্টের আকার"
            layoutParams = u.lp(top = Space.sm)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        prefs.fontScale = 0.85f + p / 100f
                        label.text = "আকার: ${bnNum((prefs.fontScale * 100).toInt())}%"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) { onDone() }
            })
        }
        wrap.addView(seek)
        // বড় ফন্টে chip সারি ভেঙে নিচে যাবে (wrap), ধার ঘেঁষে কাটবে না
        val presets = FlowLayout(this)
        listOf(0.9f to "ছোট", 1.0f to "সাধারণ", 1.15f to "বড়", 1.3f to "আরও বড়").forEach { (scale, name) ->
            presets.addView(u.filterChip(name, prefs.fontScale == scale) {
                prefs.fontScale = scale; onDone()
            })
        }
        wrap.addView(presets)
        return wrap
    }

    fun readingSheet() {
        val u = ui
        val col = u.vbox()
        col.addView(u.labelMedium("থিম", t.primary).apply { layoutParams = u.lp(bottom = Space.sm) })
        listOf(Triple("system", "contrast", "ফোনের সঙ্গে মিলিয়ে"), Triple("light", "sun", "লাইট"),
            Triple("dark", "moon", "ডার্ক"), Triple("sepia", "contrast", "সেপিয়া"))
            .forEach { (key, icon, label) ->
                col.addView(sheetOption(icon, label,
                    if (key == "system") "ফোন গাঢ় মোডে থাকলে অ্যাপও গাঢ় হবে" else "", prefs.theme == key) {
                    prefs.theme = key; closeSheet(); render()
                })
            }
        col.addView(u.labelMedium("ফন্টের আকার", t.primary).apply { layoutParams = u.lp(top = Space.md, bottom = Space.sm) })
        col.addView(fontSlider { closeSheet(); render() })
        showSheet("পড়ার সেটিংস", col)
    }

    fun refreshIntervalSheet() {
        val col = ui.vbox()
        RefreshLogic.optionsMinutes.forEach { minutes ->
            col.addView(sheetOption(
                if (minutes == 0) "block" else "clock",
                if (minutes == 0) "বন্ধ" else "${RefreshLogic.label(minutes)} পরপর",
                if (minutes == 0) "শুধু নিজে টেনে/চেপে হালনাগাদ হবে" else "অ্যাপ খোলা থাকলে নিজে থেকে নতুন খবর দেখবে",
                prefs.refreshMinutes == minutes
            ) {
                prefs.refreshMinutes = minutes
                closeSheet(); scheduleAutoRefresh(); render()
                snackbar(if (minutes == 0) "অটো হালনাগাদ বন্ধ" else "অটো হালনাগাদ: ${RefreshLogic.label(minutes)} পরপর")
            })
        }
        showSheet("অটো হালনাগাদের বিরতি", col)
    }

    fun myView(): LinearLayout {
        val u = ui
        val col = pageCol()
        col.addView(u.headlineMedium("আমার").apply { layoutParams = u.lp(bottom = Space.lg) })

        // Profile কার্ড
        val profile = u.vbox().apply {
            background = u.cardBackground(t.primaryContainer, Shape.lg, t.outlineVariant, null)
            u.applySoftShadow(this, 3f)
            setPadding(dp(Space.xl), dp(Space.xl), dp(Space.xl), dp(Space.xl))
            layoutParams = u.lp(bottom = Space.md)
        }
        val pRow = u.hbox()
        pRow.addView(FrameLayout(this).apply {
            background = u.circle(t.primary)
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(Space.lg) }
            if (prefs.userName.isNotEmpty()) addView(u.text(
                u.initialOf(prefs.userName), Type.titleLarge, t.onPrimary, android.graphics.Typeface.BOLD
            ).apply {
                gravity = Gravity.CENTER
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 22f)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            }) else addView(u.icon("person", t.onPrimary, 30).apply {
                layoutParams = FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER)
            })
        })
        val pTexts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
        pTexts.addView(u.titleLarge(
            if (prefs.userName.isNotEmpty()) prefs.userName else "অতিথি পাঠক", t.onPrimaryContainer))
        if (prefs.userEmail.isNotEmpty()) pTexts.addView(u.bodyMedium(
            prefs.userEmail, t.onPrimaryContainer))
        pTexts.addView(u.bodyMedium(
            "অনুসরণ: ${bnNum(prefs.followDistricts.size)} জেলা · ${bnNum(prefs.followTopics.size)} বিষয় · ${bnNum(prefs.followSources.size)} পত্রিকা",
            t.onPrimaryContainer))
        pRow.addView(pTexts)
        profile.addView(pRow)
        if (prefs.userName.isEmpty()) profile.addView(googleLoginButton(filled = true)
            .apply { layoutParams = u.lp(top = Space.lg) })
        else profile.addView(u.outlinedButton("বের হয়ে যান", "logout") { logoutSheet() }
            .apply { layoutParams = u.lp(top = Space.lg) })
        col.addView(profile)

        col.addView(u.sectionHead("পড়ার সেটিংস"))
        val themeRow = u.hbox().apply { layoutParams = u.lp(bottom = Space.md) }
        listOf(Triple("system", "contrast", "ফোনের সঙ্গে"), Triple("light", "sun", "লাইট"),
            Triple("dark", "moon", "ডার্ক"), Triple("sepia", "contrast", "সেপিয়া"))
            .forEachIndexed { idx, (key, icon, label) ->
                val on = prefs.theme == key
                val cell = u.vbox().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    minimumHeight = dp(72)
                    setPadding(dp(Space.sm), dp(Space.md), dp(Space.sm), dp(Space.md))
                    background = if (on) u.rippleBg(t.primaryContainer, Shape.lg, t.primary)
                                 else u.rippleBg(t.surface, Shape.lg, t.primary, t.outlineVariant)
                    isClickable = true; isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { if (idx < 3) marginEnd = dp(Space.sm) }
                    u.markButton(this, "থিম: $label", on)
                    setOnClickListener { prefs.theme = key; render() }
                }
                cell.addView(u.icon(icon, if (on) t.onPrimaryContainer else t.onSurfaceVariant, 26).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(Space.sm)
                    }
                })
                cell.addView(u.labelLarge(label, if (on) t.onPrimaryContainer else t.onSurface).apply {
                    gravity = Gravity.CENTER; maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                if (on) cell.addView(u.icon("check", t.onPrimaryContainer, 18).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(2)
                    }
                })
                themeRow.addView(cell)
            }
        col.addView(themeRow)

        val fontCard = u.filledCard().apply { layoutParams = u.lp(bottom = Space.md) }
        fontCard.addView(u.titleSmall("ফন্টের আকার"))
        fontCard.addView(u.bodySmall("সব পাতায় প্রযোজ্য হবে").apply { layoutParams = u.lp(bottom = Space.sm) })
        fontCard.addView(fontSlider { render() })
        col.addView(fontCard)

        val imgSwitch = MaterialSwitch(this, t, prefs.imagesOn).apply {
            switchLabel = "ছবি দেখান"
            onChange = { checked ->
                prefs.imagesOn = checked
                render()
                snackbar(if (checked) "ছবি চালু — এখন ছোট ছবি লোড হবে" else "ছবি বন্ধ — খবর শুধু লেখায় দ্রুত লোড হবে")
            }
        }
        col.addView(settingsGroup(listOf(
            settingRow("image", "ছবি দেখান",
                if (prefs.imagesOn) "চালু: খবরের কার্ডে ছোট ছবি লোড হয় (প্রকাশকের সার্ভার থেকে)"
                else "বন্ধ: ছোট ছবি লোড হয় না, খবর শুধু লেখায় দ্রুত আসে ও ডেটা বাঁচে",
                imgSwitch) { imgSwitch.performClick() },
            settingRow("clock", "অটো হালনাগাদ",
                if (prefs.refreshMinutes == 0) "বন্ধ: শুধু নিজে টেনে বা চেপে হালনাগাদ হবে"
                else "অ্যাপ খোলা থাকলে ${RefreshLogic.label(prefs.refreshMinutes)} পরপর নতুন খবর দেখা হবে",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { refreshIntervalSheet() }
        )))

        col.addView(u.sectionHead("পছন্দ ও নিয়ন্ত্রণ"))
        col.addView(settingsGroup(listOf(
            settingRow("newspaper", "পত্রিকা অনুসরণ / বন্ধ", "কোন পত্রিকা দেখবেন, কোনটা নয়",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { go(Screen.SourcesManage) },
            settingRow("key", "শব্দ বন্ধ করা", "শব্দ থাকা খবর লুকিয়ে রাখুন",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { go(Screen.KeywordsManage) },
            settingRow("location", "জেলা ও বিষয় বাছাই", "বিভাগ পাতা থেকে বদলান",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { goTab("cats") },
            settingRow("refresh", "প্রথমবারের বাছাই আবার দেখুন", "জেলা, বিষয় ও পত্রিকা আবার বাছাই করুন",
                ui.icon("chevron", t.onSurfaceVariant, 22)) {
                tmpDistricts.clear(); tmpDistricts.addAll(prefs.followDistricts)
                tmpTopics.clear(); tmpTopics.addAll(prefs.followTopics)
                tmpSources.clear(); tmpSources.addAll(prefs.followSources)
                onboardStep = 0; stack = mutableListOf(Screen.Onboarding); render()
            }
        )))

        col.addView(u.sectionHead("অ্যাপ"))
        col.addView(settingsGroup(listOf(
            settingRow("refresh", "খবর হালনাগাদ করুন", feedStatusText(),
                ui.icon("chevron", t.onSurfaceVariant, 22)) { refreshFromApi(mode = RefreshMode.MANUAL) },
            settingRow("zap", "আপডেট দেখুন",
                "বর্তমান সংস্করণ ${BuildConfig.VERSION_NAME} (${bnNum(BuildConfig.VERSION_CODE)})",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { checkForUpdate(manual = true) },
            settingRow("info", "অ্যাপ সম্পর্কে ও গোপনীয়তা", "কীভাবে খবর আসে, তথ্য কোথায় থাকে",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { go(Screen.About) }
        )))
        col.addView(u.bodySmall("খবরপাতা · সংস্করণ ${BuildConfig.VERSION_NAME}\nবাইরের খবরের শিরোনাম, সংক্ষেপ, পত্রিকার নাম ও মূল লিংক দেখানো হয়; পুরো লেখা মূল পত্রিকায়।").apply {
            gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.md, bottom = Space.md)
        })
        return col
    }

    // ---------- Search / List ----------
    fun searchBar(hint: String, initial: String, onChange: (String) -> Unit): LinearLayout {
        val u = ui
        val bar = u.hbox().apply {
            background = u.cardBackground(t.surfaceContainerHigh, Shape.full, t.outlineVariant, null)
            minimumHeight = dp(56)
            setPadding(dp(Space.lg), 0, dp(Space.sm), 0)
        }
        bar.addView(u.icon("search", t.onSurfaceVariant, 24).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(Space.md) }
        })
        val input = EditText(this).apply {
            tag = "searchInput"
            contentDescription = hint
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            this.hint = hint
            setText(initial)
            setSelection(text.length)
            setTextColor(t.onSurface); setHintTextColor(t.onSurfaceVariant)
            typeface = u.typeface(android.graphics.Typeface.NORMAL)
            textSize = Type.bodyLarge * prefs.fontScale
            setPadding(0, dp(6), 0, dp(6))
            background = null
            setSingleLine(true)
            layoutParams = u.lp(w = 0, weight = 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { onChange(s?.toString() ?: "") }
            })
        }
        bar.addView(input)
        val clearBtn = u.iconButton("close", t.onSurfaceVariant, null, "লেখা মুছুন") {
            input.setText("")
            input.requestFocus()
        }
        clearBtn.visibility = if (initial.isEmpty()) View.GONE else View.VISIBLE
        bar.addView(clearBtn)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clearBtn.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
        })
        return bar
    }

    fun searchView(): LinearLayout {
        val u = ui
        val col = pageCol()
        col.addView(u.headlineMedium("খুঁজুন").apply { layoutParams = u.lp(bottom = Space.lg) })
        val resultsBox = u.vbox()
        fun fillResults() {
            resultsBox.removeAllViews()
            val results = NewsLogic.search(visible(), searchQuery)
            resultsBox.addView(u.labelMedium(
                if (searchQuery.isBlank()) "সাম্প্রতিক খবর" else "‘$searchQuery’ — ${bnNum(results.size)}টি ফল",
                t.primary
            ).apply { layoutParams = u.lp(top = Space.lg, bottom = Space.md) })
            if (results.isEmpty() && searchQuery.isNotBlank()) resultsBox.addView(u.emptyState("search", "কিছু পাওয়া যায়নি",
                "অন্য শব্দ দিয়ে চেষ্টা করুন, অথবা বানান দেখুন।"))
            else if (searchQuery.isBlank()) {
                resultsBox.addView(u.labelMedium("জনপ্রিয় বিষয়", t.primary)
                    .apply { layoutParams = u.lp(bottom = Space.sm) })
                resultsBox.addView(chipFlow(
                    listOf("ঢাকা", "ক্রিকেট", "চাকরি", "আবহাওয়া", "নির্বাচন", "কাস্টমস"),
                    { false }) { q -> searchQuery = q; render() })
            }
            else results.forEach { resultsBox.addView(storyCard(it)) }
        }
        col.addView(searchBar("খবর, পত্রিকা, জেলা বা বিষয় লিখুন", searchQuery) { q ->
            searchQuery = q; fillResults(); scheduleUiStateSave()
            // প্রতি অক্ষরে সার্ভারে নয় — লেখা থামলে ৪০০ms পর খোঁজা
            searchDebounce?.let { handler.removeCallbacks(it) }
            if (q.trim().length >= 2) {
                val runnable = Runnable {
                    val key = "search:" + q.trim()
                    if (key !in fetchedKeys) {
                        fetchedKeys += key
                        thread {
                            val extra = Api.fetchStories("/api/search?q=" +
                                java.net.URLEncoder.encode(q.trim(), "UTF-8"))
                            if (extra.isNotEmpty()) runOnUiThread {
                                mergeStories(extra)
                                if (stack.lastOrNull() is Screen.Search) render()
                            }
                        }
                    }
                }
                searchDebounce = runnable
                handler.postDelayed(runnable, 400)
            }
        })
        col.addView(resultsBox)
        fillResults()
        return col
    }

    fun listPageView(screen: Screen.ListPage): LinearLayout {
        fetchMoreOnce("latest100", "/api/latest?limit=100")
        val u = ui
        val col = pageCol()
        col.addView(u.headlineMedium(screen.title).apply { layoutParams = u.lp(bottom = Space.lg) })
        when (screen.kind) {
            "category" -> {
                val on = screen.key in prefs.followTopics
                val followBtn = if (on) u.tonalButton("বিষয় অনুসরণ করা আছে — বাদ দিন", "check") {
                    val set = prefs.followTopics; set.remove(screen.key)
                    prefs.followTopics = set; render(); snackbar("অনুসরণ বাদ দেওয়া হয়েছে")
                } else u.filledButton("বিষয় অনুসরণ করুন", "plus") {
                    val set = prefs.followTopics; set.add(screen.key)
                    prefs.followTopics = set; render(); snackbar("বিষয় অনুসরণ করা হয়েছে")
                }
                col.addView(followBtn.apply { layoutParams = u.lp(bottom = Space.lg) })
            }
            "district" -> {
                val on = screen.key in prefs.followDistricts
                val followBtn = if (on) u.tonalButton("জেলা অনুসরণ করা আছে — বাদ দিন", "check") {
                    val set = prefs.followDistricts; set.remove(screen.key)
                    prefs.followDistricts = set; render(); snackbar("অনুসরণ বাদ দেওয়া হয়েছে")
                } else u.filledButton("জেলা অনুসরণ করুন", "location") {
                    val set = prefs.followDistricts; set.add(screen.key)
                    prefs.followDistricts = set; render(); snackbar("জেলা অনুসরণ করা হয়েছে")
                }
                col.addView(followBtn.apply { layoutParams = u.lp(bottom = Space.lg) })
            }
            "source" -> {
                val on = screen.key in prefs.followSources
                val blocked = screen.key in prefs.blockedSources
                val row = u.hbox().apply { layoutParams = u.lp(bottom = Space.lg) }
                val followBtn = if (on) u.tonalButton("অনুসরণ করা আছে", "check") {
                    val set = prefs.followSources; set.remove(screen.key)
                    prefs.followSources = set; render()
                } else u.filledButton("অনুসরণ করুন", "plus") {
                    val set = prefs.followSources; set.add(screen.key)
                    prefs.followSources = set
                    val bs = prefs.blockedSources; bs.remove(screen.key); prefs.blockedSources = bs
                    render()
                }
                row.addView(followBtn.apply { layoutParams = u.lp(w = 0, weight = 1f, end = Space.sm) })
                row.addView(u.outlinedButton(if (blocked) "বন্ধ তুলুন" else "বন্ধ করুন", "block") {
                    val set = prefs.blockedSources; if (blocked) set.remove(screen.key) else set.add(screen.key)
                    prefs.blockedSources = set
                    if (!blocked) { val fs = prefs.followSources; fs.remove(screen.key); prefs.followSources = fs }
                    render()
                    snackbar(if (blocked) "বন্ধ তোলা হয়েছে" else "পত্রিকা বন্ধ করা হয়েছে")
                }.apply { layoutParams = u.lp(w = 0, weight = 1f) })
                col.addView(row)
            }
        }
        val list = visible().filter {
            when (screen.kind) {
                "category" -> it.category == screen.key
                "district" -> it.district == screen.key
                "source" -> it.sourceId == screen.key
                else -> true
            }
        }
        if (list.isEmpty()) {
            val src = if (screen.kind == "source") feed.sources.firstOrNull { it.id == screen.key } else null
            col.addView(u.emptyState("newspaper", "এখানে এখনো খবর নেই",
                if (src != null && sourceIsDead(src)) sourceStatusText(src) + "। নতুন খবর এলে এখানে দেখাবে।"
                else "নতুন খবর এলে এখানে দেখাবে।"))
        }
        else list.forEach { col.addView(storyCard(it)) }
        return col
    }

    /** "এক নজরে — অটো সামারি" কার্ড (story ও cluster দুটোতেই একই ধাঁচ) */
    fun autoSummaryCard(summary: AutoSummary): LinearLayout {
        val u = ui
        val card = u.vbox().apply {
            background = u.cardBackground(t.primaryContainer, Shape.lg, t.outlineVariant, null)
            u.applySoftShadow(this, 2f)
            setPadding(dp(Space.xl), dp(Space.xl), dp(Space.xl), dp(Space.xl))
            layoutParams = u.lp(bottom = Space.lg)
        }
        val head = u.hbox()
        head.addView(u.icon("zap", t.primary, 22).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(Space.sm) }
        })
        head.addView(u.titleMedium("এক নজরে — অটো সামারি", t.onPrimaryContainer).apply {
            layoutParams = u.lp(w = 0, weight = 1f)
        })
        if (summary.limited) head.addView(u.infoChip("সীমিত তথ্যের ভিত্তিতে", t.secondaryContainer, t.onSecondaryContainer))
        card.addView(head)
        if (summary.text.isNotBlank()) {
            card.addView(u.bodyLarge(summary.text, t.onPrimaryContainer).apply { layoutParams = u.lp(top = Space.md) })
        }
        summary.bullets.forEach { bullet ->
            val row = u.hbox().apply { layoutParams = u.lp(top = Space.sm) }
            row.addView(u.icon("check", t.primary, 20).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(Space.sm) }
            })
            row.addView(u.bodyMedium(bullet, t.onPrimaryContainer).apply { layoutParams = u.lp(w = 0, weight = 1f) })
            card.addView(row)
        }
        if (summary.jointSources.isNotEmpty()) {
            // সৎ কৃতিত্ব: তথ্য কোন কোন পত্রিকা থেকে মেশানো হয়েছে
            card.addView(u.bodySmall(
                "একই ঘটনায় ${summary.jointSources.joinToString(", ")}-এর তথ্য মিলিয়ে তৈরি।",
                t.onPrimaryContainer).apply { layoutParams = u.lp(top = Space.md) })
        }
        card.addView(u.bodySmall("যন্ত্রে তৈরি সামারি — মূল খবর পড়ে যাচাই করুন।", t.onPrimaryContainer)
            .apply { layoutParams = u.lp(top = Space.sm) })
        return card
    }

    /** আর্টিকেলের sticky নিচের বার — scroll যেখানেই থাকুক কাজ নাগালে। */
    fun articleActionBar(st: Story): LinearLayout {
        val u = ui
        val bar = u.hbox().apply {
            background = u.glassBackground(topBar = false)
            u.applySoftShadow(this, 4f)
            setPadding(dp(Space.lg) + insetLeft, dp(Space.sm), dp(Space.lg) + insetRight, dp(Space.sm))
        }
        val saved = st.id in prefs.bookmarks
        bar.addView(u.tonalButton(if (saved) "সংরক্ষিত" else "সংরক্ষণ",
            if (saved) "bookmarkFilled" else "bookmark") {
            val added = prefs.toggleBookmark(st.id); render()
            snackbar(if (added) "সংরক্ষিত হয়েছে" else "সংরক্ষণ থেকে সরানো হয়েছে", "ফিরিয়ে আনুন") {
                prefs.toggleBookmark(st.id); render()
            }
        }.apply { layoutParams = u.lp(w = 0, weight = 1f, end = Space.sm) })
        bar.addView(u.tonalButton("শেয়ার", "share") { shareStory(st) }
            .apply { layoutParams = u.lp(w = 0, weight = 1f, end = Space.sm) })
        val cluster = NewsLogic.clusterForStory(feed, st.id)
        if (cluster != null) {
            bar.addView(u.tonalButton("তুলনা", "compare") { go(Screen.Compare(cluster.id)) }
                .apply { layoutParams = u.lp(w = 0, weight = 1f) })
        } else if (!st.own) {
            bar.addView(u.filledButton("পুরো খবর", "newspaper") { openInApp(st.url, st.sourceName) }
                .apply { layoutParams = u.lp(w = 0, weight = 1f) })
        }
        return bar
    }

    // ---------- Article ----------
    fun articleView(id: String): LinearLayout {
        val u = ui
        val col = ui.vbox().apply {
            setPadding(dp(Space.screenPadding), dp(Space.lg), dp(Space.screenPadding), dp(Space.xxl))
        }
        val st = story(id)
        if (st == null) {
            col.addView(u.emptyState("newspaper", "খবরটি পাওয়া যায়নি", "খবরটি হয়তো সরিয়ে ফেলা হয়েছে।",
                "হোমে যান") { goTab("home") })
            return col
        }
        // আর্টিকেল খুললে একবার detail টানা: যৌথ সামারি, সম্পর্কিত খবর,
        // নিজের পুরো লেখা — home-এর slim তথ্যের চেয়ে পূর্ণ (v1.5.0)
        val detailKey = "story:" + st.id
        if (Api.isConfigured() && detailKey !in fetchedKeys) {
            fetchedKeys += detailKey
            thread {
                val detail = Api.fetchStoryDetail(st.id)
                if (detail.isNotEmpty()) runOnUiThread {
                    mergeStories(detail)
                    val cur = stack.lastOrNull()
                    if (cur is Screen.Article && cur.storyId == st.id) render()
                }
            }
        }
        val meta = u.hbox()
        meta.addView(u.sourceChip(st.sourceName, st.sourceId))
        if (st.category.isNotEmpty()) meta.addView(u.infoChip(st.category, t.tertiaryContainer, t.tertiary))
        if (st.district.isNotEmpty()) {
            meta.addView(u.icon("location", t.onSurfaceVariant, 16).apply {
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(4) }
            })
            meta.addView(u.bodySmall(st.district))
        }
        col.addView(meta)
        // স্বয়ংক্রিয় disclaimer: খবরটি কার লেখা, খবরপাতা লেখক নয়
        val disclaimer = u.hbox().apply {
            background = u.shape(t.secondaryContainer, Shape.md, t.outlineVariant)
            setPadding(dp(Space.md), dp(Space.sm), dp(Space.md), dp(Space.sm))
            layoutParams = u.lp(top = Space.md)
        }
        disclaimer.addView(u.icon("info", t.onSecondaryContainer, 18).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(Space.sm) }
        })
        disclaimer.addView(u.bodySmall(
            if (st.own) "এটি নিজের প্রকাশনা ${st.sourceName}-এর লেখা — খবরপাতা অ্যাপে পড়ছেন।"
            else "এই খবরটি আমাদের লেখা নয় — মূল প্রকাশক ${st.sourceName}। খবরপাতা শুধু সংগ্রহ করে দেখাচ্ছে।",
            t.onSecondaryContainer
        ).apply { layoutParams = u.lp(w = 0, weight = 1f) })
        col.addView(disclaimer)
        col.addView(u.headlineMedium(st.title).apply { layoutParams = u.lp(top = Space.md) })
        col.addView(u.bodySmall("${relativeTime(st.publishedAt)} · ${safeFullTime(st.publishedAt)}")
            .apply { layoutParams = u.lp(top = Space.sm, bottom = Space.lg) })
        // এক নজরে আর পত্রিকার সংক্ষেপ প্রায় একই হলে একটাই দেখানো (দ্বিগুণ নয়)
        val autoText = st.autoSummary?.text?.trim() ?: ""
        val summaryText = st.summary.trim()
        val summariesDuplicate = autoText.isNotEmpty() && summaryText.isNotEmpty() &&
            (autoText == summaryText || autoText.startsWith(summaryText.take(60)) ||
                summaryText.startsWith(autoText.take(60)))
        val showAutoSummary = st.autoSummary != null && !summariesDuplicate
        if (showAutoSummary) col.addView(autoSummaryCard(st.autoSummary!!))
        if (prefs.imagesOn && st.imageUrl.isNotEmpty()) {
            col.addView(imageBox(st, 220))
            col.addView(u.bodySmall("ছবি: ${st.sourceName} (মূল প্রকাশকের সার্ভার থেকে)")
                .apply { layoutParams = u.lp(bottom = Space.lg) })
        }

        if (st.own) {
            // Native reader — নিজের সাইটের পুরো লেখা; home feed-এ body থাকে না,
            // তাই /api/story/:id থেকে টেনে আনা হয় (একবারই)।
            if (st.bodyText.isEmpty()) {
                col.addView(u.bodyMedium("পুরো লেখা লোড হচ্ছে…", t.onSurfaceVariant)
                    .apply { layoutParams = u.lp(bottom = Space.md) })
            }
            val body = if (st.bodyText.isNotEmpty()) st.bodyText else st.summary
            body.split("\n\n").forEach { para ->
                if (para.isNotBlank()) col.addView(u.bodyLarge(para.trim()).apply {
                    layoutParams = u.lp(bottom = Space.lg)
                })
            }
            col.addView(u.tonalButton("পড়ার সেটিংস", "text") { readingSheet() }
                .apply { layoutParams = u.lp(top = Space.sm) })
            col.addView(u.outlinedButton("মূল সাইটে দেখুন", "external") { openInApp(st.url, st.sourceName) }
                .apply { layoutParams = u.lp(top = Space.sm) })
        } else {
            // বাইরের পত্রিকা: summary + মূল পাতা in-app browser-এ (পুরো লেখা copy নয়)
            val hasAnySummary = st.summary.isNotEmpty() || autoText.isNotEmpty()
            if (st.summary.isNotEmpty() && !showAutoSummary) {
                val box = u.vbox().apply {
                    background = u.shape(t.surfaceContainerLow, Shape.lg, t.outlineVariant)
                    setPadding(dp(Space.xl), dp(Space.xl), dp(Space.xl), dp(Space.xl))
                    layoutParams = u.lp(bottom = Space.lg)
                }
                box.addView(u.labelMedium("পত্রিকার সংক্ষেপ", t.primary))
                box.addView(u.bodyLarge(st.summary).apply { layoutParams = u.lp(top = Space.sm) })
                col.addView(box)
            } else if (!hasAnySummary) {
                val box = u.vbox().apply {
                    background = u.shape(t.surfaceContainerLow, Shape.lg, t.outlineVariant)
                    setPadding(dp(Space.xl), dp(Space.xl), dp(Space.xl), dp(Space.xl))
                    layoutParams = u.lp(bottom = Space.lg)
                }
                box.addView(u.titleMedium("সংক্ষেপ পাওয়া যায়নি"))
                box.addView(u.bodyLarge(
                    "এই পত্রিকা খবরের সঙ্গে সংক্ষেপ পাঠায়নি, তাই বানানো লেখা বসানো হয়নি। " +
                    "পুরো খবরটি মূল পত্রিকার পাতায় পড়ুন।", t.onSurfaceVariant)
                    .apply { layoutParams = u.lp(top = Space.sm) })
                col.addView(box)
            }
            col.addView(u.filledButton(
                if (hasAnySummary) "পুরো খবর পড়ুন" else "মূল পত্রিকায় পুরো খবর পড়ুন", "newspaper"
            ) { openInApp(st.url, st.sourceName) }.apply {
                minimumHeight = dp(56)
                layoutParams = u.lp(bottom = Space.sm)
            })
            col.addView(u.bodySmall("মূল পত্রিকার আসল পাতা অ্যাপের ভিতরেই খুলবে — যেমন আছে তেমন, বিজ্ঞাপনসহ। খবরপাতা মূল প্রকাশক নয়; শিরোনাম ও সংক্ষেপ মূল পত্রিকার, কৃতিত্বসহ।").apply {
                gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.md)
            })
            col.addView(u.tonalButton("পড়ার সেটিংস", "text") { readingSheet() }
                .apply { layoutParams = u.lp(top = Space.md) })
        }

        val cluster = NewsLogic.clusterForStory(feed, st.id)
        if (cluster != null) {
            col.addView(u.tonalButton("অন্য পত্রিকায় এই খবর তুলনা করুন", "compare") {
                go(Screen.Compare(cluster.id))
            }.apply { layoutParams = u.lp(top = Space.lg) })
        }
        val actions = u.hbox().apply { layoutParams = u.lp(top = Space.md) }
        val saved = st.id in prefs.bookmarks
        actions.addView(u.outlinedButton(
            if (saved) "সংরক্ষিত" else "সংরক্ষণ",
            if (saved) "bookmarkFilled" else "bookmark"
        ) {
            val added = prefs.toggleBookmark(st.id); render()
            snackbar(if (added) "সংরক্ষিত হয়েছে" else "সংরক্ষণ থেকে সরানো হয়েছে", "ফিরিয়ে আনুন") {
                prefs.toggleBookmark(st.id); render()
            }
        }.apply { layoutParams = u.lp(w = 0, weight = 1f, end = Space.sm) })
        actions.addView(u.outlinedButton("শেয়ার", "share") { shareStory(st) }
            .apply { layoutParams = u.lp(w = 0, weight = 1f) })
        col.addView(actions)
        val related = visible().filter { it.id != st.id && it.category == st.category }.take(3)
        if (related.isNotEmpty()) {
            col.addView(u.sectionHead("সম্পর্কিত খবর"))
            related.forEach { col.addView(storyCard(it)) }
        }
        col.addView(u.textButton("ভুল খবর / অভিযোগ জানান", "info") {
            val intent = Intent(Intent.ACTION_SENDTO,
                Uri.parse("mailto:easinarafat7star@gmail.com?subject=" + Uri.encode("খবরপাতা — অভিযোগ: " + st.title)))
            try { startActivity(intent) } catch (e: Exception) { snackbar("ইমেইল অ্যাপ পাওয়া যায়নি") }
        }.apply { layoutParams = u.lp(top = Space.sm, bottom = Space.md) })
        return col
    }

    // ---------- Compare ----------
    fun compareView(clusterId: String): LinearLayout {
        val u = ui
        val col = pageCol()
        val cluster = feed.clusters.firstOrNull { it.id == clusterId }
        if (cluster == null) {
            col.addView(u.emptyState("compare", "তুলনার খবর পাওয়া যায়নি", "এই তুলনার খবর আর নেই।",
                "হোমে যান") { goTab("home") })
            return col
        }
        val visIds = visible().map { it.id }.toSet()
        val items = NewsLogic.clusterStories(feed, cluster, visIds)
        col.addView(u.labelMedium("একই খবর, সব পত্রিকা", t.primary))
        col.addView(u.headlineMedium(cluster.title).apply { layoutParams = u.lp(top = Space.sm) })
        col.addView(u.bodyMedium(
            "${bnNum(items.size)}টি পত্রিকা খবরটি দিয়েছে · প্রথম ${relativeTime(cluster.firstAt)} · সর্বশেষ ${relativeTime(cluster.latestAt)}",
            t.onSurfaceVariant
        ).apply { layoutParams = u.lp(top = Space.sm, bottom = Space.md) })
        cluster.autoSummary?.let { col.addView(autoSummaryCard(it)) }

        col.addView(u.labelMedium("সাজানো", t.primary).apply { layoutParams = u.lp(bottom = Space.sm) })
        val sortRow = u.hbox()
        sortRow.addView(u.filterChip("সময় অনুযায়ী", compareSort == "time") { compareSort = "time"; render() })
        sortRow.addView(u.filterChip("অনুসরণ করা আগে", compareSort == "follow") { compareSort = "follow"; render() })
        col.addView(sortRow)

        col.addView(u.sectionHead("সময়রেখা"))
        val timeline = u.vbox()
        items.forEachIndexed { idx, st ->
            val row = u.hbox().apply { layoutParams = u.lp(bottom = Space.md) }
            val dotCol = u.vbox().apply { gravity = Gravity.CENTER_HORIZONTAL }
            dotCol.addView(u.text(bnNum(idx + 1), Type.labelMedium, t.onPrimary, android.graphics.Typeface.BOLD).apply {
                gravity = Gravity.CENTER
                background = u.circle(t.primary)
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            })
            if (idx < items.lastIndex) dotCol.addView(View(this).apply {
                setBackgroundColor(t.outlineVariant)
                layoutParams = LinearLayout.LayoutParams(dp(2), dp(28)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(4)
                }
            })
            row.addView(dotCol)
            val texts = u.vbox().apply {
                setPadding(dp(Space.md), dp(4), 0, 0)
                layoutParams = u.lp(w = 0, weight = 1f)
            }
            texts.addView(u.titleSmall(st.sourceName))
            texts.addView(u.bodySmall(relativeTime(st.publishedAt)))
            row.addView(texts)
            timeline.addView(row)
        }
        col.addView(timeline)

        col.addView(u.sectionHead("প্রতিটি পত্রিকা কী লিখেছে"))
        NewsLogic.sortCompare(items, compareSort, prefs.followSources).forEach { st ->
            val card = u.outlinedCard().apply { layoutParams = u.lp(bottom = Space.md) }
            val meta = u.hbox()
            meta.addView(u.sourceChip(st.sourceName, st.sourceId))
            meta.addView(u.bodySmall(relativeTime(st.publishedAt)))
            card.addView(meta)
            card.addView(u.titleMedium(st.title).apply { layoutParams = u.lp(top = Space.md) })
            if (st.summary.isNotEmpty()) card.addView(u.bodyMedium(st.summary, t.onSurfaceVariant)
                .apply { layoutParams = u.lp(top = Space.sm) })
            else card.addView(u.bodyMedium("এই পত্রিকা সংক্ষেপ পাঠায়নি — বানানো সংক্ষেপ বসানো হয়নি।",
                t.onSurfaceVariant).apply { layoutParams = u.lp(top = Space.sm) })
            val unique = NewsLogic.uniqueWords(st, items.filter { it.id != st.id })
            if (unique.isNotEmpty()) {
                card.addView(u.infoChip("শুধু এই শিরোনামে: ${unique.joinToString(", ")}",
                    t.tertiaryContainer, t.tertiary).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(Space.md) }
                })
            }
            card.addView(u.filledButton("মূল খবর পড়ুন", "newspaper") { openInApp(st.url, st.sourceName) }
                .apply { layoutParams = u.lp(top = Space.lg) })
            card.addView(u.textButton("খবরের পাতা খুলুন", "chevron") { openArticle(st.id) })
            col.addView(card)
        }

        col.addView(u.sectionHead("মিল ও পার্থক্য"))
        val common = NewsLogic.commonWords(items)
        val box = u.vbox().apply {
            background = u.shape(t.primaryContainer, Shape.lg)
            setPadding(dp(Space.xl), dp(Space.xl), dp(Space.xl), dp(Space.xl))
            layoutParams = u.lp(bottom = Space.md)
        }
        box.addView(u.titleSmall("মিল", t.onPrimaryContainer))
        box.addView(u.bodyMedium(
            if (common.isEmpty()) "সব শিরোনামে হুবহু মিলে যাওয়া শব্দ পাওয়া যায়নি।"
            else "সব পত্রিকার শিরোনামেই আছে: ${common.joinToString(", ")}",
            t.onPrimaryContainer
        ).apply { layoutParams = u.lp(top = Space.sm) })
        box.addView(u.titleSmall("পার্থক্য", t.onPrimaryContainer).apply { layoutParams = u.lp(top = Space.lg) })
        items.forEach { st ->
            val unique = NewsLogic.uniqueWords(st, items.filter { it.id != st.id })
            box.addView(u.bodyMedium(
                "${st.sourceName}: ${if (unique.isEmpty()) "আলাদা শব্দ নেই" else unique.joinToString(", ")}",
                t.onPrimaryContainer
            ).apply { layoutParams = u.lp(top = Space.xs) })
        }
        box.addView(u.bodySmall("এই মিল/পার্থক্য শিরোনামের শব্দ মিলিয়ে যন্ত্রে তৈরি — সম্পাদকীয় মন্তব্য নয়।",
            t.onPrimaryContainer).apply { layoutParams = u.lp(top = Space.md) })
        col.addView(box)
        return col
    }

    // ---------- Manage / About ----------
    fun sourcesManageView(): LinearLayout {
        val u = ui
        val col = pageCol()
        col.addView(u.headlineMedium("পত্রিকা অনুসরণ / বন্ধ").apply { layoutParams = u.lp(bottom = Space.sm) })
        col.addView(u.bodyMedium(
            "অনুসরণ করা পত্রিকার খবর আগে আসবে। বন্ধ করা পত্রিকার খবর কোথাও দেখাবে না। " +
            "যে পত্রিকা থেকে এখন খবর আসছে না, তা অবস্থাসহ নিচে দেখানো হয়েছে।", t.onSurfaceVariant)
            .apply { layoutParams = u.lp(bottom = Space.lg) })
        // চালু পত্রিকা আগে, বন্ধ/মৃত পরে — তবু তালিকায় থাকবে, হারিয়ে যাবে না
        val ordered = feed.sources.sortedWith(
            compareBy<Source> { sourceIsDead(it) }.thenBy { it.name })
        ordered.forEach { src ->
            val card = u.outlinedCard().apply { layoutParams = u.lp(bottom = Space.md) }
            val head = u.hbox()
            head.addView(u.text(u.initialOf(src.name), Type.titleMedium, t.onPrimary, android.graphics.Typeface.BOLD).apply {
                gravity = Gravity.CENTER
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 18f)
                background = u.circle(u.sourceAccent(src.id))
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(Space.md) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            val texts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
            texts.addView(u.titleSmall(src.name + if (src.type == "own") " (নিজের)" else ""))
            val stateText = when {
                src.id in prefs.blockedSources -> "বন্ধ করা · " + sourceStatusText(src)
                src.id in prefs.followSources -> "অনুসরণ করা · " + sourceStatusText(src)
                else -> sourceStatusText(src)
            }
            texts.addView(u.bodySmall(stateText,
                if (sourceIsDead(src)) t.error else t.onSurfaceVariant))
            val lastOk = sourceLastSuccessAt(src)
            if (lastOk.isNotEmpty() && parseTime(lastOk) > 0) {
                texts.addView(u.bodySmall("শেষ সফল হালনাগাদ: ${relativeTime(lastOk)}"))
            }
            head.addView(texts)
            card.addView(head)
            val row = FlowLayout(this).apply { layoutParams = u.lp(top = Space.md) }
            val followed = src.id in prefs.followSources
            val blocked = src.id in prefs.blockedSources
            val dead = sourceIsDead(src)
            row.addView(u.filterChip(if (followed) "অনুসরণ করা" else "অনুসরণ", followed) {
                if (dead && !followed) {
                    snackbar("${src.name}: ${sourceStatusText(src)} — খবর এলে অনুসরণ করা যাবে")
                } else {
                    val set = prefs.followSources
                    if (followed) set.remove(src.id) else {
                        set.add(src.id)
                        val bs = prefs.blockedSources; bs.remove(src.id); prefs.blockedSources = bs
                    }
                    prefs.followSources = set; render()
                    snackbar(if (followed) "${src.name} অনুসরণ বাদ দেওয়া হয়েছে" else "${src.name} অনুসরণ করা হয়েছে")
                }
            })
            row.addView(u.filterChip(if (blocked) "বন্ধ করা" else "বন্ধ করুন", blocked) {
                val set = prefs.blockedSources
                if (blocked) set.remove(src.id) else {
                    set.add(src.id)
                    val fs = prefs.followSources; fs.remove(src.id); prefs.followSources = fs
                }
                prefs.blockedSources = set; render()
                snackbar(if (blocked) "${src.name} বন্ধ তোলা হয়েছে" else "${src.name} বন্ধ করা হয়েছে")
            })
            row.addView(u.textButton("খবর দেখুন", "chevron") {
                go(Screen.ListPage(src.name, "source", src.id))
            })
            card.addView(row)
            col.addView(card)
        }
        return col
    }

    fun keywordsView(): LinearLayout {
        val u = ui
        val col = pageCol()
        col.addView(u.headlineMedium("শব্দ বন্ধ করা").apply { layoutParams = u.lp(bottom = Space.sm) })
        col.addView(u.bodyMedium("এই শব্দ শিরোনাম বা সংক্ষেপে থাকা খবর দেখাবে না। অন্তত ৩ অক্ষরের শব্দ লিখুন।", t.onSurfaceVariant)
            .apply { layoutParams = u.lp(bottom = Space.lg) })
        var typed = ""
        val row = u.hbox()
        row.addView(searchBar("শব্দ লিখুন", "") { typed = it }.apply {
            layoutParams = u.lp(w = 0, weight = 1f, end = Space.sm)
        })
        row.addView(u.filledButton("যোগ করুন", "plus") {
            val kw = typed.trim()
            if (kw.length < 3) snackbar("অন্তত ৩ অক্ষরের শব্দ লিখুন — ছোট শব্দে সব খবর আটকে যাবে") else {
                val affected = visible().count {
                    (it.title + " " + it.summary).lowercase().contains(kw.lowercase())
                }
                val set = prefs.blockedKeywords; set.add(kw); prefs.blockedKeywords = set; render()
                snackbar("‘$kw’ বন্ধ করা হয়েছে" +
                    if (affected > 0) " — এখনকার ${bnNum(affected)}টি খবর লুকাবে" else "")
            }
        })
        col.addView(row)
        if (prefs.blockedKeywords.isEmpty()) {
            col.addView(u.emptyState("key", "কোনো শব্দ বন্ধ করা নেই",
                "যে শব্দের খবর দেখতে চান না, তা ওপরে লিখে যোগ করুন।"))
        } else {
            col.addView(u.sectionHead("বন্ধ করা শব্দ"))
            prefs.blockedKeywords.sorted().forEach { kw ->
                val r = u.hbox().apply {
                    minimumHeight = dp(56)
                    setPadding(dp(Space.lg), dp(Space.sm), dp(Space.sm), dp(Space.sm))
                    background = u.shape(t.surface, Shape.lg, t.outlineVariant)
                    elevation = u.dpF(1f)
                    layoutParams = u.lp(bottom = Space.sm)
                }
                r.addView(u.icon("key", t.onSurfaceVariant, 22).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(Space.md) }
                })
                r.addView(u.titleSmall(kw).apply { layoutParams = u.lp(w = 0, weight = 1f) })
                r.addView(u.iconButton("close", t.error, null, "সরান") {
                    val set = prefs.blockedKeywords; set.remove(kw); prefs.blockedKeywords = set; render()
                    snackbar("‘$kw’ সরানো হয়েছে")
                })
                col.addView(r)
            }
        }
        return col
    }

    fun aboutView(): LinearLayout {
        val u = ui
        val col = pageCol()
        val hero = u.vbox().apply {
            background = u.cardBackground(t.primaryContainer, Shape.lg, t.outlineVariant, null)
            u.applySoftShadow(this, 3f)
            setPadding(dp(Space.xl), dp(Space.xl), dp(Space.xl), dp(Space.xl))
            layoutParams = u.lp(bottom = Space.lg)
        }
        hero.addView(u.logoMark(56))
        hero.addView(u.headlineMedium("খবরপাতা", t.onPrimaryContainer).apply { layoutParams = u.lp(top = Space.md) })
        hero.addView(u.bodyMedium("সব পত্রিকার খবর এক জায়গায়", t.onPrimaryContainer))
        col.addView(hero)
        val sections = listOf(
            Triple("newspaper", "কীভাবে খবর আসে",
                "খবরপাতা বাংলাদেশের গুরুত্বপূর্ণ বাংলা খবর এক জায়গায় আনে — জেলা, বিষয় ও পছন্দের পত্রিকা অনুযায়ী সাজিয়ে। আমরা মূল প্রকাশক নই। বাইরের পত্রিকার ক্ষেত্রে শিরোনাম, সংক্ষিপ্ত সংক্ষেপ, পত্রিকার নাম, সময় ও মূল খবরের লিংক দেখানো হয়। পুরো খবর মূল পত্রিকার আসল পাতায়, অ্যাপের ভিতরেই অপরিবর্তিতভাবে পড়া যায় — সেখানে পত্রিকার নিজের বিজ্ঞাপন ও নিয়মই চলবে।"),
            Triple("text", "নিজের তিন সাইট",
                "দরকারপাতা, প্রত্নালাপ ও আমদানি রপ্তানির লেখা অ্যাপের ভিতরেই পুরো পড়া যায়। বাইরের পত্রিকার পুরো লেখা কপি করা হয় না।"),
            Triple("zap", "এক নজরে সংক্ষেপ",
                "‘এক নজরে’ লেখাটি শিরোনাম ও সংক্ষেপ থেকে যন্ত্রে তৈরি। তথ্য কম থাকলে ‘সীমিত তথ্যের ভিত্তিতে’ লেখা থাকে। এটি সম্পাদকীয় মন্তব্য নয় — মূল খবর পড়ে যাচাই করুন।"),
            Triple("info", "গোপনীয়তা — তথ্য কোথায় থাকে",
                "অনুসরণ, বন্ধ করা পত্রিকা/শব্দ, সংরক্ষিত খবর ও পড়ার ইতিহাস এই ফোনেই সংরক্ষিত থাকে; আমাদের সার্ভারে পাঠানো হয় না। থিম, ফন্ট ও ছবির পছন্দও ফোনেই থাকে। অ্যাপ মুছে ফেললে এই তথ্য মুছে যাবে।"),
            Triple("person", "Google দিয়ে প্রবেশ",
                "প্রবেশ করা বাধ্যতামূলক নয় — অতিথি হিসেবেই সব মূল সুবিধা চলবে। Google দিয়ে প্রবেশ করলে Google/Firebase-এর মাধ্যমে আপনার নাম ও ইমেইল যাচাই হয়ে শুধু প্রোফাইলে দেখানোর জন্য ফোনে থাকে। Google-এর নিজের গোপনীয়তা নীতি তাদের সেবায় প্রযোজ্য। বের হয়ে গেলে নাম ও ইমেইল ফোন থেকে মুছে যায়।"),
            Triple("globe", "আমাদের সার্ভার (API)",
                "খবরের তালিকা আনতে অ্যাপ আমাদের সার্ভারে (Cloudflare-এ চলা API) অনুরোধ পাঠায়। এতে আপনার ফোনের IP ঠিকানা ও অনুরোধের সময় সার্ভারের সাধারণ লগে থাকতে পারে, যেমন যেকোনো ওয়েবসাইটে হয়। আপনার অনুসরণ/সংরক্ষণের তালিকা সার্ভারে যায় না।"),
            Triple("image", "ছবি চালু থাকলে",
                "ছবি বন্ধ থাকাই স্বাভাবিক অবস্থা। সেটিংসে ছবি চালু করলে খবরের ছোট ছবি সরাসরি মূল প্রকাশকের সার্ভার থেকে লোড হয় — তখন প্রকাশক আপনার IP ঠিকানা ও ছবির অনুরোধ দেখতে পায়, ঠিক তাদের ওয়েবসাইটে গেলে যেমন হয়।"),
            Triple("key", "মূল পত্রিকার পাতা ও কুকি",
                "অ্যাপের ভিতরে মূল পত্রিকার পাতা খুললে সেই পত্রিকার ওয়েবসাইট যেমন আছে তেমনই চলে — তাদের কুকি (তৃতীয় পক্ষের কুকিসহ), বিজ্ঞাপন ও ট্র্যাকার তাদের নিজের নিয়মে কাজ করতে পারে। খবরপাতা সেই পাতার ভিতরের তথ্য সংগ্রহ করে না। চাইলে ওপরের বোতামে পাতাটি নিজের ব্রাউজারেও খুলতে পারবেন।"),
            Triple("refresh", "হালনাগাদ ও অ্যাপ আপডেট",
                "অ্যাপ খোলা থাকলে সেটিংসের বিরতি অনুযায়ী নতুন খবর নিজে থেকে আসে; ওপর থেকে টেনেও হালনাগাদ করা যায়। নতুন সংস্করণ এলে অ্যাপের ভিতরেই জানানো হয়; আপডেটের ফাইল (APK) GitHub থেকে নামানো হয় এবং বসানোর আগে ফোন আপনার অনুমতি চায়।"),
            Triple("block", "কপিরাইট ও আপত্তি",
                "শিরোনাম, সংক্ষেপ ও ছবির কৃতিত্ব মূল প্রকাশকের। কোনো প্রকাশক আপত্তি জানালে সেই পত্রিকা বা খবর সঙ্গে সঙ্গে সরিয়ে/বন্ধ করে দেওয়া হবে। ভুল খবর বা অভিযোগ প্রতিটি খবরের পাতার নিচ থেকে ইমেইলে জানানো যায়।")
        )
        sections.forEach { (icon, title, body) ->
            val card = u.filledCard().apply { layoutParams = u.lp(bottom = Space.md) }
            val head = u.hbox()
            head.addView(u.icon(icon, t.primary, 24).apply {
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(Space.md) }
            })
            head.addView(u.titleMedium(title).apply { layoutParams = u.lp(w = 0, weight = 1f) })
            card.addView(head)
            card.addView(u.bodyMedium(body, t.onSurfaceVariant).apply { layoutParams = u.lp(top = Space.sm) })
            col.addView(card)
        }
        col.addView(u.outlinedButton("অভিযোগ / আপত্তি জানান", "info") {
            val intent = Intent(Intent.ACTION_SENDTO,
                Uri.parse("mailto:easinarafat7star@gmail.com?subject=" + Uri.encode("খবরপাতা — অভিযোগ/আপত্তি")))
            try { startActivity(intent) } catch (e: Exception) { snackbar("ইমেইল অ্যাপ পাওয়া যায়নি") }
        }.apply { layoutParams = u.lp(top = Space.sm, bottom = Space.md) })
        col.addView(u.bodySmall("সংস্করণ: ${BuildConfig.VERSION_NAME} (${bnNum(BuildConfig.VERSION_CODE)}) · ফন্ট: Bornomala").apply {
            gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.md, bottom = Space.md)
        })
        return col
    }

    // ---------- In-app browser (audit ২৮) ----------
    // মূল পত্রিকার আসল পাতা WebView-তে অপরিবর্তিত; চারপাশের আচরণ নিরাপদ ও সৎ:
    // target=_blank একই WebView-তে, download DownloadManager-এ, HTTP/SSL
    // error-এ বাংলা পাতা, intent:// সীমাবদ্ধ, third-party cookie বন্ধ,
    // render-এ WebView পুনর্ব্যবহার (অকারণ reload/destroy নয়)।
    fun domainOf(url: String): String = try {
        Uri.parse(url).host ?: url
    } catch (e: Exception) { url }

    fun browserCurrentUrl(screen: Screen.Browser): String =
        browserUrl.ifEmpty { screen.url }

    fun browserBar(screen: Screen.Browser): LinearLayout {
        val u = ui
        val wrap = u.vbox().apply { setBackgroundColor(t.surface) }
        val bar = u.hbox().apply {
            setPadding(dp(Space.sm) + insetLeft, dp(Space.sm) + insetTop, dp(Space.sm) + insetRight, dp(Space.sm))
            minimumHeight = dp(64) + insetTop
        }
        bar.addView(u.iconButton("back", t.onSurface, null, "পেছনে") { back() })
        val titles = u.vbox().apply {
            layoutParams = u.lp(w = 0, weight = 1f)
            setPadding(dp(Space.sm), 0, 0, 0)
        }
        titles.addView(u.titleMedium(screen.sourceName).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        // navigation-এর পর domain এখানেই হালনাগাদ হয় (updateBrowserUrl) — render লাগে না
        val domainText = u.bodySmall(domainOf(browserCurrentUrl(screen))).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        browserDomainText = domainText
        titles.addView(domainText)
        bar.addView(titles)
        bar.addView(u.iconButton("refresh", t.onSurfaceVariant, null, "পাতা আবার লোড করুন") {
            val err = browserError
            if (err != null) retryBrowser(err.third) else webView?.reload()
        })
        bar.addView(u.iconButton("share", t.onSurfaceVariant, null, "শেয়ার করুন") {
            shareText(screen.sourceName, "${screen.sourceName}\n${browserCurrentUrl(screen)}")
        })
        bar.addView(u.iconButton("external", t.onSurfaceVariant, null, "ব্রাউজারে খুলুন") {
            openExternal(browserCurrentUrl(screen))
        })
        wrap.addView(bar)
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            tag = "browserProgress"
            max = 100; progress = 0
            progressTintList = ColorStateList.valueOf(t.primary)
            progressBackgroundTintList = ColorStateList.valueOf(t.surfaceContainerHigh)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
        }
        wrap.addView(progress)
        wrap.addView(u.divider())
        return wrap
    }

    /** navigation হলে বর্তমান URL + address bar-এর domain হালনাগাদ (render ছাড়া)। */
    fun updateBrowserUrl(url: String?) {
        if (url.isNullOrBlank() || url == "about:blank") return
        if (url == browserUrl) return
        browserUrl = url
        browserDomainText?.text = domainOf(url)
        scheduleUiStateSave() // process death-এ এই পাতাতেই ফেরত
    }

    fun buildBrowserErrorBox(): LinearLayout = ui.vbox().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(Space.xxl), dp(Space.xxxl), dp(Space.xxl), dp(Space.xxxl))
        visibility = View.GONE
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        )
    }

    /** বাংলা error পাতা: কারণ + আবার চেষ্টা / বাইরের ব্রাউজারে খোলা। */
    fun showBrowserError(title: String, message: String, failedUrl: String) {
        browserError = Triple(title, message, failedUrl)
        fillBrowserError(title, message, failedUrl)
    }

    fun fillBrowserError(title: String, message: String, failedUrl: String) {
        val box = browserErrorBox ?: return
        val u = ui
        box.removeAllViews()
        box.addView(u.emptyState("globe", title, message))
        box.addView(u.filledButton("আবার চেষ্টা করুন", "refresh") {
            retryBrowser(failedUrl)
        }.apply { layoutParams = u.lp(top = Space.md) })
        box.addView(u.outlinedButton("ব্রাউজারে খুলুন", "external") {
            openExternal(failedUrl.ifEmpty { browserUrl })
        }.apply { layoutParams = u.lp(top = Space.sm) })
        webView?.visibility = View.INVISIBLE
        box.visibility = View.VISIBLE
    }

    fun hideBrowserError() {
        browserError = null
        browserErrorBox?.visibility = View.GONE
        webView?.visibility = View.VISIBLE
    }

    fun retryBrowser(failedUrl: String) {
        hideBrowserError()
        val wv = webView ?: return
        val scheme = try { Uri.parse(failedUrl).scheme?.lowercase() } catch (e: Exception) { null }
        if (scheme == "http" || scheme == "https") wv.loadUrl(failedUrl) else wv.reload()
    }

    /**
     * http/https ছাড়া scheme: শুধু নিরাপদ তালিকা বাইরের অ্যাপে যাবে।
     * intent:// থেকে arbitrary component/extra কখনো নয় — শুধু data URL-এর
     * scheme যাচাই করে, অথবা browser_fallback_url থাকলে সেটা WebView-তে।
     */
    fun handleBrowserScheme(url: String, scheme: String) {
        when (scheme) {
            "tel", "mailto", "sms", "smsto", "geo", "market", "whatsapp" -> {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                catch (e: Exception) { snackbar("এই লিংক খোলার অ্যাপ পাওয়া যায়নি") }
            }
            "intent" -> {
                val parsed = try { Intent.parseUri(url, Intent.URI_INTENT_SCHEME) }
                             catch (e: Exception) { null }
                val data = parsed?.data
                val dataScheme = data?.scheme?.lowercase() ?: ""
                val fallback = parsed?.getStringExtra("browser_fallback_url") ?: ""
                val fallbackScheme = try { Uri.parse(fallback).scheme?.lowercase() }
                                     catch (e: Exception) { null }
                when {
                    data != null && (dataScheme == "http" || dataScheme == "https") ->
                        webView?.loadUrl(data.toString())
                    data != null && dataScheme in
                        setOf("tel", "mailto", "sms", "smsto", "geo", "market", "whatsapp") -> {
                        try { startActivity(Intent(Intent.ACTION_VIEW, data)) }
                        catch (e: Exception) { snackbar("এই লিংক খোলার অ্যাপ পাওয়া যায়নি") }
                    }
                    fallbackScheme == "http" || fallbackScheme == "https" ->
                        webView?.loadUrl(fallback)
                    else -> snackbar("এই লিংকটি নিরাপত্তার জন্য অ্যাপের ভিতরে খোলা হয়নি")
                }
            }
            else -> snackbar("এই ধরনের লিংক অ্যাপের ভিতরে খোলা যায় না")
        }
    }

    /**
     * Download (PDF/ফাইল): http/https হলে DownloadManager দিয়ে নামানো হয়
     * (অ্যাপের Downloads ফোল্ডারে, cookie/user-agentসহ); blob/data হলে সৎ
     * বার্তা + ব্রাউজারে খোলার সুযোগ — নীরব ব্যর্থতা নয়।
     */
    fun handleBrowserDownload(
        url: String, userAgent: String?, contentDisposition: String?,
        mimeType: String?, contentLength: Long
    ) {
        val scheme = try { Uri.parse(url).scheme?.lowercase() } catch (e: Exception) { null }
        if (scheme != "http" && scheme != "https") {
            snackbar(
                "এই ফাইল অ্যাপের ভিতরে ডাউনলোড করা যায় না — ব্রাউজারে খুলে চেষ্টা করুন",
                "ব্রাউজারে খুলুন"
            ) { openExternal(browserUrl) }
            return
        }
        try {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
                .replace(Regex("[/\\\\]"), "_").ifBlank { "download" }
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setDescription("খবরপাতা থেকে ডাউনলোড")
                if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalFilesDir(
                    this@MainActivity, Environment.DIRECTORY_DOWNLOADS, fileName)
                if (!userAgent.isNullOrBlank()) addRequestHeader("User-Agent", userAgent)
                CookieManager.getInstance().getCookie(url)?.let {
                    addRequestHeader("Cookie", it)
                }
            }
            val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            snackbar("ডাউনলোড শুরু হয়েছে: $fileName")
        } catch (e: Exception) {
            snackbar("ডাউনলোড শুরু করা যায়নি — ব্রাউজারে খুলে চেষ্টা করুন", "ব্রাউজারে খুলুন") {
                openExternal(url)
            }
        }
    }

    fun browserView(screen: Screen.Browser): FrameLayout {
        val container = FrameLayout(this).apply { setBackgroundColor(t.background) }
        val existing = webView
        if (existing != null && browserScreenUrl == screen.url) {
            // render আবার হলেও (bar-এর মাপ, insets, থিম) একই WebView — reload নয়
            (existing.parent as? ViewGroup)?.removeView(existing)
            container.addView(existing)
            val errBox = browserErrorBox ?: buildBrowserErrorBox().also { browserErrorBox = it }
            (errBox.parent as? ViewGroup)?.removeView(errBox)
            container.addView(errBox)
            val err = browserError
            if (err != null) fillBrowserError(err.first, err.second, err.third)
            else { errBox.visibility = View.GONE; existing.visibility = View.VISIBLE }
            return container
        }
        if (existing != null) destroyWebView() // অন্য পাতার পুরোনো WebView ফেলে দেওয়া

        val errorBox = buildBrowserErrorBox()
        browserErrorBox = errorBox
        browserError = null
        browserScreenUrl = screen.url
        browserUrl = screen.url
        val wv = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            contentDescription = "মূল পত্রিকার পাতা: ${screen.sourceName}"
            settings.apply {
                javaScriptEnabled = true // পত্রিকার পাতার জন্য দরকার
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION") allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION") allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                mediaPlaybackRequiresUserGesture = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                loadWithOverviewMode = true
                useWideViewPort = true
                cacheMode = WebSettings.LOAD_DEFAULT
                // target=_blank / window.open একই WebView-তে (onCreateWindow);
                // নিজে থেকে popup খোলা বন্ধ — বিজ্ঞাপনের popup আটকায়
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = false
                setGeolocationEnabled(false)
                safeBrowsingEnabled = true
            }
            // Third-party cookie বন্ধ: খবর পড়তে cross-site tracking লাগে না।
            // First-party cookie চালু থাকে, তাই পত্রিকার নিজের login/paywall
            // চলবে; embedded মন্তব্য/social widget-এ login নাও চলতে পারে —
            // গোপনীয়তার পক্ষে এই সিদ্ধান্ত।
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            setDownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
                handleBrowserDownload(url, userAgent, contentDisposition, mimeType, contentLength)
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    val bar = root.findViewWithTag<ProgressBar>("browserProgress")
                    if (bar != null) {
                        bar.progress = newProgress
                        bar.visibility = if (newProgress >= 100) View.INVISIBLE else View.VISIBLE
                    }
                }

                /**
                 * target=_blank / window.open: নতুন window নয় — লিংকটা ধরে
                 * একই WebView-তে খোলা হয়, অস্থায়ী WebView সঙ্গে সঙ্গে ধ্বংস।
                 */
                override fun onCreateWindow(
                    view: WebView?, isDialog: Boolean, isUserGesture: Boolean,
                    resultMsg: android.os.Message?
                ): Boolean {
                    val transport = resultMsg?.obj as? WebView.WebViewTransport
                        ?: return false
                    val popup = WebView(this@MainActivity)
                    var handled = false
                    fun intercept(url: String?) {
                        if (handled || url.isNullOrBlank() || url == "about:blank") return
                        handled = true
                        val scheme = try { Uri.parse(url).scheme?.lowercase() }
                                     catch (e: Exception) { null }
                        when (scheme) {
                            "http", "https" -> webView?.loadUrl(url)
                            null -> { }
                            else -> handleBrowserScheme(url, scheme)
                        }
                        popup.stopLoading()
                        popup.webViewClient = WebViewClient()
                        popup.destroy()
                    }
                    popup.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            v: WebView?, request: WebResourceRequest?
                        ): Boolean {
                            intercept(request?.url?.toString())
                            return true
                        }

                        override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                            intercept(url)
                        }
                    }
                    // কোনো navigation-ই না হলে অস্থায়ী WebView ঝুলে থাকবে না
                    handler.postDelayed({
                        if (!handled) { handled = true; popup.destroy() }
                    }, 10_000)
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url?.toString() ?: return true
                    val scheme = request.url.scheme?.lowercase() ?: ""
                    return when (scheme) {
                        "http", "https" -> false // WebView-তেই খুলবে
                        else -> {
                            // file/content/javascript/data ইত্যাদি আটকানো;
                            // নিরাপদ scheme বাইরে, intent:// সীমাবদ্ধ পথে
                            if (request.isForMainFrame) handleBrowserScheme(url, scheme)
                            true
                        }
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    hideBrowserError()
                    updateBrowserUrl(url)
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    updateBrowserUrl(url)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    updateBrowserUrl(url)
                    root.findViewWithTag<ProgressBar>("browserProgress")?.visibility =
                        View.INVISIBLE
                }

                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        showBrowserError(
                            "পাতাটি লোড হয়নি",
                            "নেটওয়ার্ক বা পত্রিকার সাইটে সমস্যা হতে পারে। আবার চেষ্টা করুন, অথবা ব্রাউজারে খুলুন।",
                            request.url?.toString() ?: browserUrl
                        )
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?, request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    if (request?.isForMainFrame != true) return
                    val code = errorResponse?.statusCode ?: 0
                    val bnCode = if (code > 0) " (${bnNum(code)})" else ""
                    val (title, message) = when (code) {
                        404 -> "পাতাটি পাওয়া যায়নি$bnCode" to
                            "খবরটি সরিয়ে ফেলা হয়ে থাকতে পারে, অথবা লিংক বদলে গেছে। আবার চেষ্টা করুন, অথবা ব্রাউজারে খুলুন।"
                        401, 403 -> "পাতাটিতে প্রবেশে বাধা$bnCode" to
                            "পত্রিকার সাইট অ্যাপের ভিতরে পাতাটি খুলতে দিচ্ছে না, অথবা login লাগতে পারে। ব্রাউজারে খুলে দেখুন।"
                        in 500..599 -> "পত্রিকার সার্ভারে সমস্যা$bnCode" to
                            "সাইটটির দিক থেকে সমস্যা হচ্ছে। কিছুক্ষণ পরে আবার চেষ্টা করুন, অথবা ব্রাউজারে খুলুন।"
                        else -> "পাতাটি লোড হয়নি$bnCode" to
                            "পত্রিকার সাইট ঠিকমতো উত্তর দেয়নি। আবার চেষ্টা করুন, অথবা ব্রাউজারে খুলুন।"
                    }
                    showBrowserError(title, message, request.url?.toString() ?: browserUrl)
                }

                override fun onReceivedSslError(
                    view: WebView?, handler: SslErrorHandler?, error: SslError?
                ) {
                    // সার্টিফিকেটের সমস্যায় কখনো এগিয়ে যাওয়া নয় (proceed নয়)
                    handler?.cancel()
                    showBrowserError(
                        "নিরাপত্তা সার্টিফিকেটে সমস্যা",
                        "এই পাতার নিরাপত্তা যাচাই করা যায়নি, তাই অ্যাপের ভিতরে খোলা হয়নি। " +
                            "ব্রাউজারে খুললে সেখানেও সতর্কবার্তা আসতে পারে — নিশ্চিত না হলে এগিয়ে যাবেন না।",
                        error?.url ?: browserUrl
                    )
                }
            }
        }
        webView = wv
        container.addView(wv)
        container.addView(errorBox)
        wv.loadUrl(screen.url)
        return container
    }
}
