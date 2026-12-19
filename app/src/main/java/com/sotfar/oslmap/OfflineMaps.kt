package com.sotfar.oslmap

import android.content.Context
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Offline road maps by state (OpenStreetMap: motorway, trunk, primary, secondary, tertiary and links).
 * Files live on the `maps` branch of the app's GitHub repository: maps/index.json + maps/XX.bin.gz
 * (format in that branch's README). Downloaded files are kept in filesDir/maps.
 * The map view asks [visible] for the states it shows; they are read in the background, at most 3 at a time in memory.
 */
object OfflineMaps {
    private const val RAW = "https://raw.githubusercontent.com/${Updater.REPO}/maps/"

    class State(val code: String, val name: String, val file: String, val size: Long, val bbox: IntArray) {
        /** bbox in map units (Albers), for culling */
        val box: RectF by lazy {
            val r = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
            for (i in 0..6) for (j in 0..6) {
                val p = Albers.project((bbox[0] + (bbox[2] - bbox[0]) * i / 6.0) / 1e5, (bbox[1] + (bbox[3] - bbox[1]) * j / 6.0) / 1e5)
                r.union(p.x, p.y)
            }
            r
        }
        fun contains(lat: Double, lon: Double) = lat * 1e5 >= bbox[0] && lat * 1e5 <= bbox[2] && lon * 1e5 >= bbox[1] && lon * 1e5 <= bbox[3]
    }

    /** Roads of one state, cut into tiles; per tile one Path per road group. */
    class Tile { val box = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE); val paths = arrayOfNulls<Path>(4); val labels = ArrayList<Label>() }
    class Label(val ref: String, val interstate: Boolean, val p: PointF)
    class Roads(val state: State, val tiles: List<Tile>)

    /** class index in the file -> group: 0 motorway/trunk, 1 primary, 2 secondary, 3 tertiary */
    private val GROUP = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3)
    private const val TILE = 5f   // map units, about 15 miles

    @Volatile var states: List<State> = emptyList(); private set
    private lateinit var dir: File
    private val loaded = LinkedHashMap<String, Roads>()   // LRU
    private val loading = HashSet<String>()
    @Volatile private var onLoaded: (() -> Unit)? = null

    fun init(ctx: Context, redraw: () -> Unit) {
        dir = File(ctx.filesDir, "maps").apply { mkdirs() }
        onLoaded = redraw
        if (states.isEmpty()) File(dir, "index.json").takeIf { it.exists() }?.let { try { states = parseIndex(it.readText()) } catch (_: Exception) {} }
    }

    private fun parseIndex(t: String): List<State> {
        val a = JSONObject(t).getJSONArray("states")
        return List(a.length()) { i ->
            val o = a.getJSONObject(i); val b = o.getJSONArray("bbox")
            State(o.getString("code"), o.getString("name"), o.getString("file"), o.getLong("size"), IntArray(4) { b.getInt(it) })
        }
    }

    /** Network: the list of states (cached for offline use). */
    fun fetchIndex(): List<State> {
        val t = get(RAW + "maps/index.json?t=" + System.currentTimeMillis()).decodeToString()
        val s = parseIndex(t)
        File(dir, "index.json").writeText(t)
        states = s
        return s
    }

    fun file(code: String) = File(dir, "$code.bin.gz")
    fun isDownloaded(code: String) = file(code).exists()
    fun downloaded(): List<State> = states.filter { isDownloaded(it.code) }

    /** Network: one state's file. progress(done, total) runs on this thread. */
    fun download(s: State, progress: (Long, Long) -> Unit = { _, _ -> }) {
        val tmp = File(dir, "${s.code}.part")
        val c = open(RAW + s.file)
        try {
            if (c.responseCode != 200) throw RuntimeException("GitHub answered ${c.responseCode}")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: s.size
            c.inputStream.use { inp -> tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var done = 0L
                while (true) { val n = inp.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n; progress(done, total) }
            } }
        } finally { c.disconnect() }
        if (!tmp.renameTo(file(s.code))) throw RuntimeException("could not save the file")
        synchronized(loaded) { loaded.remove(s.code) }
        onLoaded?.invoke()
    }

    fun delete(code: String) {
        file(code).delete()
        synchronized(loaded) { loaded.remove(code) }
        onLoaded?.invoke()
    }

    /** States whose maps cover this view (map units). Missing ones start loading; the view is redrawn when ready. */
    fun visible(view: RectF): List<Roads> {
        val out = ArrayList<Roads>()
        for (s in states) {
            if (!RectF.intersects(s.box, view) || !isDownloaded(s.code)) continue
            val r = synchronized(loaded) { loaded.remove(s.code)?.also { loaded[s.code] = it } }   // touch for LRU
            if (r != null) { out += r; continue }
            val start = synchronized(loading) { loading.add(s.code) }
            if (!start) continue
            Thread {
                try {
                    val roads = read(s)
                    synchronized(loaded) {
                        loaded[s.code] = roads
                        while (loaded.size > 3) loaded.remove(loaded.keys.first())
                    }
                } catch (_: Exception) {
                    file(s.code).delete()   // broken file: it will be downloaded again
                } finally {
                    synchronized(loading) { loading.remove(s.code) }
                }
                onLoaded?.invoke()
            }.start()
        }
        return out
    }

    private fun read(s: State): Roads {
        DataInputStream(BufferedInputStream(GZIPInputStream(FileInputStream(file(s.code)), 64 * 1024), 64 * 1024)).use { d ->
            val magic = ByteArray(4); d.readFully(magic)
            if (String(magic) != "OSR1") throw RuntimeException("not a road map")
            val strs = Array(d.readInt()) { val b = ByteArray(d.readUnsignedShort()); d.readFully(b); String(b) }
            repeat(4) { d.readInt() }   // bbox, known from the index
            val ways = d.readInt()
            val tiles = HashMap<Long, Tile>()
            val seen = HashSet<String>()
            fun vint(): Long { var r = 0L; var sh = 0; while (true) { val b = d.readUnsignedByte(); r = r or ((b and 0x7f).toLong() shl sh); if (b < 0x80) return r; sh += 7 } }
            fun zz(v: Long) = (v ushr 1) xor -(v and 1)
            repeat(ways) {
                val cls = d.readUnsignedByte(); val ri = vint().toInt(); val n = vint().toInt()
                val xs = FloatArray(n); val ys = FloatArray(n)
                var la = 0L; var lo = 0L
                for (i in 0 until n) {
                    la += zz(vint()); lo += zz(vint())
                    val p = Albers.project(la / 1e5, lo / 1e5); xs[i] = p.x; ys[i] = p.y
                }
                if (n < 2 || cls >= GROUP.size) return@repeat
                val key = (Math.floor((xs[0] / TILE).toDouble()).toLong() shl 32) or (Math.floor((ys[0] / TILE).toDouble()).toLong() and 0xffffffffL)
                val t = tiles.getOrPut(key) { Tile() }
                val g = GROUP[cls]
                val path = t.paths[g] ?: Path().also { t.paths[g] = it }
                path.moveTo(xs[0], ys[0]); t.box.union(xs[0], ys[0])
                for (i in 1 until n) { path.lineTo(xs[i], ys[i]); t.box.union(xs[i], ys[i]) }
                // one shield per road number per tile, on motorways, trunks and primaries (not ramps)
                if (ri > 0 && (cls == 0 || cls == 2 || cls == 4)) {
                    val ref = strs[ri - 1].substringBefore(';').trim()
                    if (seen.add("$key/$ref")) {
                        val m = n / 2
                        t.labels += Label(ref, ref.startsWith("I ") || ref.startsWith("I-"), PointF(xs[m], ys[m]))
                    }
                }
            }
            return Roads(s, tiles.values.toList())
        }
    }

    private fun open(u: String): HttpURLConnection {
        var url = URL(u); var hops = 0
        var c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000; c.setRequestProperty("User-Agent", "OpenDeckGTG-app")
        while (c.responseCode in 300..399 && hops++ < 5) {
            url = URL(url, c.getHeaderField("Location")); c.disconnect()
            c = url.openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 30000
        }
        return c
    }

    private fun get(u: String): ByteArray {
        val c = open(u)
        try {
            if (c.responseCode != 200) throw RuntimeException("GitHub answered ${c.responseCode}")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }
}
