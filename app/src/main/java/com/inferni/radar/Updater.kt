package com.inferni.radar

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

/** The map and route servers ask every app to say who it is. Nothing about the driver or the phone. */
val AGENT = "InferniRadar/${BuildConfig.VERSION_NAME}"

class CameraList(val country: Country, lines: List<String>) {
    val date = lines[0].drop(1)
    val cameras = parseCameras(lines.asSequence(), country.metric)
    val zones = parseZones(lines.asSequence(), country.metric)
}

/** Fetches camera lists from OpenStreetMap, a whole country at a time, so it never sends where the driver is. */
object Updater {
    private const val URL_ = "https://overpass-api.de/api/interpreter"
    private val busy = ReentrantLock()

    private fun file(c: Context, of: Country) = File(c.filesDir, of.file)

    /** Reads a country's list. A damaged download is thrown away, and the one in the app is used. */
    fun load(c: Context, of: Country): CameraList = runCatching { CameraList(of, lines(c, of)) }.getOrElse {
        Log.w("Radar", "bad ${of.name} list, using the built-in one")
        file(c, of).delete()
        CameraList(of, lines(c, of))
    }

    /** The newer of the downloaded list and the one that came with the app. */
    fun lines(c: Context, of: Country): List<String> {
        val own = c.assets.open(of.file).bufferedReader().use { it.readLines() }
        val got = runCatching { file(c, of).takeIf { it.exists() }?.readLines() }.getOrNull() ?: return own
        return if (got.isNotEmpty() && got[0] > own[0]) got else own
    }

    /** Call from a background thread. Updates the UK and the countries visited lately. Throws if any failed. */
    fun fetchAll(context: Context): Int {
        var n = 0
        MyCameras(context).toUpdate().forEachIndexed { i, c ->
            if (i > 0) Thread.sleep(5000) // the map server asks for a pause between big questions
            n += fetch(context, c)
        }
        return n
    }

    /** Returns the number of cameras, or throws and leaves the old list alone. */
    private fun fetch(context: Context, of: Country): Int {
        if (!busy.tryLock()) throw IOException("already updating")
        try {
            val query = context.resources.openRawResource(R.raw.cameras_query).bufferedReader().use { it.readText() }.replace("COUNTRY", of.name)
            val h = URL(URL_).openConnection() as HttpURLConnection
            val out = try {
                h.connectTimeout = 15000; h.readTimeout = 330000
                h.setRequestProperty("User-Agent", AGENT)
                h.doOutput = true
                h.outputStream.use { it.write(("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray()) }
                if (h.responseCode != 200) throw IOException("server answered ${h.responseCode}")
                val borders = context.assets.open("borders.tsv").bufferedReader().useLines { Borders(it) }
                borders.clean(h.inputStream.bufferedReader().use { Builder.build(it, of.metric) })
            } finally { h.disconnect() }
            val n = parseCameras(out.asSequence()).size
            parseZones(out.asSequence())
            val old = lines(context, of).count { it[0] != '#' && it[0] != 'Z' }
            // A list that suddenly shrinks is a fault at the other end, not cameras being removed.
            if (n < old * .9) throw IOException("only $n cameras, had $old")
            val part = File(context.filesDir, "${of.name}.part")
            part.writeText(out.joinToString("\n", postfix = "\n"))
            if (!part.renameTo(file(context, of))) throw IOException("could not save the list")
            Log.i("Radar", "UPDATED ${of.name} $n cameras, ${out[0]}")
            return n
        } finally { busy.unlock() }
    }

    fun schedule(c: Context) {
        val jobs = c.getSystemService(JobScheduler::class.java)
        // Looks daily whether the speed limit file is missing or a month old.
        if (jobs.getPendingJob(2) == null) jobs.schedule(JobInfo.Builder(2, ComponentName(c, LimitsJob::class.java))
            .setPeriodic(86400_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setRequiresBatteryNotLow(true).setPersisted(true).build())
        if (jobs.getPendingJob(1) != null) return
        jobs.schedule(JobInfo.Builder(1, ComponentName(c, UpdateJob::class.java))
            .setPeriodic(7 * 86400_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setRequiresBatteryNotLow(true).setPersisted(true).build())
    }
}

/** Runs once a week on Wi-Fi. Android picks the moment. */
class UpdateJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        thread {
            val r = runCatching { Updater.fetchAll(this) }
            r.onFailure { Log.w("Radar", "update failed", it) }
            Handler(Looper.getMainLooper()).post {
                if (r.isSuccess) RadarService.live?.reload()
                jobFinished(p, r.isFailure)
            }
        }
        return true
    }
    override fun onStopJob(p: JobParameters) = true
}

/** The UK speed limit file, from GitHub. The whole country at once, so the position is never sent. */
object LimitsData {
    private const val MAX = 80_000_000L
    private const val MONTH = 30 * 86400_000L
    private val busy = ReentrantLock()

    fun file(c: Context) = File(c.filesDir, "limits-gb.bin")

    /** Null when there is no file yet, or it is damaged. */
    fun open(c: Context): Limits? = file(c).takeIf { it.exists() }?.let { f ->
        runCatching { Limits(f) }.onFailure { Log.w("Radar", "bad speed limit file", it); f.delete() }.getOrNull()
    }

    /** Only on Wi-Fi, and only when there is none or it is a month old. True when a new one was saved. */
    fun fetch(context: Context): Boolean {
        val target = file(context)
        val age = System.currentTimeMillis() - target.lastModified()
        if (!MyCameras(context).wanted(Country.GB) || (target.exists() && age in 0 until MONTH)) return false
        if (context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) return false
        if (!busy.tryLock()) return false
        val part = File(context.filesDir, "limits.part")
        try {
            val h = URL(BuildConfig.LIMITS).openConnection() as HttpURLConnection
            try {
                h.connectTimeout = 15000; h.readTimeout = 60000
                h.setRequestProperty("User-Agent", AGENT)
                if (h.responseCode != 200) throw IOException("server answered ${h.responseCode}")
                h.inputStream.use { from ->
                    part.outputStream().use { to ->
                        val b = ByteArray(1 shl 16)
                        var size = 0L
                        while (true) {
                            val n = from.read(b)
                            if (n < 0) break
                            size += n
                            if (size > MAX) throw IOException("file too big")
                            to.write(b, 0, n)
                        }
                    }
                }
            } finally { h.disconnect() }
            val got = Limits(part).use { it.verify(); it.date to it.roads }
            val old = open(context)?.use { it.date to it.roads }
            if (old != null && got.first <= old.first) { target.setLastModified(System.currentTimeMillis()); return false }
            // As with cameras: a file that suddenly shrinks is a fault, not roads being removed.
            if (old != null && got.second < old.second * .9) throw IOException("only ${got.second} roads, had ${old.second}")
            if (!part.renameTo(target)) throw IOException("could not save the speed limits")
            Log.i("Radar", "LIMITS ${got.second} roads, ${got.first}")
            return true
        } finally {
            part.delete()
            busy.unlock()
        }
    }
}

class LimitsJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        thread {
            val r = runCatching { LimitsData.fetch(this) }
            r.onFailure { Log.w("Radar", "speed limits failed", it) }
            Handler(Looper.getMainLooper()).post {
                if (r.getOrDefault(false)) RadarService.live?.openLimits()
                jobFinished(p, false) // tomorrow is soon enough to try again
            }
        }
        return true
    }
    override fun onStopJob(p: JobParameters) = true
}
