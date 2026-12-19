package com.sotfar.oslmap

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        /** The OSL Map web planner (reads the permit PDF with Claude, exports the .osl file). */
        const val PLANNER_URL = "https://claude.ai/artifact/QB2mbFv2d29CrBt3KbifTg"
        private const val GREEN = 0xFF2E8B57.toInt()
        private const val GREY = 0xFF9AA2AB.toInt()
        private const val INK = 0xFF16181B.toInt()
        private const val MUTE = 0xFF5B6168.toInt()
    }

    // ---- views ----
    private lateinit var tvTitle: TextView
    private lateinit var big: TextView
    private lateinit var next: TextView
    private lateinit var nowRoad: TextView
    private lateinit var nowIcon: TurnIconView
    private lateinit var info: TextView
    private lateinit var said: TextView
    private lateinit var thenIcon: TurnIconView
    private lateinit var thenText: TextView
    private lateinit var thenDist: TextView
    private lateinit var map: RouteMapView
    private lateinit var list: ListView
    private lateinit var mph: TextView
    private lateinit var seek: SeekBar
    private lateinit var json: EditText
    private lateinit var snapStatus: TextView
    private lateinit var snapBtn: Button
    private lateinit var always: TextView
    private lateinit var pTitle: TextView
    private lateinit var pMeta: TextView
    private lateinit var pRules: TextView
    private lateinit var stateCard: View
    private lateinit var pStateTitle: TextView
    private lateinit var pState: TextView
    private lateinit var pHoliday: TextView
    private var stateReq: StateRules.Result? = null
    private val stateRulesJson by lazy { try { assets.open("state_rules.json").bufferedReader().use { it.readText() } } catch (e: Exception) { "{}" } }
    private lateinit var pWarn: TextView
    private lateinit var navPane: View
    private lateinit var permitPane: View
    private lateinit var tabNav: Button
    private lateinit var tabPermit: Button
    private lateinit var deckWeb: android.webkit.WebView
    private lateinit var oslRoot: View
    private lateinit var secDeck: Button
    private lateinit var secOsl: Button

    // ---- state ----
    private var route: RouteFile? = null
    private var nextIdx = 1                  // maneuver highlighted when not navigating (manual Next)
    private var pendingMode: String? = null
    @Volatile private var snapping = false
    private lateinit var mapsStatus: TextView
    @Volatile private var mapsBusy = false
    private var followPending = false
    private var lastClipHash = 0
    private var askedAlways = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val adapter by lazy { StepAdapter() }

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { loadUri(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        tvTitle = findViewById(R.id.title); big = findViewById(R.id.big); next = findViewById(R.id.next)
        nowRoad = findViewById(R.id.nowRoad); nowIcon = findViewById(R.id.nowIcon)
        info = findViewById(R.id.info); said = findViewById(R.id.said)
        thenIcon = findViewById(R.id.thenIcon); thenText = findViewById(R.id.thenText); thenDist = findViewById(R.id.thenDist)
        map = findViewById(R.id.map); list = findViewById(R.id.list)
        mph = findViewById(R.id.mph); seek = findViewById(R.id.seek); json = findViewById(R.id.json)
        snapStatus = findViewById(R.id.snapStatus); snapBtn = findViewById(R.id.snap); always = findViewById(R.id.always)
        pTitle = findViewById(R.id.pTitle); pMeta = findViewById(R.id.pMeta); pRules = findViewById(R.id.pRules); stateCard = findViewById(R.id.stateCard); pStateTitle = findViewById(R.id.pStateTitle); pState = findViewById(R.id.pState); pHoliday = findViewById(R.id.pHoliday); pWarn = findViewById(R.id.pWarn)
        navPane = findViewById(R.id.split); permitPane = findViewById(R.id.permitPane)
        tabNav = findViewById(R.id.tabNav); tabPermit = findViewById(R.id.tabPermit)
        list.adapter = adapter

        // ---- OpenDeckGTG: two sections, OpenDeck (weights, web page in assets) and OSL Map ----
        deckWeb = findViewById(R.id.deckWeb); oslRoot = findViewById(R.id.oslRoot)
        secDeck = findViewById(R.id.secDeck); secOsl = findViewById(R.id.secOsl)
        deckWeb.settings.javaScriptEnabled = true
        deckWeb.settings.domStorageEnabled = true
        deckWeb.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(v: android.webkit.WebView, r: android.webkit.WebResourceRequest): Boolean {
                val u = r.url
                if (u.scheme == "file") return false
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (e: Exception) {}
                return true
            }
        }
        if (savedInstanceState != null) deckWeb.restoreState(savedInstanceState)
        else deckWeb.loadUrl("file:///android_asset/opendeck.html")
        secDeck.setOnClickListener { showSection(true) }
        secOsl.setOnClickListener { showSection(false) }
        showSection(getSharedPreferences("ui", MODE_PRIVATE).getBoolean("deck", true))
        findViewById<Button>(R.id.update).setOnClickListener { Updater.check(this, silent = false) }
        // look for a new version once a day, quietly
        val ui = getSharedPreferences("ui", MODE_PRIVATE)
        if (System.currentTimeMillis() - ui.getLong("updCheck", 0) > 24 * 3600 * 1000L) {
            ui.edit().putLong("updCheck", System.currentTimeMillis()).apply()
            Updater.check(this, silent = true)
        }

        layoutForScreen()

        // tabs: the app starts on Navigation
        tabNav.setOnClickListener { showTab(true) }
        tabPermit.setOnClickListener { showTab(false) }
        showTab(true)

        // navigation
        findViewById<Button>(R.id.gps).setOnClickListener { start("gps") }
        findViewById<Button>(R.id.sim).setOnClickListener { start("sim") }
        findViewById<Button>(R.id.stop).setOnClickListener { stopService(Intent(this, NavService::class.java)); info.text = "Stopped"; map.navMode = false; map.follow = false }
        findViewById<Button>(R.id.nextBtn).setOnClickListener { manualNext() }
        findViewById<Button>(R.id.prevBtn).setOnClickListener { manualPrev() }
        findViewById<Button>(R.id.zin).setOnClickListener { map.zoomBy(1.8f) }
        findViewById<Button>(R.id.zout).setOnClickListener { map.zoomBy(1 / 1.8f) }
        findViewById<Button>(R.id.zfit).setOnClickListener { map.fitRoute() }
        findViewById<Button>(R.id.zme).setOnClickListener { if (NavService.lastLat != null) map.recenter() else toast("No position yet") }
        list.setOnItemClickListener { _, _, pos, _ -> if (pos > 0) { setPreview(pos); NavService.engine?.skipTo(pos) } }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { mph.text = "${simMph()} mph" }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        mph.text = "${simMph()} mph"

        // permit
        findViewById<Button>(R.id.openFile).setOnClickListener { openFile.launch(arrayOf("*/*")) }
        findViewById<Button>(R.id.planner).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PLANNER_URL)))
            toast("Upload the PDF, tap Show on map, then Download .osl file (or Copy) and come back")
        }
        snapBtn.setOnClickListener { snap() }
        // offline road maps by state
        mapsStatus = findViewById(R.id.mapsStatus)
        findViewById<Button>(R.id.mapsChoose).setOnClickListener { chooseMaps() }
        findViewById<Button>(R.id.mapsAll).setOnClickListener { downloadAllMaps() }
        refreshMapsStatus()
        findViewById<Button>(R.id.readRules).setOnClickListener { readRules() }
        findViewById<Button>(R.id.stopRead).setOnClickListener { tts?.stop() }
        findViewById<Button>(R.id.alwaysBtn).setOnClickListener { setupAlways(force = true) }
        findViewById<Button>(R.id.paste).setOnClickListener {
            val t = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            if (t.isNullOrBlank()) toast("Clipboard is empty") else { json.setText(t); loadRoute(cleanJson(t) ?: t) }
        }
        findViewById<Button>(R.id.load).setOnClickListener { val t = json.text.toString(); loadRoute(cleanJson(t) ?: t) }

        getSharedPreferences("route", MODE_PRIVATE).getString("json", null)?.let { loadRoute(it, quiet = true, autoSnap = false) }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); layoutForScreen() }

    /** "Open with OSL Map" on a .osl file from Downloads, Telegram, e-mail. */
    private fun handleIntent(i: Intent?) {
        val uri = when (i?.action) {
            Intent.ACTION_VIEW -> i.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                                  else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        } ?: return
        loadUri(uri)
    }

    private fun loadUri(uri: Uri) {
        if (NavService.running) stopNav()   // a new route file replaces the running one
        val raw = try {
            contentResolver.openInputStream(uri)?.use { String(it.readBytes(), Charsets.UTF_8) }
        } catch (e: Exception) {
            problem("Could not open the file", "${e.javaClass.simpleName}: ${e.message}\n\n$uri"); return
        }
        if (raw.isNullOrBlank()) { problem("The file is empty", uri.toString()); return }
        val text = cleanJson(raw)
        if (text == null) { problem("This is not an OSL Map file", "Start of the file:\n" + raw.take(200)); return }
        loadRoute(text)
    }

    /** Strip a BOM and anything around the JSON object (some apps add text when sharing). */
    private fun cleanJson(raw: String): String? {
        val t = raw.replace("\uFEFF", "")
        val a = t.indexOf('{'); val b = t.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        val j = t.substring(a, b + 1)
        return if (j.contains("\"steps\"")) j else null
    }

    /** A dialog the driver can screenshot: what went wrong, in plain words plus the technical detail. */
    private fun problem(title: String, detail: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(detail).setPositiveButton("OK", null).show()
    }

    // ---------- layout ----------
    /** Tablet (wide): map left, list right. Phone: map on top, list below. */
    private fun layoutForScreen() {
        val split = findViewById<LinearLayout>(R.id.split)
        val wide = resources.configuration.screenWidthDp >= 720
        split.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val mapCol = findViewById<View>(R.id.mapCol); val listCol = findViewById<View>(R.id.listCol)
        val dp = resources.displayMetrics.density
        mapCol.layoutParams = LinearLayout.LayoutParams(if (wide) 0 else -1, if (wide) -1 else 0, if (wide) 62f else 60f)
        listCol.layoutParams = LinearLayout.LayoutParams(if (wide) 0 else -1, if (wide) -1 else 0, if (wide) 38f else 40f).apply {
            if (wide) marginStart = (8 * dp).toInt() else topMargin = (8 * dp).toInt()
        }
    }

    /** Bottom bar: OpenDeck (weights) or OSL Map (navigation + permit). */
    private fun showSection(deck: Boolean) {
        deckWeb.visibility = if (deck) View.VISIBLE else View.GONE
        oslRoot.visibility = if (deck) View.GONE else View.VISIBLE
        for ((b, on) in listOf(secDeck to deck, secOsl to !deck)) {
            b.setTextColor(if (on) (if (deck) 0xFF0B5FA5.toInt() else INK) else MUTE)
            b.setBackgroundColor(if (on) 0xFFE6E9EB.toInt() else Color.TRANSPARENT)
        }
        getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("deck", deck).apply()
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); deckWeb.saveState(out) }

    @Deprecated("Back inside the OpenDeck page first")
    override fun onBackPressed() {
        if (deckWeb.visibility == View.VISIBLE && deckWeb.canGoBack()) deckWeb.goBack()
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun stopNav() {
        stopService(Intent(this, NavService::class.java))
        NavService.running = false
        map.navMode = false; map.follow = false
    }

    private fun showTab(nav: Boolean) {
        navPane.visibility = if (nav) View.VISIBLE else View.GONE
        permitPane.visibility = if (nav) View.GONE else View.VISIBLE
        for ((b, on) in listOf(tabNav to nav, tabPermit to !nav)) {
            b.setBackgroundResource(if (on) R.drawable.tab_on else R.drawable.tab_off)
            b.setTextColor(if (on) Color.BLACK else Color.WHITE)
        }
    }

    private fun simMph() = 25 + seek.progress * 5   // 25..75

    // ---------- route ----------
    private fun loadRoute(text: String, quiet: Boolean = false, autoSnap: Boolean = true) {
        try {
            val rf = RouteFile.parse(text)
            val eng = NavEngine(rf.steps)
            NavService.engine = eng
            route = rf
            getSharedPreferences("route", MODE_PRIVATE).edit().putString("json", text).apply()
            map.setRoute(rf.steps)
            tvTitle.text = rf.info.title.ifBlank { "Route loaded" }
            adapter.notifyDataSetChanged()
            setPreview(1)
            showPermit()
            if (eng.fullySnapped) {
                snapStatus.text = "✓ On real roads (OpenStreetMap). Points sit on the junctions."
                snapBtn.text = "Snap again"
            } else if (eng.fromPlanner) {
                // keep the driver's route from the planner exactly: guidance and alerts follow it
                snapStatus.text = "✓ Route from the planner: guidance and alerts follow this line. Snap to roads is optional (more precise off-route alert)."
                snapBtn.text = "Snap to roads"
                info.text = "Route from the planner loaded"
                info.setTextColor(0xFF2E7D32.toInt())
            } else {
                snapStatus.text = "Approximate route from the permit. Tap Snap to roads (needs internet)."
                snapBtn.text = "Snap to roads"
                info.text = "⚠ Points are approximate: Permit tab → Snap to roads"
                info.setTextColor(0xFFB07D00.toInt())
                if (autoSnap) snap()
            }
            pWarn.visibility = if (rf.warnings.isEmpty()) View.GONE else View.VISIBLE
            pWarn.text = rf.warnings.joinToString("\n") { "⚠ $it" }
            autoMaps(rf)
            if (!quiet) {
                toast("Permit loaded: ${rf.info.title.ifBlank { "${rf.steps.size} maneuvers" }}")
                // a newly loaded route file starts GPS navigation by itself
                showSection(false); showTab(true)
                start("gps")
            }
        } catch (e: Exception) {
            if (!quiet) problem("Could not read the permit file", "${e.javaClass.simpleName}: ${e.message}\n\nStart of the file:\n${text.take(200)}")
        }
    }

    /** Real roads + junctions from the road server (background thread). */
    private fun snap() {
        val rf = route ?: run { toast("Load a permit first"); return }
        if (NavService.running) { toast("Stop navigation first"); return }
        if (snapping) return
        snapping = true
        snapBtn.isEnabled = false
        snapStatus.text = "Finding the real roads and junctions…"
        Thread {
            try {
                val r = RoadSnap.snap(rf.steps, rf.truck)
                val js = rf.copy(steps = r.steps, warnings = r.warnings).toJson()
                runOnUiThread { snapping = false; snapBtn.isEnabled = true; loadRoute(js, quiet = true, autoSnap = false); toast("Route is on real roads") }
            } catch (e: Exception) {
                runOnUiThread {
                    snapping = false; snapBtn.isEnabled = true
                    snapStatus.text = "Could not snap (${e.message ?: "no internet?"}). Using the approximate route."
                    problem("Could not tie the route to real roads", "${e.javaClass.simpleName}: ${e.message ?: "no internet?"}\n\nCheck the internet and tap Snap to roads again.")
                }
            }
        }.start()
    }

    // ---------- offline road maps ----------
    private fun refreshMapsStatus() {
        val d = OfflineMaps.downloaded()
        mapsStatus.text = if (d.isEmpty())
            "State maps with highways, secondary and county roads, for use without internet. The permit's state downloads by itself when you load a permit."
        else "On this device (${d.size}): ${d.joinToString(", ") { it.code }} · ${"%.0f".format(d.sumOf { it.size } / 1e6)} MB. " +
             "Secondary and county roads show when you zoom in on the map."
    }

    /** The list of states from GitHub (or the saved copy when offline). */
    private fun withIndex(quiet: Boolean, then: (List<OfflineMaps.State>) -> Unit) {
        Thread {
            val s = try { OfflineMaps.fetchIndex() } catch (e: Exception) { OfflineMaps.states.ifEmpty { null } }
            runOnUiThread {
                if (s != null) then(s)
                else if (!quiet) problem("Could not get the list of state maps", "Check the internet and try again.")
            }
        }.start()
    }

    private fun chooseMaps() {
        if (mapsBusy) { toast("Maps are downloading…"); return }
        withIndex(false) { all ->
            val names = all.map { "${it.name} · ${"%.1f".format(it.size / 1e6)} MB" }.toTypedArray()
            val checked = BooleanArray(all.size) { OfflineMaps.isDownloaded(all[it].code) }
            AlertDialog.Builder(this).setTitle("State maps (✓ = on this device)")
                .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
                .setPositiveButton("Save") { _, _ ->
                    all.forEachIndexed { i, st -> if (!checked[i] && OfflineMaps.isDownloaded(st.code)) OfflineMaps.delete(st.code) }
                    refreshMapsStatus()
                    downloadMaps(all.filterIndexed { i, st -> checked[i] && !OfflineMaps.isDownloaded(st.code) }, quiet = false)
                }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun downloadAllMaps() {
        if (mapsBusy) { toast("Maps are downloading…"); return }
        withIndex(false) { all ->
            val todo = all.filter { !OfflineMaps.isDownloaded(it.code) }
            if (todo.isEmpty()) { toast("All states are already on this device"); refreshMapsStatus(); return@withIndex }
            AlertDialog.Builder(this).setTitle("Download ${todo.size} state maps?")
                .setMessage("About ${"%.0f".format(todo.sumOf { it.size } / 1e6)} MB. Better on Wi-Fi.")
                .setPositiveButton("Download") { _, _ -> downloadMaps(todo, quiet = false) }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun downloadMaps(list: List<OfflineMaps.State>, quiet: Boolean) {
        if (list.isEmpty() || mapsBusy) return
        mapsBusy = true
        Thread {
            var ok = 0; var err: String? = null
            for ((n, st) in list.withIndex()) {
                try {
                    var last = 0L
                    OfflineMaps.download(st) { done, total ->
                        val now = System.currentTimeMillis()
                        if (now - last > 300) { last = now; runOnUiThread { mapsStatus.text = "Downloading ${st.name} (${n + 1} of ${list.size})… ${done * 100 / maxOf(total, 1L)}%" } }
                    }
                    ok++
                } catch (e: Exception) { err = e.message ?: e.javaClass.simpleName }
            }
            runOnUiThread {
                mapsBusy = false; refreshMapsStatus(); map.invalidate()
                if (err != null && !quiet) problem("Some maps did not download", "$err\n\nCheck the internet and try again.")
                else if (ok > 0) toast(if (list.size == 1) "Road map of ${list[0].name} is ready" else "$ok state maps are ready")
            }
        }.start()
    }

    /** A loaded permit brings its state's road map (downloaded once, quietly). */
    private fun autoMaps(rf: RouteFile) {
        val code = rf.info.stateCode.trim().uppercase()
        val first = rf.steps.firstOrNull()
        withIndex(true) { all ->
            val st = all.firstOrNull { it.code == code }
                ?: first?.let { p -> all.filter { it.contains(p.lat, p.lon) }.minByOrNull { (it.bbox[2] - it.bbox[0]).toLong() * (it.bbox[3] - it.bbox[1]) } }
            if (st != null && !OfflineMaps.isDownloaded(st.code)) downloadMaps(listOf(st), quiet = true)
        }
    }

    // ---------- permit tab ----------
    private fun showPermit() {
        val i = route?.info ?: return
        pTitle.text = i.title.ifBlank { "Permit" }
        fun v(x: String) = x.ifBlank { "NA" }
        pMeta.text = listOf(
            "Valid: ${v(i.validFrom)} – ${v(i.validTo)}",
            "Width: ${v(i.width)}      Height: ${v(i.height)}",
            "Length: ${v(i.length)}      Weight: ${v(i.weight)}",
            "Miles: ${v(i.totalMiles)}      Maneuvers: ${route?.steps?.size ?: 0}"
        ).joinToString("\n")
        pRules.text = if (i.rules.isEmpty()) "No rules in this file. Download the .osl file from the planner to get them."
                      else i.rules.joinToString("\n") { "•  $it" }
        val req = try { StateRules.forPermit(stateRulesJson, i) } catch (e: Exception) { null }
        stateReq = req
        stateCard.visibility = if (req == null || req.isEmpty) View.GONE else View.VISIBLE
        if (req != null && !req.isEmpty) {
            pStateTitle.text = req.title.ifBlank { "${i.state.ifBlank { "State" }} requirements" }
            pHoliday.visibility = if (req.holidays.isEmpty()) View.GONE else View.VISIBLE
            pHoliday.text = req.holidays.joinToString("\n") { "⚠  $it" }
            pState.visibility = if (req.general.isEmpty()) View.GONE else View.VISIBLE
            pState.text = req.general.joinToString("\n") { "•  $it" }
        }
    }

    private fun readRules() {
        val i = route?.info ?: run { toast("Load a permit first"); return }
        val req = stateReq
        if (i.rules.isEmpty() && (req == null || req.isEmpty)) { toast("No rules in this permit file"); return }
        val state = i.state.ifBlank { "this state" }
        val text = listOfNotNull(
            if (i.rules.isEmpty()) null else "Permit rules for $state. " + i.rules.mapIndexed { n, r -> "Rule ${n + 1}. $r" }.joinToString(" "),
            req?.holidays?.takeIf { it.isNotEmpty() }?.let { "Holiday restrictions. " + it.joinToString(" ") },
            req?.general?.takeIf { it.isNotEmpty() }?.let { "General requirements for $state. " + it.joinToString(" ") }
        ).joinToString(" ").replace("½", "half an")
        val t = tts
        if (t != null && ttsReady) { t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "rules"); return }
        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) { ttsReady = true; tts?.language = Locale.US; tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "rules") }
            else toast("Text-to-speech is not available")
        }
    }

    // ---------- navigation ----------
    private fun start(mode: String) {
        if (NavService.engine == null) { toast("Load a permit first (Permit tab)"); showTab(false); return }
        val need = mutableListOf<String>()
        // Android 14 needs location permission for a location-type foreground service, even in simulation
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) need += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) { pendingMode = mode; requestPermissions(need.toTypedArray(), 1); return }
        stopService(Intent(this, NavService::class.java))
        NavService.engine = NavEngine(NavService.engine!!.steps)   // fresh run: reset position and spoken prompts
        NavService.lastState = null; NavService.lastSaid = null
        val i = Intent(this, NavService::class.java).putExtra(NavService.EXTRA_MODE, mode).putExtra(NavService.EXTRA_SIM_MPH, simMph())
        ContextCompat.startForegroundService(this, i)
        info.text = if (mode == "sim") "Simulating at ${simMph()} mph" else "Waiting for GPS…"
        followPending = true
        map.navMode = true
        if (mode == "gps" && (!bgGranted() || !batteryFree())) setupAlways()
    }

    /** Next button: jump the guidance to the following maneuver (e.g. GPS missed a junction). */
    private fun manualNext() {
        val e = NavService.engine ?: return
        if (NavService.running) {
            NavService.next()
            val k = ((NavService.lastState?.stepIndex ?: 1) + 1).coerceAtMost(e.steps.size - 1)
            setPreview(k)
            toast("Guiding to maneuver ${k + 1}")
        } else setPreview((nextIdx + 1).coerceAtMost(e.steps.size - 1))
    }

    /** Prev button: show the previous maneuver point (card, list, map). */
    private fun manualPrev() {
        NavService.engine ?: return
        val k = (nextIdx - 1).coerceAtLeast(1)
        setPreview(k)
        if (NavService.running) toast("Showing maneuver ${k + 1}")
    }

    /** Show maneuver k as "next" (top card, then card, list, map) without GPS. */
    private fun setPreview(k: Int) {
        val e = NavService.engine ?: return
        nextIdx = k.coerceIn(1, e.steps.size - 1)
        e.skipTo(nextIdx)
        val s = e.steps[nextIdx]
        big.text = NavEngine.fmtDist(e.manAt[nextIdx] - e.manAt[nextIdx - 1])
        fillNow(s); fillThen(e, nextIdx)
        map.nextIndex = nextIdx; map.focusStep(nextIdx)
        adapter.notifyDataSetChanged()
        list.smoothScrollToPosition(nextIdx)
    }

    private fun fillNow(s: Step) {
        nowIcon.kind = s.turn.ifBlank { Roads.turnFromText(s.text) }; nowIcon.bg = GREEN
        next.text = s.text
        nowRoad.text = s.road; nowRoad.visibility = if (s.road.isBlank()) View.GONE else View.VISIBLE
    }

    private fun fillThen(e: NavEngine, k: Int) {
        if (k + 1 >= e.steps.size) { thenIcon.kind = "finish"; thenText.text = "End of the permit route"; thenDist.text = ""; return }
        val s = e.steps[k + 1]
        thenIcon.kind = s.turn.ifBlank { Roads.turnFromText(s.text) }; thenIcon.bg = 0xFF1A4FA0.toInt()
        thenText.text = "${s.road}  ${s.text}"
        thenDist.text = "+" + NavEngine.fmtDist(e.manAt[k + 1] - e.manAt[k])
    }

    private fun show(st: NavState, s: String?) {
        val e = NavService.engine ?: return
        map.nextIndex = if (st.finished) e.steps.size else st.stepIndex
        map.setMe(NavService.lastLat, NavService.lastLon)
        if (followPending && NavService.lastLat != null) { followPending = false; map.recenter() }
        if (st.finished) { big.text = "Finish"; next.text = "End of the permit route"; nowIcon.kind = "finish"; return }
        if (st.stepIndex != nextIdx) { nextIdx = st.stepIndex; adapter.notifyDataSetChanged(); list.smoothScrollToPosition(nextIdx) }
        big.text = NavEngine.fmtDist(st.distToNextM)
        fillNow(e.steps[st.stepIndex]); fillThen(e, st.stepIndex)
        val left = (st.totalM - st.alongM) / NavEngine.MI
        info.text = String.format(Locale.US, "%.0f mph · %.0f mi left%s", st.speedMps / 0.44704, left, if (st.offRoute) " · OFF ROUTE" else "")
        info.setTextColor(if (st.offRoute) 0xFFC8102E.toInt() else MUTE)
        if (s != null) { said.text = "🔊 $s"; said.visibility = View.VISIBLE }
    }

    /** Maneuver rows: arrow badge (green ahead / grey done), number, road, instruction, miles. */
    private inner class StepAdapter : BaseAdapter() {
        override fun getCount() = route?.steps?.size ?: 0
        override fun getItem(p: Int) = route?.steps?.get(p)
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
            val dp = resources.displayMetrics.density
            val row = (convert as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding((6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt())
                addView(TurnIconView(context), LinearLayout.LayoutParams((38 * dp).toInt(), (38 * dp).toInt()).apply { marginEnd = (10 * dp).toInt() })
                addView(TextView(context).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f) },
                    LinearLayout.LayoutParams(0, -2, 1f))
                addView(TextView(context).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); gravity = Gravity.END },
                    LinearLayout.LayoutParams(-2, -2))
            }
            val s = route!!.steps[p]
            val done = p < nextIdx; val isNext = p == nextIdx
            (row.getChildAt(0) as TurnIconView).apply {
                kind = if (p == 0) "start" else s.turn.ifBlank { Roads.turnFromText(s.text) }
                bg = if (done) GREY else GREEN
            }
            (row.getChildAt(1) as TextView).apply {
                text = "${p + 1}. ${if (s.caution) "⚠ " else ""}${s.road}\n${s.text}"
                setTextColor(if (done) GREY else INK)
                setTypeface(null, if (isNext) Typeface.BOLD else Typeface.NORMAL)
            }
            (row.getChildAt(2) as TextView).apply {
                text = s.cum?.let { String.format(Locale.US, "%.1f mi", it) } ?: ""
                setTextColor(if (done) GREY else MUTE)
            }
            row.setBackgroundColor(if (isNext) 0xFFE6F4EC.toInt() else Color.TRANSPARENT)
            return row
        }
    }

    // ---------- permissions ----------
    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        showAlways()
        if (rc == 3) { if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) setupAlways(force = true); return }
        val m = pendingMode ?: return
        pendingMode = null
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) { toast("Navigation needs location permission"); return }
        start(m)
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
    private fun bgGranted() = Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    private fun batteryFree() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun showAlways() {
        val loc = when {
            !granted(Manifest.permission.ACCESS_FINE_LOCATION) -> "Location: not allowed"
            bgGranted() -> "Location: allowed all the time ✓"
            else -> "Location: only while using the app"
        }
        val bat = if (batteryFree()) "Battery: not restricted ✓" else "Battery: restricted (the phone may stop the app)"
        always.text = "$loc\n$bat"
    }

    /** Step by step: location -> "Allow all the time" -> battery unrestricted. */
    private fun setupAlways(force: Boolean = false) {
        if (!force && askedAlways) return
        askedAlways = true
        when {
            !granted(Manifest.permission.ACCESS_FINE_LOCATION) ->
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 3)
            !bgGranted() -> AlertDialog.Builder(this)
                .setTitle("Allow location all the time")
                .setMessage("So guidance keeps working with the screen off or another app open, choose \"Allow all the time\" on the next screen.")
                .setPositiveButton("Continue") { _, _ ->
                    if (Build.VERSION.SDK_INT >= 30) {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                        toast("Permissions → Location → Allow all the time")
                    } else requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 3)
                }
                .setNegativeButton("Later", null).show()
            !batteryFree() -> AlertDialog.Builder(this)
                .setTitle("Don't stop OSL Map")
                .setMessage("Some devices stop navigation apps to save battery. Allow OSL Map to run without battery restrictions.")
                .setPositiveButton("Continue") { _, _ ->
                    try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
                    catch (e: Exception) { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                }
                .setNegativeButton("Later", null).show()
            else -> toast("All set: OSL Map can run all the time")
        }
    }

    /** Coming back from the planner with "Copy": load the route from the clipboard by itself. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val t = try {
            getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (e: Exception) { null } ?: return
        val trimmed = t.trim()
        if (!trimmed.startsWith("{") || !trimmed.contains("\"steps\"")) return
        val prefs = getSharedPreferences("route", MODE_PRIVATE)
        val h = trimmed.hashCode()
        if (h == lastClipHash || h == prefs.getInt("clipHash", 0)) return   // already imported this one
        lastClipHash = h
        prefs.edit().putInt("clipHash", h).apply()
        if (NavService.running) stopNav()
        loadRoute(trimmed)
    }

    override fun onResume() {
        super.onResume()
        showAlways()
        map.navMode = NavService.running
        NavService.listener = { st, s -> show(st, s) }
        NavService.lastState?.let { show(it, NavService.lastSaid) }
    }

    override fun onPause() { NavService.listener = null; super.onPause() }

    override fun onDestroy() { tts?.shutdown(); super.onDestroy() }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
}
