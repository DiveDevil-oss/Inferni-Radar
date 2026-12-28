package com.inferni.radar

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class NewVersion(val name: String, val notes: String, val url: String, val sha256: String?)

/** Newer versions of the app itself, from its GitHub releases. Android always asks the driver before installing. */
object AppUpdate {
    private const val MAX = 60_000_000L

    fun newer(offered: String, own: String): Boolean {
        fun parts(v: String): List<Int>? = v.trim().removePrefix("v").split('.').map { it.toIntOrNull() ?: return null }
        val a = parts(offered) ?: return false
        val b = parts(own) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) (a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }).let { if (it != 0) return it > 0 }
        return false
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000; readTimeout = 30000
        setRequestProperty("User-Agent", AGENT)
    }

    /** Null when this is the newest. Call from a background thread. */
    fun check(): NewVersion? {
        val c = open(BuildConfig.RELEASES)
        try {
            if (c.responseCode == 404) return null // nothing released yet
            if (c.responseCode != 200) throw IOException("server answered ${c.responseCode}")
            val r = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val tag = r.getString("tag_name")
            if (!newer(tag, BuildConfig.VERSION_NAME)) return null
            val files = r.getJSONArray("assets")
            val apk = (0 until files.length()).map { files.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") } ?: return null
            return NewVersion(tag.removePrefix("v"), r.optString("body").take(700), apk.getString("browser_download_url"),
                apk.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 })
        } finally { c.disconnect() }
    }

    /** Downloads it, makes sure it is really this app from the same maker, and hands it to Android. */
    fun install(context: Context, v: NewVersion) {
        val file = File(context.cacheDir, "update.apk")
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            val c = open(v.url)
            try {
                if (c.responseCode != 200) throw IOException("server answered ${c.responseCode}")
                c.inputStream.use { from ->
                    file.outputStream().use { to ->
                        val b = ByteArray(1 shl 16)
                        var size = 0L
                        while (true) {
                            val n = from.read(b)
                            if (n < 0) break
                            size += n
                            if (size > MAX) throw IOException("file too big")
                            hash.update(b, 0, n); to.write(b, 0, n)
                        }
                    }
                }
            } finally { c.disconnect() }
            val got = hash.digest().joinToString("") { "%02x".format(it) }
            if (v.sha256 != null && !got.equals(v.sha256, true)) throw SecurityException("the download was damaged")
            verify(context, file)
            hand(context, file)
        } finally { file.delete() }
    }

    private fun signers(p: PackageInfo?): Set<String> =
        p?.signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet()

    private fun verify(context: Context, file: File) {
        val pm = context.packageManager
        val own = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val new = pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: throw SecurityException("not an app")
        if (new.packageName != own.packageName) throw SecurityException("a different app")
        if (new.longVersionCode <= own.longVersionCode) throw SecurityException("not newer")
        if (signers(new).isEmpty() || signers(new) != signers(own)) throw SecurityException("signed by someone else")
    }

    private fun hand(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
        })
        installer.openSession(id).use { s ->
            s.openWrite("app", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            // Mutable because Android fills in the answer. It can only reach this app's own private receiver.
            s.commit(PendingIntent.getBroadcast(context, id, Intent(context, InstallResult::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE).intentSender)
        }
    }
}

class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") // the typed version needs Android 13
                val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> {
                Log.w("Radar", "install: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                Hub.say("App not updated")
            }
        }
    }
}
