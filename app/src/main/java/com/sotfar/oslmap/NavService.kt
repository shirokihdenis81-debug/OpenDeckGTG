package com.sotfar.oslmap

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import java.util.Locale

/**
 * Foreground service: keeps GPS and voice running with the screen off.
 * Mode "gps" uses real location; mode "sim" drives a fake truck along the route.
 *
 * Urgent prompts (turn now, off route) also:
 *  - play loud beeps on the ALARM stream (loud even when media volume is low),
 *  - show a heads-up push notification with vibration.
 */
class NavService : Service(), LocationListener, TextToSpeech.OnInitListener {

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_SIM_MPH = "sim_mph"
        private const val CH_STATUS = "nav_status"
        private const val CH_ALERT = "turn_alert_v1"
        private const val ID_STATUS = 1
        private const val ID_ALERT = 2
        @Volatile var engine: NavEngine? = null
        @Volatile var running = false
        /** UI listener, called on the main thread. */
        var listener: ((NavState, String?) -> Unit)? = null
        var lastState: NavState? = null
        var lastSaid: String? = null
        /** Driver tapped Next on the list: guide to the following maneuver now. */
        fun next() {
            val e = engine ?: return
            val k = (lastState?.stepIndex ?: 1) + 1
            if (k < e.steps.size) e.skipTo(k)
        }
        @Volatile var lastLat: Double? = null
        @Volatile var lastLon: Double? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var tone: ToneGenerator? = null
    private var lm: LocationManager? = null
    private var simAlong = 0.0
    private var simMps = 0.0
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        tts = TextToSpeech(this, this)
        tone = try { ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME) } catch (e: Exception) { null }
    }

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status == TextToSpeech.SUCCESS) {
            t.setLanguage(Locale.US)
            t.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            ttsReady = true
            speak("Permit navigation started.")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (engine == null) { stopSelf(); return START_NOT_STICKY }
        startInForeground()
        running = true
        // keep the CPU awake for GPS, timers and voice while the screen is off (max 14 h, one driving day)
        if (wake == null) wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OSLMap:nav").apply { acquire(14 * 60 * 60 * 1000L) }
        when (intent?.getStringExtra(EXTRA_MODE)) {
            "sim" -> {
                simMps = (intent.getIntExtra(EXTRA_SIM_MPH, 65)) * 0.44704
                simAlong = 0.0
                main.post(simTick)
            }
            else -> startGps()
        }
        return START_STICKY
    }

    @SuppressLint("MissingPermission") // checked in MainActivity before starting
    private fun startGps() {
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        // 2 fixes per second: smoother tracking and faster "Now" timing
        lm?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, this, Looper.getMainLooper())
    }

    private val simTick = object : Runnable {
        override fun run() {
            val e = engine ?: return
            val (la, lo) = e.pointAt(simAlong)
            handleFix(la, lo, simMps)
            simAlong += simMps / 2                      // 2 updates per second, like the real GPS
            if (simAlong <= e.totalM + simMps) main.postDelayed(this, 500L)
        }
    }

    // Older Android (< 11) has no default bodies for these, so implement them.
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) { urgent(Prompt("GPS is turned off.", true)) }

    // previous fix, to estimate speed when the GPS doesn't report it
    private var prev: Location? = null

    override fun onLocationChanged(loc: Location) {
        var v = if (loc.hasSpeed()) loc.speed.toDouble() else 0.0
        prev?.let { p ->
            if (!loc.hasSpeed()) {
                val dt = (loc.time - p.time) / 1000.0
                if (dt > 0) v = loc.distanceTo(p) / dt
            }
        }
        prev = loc
        handleFix(loc.latitude, loc.longitude, v, if (loc.hasAccuracy()) loc.accuracy.toDouble() else 0.0)
    }

    private fun handleFix(lat: Double, lon: Double, v: Double, acc: Double = 0.0) {
        val e = engine ?: return
        lastLat = lat; lastLon = lon
        val (st, say) = e.update(lat, lon, v, acc)
        for (p in say) if (p.urgent) urgent(p) else speak(p.text)
        val said = say.lastOrNull()?.text
        lastState = st
        if (said != null) lastSaid = said
        listener?.invoke(st, said)
        updateStatus(st)
        if (st.finished) main.postDelayed({ stopSelf() }, 8000L)
    }

    private fun speak(s: String) {
        if (ttsReady) tts?.speak(s, TextToSpeech.QUEUE_ADD, null, s.hashCode().toString())
    }

    /** Loud beeps + heads-up push, then the voice once the beeps end. */
    private fun urgent(p: Prompt) {
        try { tone?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 900) } catch (_: Exception) {}
        val nm = getSystemService(NotificationManager::class.java)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(if (p.text.startsWith("Now")) "TURN NOW" else "ATTENTION")
            .setContentText(p.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(p.text))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVibrate(longArrayOf(0, 500, 200, 500))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(30_000)
            .build()
        nm.notify(ID_ALERT, n)
        main.postDelayed({ speak(p.text) }, 1000L)
    }

    // ---- notifications ----
    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Navigation status", NotificationManager.IMPORTANCE_LOW))
        // HIGH = heads-up banner. Sound comes from the alarm-stream beeps, so the channel itself is silent.
        val alert = NotificationChannel(CH_ALERT, "Turn alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Pops up and beeps when you must turn now or you left the permit route"
            setSound(null, null)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 500, 200, 500)
            setBypassDnd(true)
        }
        nm.createNotificationChannel(alert)
    }

    private fun statusNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CH_STATUS)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle("OSL Map")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun startInForeground() {
        val n = statusNotification("Following the permit route")
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID_STATUS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(ID_STATUS, n)
    }

    private fun updateStatus(st: NavState) {
        val e = engine ?: return
        val step = e.steps.getOrNull(st.stepIndex)
        val text = if (st.finished) "Route finished" else "${NavEngine.fmtDist(st.distToNextM)} — ${step?.text ?: ""}"
        getSystemService(NotificationManager::class.java).notify(ID_STATUS, statusNotification(text))
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacksAndMessages(null)
        lm?.removeUpdates(this)
        tts?.stop(); tts?.shutdown()
        tone?.release()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
