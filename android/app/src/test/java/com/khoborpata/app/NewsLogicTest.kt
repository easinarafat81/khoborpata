package com.khoborpata.app

import org.junit.Assert.*
import org.junit.Test

class NewsLogicTest {
    private val json = """
    {"generatedAt":"2026-12-29T08:45:00+06:00","configVersion":1,
     "sources":[{"id":"a","name":"পত্রিকা ক","type":"external","enabled":true},
                {"id":"b","name":"পত্রিকা খ","type":"external","enabled":true},
                {"id":"off","name":"বন্ধ","type":"external","enabled":false}],
     "stories":[
       {"id":"1","sourceId":"a","sourceName":"পত্রিকা ক","title":"ঘন কুয়াশায় ফেরি বন্ধ","summary":"","imageUrl":"","url":"https://example.com/1","publishedAt":"2026-12-29T07:58:00+06:00","category":"জাতীয়","district":"রাজবাড়ী","own":false,"bodyText":""},
       {"id":"2","sourceId":"b","sourceName":"পত্রিকা খ","title":"কুয়াশার কারণে ফেরি বন্ধ","summary":"সংক্ষেপ","imageUrl":"","url":"https://example.com/2","publishedAt":"2026-12-29T08:22:00+06:00","category":"জাতীয়","district":"রাজবাড়ী","own":false,"bodyText":""},
       {"id":"3","sourceId":"off","sourceName":"বন্ধ","title":"বন্ধ source-এর খবর","summary":"","imageUrl":"","url":"","publishedAt":"2026-12-29T09:00:00+06:00","category":"খেলা","district":"","own":false,"bodyText":""},
       {"id":"4","sourceId":"a","sourceName":"পত্রিকা ক","title":"ক্রিকেটে জয়","summary":"","imageUrl":"","url":"","publishedAt":"2026-12-29T08:30:00+06:00","category":"খেলা","district":"ঢাকা","own":false,"bodyText":""}],
     "clusters":[{"id":"cl1","title":"ফেরি বন্ধ","storyIds":["1","2"],"firstAt":"2026-12-29T07:58:00+06:00","latestAt":"2026-12-29T08:22:00+06:00"}]}
    """.trimIndent()

    @Test fun parseFeed() {
        val feed = FeedParser.parse(json)
        assertEquals(3, feed.sources.size)
        assertEquals(4, feed.stories.size)
        assertEquals(1, feed.clusters.size)
        assertEquals("পত্রিকা ক", feed.stories[0].sourceName)
        assertTrue(feed.stories[1].epochMs > feed.stories[0].epochMs)
    }

    @Test fun visibleExcludesDisabledBlockedSourceAndKeyword() {
        val feed = FeedParser.parse(json)
        assertEquals(listOf("4", "2", "1"), NewsLogic.visible(feed, emptySet(), emptySet()).map { it.id })
        assertEquals(listOf("4", "1"), NewsLogic.visible(feed, setOf("b"), emptySet()).map { it.id })
        assertEquals(listOf("4"), NewsLogic.visible(feed, emptySet(), setOf("ফেরি")).map { it.id })
    }

    @Test fun clusterStoriesSortedByTime() {
        val feed = FeedParser.parse(json)
        val items = NewsLogic.clusterStories(feed, feed.clusters[0], setOf("1", "2", "4"))
        assertEquals(listOf("1", "2"), items.map { it.id })
        assertEquals("cl1", NewsLogic.clusterForStory(feed, "2")?.id)
        assertNull(NewsLogic.clusterForStory(feed, "4"))
    }

    @Test fun compareSortAndWordDiff() {
        val feed = FeedParser.parse(json)
        val items = NewsLogic.clusterStories(feed, feed.clusters[0], setOf("1", "2"))
        assertEquals(listOf("2", "1"), NewsLogic.sortCompare(items, "follow", setOf("b")).map { it.id })
        assertEquals(listOf("1", "2"), NewsLogic.sortCompare(items, "time", setOf("b")).map { it.id })
        val common = NewsLogic.commonWords(items)
        assertTrue("ফেরি" in common && "বন্ধ" in common)
        assertTrue("ঘন" in NewsLogic.uniqueWords(items[0], listOf(items[1])))
    }

    @Test fun forYouAndSearch() {
        val feed = FeedParser.parse(json)
        val vis = NewsLogic.visible(feed, emptySet(), emptySet())
        val ranked = NewsLogic.forYou(vis, setOf("খেলা"), setOf("ঢাকা"), emptySet())
        assertEquals("4", ranked.first().id)
        assertEquals(2, NewsLogic.search(vis, "ফেরি").size)
        assertEquals(1, NewsLogic.search(vis, "পত্রিকা খ").size)
        assertEquals(64, DISTRICTS64.size)
        assertEquals(15, CATEGORIES.size)
    }
}

class UpdateAndRefreshTest {
    @Test fun parseUpdateManifestFull() {
        val m = AppUpdateLogic.parse(
            """{"versionCode":3,"versionName":"1.2.0","apkUrl":"https://example.com/k.apk","notes":"নতুন সুবিধা","mandatory":true}""")
        assertNotNull(m)
        assertEquals(3, m!!.versionCode)
        assertEquals("1.2.0", m.versionName)
        assertTrue(m.mandatory)
        assertTrue(AppUpdateLogic.isNewer(m, 2, "1.1.0"))
        assertFalse(AppUpdateLogic.isNewer(m, 3, "1.2.0"))
        assertFalse(AppUpdateLogic.isNewer(m, 4, "1.3.0"))
    }

    @Test fun parseUpdateManifestFlexible() {
        // versionCode string, notes array, mandatory string, downloadUrl বিকল্প key
        val m = AppUpdateLogic.parse(
            """{"versionCode":"5","versionName":"2.0","downloadUrl":"https://example.com/a.apk","notes":["ক","খ"],"mandatory":"yes"}""")
        assertNotNull(m)
        assertEquals(5, m!!.versionCode)
        assertTrue(m.notes.contains("ক") && m.notes.contains("খ"))
        assertTrue(m.mandatory)
    }

    @Test fun parseUpdateManifestRejectsBad() {
        assertNull(AppUpdateLogic.parse("not json"))
        assertNull(AppUpdateLogic.parse("""{"versionCode":9}""")) // apkUrl নেই
        assertNull(AppUpdateLogic.parse("""{"versionCode":9,"apkUrl":"http://example.com/a.apk"}""")) // https নয়
        assertNull(AppUpdateLogic.parse("""{"apkUrl":"https://example.com/a.apk"}""")) // version নেই
    }

    @Test fun versionNameCompare() {
        assertTrue(AppUpdateLogic.compareVersionNames("1.10.0", "1.9.9") > 0)
        assertTrue(AppUpdateLogic.compareVersionNames("1.1.0", "1.1.0-mvp") == 0)
        assertTrue(AppUpdateLogic.compareVersionNames("2.0", "1.9.9") > 0)
        val m = AppUpdateManifest(0, "1.2.0", "https://example.com/a.apk", "", false)
        assertTrue(AppUpdateLogic.isNewer(m, 2, "1.1.0"))
        assertFalse(AppUpdateLogic.isNewer(m, 2, "1.2.0"))
    }

    @Test fun refreshIntervalLogic() {
        assertEquals(5 * 60_000L, RefreshLogic.nextDelayMs(5))
        assertEquals(15 * 60_000L, RefreshLogic.nextDelayMs(15))
        assertEquals(30 * 60_000L, RefreshLogic.nextDelayMs(30))
        assertEquals(-1L, RefreshLogic.nextDelayMs(0))
        assertEquals(15, RefreshLogic.sanitize(7))
        assertEquals(0, RefreshLogic.sanitize(0))
        assertEquals("বন্ধ", RefreshLogic.label(0))
        assertEquals("১৫ মিনিট", RefreshLogic.label(15))
    }

    @Test fun newStoryPillLogic() {
        val feed = FeedParser.parse(
            """{"generatedAt":"","configVersion":2,"sources":[],"stories":[
              {"id":"1","sourceId":"a","sourceName":"ক","title":"t","summary":"","imageUrl":"","url":"","publishedAt":"","category":"","district":"","own":false,"bodyText":""},
              {"id":"9","sourceId":"a","sourceName":"ক","title":"t2","summary":"","imageUrl":"","url":"","publishedAt":"","category":"","district":"","own":false,"bodyText":""}],
              "clusters":[]}""")
        assertEquals(1, RefreshLogic.newStoryCount(setOf("1", "2"), feed))
        assertTrue(RefreshLogic.shouldShowPill(setOf("1"), feed, configChanged = false))
        assertFalse(RefreshLogic.shouldShowPill(setOf("1", "9"), feed, configChanged = false))
        assertFalse(RefreshLogic.shouldShowPill(setOf("1"), feed, configChanged = true))
    }

    @Test fun lastUpdatedAndAccent() {
        val now = 1_000_000_000_000L
        assertEquals("এখনো হালনাগাদ হয়নি", lastUpdatedLabel(0, now))
        assertEquals("এইমাত্র হালনাগাদ", lastUpdatedLabel(now - 10_000, now))
        assertEquals("৫ মিনিট আগে হালনাগাদ", lastUpdatedLabel(now - 5 * 60_000, now))
        assertEquals("২ ঘণ্টা আগে হালনাগাদ", lastUpdatedLabel(now - 2 * 3600_000, now))
        val idx = sourceAccentIndex("prothomalo", 6)
        assertTrue(idx in 0..5)
        assertEquals(idx, sourceAccentIndex("prothomalo", 6)) // স্থির
    }

    @Test fun parseCategoryCountsAndSourceHealth() {
        // v1.4.0: home categories[].count (বাংলা key) + sources health;
        // পুরোনো JSON-এ health না থাকলে healthOk=null, itemCount=-1 (অজানা)
        val feed = FeedParser.parse(
            """{"generatedAt":"2026-12-29T10:00:00+06:00","configVersion":3,
              "sources":[
                {"id":"a","name":"ক","type":"rss","own":false,"enabled":true,
                 "health":{"ok":false,"itemCount":0,"error":"HTTP 403","lastSuccessAt":"2026-12-29T08:00:00+06:00"}},
                {"id":"own1","name":"নিজের","type":"own","enabled":true},
                {"id":"old","name":"পুরোনো","type":"rss","enabled":true}],
              "stories":[],
              "categories":[{"id":"national","name":"জাতীয়","count":146},
                            {"id":"trade-customs","name":"আমদানি-রপ্তানি ও কাস্টমস","count":7},
                            {"id":"sports","name":"খেলা","count":0}],
              "clusters":[]}""")
        assertEquals(146, feed.categoryCounts["জাতীয়"])
        assertEquals(7, feed.categoryCounts["আমদানি-রপ্তানি ও কাস্টমস"])
        assertEquals(0, feed.categoryCounts["খেলা"])
        val dead = feed.sources.first { it.id == "a" }
        assertEquals(false, dead.healthOk)
        assertEquals(0, dead.itemCount)
        assertEquals("2026-12-29T08:00:00+06:00", dead.lastSuccessAt)
        assertFalse(dead.own)
        assertTrue(feed.sources.first { it.id == "own1" }.own)
        val old = feed.sources.first { it.id == "old" }
        assertNull(old.healthOk)
        assertEquals(-1, old.itemCount)
        assertEquals("", old.lastSuccessAt)
        // categories না থাকলে খালি map (seed/পুরোনো API)
        assertTrue(FeedParser.parse("""{"stories":[]}""").categoryCounts.isEmpty())
    }

    @Test fun parseStoryWrapperAndBrokenElements() {
        // /api/story/:id-এর {story:{...}} wrapper খুলতে হবে (own body আসবে);
        // ভাঙা element-এ পুরো feed ফেলা নয়, id-ছাড়া খবর বাদ
        val feed = FeedParser.parse(
            """{"story":{"id":"s1","sourceId":"own1","sourceName":"নিজের","title":"লেখা",
              "summary":"","imageUrl":"","url":"","publishedAt":"2026-12-29T09:00:00+06:00",
              "category":"national","district":"","own":true,"bodyText":"পুরো লেখা"},
              "clusterId":"c1","sameEvent":[]}""")
        assertEquals(1, feed.stories.size)
        assertEquals("পুরো লেখা", feed.stories[0].bodyText)
        val mixed = FeedParser.parse(
            """{"sources":[42,{"id":"a","name":"ক","type":"rss","enabled":true}],
              "stories":["ভাঙা",{"id":"","title":"id নেই"},
                {"id":"2","sourceId":"a","sourceName":"ক","title":"ঠিক","summary":"",
                 "imageUrl":"","url":"","publishedAt":"","category":"","district":"",
                 "own":false,"bodyText":""}],
              "clusters":[null]}""")
        assertEquals(1, mixed.sources.size)
        assertEquals(listOf("2"), mixed.stories.map { it.id })
        assertEquals(0, mixed.clusters.size)
    }

    @Test fun formatAndRelativeTimeSafety() {
        val now = parseTime("2026-12-29T14:00:00+06:00")
        assertEquals("সময় জানা নেই", formatTime("ভুল-তারিখ", now))
        assertEquals("সময় জানা নেই", formatTime("", now))
        assertEquals("সময় জানা নেই", relativeTime("not-a-date", now))
        // ভবিষ্যতের তারিখ: আপেক্ষিকে "এইমাত্র", পূর্ণ তারিখে এখনকার সময়ে আটকানো
        assertEquals("এইমাত্র", relativeTime("2027-01-01T00:00:00+06:00", now))
        assertEquals(formatTime("2026-12-29T14:00:00+06:00", now),
            formatTime("2027-01-01T00:00:00+06:00", now))
        assertEquals("৫ মিনিট আগে", relativeTime("2026-12-29T13:55:00+06:00", now))
        assertEquals("২ ঘণ্টা আগে", relativeTime("2026-12-29T12:00:00+06:00", now))
        assertEquals("৩ দিন আগে", relativeTime("2026-12-26T14:00:00+06:00", now))
        assertTrue(formatTime("2026-12-29T13:47:00+06:00", now).contains("দুপুর ১:৪৭"))
        assertTrue(formatTime("2025-06-15T18:30:00+06:00", now).contains("২০২৫"))
        assertTrue(timeLabel("2026-12-29T12:00:00+06:00", now).startsWith("২ ঘণ্টা আগে · "))
    }

    @Test fun forYouFreshnessDecay() {
        val now = parseTime("2026-12-29T14:00:00+06:00")
        fun story(id: String, hoursAgo: Long, district: String) = Story(
            id, "a", "ক", "শিরোনাম $id", "", "", "",
            java.time.Instant.ofEpochMilli(now - hoursAgo * 3_600_000L).toString(),
            "জাতীয়", district, false, "")
        val freshPlain = story("fresh", 0, "ঢাকা")
        val oldFollowed = story("old", 72, "নোয়াখালী")
        val recentFollowed = story("recent", 6, "নোয়াখালী")
        val ranked = NewsLogic.forYou(
            listOf(oldFollowed, freshPlain, recentFollowed),
            emptySet(), setOf("নোয়াখালী"), emptySet(), now)
        // ৬ ঘণ্টার followed সবার ওপরে; টাটকা সাধারণ ৩ দিনের followed-এর ওপরে
        assertEquals(listOf("recent", "fresh", "old"), ranked.map { it.id })
        assertTrue(NewsLogic.scoreAt(freshPlain, emptySet(), setOf("নোয়াখালী"), emptySet(), now) >
            NewsLogic.scoreAt(oldFollowed, emptySet(), setOf("নোয়াখালী"), emptySet(), now))
    }

    @Test fun refreshStatusAndUiStateCodec() {
        val now = 1_000_000_000_000L
        assertTrue(refreshStatusLabel(RefreshStatus(RefreshState.REFRESHING, now - 300_000), now)
            .startsWith("হালনাগাদ হচ্ছে…"))
        assertTrue(refreshStatusLabel(RefreshStatus(RefreshState.SUCCESS, now - 300_000), now)
            .contains("৫ মিনিট আগে"))
        assertTrue(refreshStatusLabel(RefreshStatus(RefreshState.OFFLINE, now - 3600_000), now)
            .startsWith("অফলাইন — সংরক্ষিত খবর"))
        assertTrue(refreshStatusLabel(RefreshStatus(RefreshState.IDLE, now - 60_000), now)
            .startsWith("সংরক্ষিত খবর"))
        val state = SavedUiState(
            stack = listOf(
                UiStateCodec.screenToken("tab", "latest"),
                UiStateCodec.screenToken("list", "district:নোয়াখালী", "নোয়াখালী জেলার খবর: সব")),
            tab = "latest", latestCat = "খেলা", searchQuery = "ফেরি",
            scrollPositions = mapOf("latest" to 420))
        val back = UiStateCodec.decode(UiStateCodec.encode(state))!!
        assertEquals(state, back)
        assertEquals("list", UiStateCodec.parseScreenToken(back.stack[1])!!.first)
        assertNull(UiStateCodec.decode("ভাঙা json"))
        assertNull(UiStateCodec.decode(null))
    }

    @Test fun parseOldHomeSchema() {
        // v1.2.0-র bug: /api/home-এ stories ছিল না, latest/ownLatest/breaking ছিল —
        // parser ফাঁকা feed পেয়ে অ্যাপ "অফলাইন" দেখাত। এখন union + dedup।
        val feed = FeedParser.parse(
            """{"configVersion":2,
              "breaking":{"id":"1","sourceId":"a","sourceName":"ক","title":"t1","summary":"","imageUrl":null,"url":"","publishedAt":"2026-12-29T09:00:00+06:00","category":"national","district":null,"own":false,"bodyText":null},
              "latest":[{"id":"1","sourceId":"a","sourceName":"ক","title":"t1","summary":"","imageUrl":null,"url":"","publishedAt":"2026-12-29T09:00:00+06:00","category":"national","district":null,"own":false,"bodyText":null},
                        {"id":"2","sourceId":"b","sourceName":"খ","title":"t2","summary":"","imageUrl":null,"url":"","publishedAt":"2026-12-29T08:00:00+06:00","category":"sports","district":null,"own":false,"bodyText":null}],
              "ownLatest":[{"id":"3","sourceId":"own1","sourceName":"নিজের","title":"t3","summary":"","imageUrl":null,"url":"","publishedAt":"2026-12-29T07:00:00+06:00","category":"national","district":null,"own":true,"bodyText":null}],
              "clusters":[]}""")
        assertEquals(3, feed.stories.size)
        assertEquals(3, feed.sources.size) // sources না থাকলে story থেকে তৈরি
    }
}
