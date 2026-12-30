package com.example.fastaccept

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object Account {
    private const val SERVER = "https://fastaccept-api.onrender.com"
    private val executor = Executors.newSingleThreadExecutor()
    private val uploads = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var uploadToken: String? = null
    @Volatile private var uploadBase = ""
    private val refreshing = AtomicBoolean(false)
    @Volatile private var until = 0L
    @Volatile private var lastRefresh = 0L
    @Volatile private var loaded = false
    private fun prefs(c: Context) = c.getSharedPreferences("account", Context.MODE_PRIVATE)
    @Synchronized fun load(c: Context) {
        if (loaded) return
        val oldServer = prefs(c).getString("url", null)
        if (oldServer != null && oldServer != SERVER) {
            prefs(c).edit().remove("token").remove("activity_queue").remove("url").putLong("until", 0).apply()
        }
        until = prefs(c).getLong("until", 0)
        uploadToken = prefs(c).getString("token", null)
        uploadBase = endpoint()
        uploads.scheduleWithFixedDelay({ runCatching { flush(c.applicationContext) } }, 30, 30, TimeUnit.SECONDS)
        loaded = true
    }
    fun signedIn(c: Context) = prefs(c).getString("token", null) != null
    fun active() = System.currentTimeMillis() < until
    fun endpoint() = SERVER
    private fun request(base: String, path: String, token: String?, body: JSONObject? = null): JSONObject {
        val url = URL(base + path)
        require(url.protocol == "https" && url.host.isNotBlank() && url.userInfo == null && url.query == null && url.ref == null)
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.instanceFollowRedirects = false
        try {
            if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            check(conn.responseCode in 200..299) { "Server returned ${conn.responseCode}" }
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally { conn.disconnect() }
    }
    fun login(c: Context, email: String, password: String, register: Boolean, done: (String) -> Unit) {
        val base = SERVER
        executor.execute {
            try {
                val token = request(base, if (register) "/register" else "/login", null,
                    JSONObject().put("email", email).put("password", password)).getString("token")
                val me = request(base, "/me", token)
                synchronized(this) {
                    prefs(c).edit() .putString("url", base).putString("token", token).putLong("until", 0).apply()
                    until = 0
                    uploadBase = base
                    uploadToken = token
                    update(c, me)
                }
                done("Signed in")
            } catch (e: Exception) { done(e.message ?: "Login failed") }
        }
    }
    @Synchronized private fun update(c: Context, me: JSONObject) {
        val expiry = if (me.optBoolean("active")) minOf(me.optLong("access_until") * 1000,
            System.currentTimeMillis() + 300000) else 0
        until = expiry
        prefs(c).edit().putLong("until", expiry).apply()
        lastRefresh = System.currentTimeMillis()
    }
    fun refresh(c: Context, force: Boolean = false, done: ((String) -> Unit)? = null) {
        val token = prefs(c).getString("token", null) ?: return
        val base = endpoint()
        if (!force && System.currentTimeMillis() - lastRefresh < 60000) return
        if (!refreshing.compareAndSet(false, true)) return
        executor.execute {
            try {
                val me = request(base, "/me", token)
                synchronized(this) {
                    if (prefs(c).getString("token", null) == token) update(c, me)
                }
                done?.invoke(if (active()) "Access active" else "Access inactive")
            } catch (e: Exception) {
                synchronized(this) {
                    if (prefs(c).getString("token", null) == token) {
                        until = 0
                        prefs(c).edit().putLong("until", 0).apply()
                    }
                }
                done?.invoke("Account check failed")
            } finally { refreshing.set(false) }
        }
    }
    // All serialization, disk writes and network requests run on the upload worker.
    fun record(c: Context, ok: Boolean, values: RideValues, latencyUs: Long?) {
        val token = uploadToken ?: return
        val base = uploadBase
        val context = c.applicationContext
        uploads.execute {
            if (token != uploadToken) return@execute
            val event = JSONObject()
                .put("id", UUID.randomUUID().toString())
                .put("status", if (ok) "dispatched" else "dispatch_failed")
                .put("base_paise", values.basePaise)
                .put("bonus_paise", values.bonusPaise)
                .put("pickup_km", values.pickupKm)
                .put("trip_km", values.tripKm)
            if (latencyUs != null) event.put("latency_us", latencyUs)
            val queue = prefs(context).getString("activity_queue", "").orEmpty()
            val records = runCatching { org.json.JSONArray(queue) }.getOrElse { org.json.JSONArray() }
            records.put(JSONObject().put("token", token).put("base", base).put("event", event))
            while (records.length() > 500) records.remove(0)
            prefs(context).edit().putString("activity_queue", records.toString()).commit()
            flush(context)
        }
    }

    private fun flush(c: Context) {
        val token = uploadToken ?: return
        val records = runCatching {
            org.json.JSONArray(prefs(c).getString("activity_queue", "[]"))
        }.getOrElse { org.json.JSONArray() }
        val remaining = org.json.JSONArray()
        var failed = false
        for (i in 0 until records.length()) {
            val record = records.getJSONObject(i)
            if (record.optString("token") != token) continue
            if (failed) {
                remaining.put(record)
                continue
            }
            try {
                request(record.getString("base"), "/activity", token, record.getJSONObject("event"))
            } catch (_: Exception) {
                failed = true
                remaining.put(record)
            }
        }
        prefs(c).edit().putString("activity_queue", remaining.toString()).commit()
    }

    fun activity(c: Context, done: (org.json.JSONArray?) -> Unit) {
        val token = prefs(c).getString("token", null) ?: return done(null)
        val base = endpoint()
        executor.execute {
            val rows = runCatching {
                val url = URL(base + "/activity")
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.instanceFollowRedirects = false
                try {
                    conn.setRequestProperty("Authorization", "Bearer $token")
                    check(conn.responseCode == 200)
                    org.json.JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
                } finally { conn.disconnect() }
            }.getOrNull()
            done(rows)
        }
    }
    @Synchronized fun logout(c: Context) {
        val token = prefs(c).getString("token", null)
        val base = endpoint()
        until = 0
        uploadToken = null
        uploadBase = ""
        uploads.execute { prefs(c).edit().remove("activity_queue").apply() }
        prefs(c).edit().remove("token").putLong("until", 0).apply()
        if (token != null) executor.execute { runCatching { request(base, "/logout", token, JSONObject()) } }
    }
}
