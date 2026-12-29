package com.khoborpata.app

import android.content.Context
import android.content.SharedPreferences

class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("khoborpata", Context.MODE_PRIVATE)

    var onboarded: Boolean get() = sp.getBoolean("onboarded", false); set(v) = sp.edit().putBoolean("onboarded", v).apply()
    var theme: String get() = sp.getString("theme", "light")!!; set(v) = sp.edit().putString("theme", v).apply()
    var fontScale: Float get() = sp.getFloat("fontScale", 1.0f); set(v) = sp.edit().putFloat("fontScale", v).apply()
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
    /** Firebase Auth UID; নেট না থাকলে login-এর সময় খালি থাকতে পারে */
    var firebaseUid: String get() = sp.getString("firebaseUid", "")!!; set(v) = sp.edit().putString("firebaseUid", v).apply()

    private fun getSet(key: String): MutableSet<String> =
        sp.getStringSet(key, emptySet())!!.toMutableSet()
    private fun putSet(key: String, value: Set<String>) = sp.edit().putStringSet(key, value).apply()

    var followDistricts: MutableSet<String> get() = getSet("followDistricts"); set(v) = putSet("followDistricts", v)
    var followTopics: MutableSet<String> get() = getSet("followTopics"); set(v) = putSet("followTopics", v)
    var followSources: MutableSet<String> get() = getSet("followSources"); set(v) = putSet("followSources", v)
    var blockedSources: MutableSet<String> get() = getSet("blockedSources"); set(v) = putSet("blockedSources", v)
    var blockedKeywords: MutableSet<String> get() = getSet("blockedKeywords"); set(v) = putSet("blockedKeywords", v)
    var bookmarks: MutableSet<String> get() = getSet("bookmarks"); set(v) = putSet("bookmarks", v)

    /** পড়ার ইতিহাস: সবশেষ আগে, সর্বোচ্চ ১০০ */
    var history: List<String>
        get() = (sp.getString("history", "") ?: "").split(",").filter { it.isNotEmpty() }
        set(v) = sp.edit().putString("history", v.take(100).joinToString(",")).apply()

    fun addHistory(id: String) { history = listOf(id) + history.filter { it != id } }
    fun toggleBookmark(id: String): Boolean {
        val b = bookmarks
        val added = if (id in b) { b.remove(id); false } else { b.add(id); true }
        bookmarks = b; return added
    }
    /** সংরক্ষিত/ইতিহাসের খবরের snapshot — feed থেকে সরে গেলেও হারাবে না। */
    fun saveSnapshot(id: String, json: String) =
        sp.edit().putString("snap_" + id, json).apply()
    fun snapshot(id: String): String? = sp.getString("snap_" + id, null)
    fun cachedFeed(): String? = sp.getString("cachedFeed", null)
    fun cacheFeed(json: String) = sp.edit().putString("cachedFeed", json)
        .putLong("cachedFeedAt", System.currentTimeMillis()).apply()
    fun cachedFeedAt(): Long = sp.getLong("cachedFeedAt", 0L)
}
