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

/** Login সফল হলে যা সংরক্ষণ হয়। firebaseUid খালি থাকতে পারে (নেট না থাকলে)। */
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

    private fun client(): GoogleSignInClient {
        val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(BuildConfig.GOOGLE_WEB_CLIENT_ID)
            .requestEmail()
            .build()
        return GoogleSignIn.getClient(appContext, options)
    }

    fun signIn(activity: Activity, onResult: (AuthUser?, String?) -> Unit) {
        if (BuildConfig.GOOGLE_WEB_CLIENT_ID.isEmpty()) {
            onResult(null, "Google login-এর তথ্য build-এ নেই। Guest হিসেবে সব চলবে।")
            return
        }
        pending = onResult
        try {
            activity.startActivityForResult(client().signInIntent, REQUEST_CODE)
        } catch (e: Exception) {
            pending = null
            onResult(null, "Google login খোলা যায়নি — ফোনে Google Play Services আছে কিনা দেখো।")
        }
    }

    /** MainActivity.onActivityResult থেকে ডাকা হয়; আমাদের request হলে true। */
    fun handleActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_CODE) return false
        val callback = pending
        pending = null
        if (callback == null) return true
        if (resultCode != Activity.RESULT_OK || data == null) {
            callback(null, "Login বাতিল করা হয়েছে। Guest হিসেবে সব চলবে।")
            return true
        }
        try {
            val account = GoogleSignIn.getSignedInAccountFromIntent(data)
                .getResult(ApiException::class.java)
            val name = account.displayName?.takeIf { it.isNotBlank() }
                ?: account.email?.substringBefore("@") ?: "পাঠক"
            val email = account.email ?: ""
            val idToken = account.idToken
            if (idToken.isNullOrEmpty()) {
                callback(AuthUser(name, email, ""), null)
            } else {
                exchangeWithFirebase(idToken) { uid, error ->
                    if (error != null) callback(null, error)
                    else callback(AuthUser(name, email, uid ?: ""), null)
                }
            }
        } catch (e: ApiException) {
            callback(null, signInErrorMessage(e.statusCode))
        } catch (e: Exception) {
            callback(null, "Login করা যায়নি। আবার চেষ্টা করো, অথবা Guest হিসেবে এগিয়ে যাও।")
        }
        return true
    }

    fun signOut() {
        try {
            client().signOut()
        } catch (e: Exception) {
            // Play Services না থাকলেও স্থানীয় logout আটকাবে না
        }
    }

    /**
     * Firebase Auth REST দিয়ে ID token যাচাই করে Firebase UID নেয়।
     * সার্ভার token ফিরিয়ে দিলে (HTTP error) login ব্যর্থ; শুধু নেট না থাকলে
     * স্থানীয় login চলবে, UID পরে sync-এর সময় বসবে।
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
                    BufferedReader(InputStreamReader(it, "UTF-8")).use { r -> r.readText() }
                } ?: ""
                if (code in 200..299) {
                    val uid = JSONObject(text).optString("localId", "")
                    main.post { done(uid, null) }
                } else {
                    main.post {
                        done(null, "Firebase login যাচাই ব্যর্থ হয়েছে (HTTP $code)। আবার চেষ্টা করো।")
                    }
                }
            } catch (e: Exception) {
                // নেট নেই/সময় শেষ: স্থানীয় login আটকানো হবে না
                main.post { done("", null) }
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun signInErrorMessage(statusCode: Int): String = when (statusCode) {
        12501 -> "Login বাতিল করা হয়েছে। Guest হিসেবে সব চলবে।" // SIGN_IN_CANCELLED
        7 -> "নেট সংযোগ নেই — ইন্টারনেট চালু করে আবার চেষ্টা করো।" // NETWORK_ERROR
        10 -> "Login-এর সেটআপে সমস্যা (developer error)। Guest হিসেবে সব চলবে।" // DEVELOPER_ERROR
        12500 -> "Google Play Services হালনাগাদ লাগতে পারে। Guest হিসেবে সব চলবে।" // SIGN_IN_FAILED
        else -> "Login করা যায়নি (code $statusCode)। আবার চেষ্টা করো, অথবা Guest হিসেবে এগিয়ে যাও।"
    }

    companion object {
        const val REQUEST_CODE = 9001
    }
}
