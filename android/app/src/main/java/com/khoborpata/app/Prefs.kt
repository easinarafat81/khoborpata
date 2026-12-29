package com.khoborpata.app

import android.content.Context
import android.content.SharedPreferences

class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("khoborpata", Context.MODE_PRIVATE)

    var onboarded: Boolean get() = sp.getBoolean("onboarded", false); set(v) = sp.edit().putBoolean("onboarded", v).apply()
    /** "light" / "dark" / "sepia" / "system" (ফোনের dark mode অনুসরণ) */
    var theme: String
        get() = sp.getString("theme", "light")!!.takeIf { it in THEMES } ?: "light"
        set(v) = sp.edit().putString("theme", if (v in THEMES) v else "light").apply()
    var fontScale: Float
        get() = sp.getFloat("fontScale", 1.0f).coerceIn(0.85f, 1.4f)
        set(v) = sp.edit().putFloat("fontScale", v.coerceIn(0.85f, 1.4f)).apply()
    /**
     * ছবি default বন্ধ (মালিকের সিদ্ধান্ত): খবর শুধু লেখায় দ্রুত লোড হবে।
     * Migration: পুরোনো সংস্করণে কেউ নিজে switch চালু করে থাকলে সেই স্পষ্ট পছন্দ
     * ("imagesOn" key সংরক্ষিত থাকলে) সম্মান করা হয়; key না থাকলে বন্ধই থাকবে।
     */
    var imagesOn: Boolean get() = sp.getBoolean("imagesOn", false); set(v) = sp.edit().putBoolean("imagesOn", v).apply()
    /** অটো refresh বিরতি (মিনিট): ০ = বন্ধ, ৫/১৫/৩০ */
    var refreshMinutes: Int get() = sp.getInt("refreshMinutes", 15); set(v) = sp.edit().putInt("refreshMinutes", v).apply()
    /** সর্বশেষ সফল feed হালনাগাদের সময় (epoch ms); ০ = এখনো হয়নি */
    var lastFeedAt: Long get() = sp.getLong("lastFeedAt", 0L); set(v) = sp.edit().putLong("lastFeedAt", v).apply()
    /** সর্বশেষ দেখা admin config version — বদলালে admin পরিবর্তন sync হয়েছে বোঝা যায় */
    var configVersion: Int get() = sp.getInt("configVersion", 0); set(v) = sp.edit().putInt("configVersion", v).apply()
    /** নীরব update যাচাইয়ে কোন version-এর dialog দেখানো হয়েছে (বারবার বিরক্তি নয়) */
    var promptedUpdateCode: Int get() = sp.getInt("promptedUpdateCode", 0); set(v) = sp.edit().putInt("promptedUpdateCode", v).apply()
    var userName: String get() = sp.getString("userName", "")!!; set(v) = sp.edit().putString("userName", v).apply()
    var userEmail: String get() = sp.getString("userEmail", "")!!; set(v) = sp.edit().putString("userEmail", v).apply()
    /** Firebase Auth UID; যাচাই সফল হলেই login, তাই সফল login-এ এটি খালি নয় */
    var firebaseUid: String get() = sp.getString("firebaseUid", "")!!; set(v) = sp.edit().putString("firebaseUid", v).apply()
    /** /api/home-এর ETag — If-None-Match দিয়ে 304 হলে পুরো body নামে না (audit ২৬) */
    var homeEtag: String get() = sp.getString("homeEtag", "")!!; set(v) = sp.edit().putString("homeEtag", v).apply()
    /** সর্বশেষ feed-এর generatedAt (খবর তৈরির সময়, fetch-এর সময় নয়) */
    var feedGeneratedAt: String get() = sp.getString("feedGeneratedAt", "")!!; set(v) = sp.edit().putString("feedGeneratedAt", v).apply()
    val feedGeneratedAtMs: Long get() = parseTime(feedGeneratedAt)

    // set getter কপি দেয় — বদলে আবার assign না করলে সংরক্ষণ হবে না
    private fun getSet(key: String): MutableSet<String> =
        sp.getStringSet(key, emptySet())!!.toMutableSet()
    private fun putSet(key: String, value: Set<String>) = sp.edit().putStringSet(key, value).apply()

    var followDistricts: MutableSet<String> get() = getSet("followDistricts"); set(v) = putSet("followDistricts", v)
    var followTopics: MutableSet<String> get() = getSet("followTopics"); set(v) = putSet("followTopics", v)
    var followSources: MutableSet<String> get() = getSet("followSources"); set(v) = putSet("followSources", v)
    var blockedSources: MutableSet<String> get() = getSet("blockedSources"); set(v) = putSet("blockedSources", v)
    var blockedKeywords: MutableSet<String> get() = getSet("blockedKeywords"); set(v) = putSet("blockedKeywords", v)
    var bookmarks: MutableSet<String> get() = getSet("bookmarks"); set(v) = putSet("bookmarks", v)

    /** পড়ার ইতিহাস: সবশেষ আগে, সর্বোচ্চ ১০০, duplicate নয় */
    var history: List<String>
        get() = (sp.getString("history", "") ?: "").split(",").filter { it.isNotEmpty() }
        set(v) = sp.edit().putString("history", v.distinct().take(100).joinToString(",")).apply()

    fun addHistory(id: String) { history = listOf(id) + history.filter { it != id } }

    /**
     * সংরক্ষিত খবরের ক্রম (সবশেষ সংরক্ষণ আগে) — আগে শুধু HashSet ছিল বলে
     * ক্রম এলোমেলো দেখাত (audit ৩)। পুরোনো ব্যবহারকারীর order না থাকলে
     * bookmarks set থেকেই তালিকা আসে, নতুন toggle থেকে ক্রম ঠিক হয়।
     */
    val orderedBookmarks: List<String>
        get() {
            val order = (sp.getString("bookmarkOrder", "") ?: "")
                .split(",").filter { it.isNotEmpty() }
            val current = bookmarks
            val ordered = order.filter { it in current }
            return ordered + current.filter { it !in ordered }
        }

    fun toggleBookmark(id: String): Boolean {
        val b = bookmarks
        val added = if (id in b) { b.remove(id); false } else { b.add(id); true }
        val order = orderedBookmarks.filter { it != id && it in b }
        val newOrder = if (added) listOf(id) + order else order
        sp.edit().putStringSet("bookmarks", b)
            .putString("bookmarkOrder", newOrder.joinToString(",")).apply()
        return added
    }

    /** সংরক্ষিত/ইতিহাসের খবরের snapshot — feed থেকে সরে গেলেও হারাবে না। */
    fun saveSnapshot(id: String, json: String) =
        sp.edit().putString("snap_" + id, json).apply()
    fun snapshot(id: String): String? = sp.getString("snap_" + id, null)
    fun removeSnapshot(id: String) = sp.edit().remove("snap_" + id).apply()
    /** bookmark/history-তে আর নেই এমন snapshot মুছে জায়গা খালি করা। */
    fun pruneSnapshots() {
        val keep = bookmarks + history.toSet()
        val editor = sp.edit()
        sp.all.keys.filter { it.startsWith("snap_") && it.removePrefix("snap_") !in keep }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    fun cachedFeed(): String? = sp.getString("cachedFeed", null)
    fun cacheFeed(json: String) = cacheFeed(json, null, null)
    /** feed cache + ETag + generatedAt একসঙ্গে (304 যাচাইয়ের জন্য)। */
    fun cacheFeed(json: String, etag: String?, generatedAt: String?) {
        val editor = sp.edit().putString("cachedFeed", json)
            .putLong("cachedFeedAt", System.currentTimeMillis())
        if (etag != null) editor.putString("homeEtag", etag)
        if (generatedAt != null) editor.putString("feedGeneratedAt", generatedAt)
        editor.apply()
    }
    fun cachedFeedAt(): Long = sp.getLong("cachedFeedAt", 0L)

    // ---------- process death: UI অবস্থা (audit ৩৬) ----------
    /** navigation/filter/search বদলালেই MainActivity এটি ডাকবে। */
    fun saveUiState(state: SavedUiState) =
        sp.edit().putString("uiState", UiStateCodec.encode(state)).apply()
    /** সংরক্ষিত অবস্থা; না থাকলে/ভাঙা হলে null (home থেকে শুরু)। */
    fun loadUiState(): SavedUiState? = UiStateCodec.decode(sp.getString("uiState", null))
    fun clearUiState() = sp.edit().remove("uiState").apply()

    // ---------- logout / তথ্য মোছা (audit ২৪) ----------
    /** শুধু পরিচয় মোছা — follow/bookmark/ইতিহাস থাকে (সাধারণ logout)। */
    fun clearIdentity() = sp.edit()
        .remove("userName").remove("userEmail").remove("firebaseUid").apply()

    /**
     * ব্যক্তিগত তথ্য মোছা (shared ফোনে logout-এর বিকল্প): পরিচয়, follow,
     * block, bookmark, ইতিহাস, snapshot, UI অবস্থা। থিম/ফন্ট/ছবি/refresh
     * বিরতি থাকে; onboarded=false যাতে পরের ব্যবহারকারী নিজে বাছাই করে —
     * MainActivity-কে তখন onboarding/home-এ যেতে হবে।
     */
    fun clearUserData() {
        val editor = sp.edit()
        listOf(
            "userName", "userEmail", "firebaseUid", "followDistricts", "followTopics",
            "followSources", "blockedSources", "blockedKeywords", "bookmarks",
            "bookmarkOrder", "history", "uiState"
        ).forEach { editor.remove(it) }
        sp.all.keys.filter { it.startsWith("snap_") }.forEach { editor.remove(it) }
        editor.putBoolean("onboarded", false).apply()
    }

    /** সব তথ্য মোছা (সেটিংসের "সব মুছুন"): cache/ETag/থিমসহ পুরো prefs। */
    fun clearAllData() = sp.edit().clear().apply()

    companion object {
        private val THEMES = setOf("light", "dark", "sepia", "system")
    }
}
