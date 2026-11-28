package com.woodruff.watch

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Google sign-in for Drive, read only. The browser signs in and Google sends it back to this tablet itself
 * (http://127.0.0.1:<port>, a listener here), with PKCE: the same "Desktop app" client as Woodruff Watch on the Mac
 * Pro. The lasting sign-in (refresh token) is kept in the app's private storage.
 */
object Google {
    private const val SCOPE = "https://www.googleapis.com/auth/drive.readonly"
    private val lock = Mutex()
    private var access: String? = null
    private var expires = 0L

    private fun prefs(c: Context) = c.getSharedPreferences("google", Context.MODE_PRIVATE)
    fun signedIn(c: Context) = prefs(c).getString("refresh", null) != null
    fun signOut(c: Context) { prefs(c).edit().remove("refresh").apply(); access = null }

    private fun random(n: Int): String {
        val b = ByteArray(n); SecureRandom().nextBytes(b)
        return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    /** Opens Google's sign-in in the browser and waits (five minutes at most) for it to come back. */
    suspend fun signIn(c: Context): String? = withContext(Dispatchers.IO) {
        if (BuildConfig.GOOGLE_CLIENT_SECRET.isEmpty()) return@withContext "This build has no Google key."
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 300_000
        val redirect = "http://127.0.0.1:${server.localPort}"
        val verifier = random(48)
        val challenge = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val state = random(16)
        fun q(s: String) = URLEncoder.encode(s, "UTF-8")
        val url = "https://accounts.google.com/o/oauth2/v2/auth?client_id=${q(BuildConfig.GOOGLE_CLIENT_ID)}" +
            "&redirect_uri=${q(redirect)}&response_type=code&scope=${q(SCOPE)}&code_challenge=$challenge" +
            "&code_challenge_method=S256&state=$state&access_type=offline&prompt=consent"
        withContext(Dispatchers.Main) {
            c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        try {
            server.accept().use { sock ->
                val line = sock.getInputStream().bufferedReader().readLine() ?: return@withContext "The sign-in didn't come back."
                val query = line.substringAfter("?", "").substringBefore(" ")
                val params = query.split("&").mapNotNull {
                    val kv = it.split("=", limit = 2)
                    if (kv.size == 2) kv[0] to URLDecoder.decode(kv[1], "UTF-8") else null
                }.toMap()
                // A page back in the browser, with a button that brings the app forward again.
                val page = """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                    <style>body{margin:0;height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;
                    gap:22px;font-family:sans-serif;background:#08111f;color:#fff}a{background:#fff;color:#08111f;padding:16px 34px;
                    border-radius:30px;text-decoration:none;font-weight:600;font-size:19px}</style></head><body>
                    <h2>Signed in</h2><a href="woodruffwatch://signed-in">Back to Woodruff Watch</a></body></html>"""
                val body = page.toByteArray()
                sock.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray() + body)
                sock.getOutputStream().flush()
                if (params["error"] != null) return@withContext "Google said: ${params["error"]}"
                val code = params["code"]
                if (params["state"] != state || code == null) return@withContext "The sign-in didn't match. Try again."
                val j = post(mapOf("code" to code, "client_id" to BuildConfig.GOOGLE_CLIENT_ID,
                    "client_secret" to BuildConfig.GOOGLE_CLIENT_SECRET, "redirect_uri" to redirect,
                    "grant_type" to "authorization_code", "code_verifier" to verifier))
                    ?: return@withContext "Google didn't answer. Try again."
                val refresh = j.optString("refresh_token", "")
                if (refresh.isEmpty()) return@withContext "Google gave no lasting sign-in. Try again."
                prefs(c).edit().putString("refresh", refresh).apply()
                keep(j)
                null
            }
        } catch (e: Exception) {
            "The sign-in didn't come back (${e.message})."
        } finally {
            server.close()
        }
    }

    private fun keep(j: JSONObject) {
        access = j.optString("access_token", "").ifEmpty { null }
        expires = System.currentTimeMillis() + (j.optLong("expires_in", 3600) - 120) * 1000
    }

    private fun post(fields: Map<String, String>): JSONObject? {
        val body = fields.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val conn = URL("https://oauth2.googleapis.com/token").openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000; conn.readTimeout = 20_000
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.outputStream.use { it.write(body.toByteArray()) }
            val text = (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText() ?: return null
            JSONObject(text).takeIf { conn.responseCode in 200..299 }
        } catch (e: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /** A token for Drive, renewed when it's about to run out; null when signed out (or Google won't renew it). */
    suspend fun token(c: Context): String? = lock.withLock {
        access?.let { if (System.currentTimeMillis() < expires) return it }
        val refresh = prefs(c).getString("refresh", null) ?: return null
        val j = withContext(Dispatchers.IO) {
            post(mapOf("client_id" to BuildConfig.GOOGLE_CLIENT_ID, "client_secret" to BuildConfig.GOOGLE_CLIENT_SECRET,
                "refresh_token" to refresh, "grant_type" to "refresh_token"))
        } ?: return null
        keep(j)
        access
    }

    fun dropToken() { access = null }
}
