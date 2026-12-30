package com.example.fastaccept

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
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
    private fun file(c: Context) = File(c.cacheDir, "fastaccept-update.apk")
    private fun prefs(c: Context) = c.getSharedPreferences("updates", Context.MODE_PRIVATE)
    fun required() = mandatory
    fun init(c: Context) {
        val app = c.applicationContext
        if (!started.compareAndSet(false, true)) return
        mandatory = prefs(app).getBoolean("required", false)
        val savedVersion = prefs(app).getInt("version", 0)
        available = savedVersion > version(app) && valid(app, file(app), savedVersion)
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
    @Suppress("DEPRECATION")
    private fun signatures(c: Context, apk: File? = null): Set<String> {
        val pm = c.packageManager
        val info = if (apk == null) pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNATURES)
            else pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
                ?: error("Invalid APK")
        require(info.packageName == c.packageName)
        return info.signatures.orEmpty().map {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) }
        }.toSet()
    }
    private fun valid(c: Context, apk: File, expected: Int): Boolean {
        if (!apk.exists()) return false
        return runCatching {
            @Suppress("DEPRECATION")
            val info = c.packageManager.getPackageArchiveInfo(apk.absolutePath, 0) ?: return false
            info.packageName == c.packageName && info.versionCode == expected &&
                expected > version(c) && signatures(c, apk).isNotEmpty() && signatures(c, apk) == signatures(c)
        }.getOrDefault(false)
    }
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
            if (!valid(c, file(c), latest)) {
                val temp = File(c.cacheDir, "fastaccept-update.part")
                val conn = connection(asset("fastaccept.apk"))
                try {
                    check(conn.responseCode == 200)
                    conn.inputStream.use { input ->
                        temp.outputStream().use { output ->
                            val buffer = ByteArray(8192)
                            var total = 0L
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                total += n
                                check(total <= 100L * 1024 * 1024)
                                output.write(buffer, 0, n)
                            }
                        }
                    }
                    check(valid(c, temp, latest)) { "APK signature or version mismatch" }
                    check(temp.renameTo(file(c))) { "Could not save APK" }
                } finally { conn.disconnect(); temp.delete() }
            }
            available = true
            mandatory = version(c) < minimum
            prefs(c).edit().putInt("version", latest).putBoolean("ready", true)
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
        val apk = file(c)
        if (!available || !valid(c, apk, prefs(c).getInt("version", 0))) return
        if (!c.packageManager.canRequestPackageInstalls()) {
            c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}")))
            return
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://${c.packageName}.updates/apk"), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        c.startActivity(intent)
    }
    internal fun open(c: Context) = file(c)
}

class UpdateProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/vnd.android.package-archive"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(uri.path == "/apk" && mode == "r")
        return ParcelFileDescriptor.open(Updates.open(requireNotNull(context)), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
}
