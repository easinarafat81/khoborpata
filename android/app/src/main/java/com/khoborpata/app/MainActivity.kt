package com.khoborpata.app

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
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
    var lastUpdatedAt: Long = 0L
    var isLiveFeed = false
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
    private val imageCache = object : LinkedHashMap<String, Bitmap>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean = size > 24
    }

    var latestCat = "সব"; var latestSource = "সব"
    var compareSort = "time"
    var searchQuery = ""
    var onboardStep = 0
    val tmpDistricts = mutableSetOf<String>(); val tmpTopics = mutableSetOf<String>(); val tmpSources = mutableSetOf<String>()

    val t: ColorTokens get() = Themes.of(prefs.theme)
    val ui: Ui get() = Ui(this, t, prefs.fontScale)
    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    fun visible() = NewsLogic.visible(feed, prefs.blockedSources, prefs.blockedKeywords)
    fun story(id: String) = feed.stories.firstOrNull { it.id == id }

    enum class RefreshMode { STARTUP, MANUAL, PULL, AUTO }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        auth = GoogleAuthGateway(this)
        prefs.refreshMinutes = RefreshLogic.sanitize(prefs.refreshMinutes)
        val initial = Api.loadInitialWithOrigin(this, prefs)
        feed = initial.feed
        feedOrigin = initial.origin
        lastUpdatedAt = when {
            prefs.lastFeedAt > 0 -> prefs.lastFeedAt
            initial.cachedAt > 0 -> initial.cachedAt
            else -> parseTime(feed.generatedAt)
        }
        if (prefs.configVersion == 0) prefs.configVersion = feed.configVersion
        root = FrameLayout(this)
        setContentView(root)
        if (!prefs.onboarded) stack.add(Screen.Onboarding) else stack.add(Screen.Tab("home"))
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
                showInfoDialog("আপডেট install করুন", "অনুমতি দেওয়া হয়েছে। এখন নতুন সংস্করণ install করা যাবে।",
                    "Install করুন") { launchInstall(file) }
            }
        }
    }

    override fun onPause() {
        handler.removeCallbacks(autoRefreshRunnable) // background-এ timer বন্ধ, leak নয়
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoRefreshRunnable)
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
        if (isRefreshing) { pullLayout?.setRefreshing(false); return }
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
                    isLiveFeed = true
                    lastUpdatedAt = prefs.lastFeedAt
                    val configChanged = fresh.configVersion != oldConfig
                    prefs.configVersion = fresh.configVersion
                    when {
                        // Admin config বদলেছে: সঙ্গে সঙ্গে sync (source/বিভাগ তালিকা হালনাগাদ)
                        configChanged -> {
                            feed = fresh; pendingFeed = null
                            if (stack.lastOrNull() !is Screen.Browser) render()
                            snackbar("Admin পরিবর্তন হালনাগাদ হয়েছে")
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
                    isLiveFeed = false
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

    fun feedStatusText(): String {
        val updated = lastUpdatedLabel(lastUpdatedAt, System.currentTimeMillis())
        return if (isLiveFeed) "সর্বশেষ হালনাগাদ: $updated"
        else "অফলাইন তথ্য · $updated"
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
        showSheet("অ্যাপ আপডেট", col)
    }

    fun downloadUpdate(manifest: AppUpdateManifest) {
        val u = ui
        updateDownloadCancelled = false
        val col = u.vbox()
        val status = u.bodyMedium("Download শুরু হচ্ছে…", t.onSurfaceVariant)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0
            progressTintList = ColorStateList.valueOf(t.primary)
            progressBackgroundTintList = ColorStateList.valueOf(t.surfaceContainerHigh)
            layoutParams = u.lp(top = Space.md, bottom = Space.md)
            minimumHeight = dp(8)
        }
        col.addView(status); col.addView(bar)
        col.addView(u.outlinedButton("বাতিল করুন", "close") {
            updateDownloadCancelled = true; closeSheet(); snackbar("Download বাতিল হয়েছে")
        })
        showSheet("আপডেট download হচ্ছে", col)
        thread {
            val file = Api.downloadApk(this, manifest, { updateDownloadCancelled }) { percent, done, total ->
                runOnUiThread {
                    if (percent >= 0) {
                        bar.progress = percent
                        status.text = "Download হচ্ছে… ${bnNum(percent)}% " +
                            "(${bnNum((done / 1024).toInt())} KB / ${bnNum((total / 1024).toInt())} KB)"
                    } else {
                        status.text = "Download হচ্ছে… ${bnNum((done / 1024).toInt())} KB"
                    }
                }
            }
            runOnUiThread {
                if (updateDownloadCancelled) return@runOnUiThread
                closeSheet()
                if (file == null || !file.exists() || file.length() <= 0) {
                    snackbar("Download ব্যর্থ হয়েছে — পরে আবার চেষ্টা করুন")
                } else if (!canInstallPackages()) {
                    pendingInstallFile = file
                    showInfoDialog("Install-এর অনুমতি লাগবে",
                        "খবরপাতা থেকে আপডেট install করতে ফোনের সেটিংসে " +
                        "‘অজানা অ্যাপ install-এর অনুমতি’ চালু করতে হবে। অনুমতি দিয়ে ফিরে এলেই install এগিয়ে যাবে।",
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
            snackbar("Install শুরু করা যায়নি")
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
            sheetView != null -> closeSheet()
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
            wv.stopLoading(); wv.webChromeClient = null; wv.webViewClient = WebViewClient()
            wv.destroy()
        }
        webView = null
    }

    // ---------- snackbar ----------
    fun snackbar(msg: String) {
        if (!::root.isInitialized) { pendingSnackbar = msg; return }
        showSnackbar(msg)
    }

    private fun showSnackbar(msg: String) {
        val u = ui
        // আগের snackbar সরাও
        for (i in root.childCount - 1 downTo 0) {
            if (root.getChildAt(i).tag == "snackbar") root.removeViewAt(i)
        }
        val isBrowser = stack.lastOrNull() is Screen.Browser
        val isOnboarding = stack.lastOrNull() is Screen.Onboarding
        val bottom = if (isBrowser || isOnboarding) Space.lg else 96 // nav bar-এর ওপরে, ঢাকবে না
        val bar = u.hbox().apply {
            tag = "snackbar"
            background = u.shape(t.inverseSurface, Shape.sm)
            elevation = u.dpF(6f)
            setPadding(dp(Space.lg), dp(Space.md), dp(Space.md), dp(Space.md))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
            ).apply { setMargins(dp(Space.lg), 0, dp(Space.lg), dp(bottom)) }
        }
        bar.addView(u.bodyMedium(msg, t.inverseOnSurface).apply { layoutParams = u.lp(w = 0, weight = 1f) })
        bar.addView(u.iconButton("close", t.inverseOnSurface, null, "বন্ধ করুন") { root.removeView(bar) })
        root.addView(bar)
        bar.translationY = dp(24).toFloat(); bar.alpha = 0f
        bar.animate().translationY(0f).alpha(1f).setDuration(220).start()
        handler.postDelayed({
            if (bar.parent != null) bar.animate().alpha(0f).translationY(dp(16).toFloat()).setDuration(200)
                .withEndAction { root.removeView(bar) }.start()
        }, 3200)
    }

    // ---------- bottom sheet ----------
    fun showSheet(title: String, content: LinearLayout) {
        closeSheet()
        val u = ui
        val wrap = FrameLayout(this).apply { tag = "sheet" }
        val scrim = View(this).apply {
            setBackgroundColor(Color.argb(140, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            alpha = 0f
            setOnClickListener { closeSheet() }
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
            setPadding(dp(Space.xxl), dp(Space.md), dp(Space.xxl), dp(Space.xxl))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
            )
            isClickable = true
        }
        sheet.addView(View(this).apply {
            background = u.shape(t.outline, Shape.full)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(Space.lg)
            }
        })
        sheet.addView(u.titleLarge(title).apply { layoutParams = u.lp(bottom = Space.lg) })
        sheet.addView(content)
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
    }

    fun sheetOption(iconName: String, label: String, sub: String, selected: Boolean, onClick: () -> Unit): LinearLayout {
        val u = ui
        val row = u.hbox().apply {
            minimumHeight = dp(56)
            setPadding(dp(Space.md), dp(Space.sm), dp(Space.md), dp(Space.sm))
            background = if (selected) u.rippleBg(t.primaryContainer, Shape.md, t.primary)
                         else u.rippleBg(Color.TRANSPARENT, Shape.md, t.primary)
            isClickable = true; isFocusable = true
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
            Triple("light", "sun", "লাইট"), Triple("dark", "moon", "ডার্ক"), Triple("sepia", "contrast", "সেপিয়া")
        ).forEach { (key, icon, label) ->
            col.addView(sheetOption(icon, label, "", prefs.theme == key) {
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
        window.statusBarColor = t.surface
        window.navigationBarColor = t.surfaceContainer
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            if (prefs.theme == "dark") 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR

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
        if (isBrowser) {
            content.setPadding(0, dp(68), 0, 0)
            content.addView(browserView(screen as Screen.Browser))
            pullLayout = null
        } else {
            val scroll = ScrollView(this).apply {
                setBackgroundColor(t.background)
                isFillViewport = true
                // content bar-এর পেছনে যাবে, কিন্তু শুরু/শেষে আটকাবে না
                setPadding(0, if (isOnboarding) 0 else dp(68), 0, if (isOnboarding) 0 else dp(100))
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
            scroll.addView(body)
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
                if (isRefreshing) pull.setRefreshing(true)
                pullLayout = pull
                content.addView(pull)
            }
        }
        shell.addView(content)
        when {
            isBrowser -> shell.addView(browserBar(screen as Screen.Browser).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
            })
            !isOnboarding -> shell.addView(appBar(screen).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
            })
        }
        if (!isOnboarding && !isBrowser) shell.addView(bottomNav().apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        })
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
                contentDescription = "নতুন খবর দেখুন"
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                ).apply { topMargin = dp(76) }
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
        pendingSnackbar?.let { pendingSnackbar = null; showSnackbar(it) }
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
        row.addView(u.accentDot(if (isLiveFeed) t.tertiary else t.secondary))
        row.addView(u.bodySmall(feedStatusText()).apply { layoutParams = u.lp(w = 0, weight = 1f) })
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
            setPadding(dp(Space.sm), dp(Space.sm), dp(Space.sm), dp(Space.sm))
            minimumHeight = dp(64)
        }
        val showBack = stack.size > 1
        bar.addView(u.iconButton(if (showBack) "back" else "menu", t.onSurface, null,
            if (showBack) "পেছনে" else "মেনু") {
            if (showBack) back() else { drawerOpen = true; render() }
        })
        val logoBox = u.hbox().apply {
            layoutParams = u.lp(w = 0, weight = 1f)
            setPadding(dp(Space.sm), 0, 0, 0)
            background = u.rippleBg(Color.TRANSPARENT, Shape.md, t.primary)
            isClickable = true; isFocusable = true
            setOnClickListener { goTab("home") }
        }
        val logo = u.logoMark(40)
        appBarLogo = logo
        logoBox.addView(logo)
        val titles = u.vbox().apply { setPadding(dp(Space.md), 0, 0, 0) }
        titles.addView(u.titleLarge("খবরপাতা"))
        val subtitle = u.bodySmall(screenSubtitle(screen))
        appBarSubtitle = subtitle
        titles.addView(subtitle)
        logoBox.addView(titles)
        bar.addView(logoBox)
        bar.addView(u.iconButton("refresh", t.onSurfaceVariant, null, "খবর হালনাগাদ করুন") { refreshFromApi(mode = RefreshMode.MANUAL) })
        bar.addView(u.iconButton(
            when (prefs.theme) { "dark" -> "sun"; "sepia" -> "contrast"; else -> "moon" },
            t.onSurfaceVariant, null, "থিম বাছাই করুন"
        ) { themeSheet() })
        bar.addView(u.iconButton("search", t.onSurfaceVariant, null, "খুঁজুন") {
            if (screen !is Screen.Search) go(Screen.Search)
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
        is Screen.SourcesManage -> "পত্রিকা follow / block"
        is Screen.KeywordsManage -> "Keyword block"
        is Screen.About -> "অ্যাপ সম্পর্কে ও privacy"
        else -> "খবরপাতা"
    }

    fun bottomNav(): LinearLayout {
        val u = ui
        val wrap = u.vbox().apply {
            background = u.glassBackground(topBar = false)
            u.applySoftShadow(this, 4f)
        }
        val nav = u.hbox().apply { setPadding(dp(Space.sm), dp(Space.sm), dp(Space.sm), dp(Space.md)) }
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
                contentDescription = label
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
        val panel = ScrollView(this).apply {
            setBackgroundColor(t.surface)
            elevation = u.dpF(8f)
            layoutParams = FrameLayout.LayoutParams(dp(312), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START)
        }
        val col = u.vbox()
        // header: primaryContainer
        val header = u.vbox().apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(blendColor(t.primaryContainer, t.surface, 0.35f), t.primaryContainer)
            )
            setPadding(dp(Space.xl), dp(Space.xxl), dp(Space.xl), dp(Space.xl))
        }
        header.addView(u.logoMark(48))
        header.addView(u.titleLarge("খবরপাতা", t.onPrimaryContainer).apply { layoutParams = u.lp(top = Space.md) })
        header.addView(u.bodyMedium(
            if (prefs.userName.isNotEmpty()) prefs.userName else "Guest হিসেবে পড়ছো",
            t.onPrimaryContainer
        ))
        col.addView(header)

        val body = u.vbox().apply { setPadding(dp(Space.md), dp(Space.md), dp(Space.md), dp(Space.xxl)) }
        fun item(icon: String, label: String, selected: Boolean = false, action: () -> Unit) {
            val row = u.hbox().apply {
                minimumHeight = dp(52)
                setPadding(dp(Space.md), dp(Space.sm), dp(Space.md), dp(Space.sm))
                background = if (selected) u.rippleBg(t.primaryContainer, Shape.full, t.primary)
                             else u.rippleBg(Color.TRANSPARENT, Shape.full, t.primary)
                isClickable = true; isFocusable = true
                setOnClickListener { drawerOpen = false; action() }
            }
            row.addView(u.icon(icon, if (selected) t.onPrimaryContainer else t.onSurfaceVariant, 24).apply {
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(Space.lg) }
            })
            row.addView(u.labelLarge(label, if (selected) t.onPrimaryContainer else t.onSurface))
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
        feed.sources.filter { it.enabled }.forEach { s ->
            item("newspaper", s.name) { go(Screen.ListPage(s.name, "source", s.id)) }
        }
        groupHead("আরও")
        item("plus", "পত্রিকা follow / block") { go(Screen.SourcesManage) }
        item("key", "Keyword block") { go(Screen.KeywordsManage) }
        item("settings", "সেটিংস") { goTab("my") }
        item("info", "অ্যাপ সম্পর্কে ও privacy") { go(Screen.About) }
        col.addView(body)
        panel.addView(col)
        wrap.addView(panel)
        scrim.animate().alpha(1f).setDuration(200).start()
        panel.translationX = -dp(312).toFloat()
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
        if (st.imageUrl.isNotEmpty()) loadImage(st.imageUrl, box)
        return box
    }

    /**
     * ছবি শুধু সেটিংসে "ছবি দেখান" চালু থাকলেই এখানে আসে (default বন্ধ)।
     * Memory cache (সর্বোচ্চ ২৪) + sampled decode — কম RAM ফোনে ভারী নয়।
     */
    fun loadImage(url: String, box: FrameLayout) {
        synchronized(imageCache) { imageCache[url] }?.let { bmp ->
            box.addView(ImageView(this).apply {
                setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            })
            return
        }
        thread {
            try {
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 15000; conn.readTimeout = 20000
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1080) sample *= 2
                val bmp = android.graphics.BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                if (bmp != null) {
                    synchronized(imageCache) { imageCache[url] = bmp }
                    runOnUiThread {
                        if (box.parent == null && box.childCount == 0) return@runOnUiThread
                        val iv = ImageView(this).apply {
                            setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        }
                        box.addView(iv)
                        if (ui.animationsEnabled) {
                            iv.alpha = 0f
                            iv.animate().alpha(1f).setDuration(260).start()
                        }
                    }
                }
            } catch (e: Exception) { /* placeholder থাকে */ }
        }
    }

    fun bookmarkButton(st: Story): FrameLayout {
        val u = ui
        val saved = st.id in prefs.bookmarks
        return u.iconButton(
            if (saved) "bookmarkFilled" else "bookmark",
            if (saved) t.primary else t.onSurfaceVariant, null,
            if (saved) "সংরক্ষণ থেকে সরান" else "সংরক্ষণ করুন"
        ) {
            val added = prefs.toggleBookmark(st.id)
            render()
            snackbar(if (added) "সংরক্ষিত হয়েছে" else "সংরক্ষণ থেকে সরানো হয়েছে")
        }
    }

    fun storyMeta(st: Story): LinearLayout {
        val u = ui
        val meta = u.hbox().apply { layoutParams = u.lp(top = Space.md) }
        meta.addView(u.sourceChip(st.sourceName, st.sourceId))
        meta.addView(u.bodySmall(formatTime(st.publishedAt)).apply {
            layoutParams = u.lp(w = 0, weight = 1f)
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
        if (st.own) row.addView(u.infoChip("নিজের প্রকাশনা", t.tertiaryContainer, t.tertiary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(Space.sm) }
        })
        return row
    }

    fun storyCard(st: Story, showWhy: Boolean = false, filled: Boolean = false): LinearLayout {
        val u = ui
        val card = (if (filled) u.filledCard { openArticle(st.id) } else u.outlinedCard { openArticle(st.id) })
            .apply { layoutParams = u.lp(bottom = Space.md) }
        // ছবি শুধু চালু থাকলে ও URL থাকলে; নইলে typographic কার্ডই premium রূপ
        if (prefs.imagesOn && st.imageUrl.isNotEmpty()) card.addView(imageBox(st, 150))
        card.addView(storyKicker(st))
        card.addView(u.titleMedium(st.title))
        val summary = st.summary.ifBlank { st.autoSummary?.text ?: "" }
        if (summary.isNotEmpty()) {
            card.addView(u.bodyMedium(summary, t.onSurfaceVariant).apply {
                maxLines = 2; layoutParams = u.lp(top = Space.sm)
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
                "কেন দেখছি: " + NewsLogic.whyShown(st, prefs.followTopics, prefs.followDistricts, prefs.followSources)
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
            layoutParams = u.lp(bottom = Space.md)
            setOnClickListener { openArticle(st.id) }
            u.addPressFeedback(this)
        }
        if (prefs.imagesOn && st.imageUrl.isNotEmpty()) card.addView(imageBox(st, 210))
        val kicker = u.hbox().apply { layoutParams = u.lp(bottom = Space.md) }
        kicker.addView(u.infoChip("প্রধান খবর", t.secondary, if (prefs.theme == "dark") t.onSecondaryContainer else Color.WHITE))
        if (st.category.isNotEmpty()) kicker.addView(u.categoryLabel(st.category, u.sourceAccent(st.sourceId)))
        card.addView(kicker)
        card.addView(u.text(st.title, 25f, t.onSurface, android.graphics.Typeface.BOLD, 1.38f))
        val summary = st.summary.ifBlank { st.autoSummary?.text ?: "" }
        if (summary.isNotEmpty()) {
            card.addView(u.bodyLarge(summary, t.onSurfaceVariant).apply {
                maxLines = 3; layoutParams = u.lp(top = Space.md)
            })
        }
        card.addView(u.divider().apply { layoutParams = u.lp(top = Space.lg) })
        card.addView(storyMeta(st))
        return card
    }

    /** নম্বরসহ typographic সারি (সম্পাদকের বাছাই / সবচেয়ে আলোচিত) */
    fun rankedRow(rank: Int, st: Story, last: Boolean): LinearLayout {
        val u = ui
        val wrap = u.vbox()
        val row = u.hbox().apply {
            minimumHeight = dp(64)
            setPadding(dp(Space.sm), dp(Space.md), dp(Space.sm), dp(Space.md))
            background = u.rippleBg(Color.TRANSPARENT, Shape.md, t.primary)
            isClickable = true; isFocusable = true
            setOnClickListener { openArticle(st.id) }
            u.addPressFeedback(this)
        }
        row.addView(u.text(bnNum(rank), 26f, u.sourceAccent(st.sourceId), android.graphics.Typeface.BOLD, 1.2f).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = dp(Space.md) }
        })
        val texts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
        texts.addView(u.titleSmall(st.title).apply { maxLines = 2 })
        texts.addView(u.bodySmall("${st.sourceName} · ${formatTime(st.publishedAt)}")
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
        col.addView(u.logoMark(64))
        col.addView(u.headlineLarge("খবরপাতা").apply { layoutParams = u.lp(top = Space.lg) })
        col.addView(u.bodyLarge("সব গুরুত্বপূর্ণ বাংলা খবর, তোমার জেলা আর পছন্দ অনুযায়ী সাজানো।", t.onSurfaceVariant)
            .apply { layoutParams = u.lp(top = Space.sm, bottom = Space.xxl) })

        // অগ্রগতি: ৩ ধাপের segment
        val progress = u.hbox().apply { layoutParams = u.lp(bottom = Space.lg) }
        for (i in 0..2) {
            progress.addView(View(this).apply {
                background = u.shape(if (i <= onboardStep) t.primary else t.surfaceContainerHigh, Shape.full)
                layoutParams = LinearLayout.LayoutParams(0, dp(6), 1f).apply { marginEnd = dp(Space.sm) }
            })
        }
        col.addView(progress)
        col.addView(u.labelMedium("ধাপ ${bnNum(onboardStep + 1)} / ৩", t.primary))

        when (onboardStep) {
            0 -> {
                col.addView(u.headlineMedium("তোমার জেলা বাছাই করো").apply { layoutParams = u.lp(top = Space.sm) })
                col.addView(u.bodyMedium("এক বা একাধিক জেলা follow করা যাবে। পরে বদলানো যাবে।", t.onSurfaceVariant)
                    .apply { layoutParams = u.lp(top = Space.sm, bottom = Space.lg) })
                col.addView(chipFlow(DISTRICTS64, { it in tmpDistricts }) {
                    if (it in tmpDistricts) tmpDistricts.remove(it) else tmpDistricts.add(it); render()
                })
                col.addView(u.filledButton("পরের ধাপ", "chevron") { onboardStep = 1; render(forward = true) }
                    .apply { layoutParams = u.lp(top = Space.lg) })
            }
            1 -> {
                col.addView(u.headlineMedium("কোন বিষয়ে আগ্রহ?").apply { layoutParams = u.lp(top = Space.sm, bottom = Space.lg) })
                col.addView(chipFlow(CATEGORIES, { it in tmpTopics }) {
                    if (it in tmpTopics) tmpTopics.remove(it) else tmpTopics.add(it); render()
                })
                col.addView(u.filledButton("পরের ধাপ", "chevron") { onboardStep = 2; render(forward = true) }
                    .apply { layoutParams = u.lp(top = Space.lg) })
                col.addView(u.textButton("আগের ধাপ", "back") { onboardStep = 0; render(forward = false) })
            }
            else -> {
                col.addView(u.headlineMedium("পছন্দের পত্রিকা").apply { layoutParams = u.lp(top = Space.sm, bottom = Space.lg) })
                feed.sources.filter { it.enabled }.forEach { s ->
                    val on = s.id in tmpSources
                    val row = u.hbox().apply {
                        minimumHeight = dp(60)
                        setPadding(dp(Space.lg), dp(Space.md), dp(Space.lg), dp(Space.md))
                        background = if (on) u.rippleBg(t.primaryContainer, Shape.lg, t.primary)
                                     else u.rippleBg(t.surface, Shape.lg, t.primary, t.outlineVariant)
                        isClickable = true; isFocusable = true
                        layoutParams = u.lp(bottom = Space.sm)
                        setOnClickListener {
                            if (s.id in tmpSources) tmpSources.remove(s.id) else tmpSources.add(s.id); render()
                        }
                    }
                    row.addView(u.text(s.name.take(1), Type.titleMedium, t.onPrimary, android.graphics.Typeface.BOLD).apply {
                        gravity = Gravity.CENTER
                        background = u.circle(u.sourceAccent(s.id))
                        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(Space.md) }
                    })
                    row.addView(u.titleSmall(s.name).apply { layoutParams = u.lp(w = 0, weight = 1f) })
                    if (on) row.addView(u.icon("check", t.onPrimaryContainer, 24))
                    else row.addView(u.icon("plus", t.onSurfaceVariant, 24))
                    col.addView(row)
                }
                col.addView(u.filledButton("শুরু করো") { finishOnboarding() }.apply { layoutParams = u.lp(top = Space.lg) })
                col.addView(u.tonalButton("Google দিয়ে login", "person") { googleLogin() }.apply { layoutParams = u.lp(top = Space.sm) })
                col.addView(u.textButton("Guest হিসেবে এগিয়ে যাও") { finishOnboarding() })
                col.addView(u.bodySmall("Login ছাড়াই সব মূল সুবিধা চলবে। Google login করলে নাম ও email প্রোফাইলে থাকবে।").apply {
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
        goTab("home")
        snackbar("স্বাগতম! তোমার পছন্দ অনুযায়ী খবর সাজানো হয়েছে")
    }

    fun googleLogin() {
        auth.signIn(this) { user, error ->
            if (user != null) {
                prefs.userName = user.name
                prefs.userEmail = user.email
                prefs.firebaseUid = user.firebaseUid
                if (!prefs.onboarded) finishOnboarding() else render()
                snackbar("স্বাগতম, ${user.name}")
            } else showInfoDialog("Google login", error ?: "Login করা যায়নি।", "ঠিক আছে") {}
        }
    }

    // ---------- Home ----------
    // প্রফেশনাল নিউজপেপার কাঠামো (v1.3.0, Easin-এর নির্দেশ):
    // ব্রেকিং -> সর্বশেষ (সবার উপরে) -> একই খবর slider -> তোমার জন্য (সব
    // সাইট মিশিয়ে, নিজের সাইট আলাদা ব্লক নয়) -> জেলার খবর -> বিভাগভিত্তিক
    // সেকশন -> পত্রিকা অনুযায়ী সারি -> সম্পাদকের বাছাই -> নিজের প্রকাশনার
    // বিজ্ঞাপন কার্ড (লেবেলসহ, একটিই)।
    fun homeView(): LinearLayout {
        val u = ui
        val col = pageCol()
        val vis = visible()
        if (vis.isEmpty()) {
            col.addView(u.emptyState("newspaper", "দেখানোর মতো খবর নেই",
                "Block করা source বা keyword-এর কারণে সব খবর লুকানো থাকতে পারে।",
                "পত্রিকা follow / block") { go(Screen.SourcesManage) })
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
        strip.addView(u.infoChip("ব্রেকিং", t.secondary, if (prefs.theme == "light" || prefs.theme == "sepia") Color.WHITE else t.onSecondaryContainer))
        strip.addView(u.titleSmall(breaking.title, t.onSecondaryContainer).apply {
            maxLines = 2; layoutParams = u.lp(w = 0, weight = 1f)
        })
        strip.addView(u.icon("chevron", t.onSecondaryContainer, 22))
        u.addPressFeedback(strip)
        col.addView(strip)
        col.addView(u.spacer(Space.md))
        col.addView(feedStatusRow())

        // ১) সর্বশেষ — সবার উপরে (প্রধান খবর hero + তাজা তালিকা)
        col.addView(u.sectionHead("সর্বশেষ", "সব দেখুন") { goTab("latest") })
        val latest = vis.take(6)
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
        }

        // ৩) তোমার জন্য — সব সাইট মিশিয়ে; নিজের পোস্ট সর্বোচ্চ একটি,
        //    সর্বশেষে দেখানো খবর আবার নয়।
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
            col.addView(u.sectionHead("তোমার জন্য", "সব দেখুন") { goTab("latest") })
            forYouMixed.forEach { st -> col.addView(storyCard(st, showWhy = true)); shown += st.id }
        }

        // ৪) জেলার খবর
        val myDistricts = prefs.followDistricts
        col.addView(u.sectionHead(
            if (myDistricts.isEmpty()) "জেলার খবর" else "তোমার জেলার খবর",
            "জেলা বাছাই"
        ) { goTab("cats") })
        if (myDistricts.isNotEmpty()) {
            col.addView(chipScroll(myDistricts.toList(), { true }) { d ->
                go(Screen.ListPage(d + " জেলার খবর", "district", d))
            })
        }
        val districtNews = vis.filter {
            it.district.isNotEmpty() && (myDistricts.isEmpty() || it.district in myDistricts)
        }
        if (districtNews.isEmpty()) col.addView(u.emptyState("location", "এই জেলার খবর এখনো আসেনি",
            "নতুন খবর এলে এখানে দেখাবে। অন্য জেলা বাছাই করে দেখতে পারো।"))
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
        val activeSources = feed.sources.filter { s -> s.enabled && vis.any { it.sourceId == s.id } }
        if (activeSources.isNotEmpty()) {
            col.addView(u.sectionHead("পত্রিকা অনুযায়ী", "সব পত্রিকা") { go(Screen.SourcesManage) })
            val row = u.hbox()
            activeSources.forEach { s ->
                val count = vis.count { it.sourceId == s.id }
                val cell = u.vbox().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = u.cardBackground(t.surface, Shape.lg, t.outlineVariant, t.primary)
                    u.applySoftShadow(this, 2f)
                    setPadding(dp(Space.md), dp(Space.lg), dp(Space.md), dp(Space.lg))
                    minimumHeight = dp(92)
                    isClickable = true; isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(dp(118), ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { marginEnd = dp(Space.sm) }
                    setOnClickListener { go(Screen.ListPage(s.name, "source", s.id)) }
                }
                cell.addView(u.text(s.name.take(1), Type.titleMedium, Color.WHITE, android.graphics.Typeface.BOLD).apply {
                    gravity = Gravity.CENTER
                    background = u.circle(u.sourceAccent(s.id))
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(Space.sm)
                    }
                })
                cell.addView(u.titleSmall(s.name).apply { gravity = Gravity.CENTER; maxLines = 1 })
                cell.addView(u.bodySmall(bnNum(count) + "টি খবর").apply { gravity = Gravity.CENTER })
                if (s.type == "own") cell.addView(u.infoChip("নিজের প্রকাশনা", t.tertiaryContainer, t.tertiary)
                    .apply { layoutParams = u.lp(top = Space.xs) })
                row.addView(cell)
            }
            col.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = u.lp(bottom = Space.md)
                addView(row)
            })
        }

        // ৭) সম্পাদকের বাছাই (cluster-এ থাকা খবর আগে)
        col.addView(u.sectionHead("সম্পাদকের বাছাই"))
        val clusterIds = feed.clusters.flatMap { it.storyIds }.toSet()
        val picks = vis.sortedWith(
            compareByDescending<Story> { it.id in clusterIds }.thenByDescending { it.epochMs }
        ).take(3)
        val rankCard = u.outlinedCard().apply { layoutParams = u.lp(bottom = Space.md) }
        picks.forEachIndexed { idx, st -> rankCard.addView(rankedRow(idx + 1, st, idx == picks.lastIndex)) }
        col.addView(rankCard)
        col.addView(u.bodySmall("সবচেয়ে পড়া তালিকা পাঠকের পড়ার হিসাব জমলে এখানে আসবে — বানানো সংখ্যা দেখানো হয় না।").apply {
            gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.sm, bottom = Space.md)
        })

        // ৮) নিজের প্রকাশনার বিজ্ঞাপন কার্ড — লেবেলসহ একটিই, আলাদা ব্লক নয়
        vis.firstOrNull { it.own }?.let { own ->
            val ad = u.vbox(Space.lg).apply {
                background = u.cardBackground(t.tertiaryContainer, Shape.lg, t.outlineVariant, t.tertiary)
                u.applySoftShadow(this, 2f)
                isClickable = true; isFocusable = true
                layoutParams = u.lp(top = Space.md, bottom = Space.md)
                setOnClickListener { openArticle(own.id) }
                u.addPressFeedback(this)
            }
            val adHead = u.hbox()
            adHead.addView(u.infoChip("বিজ্ঞাপন", t.tertiary, Color.WHITE))
            adHead.addView(u.bodySmall("নিজের প্রকাশনা · ${own.sourceName}"))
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
            head.addView(u.bodySmall("${formatTime(cl.firstAt)} থেকে"))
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
        col.addView(chipScroll(listOf("সব") + CATEGORIES, { it == latestCat }) { latestCat = it; render() })
        col.addView(u.labelMedium("পত্রিকা", t.primary).apply { layoutParams = u.lp(top = Space.sm, bottom = Space.sm) })
        val sourceNames = listOf("সব") + feed.sources.filter { it.enabled }.map { it.name }
        col.addView(chipScroll(sourceNames, { it == latestSource }) { latestSource = it; render() })
        var list = visible()
        if (latestCat != "সব") list = list.filter { it.category == latestCat }
        if (latestSource != "সব") list = list.filter { it.sourceName == latestSource }
        col.addView(u.bodySmall("${bnNum(list.size)}টি খবর").apply { layoutParams = u.lp(top = Space.md, bottom = Space.md) })
        if (list.isEmpty()) col.addView(u.emptyState("sort", "এই filter-এ কোনো খবর নেই",
            "অন্য বিভাগ বা পত্রিকা বাছাই করে দেখুন।", "filter মুছুন") {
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
            val count = vis.count { it.category == cat }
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
            if (followed) iconRow.addView(u.infoChip("follow", t.tertiaryContainer, t.tertiary).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(Space.sm) }
            })
            cell.addView(iconRow)
            cell.addView(u.titleSmall(cat).apply { layoutParams = u.lp(top = Space.md) })
            cell.addView(u.bodySmall("${bnNum(count)}টি খবর"))
            row.addView(cell); n++
        }
        if (n > 0) {
            row.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
            col.addView(row)
        }

        col.addView(u.sectionHead("জেলা (৬৪)"))
        col.addView(u.bodyMedium("জেলায় চাপ দিলে follow হবে; জেলার খবর হোমে ও drawer-এ আসবে।", t.onSurfaceVariant)
            .apply { layoutParams = u.lp(bottom = Space.md) })
        col.addView(chipFlow(DISTRICTS64, { it in prefs.followDistricts }) { d ->
            val set = prefs.followDistricts
            val added = if (d in set) { set.remove(d); false } else { set.add(d); true }
            prefs.followDistricts = set; render()
            snackbar(if (added) "$d follow করা হয়েছে" else "$d follow বাদ দেওয়া হয়েছে")
        })

        col.addView(u.sectionHead("পত্রিকা", "follow / block") { go(Screen.SourcesManage) })
        feed.sources.filter { it.enabled }.forEach { s ->
            val r = u.hbox().apply {
                minimumHeight = dp(64)
                setPadding(dp(Space.lg), dp(Space.md), dp(Space.md), dp(Space.md))
                background = u.cardBackground(t.surface, Shape.lg, t.outlineVariant, t.primary)
                u.applySoftShadow(this, 2f)
                u.addPressFeedback(this)
                isClickable = true; isFocusable = true
                layoutParams = u.lp(bottom = Space.sm)
                setOnClickListener { go(Screen.ListPage(s.name, "source", s.id)) }
            }
            r.addView(u.text(s.name.take(1), Type.titleMedium, t.onPrimary, android.graphics.Typeface.BOLD).apply {
                gravity = Gravity.CENTER
                background = u.circle(u.sourceAccent(s.id))
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(Space.md) }
            })
            val texts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
            texts.addView(u.titleSmall(s.name + if (s.type == "own") " (নিজের)" else ""))
            texts.addView(u.bodySmall("${bnNum(vis.count { it.sourceId == s.id })}টি খবর"))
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
        val saved = prefs.bookmarks.mapNotNull { id ->
            story(id) ?: prefs.snapshot(id)?.let { snap ->
                runCatching { FeedParser.parse("{\"stories\":[" + snap + "]}").stories.firstOrNull() }.getOrNull()
            }
        }.sortedByDescending { it.epochMs }
        if (saved.isEmpty()) col.addView(u.emptyState("bookmark", "কোনো খবর সংরক্ষিত নেই",
            "খবরের কার্ডে bookmark আইকনে চাপ দিলে এখানে জমবে।", "হোমে যান") { goTab("home") })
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
            "যে খবর পড়বে, তা এখানে ইতিহাসে থাকবে।"))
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
        val presets = u.hbox()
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
        listOf(Triple("light", "sun", "লাইট"), Triple("dark", "moon", "ডার্ক"), Triple("sepia", "contrast", "সেপিয়া"))
            .forEach { (key, icon, label) ->
                col.addView(sheetOption(icon, label, "", prefs.theme == key) {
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
                prefs.userName.take(1), Type.titleLarge, t.onPrimary, android.graphics.Typeface.BOLD
            ).apply {
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            }) else addView(u.icon("person", t.onPrimary, 30).apply {
                layoutParams = FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER)
            })
        })
        val pTexts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
        pTexts.addView(u.titleLarge(
            if (prefs.userName.isNotEmpty()) prefs.userName else "Guest পাঠক", t.onPrimaryContainer))
        if (prefs.userEmail.isNotEmpty()) pTexts.addView(u.bodyMedium(
            prefs.userEmail, t.onPrimaryContainer))
        pTexts.addView(u.bodyMedium(
            "Follow: ${bnNum(prefs.followDistricts.size)} জেলা · ${bnNum(prefs.followTopics.size)} বিষয় · ${bnNum(prefs.followSources.size)} পত্রিকা",
            t.onPrimaryContainer))
        pRow.addView(pTexts)
        profile.addView(pRow)
        if (prefs.userName.isEmpty()) profile.addView(u.filledButton("Google দিয়ে login", "person") { googleLogin() }
            .apply { layoutParams = u.lp(top = Space.lg) })
        else profile.addView(u.outlinedButton("Logout", "logout") {
            auth.signOut(); prefs.userName = ""; prefs.userEmail = ""; prefs.firebaseUid = ""
            render(); snackbar("Logout হয়েছে")
        }.apply { layoutParams = u.lp(top = Space.lg) })
        col.addView(profile)

        col.addView(u.sectionHead("পড়ার সেটিংস"))
        val themeRow = u.hbox().apply { layoutParams = u.lp(bottom = Space.md) }
        listOf(Triple("light", "sun", "লাইট"), Triple("dark", "moon", "ডার্ক"), Triple("sepia", "contrast", "সেপিয়া"))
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
                        .apply { if (idx < 2) marginEnd = dp(Space.sm) }
                    setOnClickListener { prefs.theme = key; render() }
                }
                cell.addView(u.icon(icon, if (on) t.onPrimaryContainer else t.onSurfaceVariant, 26).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(Space.sm)
                    }
                })
                cell.addView(u.labelLarge(label, if (on) t.onPrimaryContainer else t.onSurface).apply {
                    gravity = Gravity.CENTER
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
            onChange = { checked ->
                prefs.imagesOn = checked
                render()
                snackbar(if (checked) "ছবি চালু — এখন থাম্বনাইল লোড হবে" else "ছবি বন্ধ — খবর শুধু লেখায় দ্রুত লোড হবে")
            }
        }
        col.addView(settingsGroup(listOf(
            settingRow("image", "ছবি দেখান",
                if (prefs.imagesOn) "চালু: খবরের কার্ডে থাম্বনাইল লোড হয়"
                else "বন্ধ (default): থাম্বনাইল লোড হয় না, খবর শুধু লেখায় দ্রুত আসে", imgSwitch),
            settingRow("clock", "অটো হালনাগাদ",
                "অ্যাপ খোলা থাকলে ${RefreshLogic.label(prefs.refreshMinutes)} পরপর নতুন খবর দেখা হবে",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { refreshIntervalSheet() }
        )))

        col.addView(u.sectionHead("পছন্দ ও নিয়ন্ত্রণ"))
        col.addView(settingsGroup(listOf(
            settingRow("newspaper", "পত্রিকা follow / block", "কোন পত্রিকা দেখবে, কোনটা নয়",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { go(Screen.SourcesManage) },
            settingRow("key", "Keyword block", "শব্দ থাকা খবর লুকিয়ে রাখুন",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { go(Screen.KeywordsManage) },
            settingRow("location", "জেলা ও বিষয় বাছাই", "বিভাগ পাতা থেকে বদলান",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { goTab("cats") },
            settingRow("refresh", "Onboarding আবার দেখুন", "প্রথমবারের বাছাই আবার করুন",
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
            settingRow("info", "অ্যাপ সম্পর্কে ও privacy", "কীভাবে খবর আসে, তথ্য কোথায় থাকে",
                ui.icon("chevron", t.onSurfaceVariant, 22)) { go(Screen.About) }
        )))
        col.addView(u.bodySmall("খবরপাতা · সংস্করণ ${BuildConfig.VERSION_NAME}\nবাইরের খবরের headline, summary, source ও মূল লিংক দেখানো হয়; পুরো লেখা মূল পত্রিকায়।").apply {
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
        bar.addView(u.iconButton("close", t.onSurfaceVariant, null, "মুছুন") {
            input.setText("")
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
            if (results.isEmpty()) resultsBox.addView(u.emptyState("search", "কিছু পাওয়া যায়নি",
                "অন্য শব্দ দিয়ে চেষ্টা করো।"))
            else results.forEach { resultsBox.addView(storyCard(it)) }
        }
        col.addView(searchBar("খবর, পত্রিকা, জেলা বা বিষয় লিখুন", searchQuery) { q ->
            searchQuery = q; fillResults()
            if (q.trim().length >= 2) {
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
                val followBtn = if (on) u.tonalButton("বিষয় follow করা আছে — বাদ দিন", "check") {
                    val set = prefs.followTopics; set.remove(screen.key)
                    prefs.followTopics = set; render(); snackbar("follow বাদ দেওয়া হয়েছে")
                } else u.filledButton("বিষয় follow করুন", "plus") {
                    val set = prefs.followTopics; set.add(screen.key)
                    prefs.followTopics = set; render(); snackbar("বিষয় follow করা হয়েছে")
                }
                col.addView(followBtn.apply { layoutParams = u.lp(bottom = Space.lg) })
            }
            "district" -> {
                val on = screen.key in prefs.followDistricts
                val followBtn = if (on) u.tonalButton("জেলা follow করা আছে — বাদ দিন", "check") {
                    val set = prefs.followDistricts; set.remove(screen.key)
                    prefs.followDistricts = set; render(); snackbar("follow বাদ দেওয়া হয়েছে")
                } else u.filledButton("জেলা follow করুন", "location") {
                    val set = prefs.followDistricts; set.add(screen.key)
                    prefs.followDistricts = set; render(); snackbar("জেলা follow করা হয়েছে")
                }
                col.addView(followBtn.apply { layoutParams = u.lp(bottom = Space.lg) })
            }
            "source" -> {
                val on = screen.key in prefs.followSources
                val blocked = screen.key in prefs.blockedSources
                val row = u.hbox().apply { layoutParams = u.lp(bottom = Space.lg) }
                val followBtn = if (on) u.tonalButton("follow করা আছে", "check") {
                    val set = prefs.followSources; set.remove(screen.key)
                    prefs.followSources = set; render()
                } else u.filledButton("follow করুন", "plus") {
                    val set = prefs.followSources; set.add(screen.key)
                    prefs.followSources = set
                    val bs = prefs.blockedSources; bs.remove(screen.key); prefs.blockedSources = bs
                    render()
                }
                row.addView(followBtn.apply { layoutParams = u.lp(w = 0, weight = 1f, end = Space.sm) })
                row.addView(u.outlinedButton(if (blocked) "block তুলুন" else "block করুন", "block") {
                    val set = prefs.blockedSources; if (blocked) set.remove(screen.key) else set.add(screen.key)
                    prefs.blockedSources = set
                    if (!blocked) { val fs = prefs.followSources; fs.remove(screen.key); prefs.followSources = fs }
                    render()
                    snackbar(if (blocked) "Block তোলা হয়েছে" else "পত্রিকা block করা হয়েছে")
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
        if (list.isEmpty()) col.addView(u.emptyState("newspaper", "এখানে এখনো খবর নেই",
            "নতুন খবর এলে এখানে দেখাবে।"))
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
        card.addView(u.bodySmall("যন্ত্রে তৈরি সামারি — মূল খবর পড়ে যাচাই করুন।", t.onPrimaryContainer)
            .apply { layoutParams = u.lp(top = Space.md) })
        return card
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
        col.addView(u.bodySmall(formatTime(st.publishedAt)).apply { layoutParams = u.lp(top = Space.sm, bottom = Space.lg) })
        st.autoSummary?.let { col.addView(autoSummaryCard(it)) }
        if (prefs.imagesOn && st.imageUrl.isNotEmpty()) col.addView(imageBox(st, 220))

        if (st.own) {
            // Native reader — নিজের সাইটের পুরো লেখা; home feed-এ body থাকে না,
            // তাই /api/story/:id থেকে টেনে আনা হয় (একবারই)।
            if (st.bodyText.isEmpty()) {
                val key = "story:" + st.id
                if (key !in fetchedKeys) {
                    fetchedKeys += key
                    thread {
                        val full = Api.fetchStory(st.id)
                        if (full != null && full.bodyText.isNotEmpty()) runOnUiThread {
                            mergeStories(listOf(full))
                            val cur = stack.lastOrNull()
                            if (cur is Screen.Article && cur.storyId == st.id) render()
                        }
                    }
                }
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
            if (st.summary.isNotEmpty()) {
                val box = u.vbox().apply {
                    background = u.shape(t.surfaceContainerLow, Shape.lg, t.outlineVariant)
                    setPadding(dp(Space.xl), dp(Space.xl), dp(Space.xl), dp(Space.xl))
                    layoutParams = u.lp(bottom = Space.lg)
                }
                box.addView(u.labelMedium("পত্রিকার সংক্ষেপ", t.primary))
                box.addView(u.bodyLarge(st.summary).apply { layoutParams = u.lp(top = Space.sm) })
                col.addView(box)
            } else {
                col.addView(u.bodyMedium("এই পত্রিকার feed-এ summary পাওয়া যায়নি। পুরো খবর মূল পত্রিকায় পড়ুন।",
                    t.onSurfaceVariant).apply { layoutParams = u.lp(bottom = Space.lg) })
            }
            col.addView(u.filledButton("পুরো খবর পড়ুন", "newspaper") { openInApp(st.url, st.sourceName) })
            col.addView(u.bodySmall("মূল পত্রিকার আসল পাতা অ্যাপের ভিতরেই খুলবে — যেমন আছে তেমন, বিজ্ঞাপনসহ। খবরপাতা মূল প্রকাশক নয়; headline ও summary মূল পত্রিকার, কৃতিত্বসহ।").apply {
                gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.md)
            })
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
            snackbar(if (added) "সংরক্ষিত হয়েছে" else "সংরক্ষণ থেকে সরানো হয়েছে")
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
            col.addView(u.emptyState("compare", "তুলনার খবর পাওয়া যায়নি", "এই cluster আর নেই।",
                "হোমে যান") { goTab("home") })
            return col
        }
        val visIds = visible().map { it.id }.toSet()
        val items = NewsLogic.clusterStories(feed, cluster, visIds)
        col.addView(u.labelMedium("একই খবর, সব পত্রিকা", t.primary))
        col.addView(u.headlineMedium(cluster.title).apply { layoutParams = u.lp(top = Space.sm) })
        col.addView(u.bodyMedium(
            "${bnNum(items.size)}টি পত্রিকা খবরটি দিয়েছে · প্রথম ${formatTime(cluster.firstAt)} · সর্বশেষ ${formatTime(cluster.latestAt)}",
            t.onSurfaceVariant
        ).apply { layoutParams = u.lp(top = Space.sm, bottom = Space.md) })
        cluster.autoSummary?.let { col.addView(autoSummaryCard(it)) }

        val sortRow = u.hbox()
        sortRow.addView(u.filterChip("সময় অনুযায়ী", compareSort == "time") { compareSort = "time"; render() })
        sortRow.addView(u.filterChip("Follow করা আগে", compareSort == "follow") { compareSort = "follow"; render() })
        sortRow.addView(u.textButton("সাজানো", "sort") {
            val sheetCol = ui.vbox()
            sheetCol.addView(sheetOption("clock", "সময় অনুযায়ী", "আগে প্রকাশিত আগে", compareSort == "time") {
                compareSort = "time"; closeSheet(); render()
            })
            sheetCol.addView(sheetOption("plus", "Follow করা আগে", "follow করা পত্রিকা ওপরে", compareSort == "follow") {
                compareSort = "follow"; closeSheet(); render()
            })
            showSheet("তুলনা সাজানো", sheetCol)
        })
        col.addView(sortRow)

        col.addView(u.sectionHead("Timeline"))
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
            texts.addView(u.bodySmall(formatTime(st.publishedAt)))
            row.addView(texts)
            timeline.addView(row)
        }
        col.addView(timeline)

        col.addView(u.sectionHead("প্রতিটি পত্রিকা কী লিখেছে"))
        NewsLogic.sortCompare(items, compareSort, prefs.followSources).forEach { st ->
            val card = u.outlinedCard().apply { layoutParams = u.lp(bottom = Space.md) }
            val meta = u.hbox()
            meta.addView(u.sourceChip(st.sourceName, st.sourceId))
            meta.addView(u.bodySmall(formatTime(st.publishedAt)))
            card.addView(meta)
            card.addView(u.titleMedium(st.title).apply { layoutParams = u.lp(top = Space.md) })
            if (st.summary.isNotEmpty()) card.addView(u.bodyMedium(st.summary, t.onSurfaceVariant)
                .apply { layoutParams = u.lp(top = Space.sm) })
            else card.addView(u.bodyMedium("এই পত্রিকার feed-এ summary পাওয়া যায়নি — বানানো summary বসানো হয়নি।",
                t.onSurfaceVariant).apply { layoutParams = u.lp(top = Space.sm) })
            val unique = NewsLogic.uniqueWords(st, items.filter { it.id != st.id })
            if (unique.isNotEmpty()) {
                card.addView(u.infoChip("শুধু এই headline-এ: ${unique.joinToString(", ")}",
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
            if (common.isEmpty()) "সব headline-এ হুবহু মিলে যাওয়া শব্দ পাওয়া যায়নি।"
            else "সব পত্রিকার headline-এই আছে: ${common.joinToString(", ")}",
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
        box.addView(u.bodySmall("এই মিল/পার্থক্য headline-এর শব্দ মিলিয়ে যন্ত্রে তৈরি — সম্পাদকীয় মন্তব্য নয়।",
            t.onPrimaryContainer).apply { layoutParams = u.lp(top = Space.md) })
        col.addView(box)
        return col
    }

    // ---------- Manage / About ----------
    fun sourcesManageView(): LinearLayout {
        val u = ui
        val col = pageCol()
        col.addView(u.headlineMedium("পত্রিকা follow / block").apply { layoutParams = u.lp(bottom = Space.sm) })
        col.addView(u.bodyMedium("Block করা পত্রিকার খবর কোথাও দেখাবে না।", t.onSurfaceVariant)
            .apply { layoutParams = u.lp(bottom = Space.lg) })
        feed.sources.filter { it.enabled }.forEach { s ->
            val card = u.outlinedCard().apply { layoutParams = u.lp(bottom = Space.md) }
            val head = u.hbox()
            head.addView(u.text(s.name.take(1), Type.titleMedium, t.onPrimary, android.graphics.Typeface.BOLD).apply {
                gravity = Gravity.CENTER
                background = u.circle(u.sourceAccent(s.id))
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(Space.md) }
            })
            val texts = u.vbox().apply { layoutParams = u.lp(w = 0, weight = 1f) }
            texts.addView(u.titleSmall(s.name + if (s.type == "own") " (নিজের)" else ""))
            texts.addView(u.bodySmall(when {
                s.id in prefs.blockedSources -> "block করা"
                s.id in prefs.followSources -> "follow করা"
                else -> "সাধারণ"
            }))
            head.addView(texts)
            card.addView(head)
            val row = u.hbox().apply { layoutParams = u.lp(top = Space.md) }
            val followed = s.id in prefs.followSources
            val blocked = s.id in prefs.blockedSources
            row.addView(u.filterChip(if (followed) "Follow করা" else "Follow", followed) {
                val set = prefs.followSources; if (followed) set.remove(s.id) else set.add(s.id)
                prefs.followSources = set; render()
            })
            row.addView(u.filterChip(if (blocked) "Block করা" else "Block", blocked) {
                val set = prefs.blockedSources; if (blocked) set.remove(s.id) else set.add(s.id)
                prefs.blockedSources = set; render()
                snackbar(if (blocked) "${s.name} block তোলা হয়েছে" else "${s.name} block করা হয়েছে")
            })
            row.addView(u.textButton("খবর দেখুন", "chevron") { go(Screen.ListPage(s.name, "source", s.id)) })
            card.addView(row)
            col.addView(card)
        }
        return col
    }

    fun keywordsView(): LinearLayout {
        val u = ui
        val col = pageCol()
        col.addView(u.headlineMedium("Keyword block").apply { layoutParams = u.lp(bottom = Space.sm) })
        col.addView(u.bodyMedium("এই শব্দ থাকা খবর দেখাবে না।", t.onSurfaceVariant)
            .apply { layoutParams = u.lp(bottom = Space.lg) })
        var typed = ""
        val row = u.hbox()
        row.addView(searchBar("শব্দ লিখুন", "") { typed = it }.apply {
            layoutParams = u.lp(w = 0, weight = 1f, end = Space.sm)
        })
        row.addView(u.filledButton("যোগ করুন", "plus") {
            val kw = typed.trim()
            if (kw.length < 3) snackbar("অন্তত ৩ অক্ষরের শব্দ লিখুন — ছোট শব্দে সব খবর আটকে যাবে") else {
                val set = prefs.blockedKeywords; set.add(kw); prefs.blockedKeywords = set; render()
                snackbar("‘$kw’ block করা হয়েছে")
            }
        })
        col.addView(row)
        if (prefs.blockedKeywords.isEmpty()) {
            col.addView(u.emptyState("key", "কোনো keyword block করা নেই",
                "যে শব্দের খবর দেখতে চাও না, তা ওপরে লিখে যোগ করো।"))
        } else {
            col.addView(u.sectionHead("Block করা শব্দ"))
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
                "খবরপাতা বাংলাদেশের গুরুত্বপূর্ণ বাংলা খবর এক জায়গায় আনে — জেলা, বিষয় ও পছন্দের পত্রিকা অনুযায়ী সাজিয়ে। আমরা মূল প্রকাশক নই। বাইরের পত্রিকার ক্ষেত্রে headline, সংক্ষিপ্ত summary, পত্রিকার নাম, সময় ও মূল খবরের লিংক দেখানো হয়। পুরো খবর মূল পত্রিকার আসল পাতায়, অ্যাপের ভিতরেই অপরিবর্তিতভাবে পড়া যায়।"),
            Triple("text", "নিজের তিন সাইট",
                "দরকারপাতা, প্রত্নালাপ ও আমদানি রপ্তানির লেখা অ্যাপের native reader-এ পুরো পড়া যায়।"),
            Triple("info", "Privacy",
                "Follow, block, bookmark ও পড়ার ইতিহাস এই ফোনেই সংরক্ষিত থাকে। Google login করলে শুধু নাম ও email প্রোফাইলের জন্য ব্যবহার হয়।"),
            Triple("refresh", "অটো আপডেট",
                "অ্যাপ খোলা থাকলে সেটিংসের বিরতি অনুযায়ী নতুন খবর নিজে থেকে আসে; ওপর থেকে টেনেও হালনাগাদ করা যায়। নতুন সংস্করণ এলে অ্যাপের ভিতরেই জানানো হয় ও download করে install করা যায়। ছবি default বন্ধ থাকে — সেটিংসে চালু করলেই থাম্বনাইল লোড হয়।"),
            Triple("block", "Copyright / takedown",
                "কোনো প্রকাশক আপত্তি জানালে সেই source সঙ্গে সঙ্গে বন্ধ করা হবে। অভিযোগ খবরের পাতা থেকে জানানো যায়।")
        )
        sections.forEach { (icon, title, body) ->
            val card = u.filledCard().apply { layoutParams = u.lp(bottom = Space.md) }
            val head = u.hbox()
            head.addView(u.icon(icon, t.primary, 24).apply {
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(Space.md) }
            })
            head.addView(u.titleMedium(title))
            card.addView(head)
            card.addView(u.bodyMedium(body, t.onSurfaceVariant).apply { layoutParams = u.lp(top = Space.sm) })
            col.addView(card)
        }
        col.addView(u.bodySmall("সংস্করণ: ${BuildConfig.VERSION_NAME} (${bnNum(BuildConfig.VERSION_CODE)}) · ফন্ট: Bornomala").apply {
            gravity = Gravity.CENTER; layoutParams = u.lp(top = Space.md, bottom = Space.md)
        })
        return col
    }

    // ---------- In-app browser ----------
    fun domainOf(url: String): String = try {
        Uri.parse(url).host ?: url
    } catch (e: Exception) { url }

    fun browserBar(screen: Screen.Browser): LinearLayout {
        val u = ui
        val wrap = u.vbox().apply { setBackgroundColor(t.surface) }
        val bar = u.hbox().apply {
            setPadding(dp(Space.sm), dp(Space.sm), dp(Space.sm), dp(Space.sm))
            minimumHeight = dp(64)
        }
        bar.addView(u.iconButton("back", t.onSurface, null, "পেছনে") { back() })
        val titles = u.vbox().apply {
            layoutParams = u.lp(w = 0, weight = 1f)
            setPadding(dp(Space.sm), 0, 0, 0)
        }
        titles.addView(u.titleMedium(screen.sourceName).apply { maxLines = 1 })
        titles.addView(u.bodySmall(domainOf(webView?.url ?: screen.url)).apply { maxLines = 1 })
        bar.addView(titles)
        bar.addView(u.iconButton("refresh", t.onSurfaceVariant, null, "আবার load করুন") { webView?.reload() })
        bar.addView(u.iconButton("share", t.onSurfaceVariant, null, "শেয়ার করুন") {
            val current = webView?.url ?: screen.url
            shareText(screen.sourceName, "${screen.sourceName}\n$current")
        })
        bar.addView(u.iconButton("external", t.onSurfaceVariant, null, "ব্রাউজারে খুলুন") {
            openExternal(webView?.url ?: screen.url)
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

    fun browserView(screen: Screen.Browser): FrameLayout {
        val u = ui
        val container = FrameLayout(this).apply { setBackgroundColor(t.background) }
        val errorBox = u.vbox().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(Space.xxl), dp(Space.xxxl), dp(Space.xxl), dp(Space.xxxl))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            )
        }
        val wv = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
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
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    val bar = root.findViewWithTag<ProgressBar>("browserProgress")
                    if (bar != null) {
                        bar.progress = newProgress
                        bar.visibility = if (newProgress >= 100) View.INVISIBLE else View.VISIBLE
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url?.toString() ?: return true
                    val scheme = request.url.scheme?.lowercase() ?: ""
                    return when (scheme) {
                        "http", "https" -> false // WebView-তেই খুলবে
                        "tel", "mailto", "sms", "smsto", "geo", "market", "intent", "whatsapp" -> {
                            try {
                                val intent = if (scheme == "intent") Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                                             else Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                startActivity(intent)
                            } catch (e: Exception) {
                                snackbar("এই link খোলার অ্যাপ পাওয়া যায়নি")
                            }
                            true
                        }
                        else -> true // file/content/javascript/data ইত্যাদি আটকানো
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    errorBox.visibility = View.GONE
                    view?.visibility = View.VISIBLE
                }

                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        view?.visibility = View.INVISIBLE
                        errorBox.removeAllViews()
                        errorBox.addView(u.emptyState("globe", "পাতাটি load হয়নি",
                            "নেটওয়ার্ক বা পত্রিকার সাইটে সমস্যা হতে পারে। আবার চেষ্টা করুন, অথবা ব্রাউজারে খুলুন।"))
                        errorBox.addView(u.filledButton("আবার চেষ্টা করুন", "refresh") {
                            errorBox.visibility = View.GONE
                            view?.visibility = View.VISIBLE
                            view?.reload()
                        }.apply { layoutParams = u.lp(top = Space.md) })
                        errorBox.addView(u.outlinedButton("ব্রাউজারে খুলুন", "external") {
                            openExternal(view?.url ?: screen.url)
                        }.apply { layoutParams = u.lp(top = Space.sm) })
                        errorBox.visibility = View.VISIBLE
                    }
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
