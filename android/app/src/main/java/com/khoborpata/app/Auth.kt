package com.khoborpata.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

/** Login সফল হলে যা সংরক্ষণ হয়। যাচাই সফল না হলে login-ই হয় না, তাই firebaseUid খালি নয়। */
data class AuthUser(val name: String, val email: String, val firebaseUid: String)

/**
 * আসল Google login — Play Services Auth (GoogleSignIn) দিয়ে account বাছাই,
 * তারপর Google ID token Firebase Auth REST (signInWithIdp) দিয়ে যাচাই/বিনিময়।
 * Firebase project: khoborpata (ID newspaper-tracker, nsdnirob.93)।
 * Web client ID ও Firebase API key google-services.json থেকে build-এর সময়
 * BuildConfig-এ বসে — এগুলো public client পরিচয়, কোনো secret নয়।
 * Guest mode আগের মতোই: login ছাড়া সব মূল সুবিধা চলে।
 */
class GoogleAuthGateway(context: Context) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var pending: ((AuthUser?, String?) -> Unit)? = null
    /** login চলমান কিনা — double-tap-এ দ্বিতীয় ডাক উপেক্ষা (audit ২৪)। */
    @Volatile private var signInInFlight = false
    fun isSignInInFlight(): Boolean = signInInFlight

    private fun client(): GoogleSignInClient {
        val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(BuildConfig.GOOGLE_WEB_CLIENT_ID)
            .requestEmail()
            .build()
        return GoogleSignIn.getClient(appContext, options)
    }

    /**
     * Login শুরু। চলমান থাকলে দ্বিতীয় ডাক নীরবে উপেক্ষা (প্রথমটার callback-ই
     * ফল দেবে) — UI চাইলে isSignInInFlight() দেখে বোতাম বন্ধ রাখতে পারে।
     * সফল callback মানেই Firebase যাচাই পাস; যাচাই ব্যর্থ/নেট না থাকলে
     * login হয় না, সৎ বাংলা error আসে (আগে যাচাই ছাড়াই login হতো)।
     */
    fun signIn(activity: Activity, onResult: (AuthUser?, String?) -> Unit) {
        if (signInInFlight) return
        if (BuildConfig.GOOGLE_WEB_CLIENT_ID.isEmpty() || BuildConfig.FIREBASE_API_KEY.isEmpty()) {
            onResult(null, "Google login এই সংস্করণে চালু নেই। Guest হিসেবে সব খবর পড়া যাবে।")
            return
        }
        signInInFlight = true
        pending = onResult
        try {
            activity.startActivityForResult(client().signInIntent, REQUEST_CODE)
        } catch (e: Exception) {
            finish(null, "Google login খোলা যায়নি — ফোনে Google Play Services আছে কিনা দেখুন। Guest হিসেবে সব চলবে।")
        }
    }

    /** callback ঠিক একবার, তারপর অবস্থা পরিষ্কার। */
    private fun finish(user: AuthUser?, error: String?) {
        val callback = pending
        pending = null
        signInInFlight = false
        callback?.invoke(user, error)
    }

    /** MainActivity.onActivityResult থেকে ডাকা হয়; আমাদের request হলে true। */
    fun handleActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_CODE) return false
        if (pending == null) { signInInFlight = false; return true }
        if (resultCode != Activity.RESULT_OK || data == null) {
            finish(null, "Login বাতিল করা হয়েছে। Guest হিসেবে সব চলবে।")
            return true
        }
        try {
            val account = GoogleSignIn.getSignedInAccountFromIntent(data)
                .getResult(ApiException::class.java)
            val email = account.email?.trim().orEmpty()
            val name = account.displayName?.takeIf { it.isNotBlank() }
                ?: email.substringBefore("@").takeIf { it.isNotBlank() } ?: "পাঠক"
            val idToken = account.idToken
            when {
                email.isEmpty() ->
                    finish(null, "Google account-এর email পাওয়া যায়নি, তাই login করা হয়নি। Guest হিসেবে সব চলবে।")
                idToken.isNullOrEmpty() ->
                    finish(null, "Login যাচাইয়ের token পাওয়া যায়নি, তাই login করা হয়নি। আবার চেষ্টা করুন, অথবা Guest হিসেবে এগিয়ে যান।")
                else -> exchangeWithFirebase(idToken) { uid, error ->
                    if (error != null || uid.isNullOrEmpty()) {
                        finish(null, error ?: "Login যাচাই করা যায়নি, তাই login হয়নি। আবার চেষ্টা করুন।")
                    } else {
                        finish(AuthUser(name, email, uid), null)
                    }
                }
            }
        } catch (e: ApiException) {
            finish(null, signInErrorMessage(e.statusCode))
        } catch (e: Exception) {
            finish(null, "Login করা যায়নি। আবার চেষ্টা করুন, অথবা Guest হিসেবে এগিয়ে যান।")
        }
        return true
    }

    fun signOut() = signOut {}

    /**
     * Sign-out সম্পূর্ণ হলে (বা ব্যর্থ/সময় শেষ হলেও) main thread-এ callback।
     * Play Services আটকে গেলে ৩ সেকেন্ডে নিজে থেকেই callback — UI ঝুলে থাকবে না।
     */
    fun signOut(onComplete: () -> Unit) {
        var done = false
        fun completeOnce() {
            if (!done) { done = true; main.post { onComplete() } }
        }
        main.postDelayed({ completeOnce() }, 3000)
        try {
            client().signOut().addOnCompleteListener { completeOnce() }
        } catch (e: Exception) {
            // Play Services না থাকলেও স্থানীয় logout আটকাবে না
            completeOnce()
        }
    }

    /**
     * Logout: স্থানীয় পরিচয় সঙ্গে সঙ্গে মোছা হয়, তারপর Google sign-out;
     * শেষ হলে onComplete। clearData=true হলে follow/bookmark/ইতিহাসসহ
     * ব্যক্তিগত তথ্য ও ছবির cache-ও মোছা হয় (shared ফোনের জন্য) —
     * তখন MainActivity onboarding/home-এ যাবে (onboarded=false হয়ে যায়)।
     */
    fun logout(prefs: Prefs, clearData: Boolean, onComplete: () -> Unit) {
        if (clearData) {
            prefs.clearUserData()
            ImageCache.clear(appContext)
        } else {
            prefs.clearIdentity()
        }
        signOut(onComplete)
    }

    /**
     * Firebase Auth REST দিয়ে ID token যাচাই করে Firebase UID নেয়।
     * যেকোনো ব্যর্থতায় (HTTP error, নেট নেই, UID খালি) login হয় না —
     * আগে নেট ব্যর্থ হলে যাচাই ছাড়াই স্থানীয় login মেনে নেওয়া হতো (audit ২৪)।
     * Guest mode সবসময় আছে, তাই কড়া যাচাইয়ে খবর পড়া আটকায় না।
     */
    private fun exchangeWithFirebase(idToken: String, done: (String?, String?) -> Unit) {
        thread {
            var conn: HttpURLConnection? = null
            try {
                val url = URL(
                    "https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp" +
                        "?key=" + URLEncoder.encode(BuildConfig.FIREBASE_API_KEY, "UTF-8")
                )
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10000
                    readTimeout = 10000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
                val postBody = "id_token=" + URLEncoder.encode(idToken, "UTF-8") +
                    "&providerId=google.com"
                val body = JSONObject()
                    .put("postBody", postBody)
                    .put("requestUri", "http://localhost")
                    .put("returnIdpCredential", true)
                    .put("returnSecureToken", true)
                    .toString()
                OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(body) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.let {
                    BufferedReader(InputStreamReader(it, "UTF-8")).use { r ->
                        val buf = CharArray(8192)
                        val sb = StringBuilder()
                        while (true) {
                            val n = r.read(buf)
                            if (n < 0) break
                            sb.append(buf, 0, n)
                            if (sb.length > 65_536) break // অস্বাভাবিক বড় উত্তর নয়
                        }
                        sb.toString()
                    }
                } ?: ""
                if (code in 200..299) {
                    val uid = try { JSONObject(text).optString("localId", "") } catch (e: Exception) { "" }
                    if (uid.isNotEmpty()) main.post { done(uid, null) }
                    else main.post { done(null, "Login যাচাইয়ের উত্তর ঠিকমতো আসেনি, তাই login হয়নি। আবার চেষ্টা করুন।") }
                } else {
                    main.post {
                        done(null, "Login যাচাই করা যায়নি (সার্ভার উত্তর $code), তাই login হয়নি। কিছুক্ষণ পরে আবার চেষ্টা করুন, অথবা Guest হিসেবে এগিয়ে যান।")
                    }
                }
            } catch (e: Exception) {
                // নেট নেই/সময় শেষ: যাচাই ছাড়া login নয়, কারণটা সৎভাবে বলা হয়
                val msg = when (e) {
                    is java.net.UnknownHostException, is java.net.ConnectException ->
                        "নেট সংযোগ পাওয়া যাচ্ছে না, তাই login যাচাই করা যায়নি। ইন্টারনেট চালু করে আবার চেষ্টা করুন — ততক্ষণ Guest হিসেবে সব খবর পড়া যাবে।"
                    is java.net.SocketTimeoutException ->
                        "নেট খুব ধীর, login যাচাইয়ের সময় শেষ হয়ে গেছে। আবার চেষ্টা করুন, অথবা Guest হিসেবে এগিয়ে যান।"
                    else ->
                        "Login যাচাই করা যায়নি, তাই login হয়নি। আবার চেষ্টা করুন, অথবা Guest হিসেবে এগিয়ে যান।"
                }
                main.post { done(null, msg) }
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun signInErrorMessage(statusCode: Int): String = when (statusCode) {
        12501 -> "Login বাতিল করা হয়েছে। Guest হিসেবে সব চলবে।" // SIGN_IN_CANCELLED
        7 -> "নেট সংযোগ নেই — ইন্টারনেট চালু করে আবার চেষ্টা করুন। Guest হিসেবে খবর পড়া যাবে।" // NETWORK_ERROR
        10 -> "Login-এর সেটআপে সমস্যা আছে, তাই login হয়নি। Guest হিসেবে সব চলবে।" // DEVELOPER_ERROR
        12500 -> "Google Play Services হালনাগাদ লাগতে পারে, তাই login হয়নি। Guest হিসেবে সব চলবে।" // SIGN_IN_FAILED
        else -> "Login করা যায়নি। আবার চেষ্টা করুন, অথবা Guest হিসেবে এগিয়ে যান।"
    }

    companion object {
        const val REQUEST_CODE = 9001
    }
}
