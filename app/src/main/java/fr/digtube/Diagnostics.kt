package fr.digtube

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import javax.net.ssl.SSLException
import org.json.JSONObject

/** Les clés sont des catégories fixes. Aucun événement individuel n’est conservé. */
internal class DiagnosticStats(saved: JSONObject = JSONObject()) {
    private val counters = saved.optJSONObject("counts") ?: JSONObject()
    private val timings = saved.optJSONObject("timingsMs") ?: JSONObject()
    private val days = saved.optJSONObject("storageBytes") ?: JSONObject()

    fun add(key: String, amount: Long = 1) {
        counters.put(key, counters.optLong(key) + amount)
    }

    fun duration(key: String, ms: Double) {
        if (ms < 0 || !ms.isFinite()) return
        val stats = timings.optJSONObject(key) ?: JSONObject().also { timings.put(key, it) }
        val count = stats.optLong("count") + 1
        val mean = stats.optDouble("mean", 0.0)
        stats.put("count", count).put("mean", mean + (ms - mean) / count)
            .put("max", maxOf(ms, stats.optDouble("max", 0.0)))
        if (ms >= 1000) stats.put("over1s", stats.optLong("over1s") + 1)
    }

    fun frame(nanos: Long, budget: Long, missedReports: Int, scrolling: Boolean) {
        if (nanos < 0 || budget <= 0) return
        add("uiFrames")
        if (nanos > budget) add("slowUiFrames")
        if (scrolling) {
            add("scrollFrames")
            if (nanos > budget) add("slowScrollFrames")
        }
        if (nanos >= 700_000_000L) add("frozenUiFrames")
        if (missedReports > 0) add("missingFrameReports", missedReports.toLong())
        duration("uiFrame", nanos / 1e6)
    }

    fun sample(pssKb: Long, day: String, storage: JSONObject?, location: String? = null) {
        if (pssKb > 0) {
            counters.put("lastPssKiB", pssKb)
            counters.put("peakPssKiB", maxOf(pssKb, counters.optLong("peakPssKiB")))
            add("memorySamples")
            if (location != null) {
                val key = "peakPssKiB_$location"
                counters.put(key, maxOf(pssKb, counters.optLong(key)))
                add("memorySamples_$location")
            }
        }
        if (storage != null) {
            days.put(day, storage)
            days.keys().asSequence().toList().sortedDescending().drop(14).forEach { days.remove(it) }
        }
    }

    fun snapshot(): JSONObject {
        val data = JSONObject().put("counts", counters).put("timingsMs", timings).put("storageBytes", days)
        val hits = counters.optLong("imageMemory") + counters.optLong("imageDisk")
        val requests = hits + counters.optLong("imageMiss")
        if (requests > 0) data.put("imageHitPercent", 100.0 * hits / requests)
        return JSONObject(data.toString())
    }
}

/** Mesures enregistrées, ou vides après une mise à jour : un rapport ne mélange jamais deux versions de l’appli. */
internal fun restoredStats(saved: String?, savedVersion: Long, version: Long): DiagnosticStats =
    DiagnosticStats(if (saved == null || savedVersion != version) JSONObject()
        else runCatching { JSONObject(saved) }.getOrDefault(JSONObject()))

internal fun requestFamily(host: String, path: String): String = when {
    host.endsWith(".ytimg.com") -> "image"
    host.endsWith(".googleapis.com") -> "api"
    path.startsWith("/feeds/") -> "rss"
    path == "/youtubei/v1/player" -> "player"
    path.startsWith("/youtubei/") -> "catalog"
    else -> "page"
}

internal object Diagnostics {
    @Volatile var enabled = false
        private set
    private var stats = DiagnosticStats()
    private var restored = false
    private var epoch = 0L
    @Volatile private var lastScroll = 0L
    private fun prefs(context: Context) = context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)

    @Synchronized fun restore(context: Context) {
        if (restored) return
        val saved = prefs(context)
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        stats = restoredStats(saved.getString("stats", null), saved.getLong("version", 0), version)
        enabled = saved.getBoolean("enabled", false)
        restored = true
        if (saved.getLong("version", 0) != version) {
            saved.edit().putLong("version", version).putString("stats", stats.snapshot().toString()).apply()
        }
    }

    @Synchronized fun enable(context: Context, value: Boolean) {
        enabled = value
        epoch++
        save(context)
    }

    @Synchronized fun reset(context: Context) {
        epoch++
        stats = DiagnosticStats()
        save(context)
    }

    @Synchronized fun save(context: Context) {
        prefs(context).edit().putBoolean("enabled", enabled).putString("stats", stats.snapshot().toString()).apply()
    }

    @Synchronized fun snapshot() = stats.snapshot()

    fun count(key: String, amount: Long = 1) {
        if (enabled) synchronized(this) { if (enabled) stats.add(key, amount) }
    }

    fun duration(key: String, ms: Double) {
        if (enabled) synchronized(this) { if (enabled) stats.duration(key, ms) }
    }

    fun scrolled() {
        if (enabled) lastScroll = SystemClock.uptimeMillis()
    }

    fun frame(nanos: Long, budget: Long, dropped: Int) {
        val scrolling = SystemClock.uptimeMillis() - lastScroll in 0..150L
        synchronized(this) { if (enabled) stats.frame(nanos, budget, dropped, scrolling) }
    }

    fun sample(context: Context, disk: (() -> JSONObject)?, location: String? = null) {
        val ticket = synchronized(this) { if (!enabled) return else epoch }
        val pss = Debug.getPss()
        val storage = disk?.let { runCatching(it).getOrNull() }
        synchronized(this) {
            if (enabled && epoch == ticket) {
                stats.sample(pss, LocalDate.now().toString(), storage, location)
                if (disk != null) save(context)
            }
        }
    }

    fun report(context: Context): JSONObject = snapshot()
        .put("format", "digtube-diagnostic-v1")
        .put("version", context.packageManager.getPackageInfo(context.packageName, 0).versionName)
        .put("androidApi", Build.VERSION.SDK_INT)
        .put("mediaBudgetMiB", MediaBudget.current(context).mb)
        .put("scope", "Native YouTube HTTP, image cache, app UI frames. Scroll window 150 ms. Web playback uses PLAYING.")
        .put("recording", enabled)

    fun response(connection: HttpURLConnection): Int {
        if (!enabled) return connection.responseCode
        val host = connection.url.host.lowercase()
        val youtube = host == "youtube.com" || host.endsWith(".youtube.com") || host.endsWith(".ytimg.com") ||
            host == "youtube.googleapis.com" || (host == "www.googleapis.com" && connection.url.path.startsWith("/youtube/"))
        if (!youtube) return connection.responseCode
        val family = requestFamily(host, connection.url.path.orEmpty())
        count("youtubeRequests")
        count("requests_$family")
        val start = System.nanoTime()
        try {
            val status = connection.responseCode
            if (status == 429) count("http429")
            if (status >= 400) {
                count("httpErrors")
                count("http_${status.coerceAtMost(600)}_$family")
            }
            return status
        } catch (failure: IOException) {
            count("networkErrors")
            val reason = when (failure) {
                is SocketTimeoutException -> "timeout"
                is UnknownHostException -> "dns"
                is SSLException -> "tls"
                is ConnectException -> "connect"
                else -> "io"
            }
            count("network_${reason}_$family")
            throw failure
        } finally {
            duration("youtubeHeaders", (System.nanoTime() - start) / 1e6)
        }
    }
}

/** Écoute limitée à la fenêtre au premier plan. Le travail de mesure reste hors de l’interface. */
internal class DiagnosticMonitor(private val window: Window, private val storage: () -> JSONObject, private val location: () -> String) {
    private var thread: HandlerThread? = null
    private var listener: Window.OnFrameMetricsAvailableListener? = null

    fun start() {
        if (!Diagnostics.enabled || thread != null) return
        val worker = HandlerThread("digtube-diagnostics").also { it.start() }
        thread = worker
        val handler = Handler(worker.looper)
        val fallback = (1e9 / (window.decorView.display?.refreshRate ?: 60f).coerceAtLeast(1f)).toLong()
        val frames = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else 0
            Diagnostics.frame(metrics.getMetric(FrameMetrics.TOTAL_DURATION), deadline.takeIf { it > 0 } ?: fallback, dropped)
        }
        listener = frames
        window.addOnFrameMetricsAvailableListener(frames, handler)
        handler.post(object : Runnable {
            private var tick = 0
            override fun run() {
                Diagnostics.sample(window.context, if (tick++ % 12 == 0) storage else null, location())
                handler.postDelayed(this, 5000)
            }
        })
    }

    fun stop() {
        listener?.let { window.removeOnFrameMetricsAvailableListener(it) }
        listener = null
        thread?.quit()
        thread = null
        if (Diagnostics.enabled) Diagnostics.save(window.context)
    }
}
