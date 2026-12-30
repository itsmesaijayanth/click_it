package com.example.fastaccept

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object Updates {
    private const val RELEASES = "https://api.github.com/repos/itsmesaijayanth/click_it/releases/latest"
    private const val DOWNLOAD = "https://github.com/itsmesaijayanth/click_it/releases/download/"
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val started = AtomicBoolean(false)
    @Volatile private var mandatory = false
    @Volatile var available = false
        private set
    @Volatile var checking = false
        private set
    private fun prefs(c: Context) = c.getSharedPreferences("updates", Context.MODE_PRIVATE)
    fun required() = mandatory
    fun init(c: Context) {
        val app = c.applicationContext
        if (!started.compareAndSet(false, true)) return
        mandatory = prefs(app).getBoolean("required", false)
        val savedVersion = prefs(app).getInt("version", 0)
        available = savedVersion > version(app) && prefs(app).getString("url", "")?.startsWith(DOWNLOAD) == true
        if (!available) {
            mandatory = false
            prefs(app).edit().putBoolean("required", false).putBoolean("ready", false).apply()
        }
        executor.scheduleWithFixedDelay({ check(app) }, 0, 6, TimeUnit.HOURS)
    }
    private fun connection(url: String): HttpURLConnection {
        require(URL(url).protocol == "https")
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("User-Agent", "FastAccept-Android")
        }
    }
    private fun json(url: String): JSONObject {
        val conn = connection(url)
        try {
            check(conn.responseCode == 200)
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally { conn.disconnect() }
    }
    @Suppress("DEPRECATION")
    private fun version(c: Context) = c.packageManager.getPackageInfo(c.packageName, 0).versionCode
    private fun check(c: Context) {
        checking = true
        try {
            val release = json(RELEASES)
            val assets = release.getJSONArray("assets")
            fun asset(name: String): String {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.getString("name") == name) {
                        val url = a.getString("browser_download_url")
                        require(url.startsWith(DOWNLOAD))
                        return url
                    }
                }
                error("Release asset missing")
            }
            val manifest = json(asset("fastaccept-update.json"))
            val latest = manifest.getInt("versionCode")
            val minimum = manifest.getInt("minVersionCode")
            require(latest > 0 && minimum in 0..latest)
            if (latest <= version(c)) {
                mandatory = false
                available = false
                prefs(c).edit().putBoolean("required", false).putBoolean("ready", false).apply()
                return
            }
            val url = asset("fastaccept.apk")
            available = true
            mandatory = version(c) < minimum
            prefs(c).edit().putInt("version", latest).putString("url", url).putBoolean("ready", true)
                .putBoolean("required", mandatory).apply()
        } catch (e: Exception) {
            Log.i("FastAcceptUpdates", "Update check unavailable: ${e.javaClass.simpleName}")
        } finally { checking = false }
    }
    fun checkNow(c: Context) {
        val app = c.applicationContext
        if (!started.get()) init(app) else executor.execute { check(app) }
    }
    fun install(c: Context) {
        val url = prefs(c).getString("url", null) ?: return
        if (!available || !url.startsWith(DOWNLOAD)) return
        runCatching {
            c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure { Log.i("FastAcceptUpdates", "No browser available") }
    }
}
