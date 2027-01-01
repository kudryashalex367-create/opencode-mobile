package ai.opencode.feature.system.glyph

import ai.opencode.core.log.AppLog
import ai.opencode.core.sharing.SharedKeys
import ai.opencode.core.sharing.shared
import ai.opencode.core.strings.localized
import ai.opencode.feature.system.R
import ai.opencode.feature.system.notifications.SystemNotificationChannels
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nothing.ketchum.GlyphException
import com.nothing.ketchum.GlyphManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps a foreground service alive while Settings › Notifications › Glyph Interface is on and plays
 * the light pattern for each signal. The Glyph SDK turns apps away in the background, which a
 * foreground service passes.
 */
internal class GlyphService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val signals = MutableSharedFlow<GlyphSignal>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var manager: GlyphManager? = null
    private var connected = CompletableDeferred<Unit>()
    private var initialized = false
    private var registered = false
    private var sessionOpen = false

    private val callback = object : GlyphManager.Callback {
        override fun onServiceConnected(name: ComponentName?) {
            if (!connected.isCompleted) connected.complete(Unit)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            connected = CompletableDeferred()
            initialized = false
            registered = false
            sessionOpen = false
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Enter the foreground before any other work: a service started with
        // startForegroundService() that does not call startForeground() is killed by Android.
        val foreground = runCatching {
            SystemNotificationChannels.ensure(this)
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }
        if (foreground.isFailure) {
            AppLog.app.error { "Glyph service could not enter foreground: ${foreground.exceptionOrNull()?.javaClass?.simpleName}" }
            stopSelf()
            return
        }
        val setup = runCatching {
            val sdk = GlyphManager.getInstance(applicationContext)
            manager = sdk
            if (sdk != null) connect(sdk)
            scope.launch {
                signals.collectLatest { signal ->
                    val current = manager ?: return@collectLatest
                    play(current, signal)
                }
            }
        }
        setup.onFailure { error ->
            AppLog.app.error { "Glyph service setup failed: ${error.javaClass.simpleName}" }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_OFF -> {
                shared(SharedKeys.glyphLights).set(false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PREVIEW -> (intent.signal() ?: GlyphSignal.Test).let(signals::tryEmit)
            ACTION_SHOW -> intent.signal()?.let(signals::tryEmit)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        val sdk = manager
        if (sdk != null) {
            val channels = GlyphSupport.profile?.channels
            runCatching { if (sessionOpen && channels != null) sdk.setFrameColors(IntArray(channels)) }
            runCatching { if (sessionOpen) sdk.closeSession() }
            runCatching { if (initialized) sdk.unInit() }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun Intent.signal(): GlyphSignal? = getStringExtra(EXTRA_SIGNAL)?.let { name -> GlyphSignal.entries.firstOrNull { it.name == name } }

    private fun connect(sdk: GlyphManager) {
        if (initialized) return
        initialized = runCatching { sdk.init(callback) }.isSuccess
    }

    private suspend fun ready(sdk: GlyphManager): Boolean {
        connect(sdk)
        if (withTimeoutOrNull(CONNECT_TIMEOUT) { connected.await() } == null) return false
        val profile = GlyphSupport.activeProfile ?: return false
        if (!registered) {
            registered = runCatching { sdk.register(profile.registerDevice) }.getOrDefault(false)
            if (!registered) {
                AppLog.app.info { "Glyph registration refused" }
                return false
            }
        }
        if (!sessionOpen) {
            val opened = runCatching { sdk.openSession() }
            if (opened.isFailure) {
                AppLog.app.info { "Glyph session refused: ${opened.exceptionOrNull()?.javaClass?.simpleName}" }
                return false
            }
            sessionOpen = true
        }
        return true
    }

    private suspend fun play(sdk: GlyphManager, signal: GlyphSignal) {
        val profile = GlyphSupport.activeProfile ?: return
        if (systemGlyphPlaysFirst()) delay(SYSTEM_GLYPH_SETTLE)
        if (!ready(sdk)) return
        try {
            for (frame in GlyphPatterns.frames(signal, profile)) {
                sdk.setFrameColors(frame.levels)
                delay(frame.durationMillis)
            }
            sdk.setFrameColors(IntArray(profile.channels))
            AppLog.app.info { "Glyph played signal=${signal.name}" }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // A replaced session or a revoked permission arrives as GlyphException (or a dead binder).
            registered = false
            sessionOpen = false
            AppLog.app.info { "Glyph signal stopped signal=${signal.name} error=${error.javaClass.simpleName}" }
        }
    }

    /**
     * With the screen off and Flip to Glyph on, Nothing OS lights the Glyph Interface for the
     * notification sound and switches the matrix off, cutting a pattern after a few frames. The
     * system effect lasts about 1.6 s, so the pattern waits it out.
     */
    private fun systemGlyphPlaysFirst(): Boolean {
        val interactive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        if (interactive) return false
        val flip = runCatching { Settings.Global.getInt(contentResolver, FLIP_TO_GLYPH_KEY, 0) }
            .getOrDefault(0)
        return flip == 1
    }

    private fun notification(): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val off = PendingIntent.getService(
            this,
            1,
            Intent(this, GlyphService::class.java).setAction(ACTION_OFF),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, SystemNotificationChannels.GLYPH_LIGHTS)
            .setSmallIcon(R.drawable.ic_opencode_mark)
            .setContentTitle(localized(R.string.system_glyph_notification_title))
            .setContentText(localized(R.string.system_glyph_notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(0, localized(R.string.system_glyph_notification_turn_off), off)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 4203
        private const val ACTION_SHOW = "ai.opencode.feature.system.glyph.SHOW"
        private const val ACTION_PREVIEW = "ai.opencode.feature.system.glyph.PREVIEW"
        private const val ACTION_OFF = "ai.opencode.feature.system.glyph.OFF"
        private const val EXTRA_SIGNAL = "signal"
        // Nothing OS setting, spelled as the system writes it.
        private const val FLIP_TO_GLYPH_KEY = "led_effect_gestures_flip_ebable"
        private val CONNECT_TIMEOUT = 5.seconds
        private val SYSTEM_GLYPH_SETTLE = 2.seconds

        /** Keeps the foreground service up while the setting is on. */
        fun start(context: Context) {
            if (!GlyphSupport.isSupported) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, GlyphService::class.java)) }
                .onFailure { AppLog.app.error { "Glyph service not started: ${it.javaClass.simpleName}" } }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, GlyphService::class.java)) }
        }

        /** Plays [signal] when the lights are turned on; a push in the background reaches an already running service. */
        fun show(context: Context, signal: GlyphSignal) {
            if (!GlyphSupport.isSupported || !shared(SharedKeys.glyphLights).value) return
            send(context, Intent(context, GlyphService::class.java).setAction(ACTION_SHOW).putExtra(EXTRA_SIGNAL, signal.name))
        }

        fun preview(context: Context, signal: GlyphSignal) {
            if (!GlyphSupport.isSupported) return
            send(
                context,
                Intent(context, GlyphService::class.java)
                    .setAction(ACTION_PREVIEW)
                    .putExtra(EXTRA_SIGNAL, signal.name),
            )
        }

        private fun send(context: Context, intent: Intent) {
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { AppLog.app.error { "Glyph signal not sent: ${it.javaClass.simpleName}" } }
        }
    }
}
