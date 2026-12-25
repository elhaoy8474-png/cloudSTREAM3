package com.kodastream.app.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.kodastream.app.R
import com.kodastream.app.data.AppPrefs
import com.kodastream.app.data.DownloadLocations
import com.kodastream.app.data.DownloadStore
import com.kodastream.app.engine.AppBootstrap
import com.kodastream.app.engine.Engine
import android.util.Log
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.HlsPlaylistParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dispatcher
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.SocketException
import java.net.URI
import java.net.UnknownHostException
import java.time.Duration
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLException

/**
 * The download engine: a small dataSync foreground service that keeps
 * running while the app is closed. Concurrency, Wi-Fi gating, pause/resume
 * (HTTP Range for direct files, segment index for HLS), retry with backoff,
 * AES-128 HLS support and progress notifications all live here. State is
 * persisted through [DownloadStore] after every step, so anything can be
 * interrupted - network drop, app kill, reboot - and continued later.
 */
class DownloadService : Service() {

    companion object {
        private const val TAG = "DownloadService"
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 10

        /** Progress ticks are frequent; the notification only needs a few per minute. */
        private const val NOTIFICATION_MIN_INTERVAL_MS = 2_000L

        /** One pump per burst: network callbacks arrive in flurries on a busy link. */
        private const val PUMP_DEBOUNCE_MS = 250L

        /**
         * How long a download parked on a dead link waits before it tries again.
         * Nothing is lost by waiting: the network callback starts it the moment the
         * link is back, and this is only the fallback for a link that never says so.
         */
        private const val NETWORK_RECHECK_MS = 20_000L

        /** The wake lock is renewed on every pump, so it only needs to outlive one gap. */
        private const val WAKE_LOCK_TIMEOUT_MS = 60L * 60L * 1_000L

        /** How many fresh links one run may ask the provider for before it gives up. */
        private const val MAX_LINK_REFRESHES = 3
        /**
         * How many times one run may throw the partial file away and start again
         * from zero. This is the last resort, after every resume and retry has
         * failed: a download that lost hours to a dead phone or a long outage is
         * still better finished from the start than sitting at 40 percent forever.
         */
        private const val MAX_FULL_RESTARTS = 2

        /** A provider call for a fresh link must not hold the queue for minutes. */
        private const val REFRESH_TIMEOUT_MS = 60_000L

        /**
         * A link minted this long ago is treated as stale even if it has not failed
         * yet: a season queued at once keeps URLs that were signed hours earlier.
         */
        private const val LINK_MAX_AGE_MS = 30L * 60L * 1_000L

        /**
         * Ten minutes without a single byte while a network is up is not a dropout.
         * A host that hangs must end as an error he can press, not as a 0 percent
         * bar that never moves. Measured on a wall clock, so a drip that advances a
         * byte occasionally still counts as progress.
         */
        private const val NO_PROGRESS_DEADLINE_MS = 10L * 60L * 1_000L

        /** How often the watchdog looks at the downloads that are supposed to be running. */
        private const val WATCHDOG_INTERVAL_MS = 15_000L
        /** A download that has written nothing at all in this long is stuck, not slow. */
        private const val FIRST_BYTE_DEADLINE_MS = 90_000L
        /** A download with bytes that has not advanced in this long is stuck. */
        private const val STALL_DEADLINE_MS = 5L * 60L * 1_000L
        /** How many times a stuck download is pulled back into the queue before it fails. */
        private const val STALL_STRIKES_LIMIT = 3
        /** Consecutive network failures before a download stops retrying by itself. */
        private const val NETWORK_STRIKES_LIMIT = 10
        /** Wall-clock bound on one provider or storage call. */
        private const val EXTERNAL_CALL_DEADLINE_MS = 45_000L

        /**
         * Overload strikes before a download asks for a different mirror, and before it
         * stops being retried at all. A 502 is the host's mood, not a broken file, so the
         * item is parked and retried far longer than a real error would be.
         */
        private const val OVERLOAD_STRIKES_BEFORE_MIRROR = 3
        private const val OVERLOAD_STRIKES_LIMIT = 6

        const val ACTION_START = "com.kodastream.app.downloads.START"
        const val ACTION_PAUSE = "com.kodastream.app.downloads.PAUSE"
        const val ACTION_RESUME = "com.kodastream.app.downloads.RESUME"
        const val ACTION_CANCEL = "com.kodastream.app.downloads.CANCEL"
        const val ACTION_RETRY = "com.kodastream.app.downloads.RETRY"
        const val ACTION_PAUSE_ALL = "com.kodastream.app.downloads.PAUSE_ALL"
        const val ACTION_CANCEL_ALL = "com.kodastream.app.downloads.CANCEL_ALL"
        const val EXTRA_ID = "id"

        /** Kicks the service: starts anything queued and re-adopts interrupted work. */
        fun ensure(context: Context) = send(context, ACTION_START, null)
        fun pause(context: Context, id: String) = send(context, ACTION_PAUSE, id)
        fun resume(context: Context, id: String) = send(context, ACTION_RESUME, id)
        fun cancel(context: Context, id: String) = send(context, ACTION_CANCEL, id)
        fun retry(context: Context, id: String) = send(context, ACTION_RETRY, id)

        private fun send(context: Context, action: String, id: String?) {
            val intent = Intent(context, DownloadService::class.java).setAction(action)
            if (id != null) intent.putExtra(EXTRA_ID, id)
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: IllegalStateException) {
                // Android 12+ refuses a foreground-service start once the app is no
                // longer in the foreground (ForegroundServiceStartNotAllowedException),
                // and that used to take the whole app down in the middle of a season
                // download. Nothing is lost: every queued episode is already persisted,
                // and the next time the app comes back ensure() starts the service and
                // the queue carries on.
                Log.w(TAG, "send(): service start refused for $action, will retry in the foreground", e)
            } catch (e: SecurityException) {
                Log.w(TAG, "send(): no permission to start the service for $action", e)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = HashMap<String, Job>()
    /**
     * Consecutive HTTP 502/503/429 answers per download, kept across the parks so the
     * third strike can ask the provider for another mirror instead of knocking on the
     * same overloaded server forever. Cleared as soon as the file moves.
     */
    private val overloadStrikes = HashMap<String, Int>()
    /**
     * The calls each download has open. Cancelling the coroutine does not close the
     * socket: the transfer is a blocking execute(), so the old connection kept reading
     * for up to the read timeout and could still write into the file after the app
     * believed the download had stopped. Pause closes these calls, and only these.
     */
    private val downloadCalls = DownloadCalls()
    /** How many times the watchdog has pulled a stuck download back into the queue. */
    private val stallStrikes = HashMap<String, Int>()
    /** Consecutive network failures per download, kept across parks. */
    private val networkStrikes = HashMap<String, Int>()
    private lateinit var notifications: NotificationManager
    private var lastNotificationAt = 0L
    private var lastNotificationSignature: String? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallbackRegistered = false
    private var wakeLock: PowerManager.WakeLock? = null

    /**
     * Android 15 and later end a dataSync service after six hours in a day and kill
     * the app if it does not stop itself. Once that has happened the service must not
     * start work again from inside the same process; the next foreground start does.
     */
    @Volatile
    private var fgsTimedOut = false

    // Pumps run here, never on the caller's thread: the network callback and the
    // preference listener both fire on the main thread, and a pump reads
    // connectivity, reads preferences and rebuilds the notification.
    private var pumpThread: HandlerThread? = null
    private var pumpHandler: Handler? = null
    private val pumpLock = Any()
    private var pumpQueued = false
    private var pendingHasWifi: Boolean? = null
    private var pendingNonNetwork = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Log.d(TAG, "networkCallback.onAvailable: network=$network")
            requestPump()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            // Only the capability flag is read here: the pump thread decides what to do
            // with it, so a flap on the link does not put work on the main thread.
            val hasWifi = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            requestPump(hasWifi = hasWifi)
        }

        override fun onLost(network: Network) {
            Log.d(TAG, "networkCallback.onLost: network=$network")
            requestPump(always = true)
        }
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppPrefs.KEY_DL_WIFI || key == AppPrefs.KEY_DL_MAX) {
            Log.d(TAG, "prefListener changed key=$key -> requesting a pump")
            requestPump()
        }
    }

    /**
     * Coalesces every pump request into one run on the pump thread. Triggers arrive in
     * bursts (capability changes especially), so one pump per burst is all that is needed.
     * [hasWifi] carries a network event's transport so the Wi-Fi-only rule can be applied
     * on the pump thread instead of here.
     */
    private fun requestPump(hasWifi: Boolean? = null, always: Boolean = false) {
        val handler = pumpHandler
        if (handler == null) {
            pump()
            return
        }
        synchronized(pumpLock) {
            if (hasWifi != null) pendingHasWifi = hasWifi
            if (hasWifi == null || always) pendingNonNetwork = true
            if (pumpQueued) return
            pumpQueued = true
        }
        handler.postDelayed({ runCoalescedPump() }, PUMP_DEBOUNCE_MS)
    }

    /**
     * Looks at the downloads that are supposed to be running and does something about the
     * ones that are not. Everything else in this service only recovers from an exception;
     * a call that opens and then says nothing never throws, so nothing noticed it and the
     * item sat at zero bytes for ever. This is that missing piece.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            runWatchdog()
            pumpHandler?.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    private fun startWatchdog() {
        val handler = pumpHandler ?: return
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, WATCHDOG_INTERVAL_MS)
    }

    private fun runWatchdog() {
        val now = System.currentTimeMillis()
        val running = DownloadStore.current(this).filter { it.state == DownloadStore.STATE_DOWNLOADING }
        if (running.isEmpty()) return
        for (record in running) {
            val job = synchronized(active) { active[record.id] }
            val verdict = watchdogVerdict(
                receivedBytes = record.receivedBytes,
                hlsSegment = record.hlsSegment,
                lastProgressAt = record.lastProgressAt,
                now = now,
                hasLiveJob = job != null && !job.isCompleted,
                firstByteDeadlineMs = FIRST_BYTE_DEADLINE_MS,
                stallDeadlineMs = STALL_DEADLINE_MS,
            )
            if (verdict == WatchdogVerdict.OK) continue
            val quietFor = now - (if (record.lastProgressAt > 0L) record.lastProgressAt else now)
            val where = record.stage.ifBlank { "unknown" }
            if (verdict == WatchdogVerdict.NO_JOB) {
                Log.w(TAG, "watchdog: id=${record.id} is marked running with no live job, re-queueing")
                DownloadStore.updateState(this, record.id, DownloadStore.STATE_QUEUED)
                requestPump()
                continue
            }

            val strikes = synchronized(active) {
                val count = (stallStrikes[record.id] ?: 0) + 1
                stallStrikes[record.id] = count
                count
            }
            Log.w(
                TAG,
                "watchdog: id=${record.id} stuck in stage=$where for ${quietFor / 1_000}s, " +
                    "bytes=${record.receivedBytes}, strike=$strikes",
            )
            cancelDownloadCalls(record.id)
            job?.cancel()
            if (strikes >= STALL_STRIKES_LIMIT) {
                DownloadStore.updateState(
                    this,
                    record.id,
                    DownloadStore.STATE_FAILED,
                    getString(R.string.download_error_stalled),
                    DownloadStore.FAILURE_TIMEOUT,
                )
                // A call that will not return must not keep the slot for ever: the record
                // is failed now, so only an explicit retry can start it again.
                synchronized(active) { active.remove(record.id) }
                Log.w(TAG, "watchdog: id=${record.id} failed in stage=$where after $strikes strikes")
                updateNotification()
            } else {
                parkForRetry(record.id, "stall")
            }
        }
    }

    /**
     * Runs a blocking call on a worker and stops waiting after [timeoutMs]. A binder call
     * to a wedged storage provider, or an extension that blocks its own thread inside a
     * suspending call, cannot hold the download open for ever: we give up on it and fail
     * with a reason instead of sitting at zero bytes.
     */
    private suspend fun <T> bounded(
        what: String,
        timeoutMs: Long = EXTERNAL_CALL_DEADLINE_MS,
        block: () -> T,
    ): T? {
        val result = withTimeoutOrNull(timeoutMs) { withContext(Dispatchers.IO) { block() } }
        if (result == null) {
            Log.w(TAG, "bounded: $what did not answer within ${timeoutMs / 1_000}s, giving up on it")
        }
        return result
    }

    /** [refreshLink] with a wall-clock bound: a provider that never answers is abandoned. */
    private suspend fun refreshLinkBounded(id: String): LinkRefresh {
        val result = withTimeoutOrNull(EXTERNAL_CALL_DEADLINE_MS) { refreshLink(id) }
        if (result == null) {
            Log.w(TAG, "refreshLinkBounded(): provider did not answer for id=$id, keeping the stored link")
            return LinkRefresh.FAILED
        }
        return result
    }

    /** Records the phase a download is in, so a stall names its own wait. */
    private fun markStage(id: String, stage: String) {
        Log.d(TAG, "stage: id=$id -> $stage")
        DownloadStore.update(this, id) { if (it.stage == stage) it else it.copy(stage = stage) }
    }

    private fun runCoalescedPump() {
        var hasWifi: Boolean? = null
        var nonNetwork = false
        synchronized(pumpLock) {
            pumpQueued = false
            hasWifi = pendingHasWifi
            nonNetwork = pendingNonNetwork
            pendingHasWifi = null
            pendingNonNetwork = false
        }
        // Unchanged rule: with Wi-Fi-only on, a mobile-data event is not a reason to pump.
        if (!nonNetwork && hasWifi != null &&
            !shouldTriggerPumpOnNetworkEvent(AppPrefs.downloadWifiOnly(this), hasWifi)
        ) {
            return
        }
        pump()
    }

    /**
     * The same client the player would play this link through: the engine's
     * base client plus the provider's own URL-signing interceptor. A bare
     * client gets 403s on providers that sign their video requests.
     */
    private fun clientFor(record: DownloadStore.Download): OkHttpClient {
        val api = Engine.provider(record.apiName)
        val link = ExtractorLink(
            source = record.apiName,
            name = record.linkName,
            url = record.linkUrl,
            referer = record.headers["referer"] ?: "",
            quality = record.quality,
            headers = record.headers,
            type = if (record.isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO,
        )
        return app.baseClient.newBuilder()
            .apply {
                api?.getVideoInterceptor(link)?.let { addInterceptor(it) }
                connectTimeout(Duration.ofSeconds(20))
                readTimeout(Duration.ofSeconds(30))
            }
            .build()
    }

    /**
     * Closes the sockets [id] has open right now, and nothing else. Cancelling a client's
     * dispatcher would close the wrong things: every client built from the app's base
     * client shares that dispatcher, so it would also kill the other download in flight,
     * the player's stream and any extension request.
     */
    private fun cancelDownloadCalls(id: String) {
        downloadCalls.cancel(id)
    }

    /**
     * Runs a call for [id] and keeps its handle while it is open. A blocking execute()
     * ignores coroutine cancellation; cancelling this handle is what actually stops it.
     * Inline so the block keeps its non-local returns, exactly like the `use` it replaces.
     */
    private inline fun <T> runDownloadCall(
        id: String,
        client: OkHttpClient,
        request: Request,
        block: (okhttp3.Response) -> T,
    ): T {
        val call = client.newCall(request)
        val handle = downloadCalls.track(id) { call.cancel() }
        try {
            return call.execute().use(block)
        } finally {
            downloadCalls.untrack(id, handle)
        }
    }

    /** Providers sometimes hand out header maps okhttp refuses; clean them. */
    private fun safeHeaders(headers: Map<String, String>): Map<String, String> =
        headers
            .filterKeys { it.isNotBlank() && !it.contains(':') }
            .mapValues { (_, value) -> value.replace(Regex("[\\r\\n]"), "") }

    override fun onCreate() {
        super.onCreate()
        // Extensions are what mint and sign the links, and the service can be started
        // without the app (boot, a resume job), where nothing else has loaded them yet.
        AppBootstrap.start(this)
        notifications = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.download_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
        notifications.createNotificationChannel(channel)
        // Promote before any disk/binder work: Android kills the service when
        // startForeground is more than five seconds late.
        promote()

        connectivityManager = getSystemService(ConnectivityManager::class.java)
        val thread = HandlerThread("downloads-pump").apply { start() }
        pumpThread = thread
        pumpHandler = Handler(thread.looper)
        try {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        } catch (e: Exception) {
            logWarning(TAG, "Failed to register default network callback: ${e.message}")
            try {
                val request = NetworkRequest.Builder().build()
                connectivityManager?.registerNetworkCallback(request, networkCallback)
                networkCallbackRegistered = true
            } catch (e2: Exception) {
                logWarning(TAG, "Failed to register network callback: ${e2.message}")
            }
        }

        AppPrefs.prefs(this).registerOnSharedPreferenceChangeListener(prefListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every entry point must promote the service to foreground fast.
        promote()
        startWatchdog()
        val id = intent?.getStringExtra(EXTRA_ID)
        Log.d(TAG, "onStartCommand action=${intent?.action}, id=$id")
        when (intent?.action) {
            ACTION_PAUSE -> {
                if (id != null) {
                    DownloadStore.updateState(this, id, DownloadStore.STATE_PAUSED)
                    // Close the socket, then the coroutine, and leave the job in `active`
                    // until it has really stopped. Removing it here is what let a quick
                    // pause-then-resume start a second writer on the same file while the
                    // first connection was still alive.
                    cancelDownloadCalls(id)
                    synchronized(active) { active[id] }?.cancel()
                }
                requestPump()
            }

            ACTION_RESUME -> {
                id?.let {
                    DownloadStore.updateState(this, it, DownloadStore.STATE_QUEUED)
                    // He asked for it now, so it gets a fresh ten-minute window.
                    touchProgress(it)
                }
                requestPump()
            }

            ACTION_CANCEL -> {
                if (id != null) {
                    val record = DownloadStore.find(this, id)
                    // Cancelling is not deleting. A finished download is his file on
                    // disk, and this action used to wipe it - which is how a stray
                    // press on a select-all selection destroyed every download he had.
                    // Only an explicit delete removes a completed file.
                    if (record != null && record.state == DownloadStore.STATE_DONE) {
                        Log.d(TAG, "cancel(): ignoring id=$id, the download is finished")
                    } else {
                        cancelDownloadCalls(id)
                        val job = synchronized(active) { active[id] }
                        job?.cancel()
                        // The file must not be unlinked while the old connection is
                        // still writing into it, so the removal waits for the job.
                        scope.launch {
                            runCatching { job?.join() }
                            record?.let { d ->
                                DownloadLocations.delete(this@DownloadService, d.fileUri)
                                DownloadLocations.delete(this@DownloadService, d.posterUri)
                            }
                            DownloadStore.remove(this@DownloadService, id)
                            requestPump()
                        }
                    }
                }
                requestPump()
            }

            ACTION_RETRY -> {
                id?.let {
                    DownloadStore.updateState(this, it, DownloadStore.STATE_QUEUED)
                    touchProgress(it)
                }
                requestPump()
            }

            ACTION_PAUSE_ALL -> stopEverything("pause all", pause = true)

            ACTION_CANCEL_ALL -> {
                // This used to delete every unfinished download. Nothing offers it any
                // more - the notification's button is gone - but a notification that is
                // still on screen from an older build can fire it, and one tap must never
                // destroy files. It stops the queue instead; deleting lives in the app.
                Log.w(TAG, "ACTION_CANCEL_ALL: refusing to delete from an intent, stopping the queue instead")
                stopEverything("cancel all from an intent", pause = true)
            }

            // START and a sticky restart both fall through to the pump, which
            // re-adopts records left "downloading" by a killed service.
            else -> requestPump()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        DownloadStore.flush(this)
        AppPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefListener)
        if (networkCallbackRegistered) {
            try {
                connectivityManager?.unregisterNetworkCallback(networkCallback)
            } catch (_: Exception) {
            }
            networkCallbackRegistered = false
        }
        pumpHandler?.removeCallbacksAndMessages(null)
        pumpHandler = null
        pumpThread?.quitSafely()
        pumpThread = null
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Android 15+ calls this when the app has used its six hours of dataSync in a day.
     * The service has a few seconds to stop itself or the system kills the process, so
     * the queue is parked cleanly and the work is left to the next foreground start.
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int) {
        onDataSyncWindowEnded()
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        onDataSyncWindowEnded()
    }

    private fun onDataSyncWindowEnded() {
        fgsTimedOut = true
        stopEverything("the system ended this service's dataSync window", pause = true) {
            DownloadResume.sync(this, hasUnfinishedDownloads(DownloadStore.current(this)))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /**
     * The one way to stop everything. Cancels each download's calls, cancels the jobs,
     * waits for them to finish writing, saves what is on disk, and only then runs [then].
     * Clearing the active map under a live write is how two writers on one file happened
     * before; every caller that needs to stop the queue goes through here instead.
     */
    private fun stopEverything(reason: String, pause: Boolean, then: (() -> Unit)? = null) {
        Log.w(TAG, "stopEverything(): $reason")
        synchronized(active) { active.keys.toList() }.forEach { cancelDownloadCalls(it) }
        val jobs = synchronized(active) { active.values.toList() }
        jobs.forEach { it.cancel() }
        scope.launch {
            jobs.forEach { job -> runCatching { withTimeoutOrNull(10_000L) { job.join() } } }
            if (pause) {
                DownloadStore.current(this@DownloadService)
                    .filter {
                        it.state == DownloadStore.STATE_DOWNLOADING || it.state == DownloadStore.STATE_QUEUED
                    }
                    .forEach {
                        DownloadStore.updateState(this@DownloadService, it.id, DownloadStore.STATE_PAUSED)
                    }
            }
            // The resume point is whatever the downloaders committed before they stopped.
            DownloadStore.flush(this@DownloadService)
            releaseWakeLock()
            then?.invoke()
            requestPump()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promote() {
        // Deliberately store-free and pref-free: the pump replaces this with
        // the real progress notification as soon as the main thread is free.
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentTitle(getString(R.string.download_notification_channel))
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /** Starts queued work up to the concurrency limit, then stops when idle. */
    private fun pump() {
        if (fgsTimedOut) {
            Log.d(TAG, "pump(): the system ended this service's dataSync window, not restarting")
            return
        }
        synchronized(active) {
            val now = System.currentTimeMillis()
            // A restart, a killed service or a link that came back leaves records that
            // should be running but have no job behind them. Adopt them here: a network
            // failure is unfinished work, not a dead download.
            DownloadStore.current(this)
                .filter {
                    it.id !in active && (
                        it.state == DownloadStore.STATE_DOWNLOADING ||
                            (it.state == DownloadStore.STATE_FAILED &&
                                (it.failureKind == DownloadStore.FAILURE_NETWORK ||
                                    it.failureKind == DownloadStore.FAILURE_TIMEOUT))
                        )
                }
                .forEach { DownloadStore.updateState(this, it.id, DownloadStore.STATE_QUEUED) }

            // Keep one resume job pending while there is work, so a reboot or a
            // process kill the system does not recover still ends up here.
            DownloadResume.sync(this, hasUnfinishedDownloads(DownloadStore.current(this)))

            val wifiOnly = AppPrefs.downloadWifiOnly(this)
            val max = AppPrefs.downloadMaxConcurrent(this)
            val onWifi = isOnWifi()
            // A parked item is only ready once its delay is up; retryAt 0 means ready.
            val queuedItems = DownloadStore.current(this)
                .filter { it.state == DownloadStore.STATE_QUEUED && it.retryAt <= now }

            Log.d(
                TAG,
                "pump(): active=${active.size}, max=$max, wifiOnly=$wifiOnly, onWifi=$onWifi, queued=${queuedItems.size}",
            )

            if (wifiOnly && !onWifi) {
                if (active.isNotEmpty()) {
                    Log.d(TAG, "pump(): cancelling active downloads because Wi-Fi only is required and Wi-Fi is lost")
                    active.keys.toList().forEach { cancelDownloadCalls(it) }
                    active.values.toList().forEach { it.cancel() }
                }
                releaseWakeLock()
                updateNotification()
                return
            }

            val availableSlots = calculateAvailableSlots(max, active.size)
            if (availableSlots > 0) {
                // A host that is resting must not be probed by the rest of the queue. The
                // breaker is opened by parkForRetry for overload and network failures; the
                // old pump ignored it, so every other episode walked straight into the same
                // dead server and the queue looked like it was stopping and starting.
                val hostReady = queuedItems.filter { hostReadyAt(it.linkUrl) <= now }
                if (hostReady.size < queuedItems.size) {
                    Log.d(
                        TAG,
                        "pump(): ${queuedItems.size - hostReady.size} queued item(s) held back by a resting host",
                    )
                }
                val toStart = selectQueuedCandidates(
                    queued = hostReady,
                    activeIds = active.keys,
                    availableSlots = availableSlots,
                )

                for (download in toStart) {
                    // Two jobs for one file is the corruption path. The candidate filter
                    // already excludes active ids; this is the belt to its braces.
                    if (download.id in active) continue
                    Log.d(TAG, "pump(): starting queued download id=${download.id}")
                    DownloadStore.update(this, download.id) {
                        it.copy(
                            state = DownloadStore.STATE_DOWNLOADING,
                            retryAt = 0L,
                            failureKind = null,
                            error = null,
                            // The watchdog measures the quiet from here: without this a
                            // record last touched hours ago would be judged stuck the
                            // moment it starts.
                            lastProgressAt = System.currentTimeMillis(),
                            stage = "starting",
                        )
                    }
                    active[download.id] = scope.launch {
                        try {
                            runDownload(download.id)
                        } catch (e: CancellationException) {
                            Log.d(TAG, "Download cancelled for ${download.id}")
                            throw e
                        } catch (t: Throwable) {
                            val kind = classifyFailure(t)
                            Log.e(TAG, "Download failed for ${download.id}: kind=$kind, ${t.message}", t)
                            // A stop the user asked for is not a failure: the record's own
                            // state already says paused or gone, so leave it alone.
                            if (kind != DownloadStore.FAILURE_CANCELLED) {
                                DownloadStore.updateState(
                                    this@DownloadService,
                                    download.id,
                                    DownloadStore.STATE_FAILED,
                                    t.message,
                                    kind,
                                )
                            }
                        } finally {
                            synchronized(active) {
                                active.remove(download.id)
                            }
                            requestPump()
                        }
                    }
                }
            }

            val waiting = DownloadStore.current(this).filter { it.state == DownloadStore.STATE_QUEUED }
            if (active.isEmpty() && waiting.isEmpty()) {
                Log.d(TAG, "pump(): idle and no queued items, stopping foreground service")
                releaseWakeLock()
                DownloadStore.flush(this)
                stopForeground(STOP_FOREGROUND_REMOVE)
                if (::notifications.isInitialized) {
                    notifications.cancel(NOTIFICATION_ID)
                }
                stopSelf()
            } else {
                holdWakeLock()
                // Come back when the earliest parked item is due again. A network
                // callback is quicker, this is the fallback when one never arrives.
                waiting.map { it.retryAt }
                    .filter { it > now }
                    .minOrNull()
                    ?.let { due ->
                        pumpHandler?.postDelayed({ requestPump() }, (due - now).coerceAtLeast(1_000L))
                    }
                // A queue held back only by a resting host has no retryAt of its own, so
                // come back when the earliest breaker closes or it would never start again.
                queuedItems.map { hostReadyAt(it.linkUrl) }
                    .filter { it > now }
                    .minOrNull()
                    ?.let { due ->
                        pumpHandler?.postDelayed({ requestPump() }, (due - now).coerceAtLeast(1_000L))
                    }
                updateNotification()
            }
        }
    }

    /**
     * Throws the partial work away: the file, the staged pieces, every offset.
     * Used only when a download can no longer be continued, so the next attempt
     * fetches a fresh link and starts at byte zero instead of resuming into a
     * broken state.
     */
    private fun resetForRestart(id: String): Boolean {
        val record = DownloadStore.find(this, id) ?: return false
        DownloadLocations.delete(this, record.fileUri)
        runCatching { directTempDir(id).deleteRecursively() }
        runCatching { segmentTempDir(id).deleteRecursively() }
        DownloadStore.update(this, id) { d ->
            d.copy(
                fileUri = null,
                receivedBytes = 0L,
                totalBytes = 0L,
                totalBytesApproximate = false,
                hlsSegment = 0,
                hlsSegmentOffset = 0L,
                hlsInitWritten = false,
                directPieces = 0,
                directPieceOffset = 0L,
                bytesPerSecond = 0L,
                lastProgressAt = System.currentTimeMillis(),
                restartedFromZero = true,
                error = null,
            )
        }
        DownloadStore.flush(this)
        return true
    }

    private suspend fun runDownload(id: String) {
        val record = DownloadStore.find(this, id) ?: run {
            Log.d(TAG, "runDownload(): record not found for id=$id")
            return
        }
        Log.d(TAG, "runDownload(): starting id=$id, type=${record.streamType}")
        DownloadStore.updateState(this, id, DownloadStore.STATE_DOWNLOADING)

        // One folder per title: resolved once (reusing a sibling episode's
        // folder when there is one) and kept on the record from then on.
        DownloadStore.find(this, id)?.let { current ->
            if (current.folderUri == null) {
                DownloadLocations.resolveFolder(this, current)?.let { folder ->
                    DownloadStore.update(this, id) { it.copy(folderUri = folder) }
                }
            }
        }

        // The worker checks this between reads: pause and cancel must not wait
        // for a blocking socket to time out.
        val job = currentCoroutineContext()[Job]

        // Transient failures retry quietly; the user only sees "failed" after
        // several attempts. State changes made meanwhile end the run.
        var attempt = 0
        var refreshes = 0
        var fullRestarts = 0
        var lastReceivedBytes = record.receivedBytes
        var lastHlsSegment = record.hlsSegment

        // The no-progress deadline is measured from here for a download that has never
        // written a byte, and from its last advance for one that has.
        if (record.lastProgressAt == 0L) {
            DownloadStore.update(this, id) { it.copy(lastProgressAt = System.currentTimeMillis()) }
        }
        // A season queued at once keeps links that were signed when it was added, and
        // by the time a late episode starts the signature can be hours old. Mint a
        // fresh one now, the way the player does; the stored link stays as the fallback.
        val linkAge = System.currentTimeMillis() - record.linkRefreshedAt
        if (!record.data.isNullOrBlank() &&
            (record.linkRefreshedAt == 0L || linkAge > LINK_MAX_AGE_MS)
        ) {
            markStage(id, "refresh")
            refreshLinkBounded(id)
        }

        while (true) {
            // The record changes under us: a refresh swaps the link, and the container
            // that link serves decides which downloader runs and what is left to fetch.
            val latest = DownloadStore.find(this, id) ?: return
            try {
                coroutineScope {
                    if (latest.isHls) downloadHls(id, job)
                    else downloadDirect(id, job)
                }
                if (latest.subUrl != null && DownloadStore.find(this, id)?.subtitleUri == null) {
                    downloadSubtitle(id)
                }
                if (latest.posterUrl != null && DownloadStore.find(this, id)?.posterUri == null) {
                    downloadPoster(id)
                }
                // Finished means the file on disk is the whole file, not that the
                // downloader ran out of work. A short file must never be called done.
                val finished = DownloadStore.find(this, id)
                val onDisk = finished?.fileUri?.let { DownloadLocations.fileLength(this, it) } ?: 0L
                val expected = finished?.totalBytes ?: 0L
                val estimated = finished?.totalBytesApproximate ?: false
                if (!estimated && expected > 0L && onDisk > 0L && onDisk < expected) {
                    Log.w(
                        TAG,
                        "runDownload(): id=$id ended short: $onDisk of $expected bytes on disk, " +
                            "not marking it done",
                    )
                    parkForRetry(id, "short")
                    return
                }
                Log.d(TAG, "runDownload(): completed successfully id=$id ($onDisk bytes on disk)")
                // The estimate that filled the bar while downloading is not
                // the size on disk: once the file is finished, the bytes that
                // were written are the only honest number to show.
                DownloadStore.update(this, id) { d ->
                    d.copy(
                        totalBytes = if (onDisk > 0L) onDisk else d.receivedBytes,
                        receivedBytes = if (onDisk > 0L) onDisk else d.receivedBytes,
                        totalBytesApproximate = false,
                        restartedFromZero = false,
                        stage = "done",
                    )
                }
                DownloadStore.updateState(this, id, DownloadStore.STATE_DONE)
                updateNotification()
                return
            } catch (e: CancellationException) {
                Log.d(TAG, "runDownload(): cancelled id=$id")
                throw e
            } catch (e: LinkExpiredException) {
                // Retrying this URL can never work. Ask the provider for a fresh one and
                // carry on from the saved segment or byte offset instead of telling him
                // to add the episode again.
                Log.w(TAG, "runDownload(): link expired for id=$id (HTTP ${e.code})")
                val refreshed = if (refreshes < MAX_LINK_REFRESHES) {
                    refreshLinkBounded(id)
                } else {
                    LinkRefresh.FAILED
                }
                if (refreshed == LinkRefresh.REFRESHED) {
                    refreshes++
                    Log.d(TAG, "runDownload(): refreshed the link for id=$id, continuing")
                    continue
                }
                if (refreshed == LinkRefresh.PLAN_CHANGED) {
                    // The new link serves a different container, and there are hours on
                    // disk. Splicing is wrong and silently starting over is worse.
                    DownloadStore.updateState(
                        this,
                        id,
                        DownloadStore.STATE_FAILED,
                        getString(R.string.download_error_plan_changed),
                        DownloadStore.FAILURE_OTHER,
                    )
                    updateNotification()
                    return
                }
                // The stored link is dead and the provider has not given a usable
                // one either. Start the whole file again before giving up: a fresh
                // resolve often lands on a different server.
                if (fullRestarts < MAX_FULL_RESTARTS && hasInternet()) {
                    fullRestarts++
                    Log.w(TAG, "runDownload(): link dead for id=$id, restarting from zero ($fullRestarts)")
                    resetForRestart(id)
                    refreshLinkBounded(id)
                    attempt = 0
                    refreshes = 0
                    lastReceivedBytes = 0L
                    lastHlsSegment = 0
                    continue
                }
                DownloadStore.updateState(
                    this,
                    id,
                    DownloadStore.STATE_FAILED,
                    "HTTP ${e.code}",
                    DownloadStore.FAILURE_OTHER,
                )
                updateNotification()
                return
            } catch (e: TargetFileException) {
                val message = when (e.failure) {
                    DownloadLocations.TargetFailure.NO_FOLDER -> getString(R.string.download_error_no_folder)
                    DownloadLocations.TargetFailure.NO_SPACE -> getString(R.string.download_error_space)
                    else -> getString(R.string.download_error_target_file)
                }
                Log.e(TAG, "runDownload(): target file refused for id=$id (${e.failure})", e)
                DownloadStore.updateState(
                    this,
                    id,
                    DownloadStore.STATE_FAILED,
                    message,
                    DownloadStore.FAILURE_OTHER,
                )
                updateNotification()
                return
            } catch (e: NoAudioVariantException) {
                Log.w(TAG, "runDownload(): no variant with audio for id=$id", e)
                DownloadStore.updateState(
                    this,
                    id,
                    DownloadStore.STATE_FAILED,
                    getString(R.string.download_error_no_audio),
                    DownloadStore.FAILURE_OTHER,
                )
                updateNotification()
                return
            } catch (e: NotEnoughSpaceException) {
                Log.e(TAG, "runDownload(): not enough space for id=$id", e)
                DownloadStore.updateState(
                    this,
                    id,
                    DownloadStore.STATE_FAILED,
                    getString(R.string.download_error_space),
                    DownloadStore.FAILURE_SPACE,
                )
                updateNotification()
                return
            } catch (e: ServerOverloadException) {
                // An overloaded server is the host's problem, not this file's. This used
                // to sleep right here, inside the job: the coroutine kept its slot for
                // the whole backoff, so with two slots allowed only one file was ever
                // moving and the panel sat at "1 downloading" while the other slot
                // snoozed. Hand it back to the queue instead: the slot is released now,
                // the bytes stay on disk, and the item returns when the host has rested.
                val current = DownloadStore.find(this, id)
                val currentBytes = current?.receivedBytes ?: 0L
                val currentSegment = current?.hlsSegment ?: 0
                val advanced = currentBytes > lastReceivedBytes || currentSegment > lastHlsSegment
                if (advanced) {
                    lastReceivedBytes = currentBytes
                    lastHlsSegment = currentSegment
                }
                val strikes = synchronized(active) {
                    val count = if (advanced) 1 else (overloadStrikes[id] ?: 0) + 1
                    overloadStrikes[id] = count
                    count
                }
                // The same mirror keeps answering 502 while it is overloaded, so from
                // the third strike on ask the provider for another one, the way the
                // player walks its mirror list. refreshLink keeps the partial file only
                // when the new link serves the same container.
                val refreshed = if (strikes >= OVERLOAD_STRIKES_BEFORE_MIRROR) {
                    refreshLinkBounded(id)
                } else {
                    LinkRefresh.FAILED
                }
                if (strikes >= OVERLOAD_STRIKES_LIMIT && refreshed != LinkRefresh.REFRESHED) {
                    Log.e(TAG, "runDownload(): server stayed busy for id=$id after $strikes strikes", e)
                    DownloadStore.updateState(
                        this,
                        id,
                        DownloadStore.STATE_FAILED,
                        serverOverloadErrorMessage(e.code),
                        DownloadStore.FAILURE_SERVER,
                    )
                    updateNotification()
                    return
                }
                Log.w(
                    TAG,
                    "Server overloaded (HTTP ${e.code}) for id=$id, strike $strikes, " +
                        "mirror refresh=$refreshed, parking",
                )
                parkForRetry(id, "overload")
                return
            } catch (t: Throwable) {
                // A pause, a cancel or a Wi-Fi stop closed the socket, which surfaces here
                // as an IOException. That is not a network failure: parking it would undo
                // what the user asked for, and the record's state already says so.
                val stateNow = DownloadStore.find(this, id)?.state
                if (stateNow != null && stateNow != DownloadStore.STATE_DOWNLOADING) {
                    Log.d(TAG, "runDownload(): id=$id stopped while its call was open (state=$stateNow)")
                    return
                }
                Log.w(TAG, "runDownload(): attempt $attempt failed for id=$id: ${t.message}")
                if (AppPrefs.downloadWifiOnly(this) && !isOnWifi()) {
                    Log.d(TAG, "runDownload(): Wi-Fi lost for id=$id, re-queuing")
                    parkForRetry(id, "wifi")
                    return
                }
                // A link that is down is not a failed download. Waiting costs nothing
                // and keeps the attempt budget for errors that are the host's fault.
                // Without this a dropout longer than the budget ended the download for
                // good, and nothing in the app brought it back by itself.
                if (!hasInternet() || isNetworkError(t)) {
                    val lastProgress = DownloadStore.find(this, id)?.lastProgressAt ?: 0L
                    val stalledFor = if (lastProgress > 0L) {
                        System.currentTimeMillis() - lastProgress
                    } else {
                        0L
                    }
                    // Ten minutes with no byte written while a network is up is not a
                    // dropout. Try one fresh link, then stop hiding it behind a 0 percent
                    // bar: an error he can act on beats a silent wait.
                    if (hasInternet() && stalledFor > NO_PROGRESS_DEADLINE_MS) {
                        Log.w(TAG, "runDownload(): no progress for ${stalledFor / 1_000}s on id=$id")
                        if (refreshLinkBounded(id) == LinkRefresh.REFRESHED) {
                            DownloadStore.update(this, id) {
                                it.copy(lastProgressAt = System.currentTimeMillis())
                            }
                            continue
                        }
                        if (fullRestarts < MAX_FULL_RESTARTS) {
                            fullRestarts++
                            Log.w(TAG, "runDownload(): stalled for good on id=$id, restarting from zero ($fullRestarts)")
                            resetForRestart(id)
                            refreshLinkBounded(id)
                            attempt = 0
                            refreshes = 0
                            lastReceivedBytes = 0L
                            lastHlsSegment = 0
                            continue
                        }
                        DownloadStore.updateState(
                            this,
                            id,
                            DownloadStore.STATE_FAILED,
                            getString(R.string.download_error_stalled),
                            DownloadStore.FAILURE_OTHER,
                        )
                        updateNotification()
                        return
                    }
                    // The attempt counter is a local of this run, so a park restarted it
                    // and a download that could never succeed parked and retried for ever.
                    // This one lives with the service and only a byte on disk resets it.
                    val strikes = synchronized(active) {
                        val count = (networkStrikes[id] ?: 0) + 1
                        networkStrikes[id] = count
                        count
                    }
                    if (strikes >= NETWORK_STRIKES_LIMIT) {
                        Log.e(TAG, "runDownload(): id=$id failed $strikes times in a row, giving up")
                        DownloadStore.updateState(
                            this,
                            id,
                            DownloadStore.STATE_FAILED,
                            getString(R.string.download_error_network),
                            DownloadStore.FAILURE_NETWORK,
                        )
                        updateNotification()
                        return
                    }
                    Log.d(TAG, "runDownload(): no usable network for id=$id, parking until it returns (strike $strikes)")
                    parkForRetry(id, "network")
                    return
                }
                // A drop that advanced the file is not a failed attempt: keep
                // resuming until five consecutive attempts stall.
                val current = DownloadStore.find(this, id)
                val currentBytes = current?.receivedBytes ?: 0L
                val currentSegment = current?.hlsSegment ?: 0
                if (downloadAdvanced(lastReceivedBytes, lastHlsSegment, currentBytes, currentSegment)) {
                    attempt = 0
                    lastReceivedBytes = currentBytes
                    lastHlsSegment = currentSegment
                    touchProgress(id)
                }
                attempt++
                if (attempt >= 5) {
                    // Last resort: nothing to resume from any more. Throw the
                    // partial file away, take a fresh link and start at zero.
                    if (fullRestarts < MAX_FULL_RESTARTS && hasInternet() && !isNetworkError(t)) {
                        fullRestarts++
                        Log.w(TAG, "runDownload(): restarting id=$id from zero (full restart $fullRestarts)", t)
                        resetForRestart(id)
                        refreshLinkBounded(id)
                        attempt = 0
                        refreshes = 0
                        lastReceivedBytes = 0L
                        lastHlsSegment = 0
                        continue
                    }
                    Log.e(TAG, "runDownload(): max attempts reached for id=$id", t)
                    DownloadStore.updateState(
                        this,
                        id,
                        DownloadStore.STATE_FAILED,
                        t.message ?: t.javaClass.simpleName,
                        DownloadStore.FAILURE_OTHER,
                    )
                    updateNotification()
                    return
                }
                delay(5_000)
                // Re-read: the user may have paused or cancelled meanwhile.
                if (DownloadStore.find(this, id)?.state != DownloadStore.STATE_DOWNLOADING) {
                    Log.d(TAG, "runDownload(): state changed while backing off for id=$id, aborting")
                    return
                }
            }
        }
    }

    private class NotEnoughSpaceException : IOException("Not enough free space")

    /**
     * Which of the five things went wrong. The queue retries only what can come back on
     * its own: a network drop, a timeout, a busy server. Storage and a stop are not.
     */
    private fun classifyFailure(t: Throwable): String = when {
        t is ServerOverloadException -> DownloadStore.FAILURE_SERVER
        t is NotEnoughSpaceException -> DownloadStore.FAILURE_SPACE
        t is TargetFileException -> DownloadStore.FAILURE_STORAGE
        t is StorageTimeoutException -> DownloadStore.FAILURE_STORAGE
        isCancelledError(t) -> DownloadStore.FAILURE_CANCELLED
        isStorageError(t) -> DownloadStore.FAILURE_STORAGE
        isTimeoutError(t) -> DownloadStore.FAILURE_TIMEOUT
        isNetworkError(t) -> DownloadStore.FAILURE_NETWORK
        else -> DownloadStore.FAILURE_OTHER
    }

    /** A storage call that never answered. Not retried against the same place. */
    internal class StorageTimeoutException(what: String) : IOException("Storage did not answer: $what")

    internal class ServerOverloadException(val code: Int) : IOException("Server overloaded (HTTP $code)")

    /**
     * A 401, 403 or 410: the host's signed link is gone. Retrying the same URL can
     * never work, so this is caught separately and answered with a fresh link from
     * the provider instead of spending the attempt budget.
     */
    internal class LinkExpiredException(val code: Int) : IOException("HTTP $code")

    /**
     * Every HLS variant on offer is video-only. Saving that would look finished and
     * play silent, so it stops here with a reason instead.
     */
    internal class NoAudioVariantException : IOException("No HLS variant with audio")

    /**
     * The target file could not be created at all. [failure] says which step refused,
     * so the row can name the reason instead of one generic sentence.
     */
    internal class TargetFileException(val failure: DownloadLocations.TargetFailure?) :
        IOException("Cannot create the target file: $failure")

    /** One place that turns a status code into the right exception. */
    private fun httpFailure(code: Int): IOException = when {
        isServerOverload(code) -> ServerOverloadException(code)
        code == 401 || code == 403 || code == 410 -> LinkExpiredException(code)
        else -> IOException("HTTP $code")
    }

    private fun checkAlive(job: Job?) {
        if (job != null && !job.isActive) throw CancellationException("download stopped")
    }

    /**
     * Puts a download back in the queue instead of counting the attempt as failed.
     * The pump starts it again when the delay is up, and a network callback starts
     * it the moment the link is back, so a dropout of any length costs nothing.
     */
    /** When the host behind [url] may be probed again, or 0 when it is not resting. */
    private fun hostReadyAt(url: String): Long {
        val remaining = HostBreaker.remaining(HostBreaker.hostOf(url))
        return if (remaining > 0L) System.currentTimeMillis() + remaining else 0L
    }

    private fun parkForRetry(id: String, reason: String) {
        // A host that has been failing for everything else gets a longer rest, so
        // eleven episodes cannot each probe the same dead server every twenty seconds.
        val record = DownloadStore.find(this, id)
        val host = record?.linkUrl?.let { HostBreaker.hostOf(it) } ?: ""
        if (reason != "wifi") HostBreaker.fail(host)
        val wait = maxOf(NETWORK_RECHECK_MS, HostBreaker.remaining(host))
        val retryAt = System.currentTimeMillis() + wait
        DownloadStore.update(this, id) {
            it.copy(
                state = DownloadStore.STATE_QUEUED,
                retryAt = retryAt,
                failureKind = null,
                error = null,
                bytesPerSecond = 0L,
            )
        }
        DownloadStore.flush(this)
        Log.d(TAG, "parkForRetry(): id=$id reason=$reason host=$host, next try in ${wait / 1_000}s")
        updateNotification()
        pumpHandler?.postDelayed({ requestPump() }, wait)
    }

    /** Marks a download that is making progress, which is what the deadline watches. */    private fun touchProgress(id: String) {
        DownloadStore.update(this, id) { it.copy(lastProgressAt = System.currentTimeMillis()) }
        val host = DownloadStore.find(this, id)?.linkUrl?.let { HostBreaker.hostOf(it) } ?: ""
        HostBreaker.succeed(host)
        // A file that is moving is not being refused by its server, so the next 502
        // starts the strike count again.
        synchronized(active) {
            overloadStrikes.remove(id)
            stallStrikes.remove(id)
            networkStrikes.remove(id)
        }
    }

    /** True when the active network claims internet access at all. */
    private fun hasInternet(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Mints a fresh link for a record from its own provider, the same call the player
     * makes when playback starts. A stored link is a snapshot: hosts sign them, the
     * signature ages out, and a season queued at once keeps links signed hours before
     * their episode's turn. That is what used to end as "add it again".
     *
     * Returns true when the record now holds a usable link. Progress is kept unless the
     * container changed, because a half-written file of the other kind cannot be
     * continued.
     */
    private suspend fun refreshLink(id: String): LinkRefresh {
        val record = DownloadStore.find(this, id) ?: return LinkRefresh.FAILED
        val data = record.data?.takeIf { it.isNotBlank() } ?: return LinkRefresh.FAILED
        val api = Engine.provider(record.apiName) ?: run {
            Log.d(TAG, "refreshLink(): provider ${record.apiName} is not loaded for id=$id")
            return LinkRefresh.FAILED
        }
        // Providers resolve their extractors on several threads at once, so the
        // callbacks append to synchronized lists and the result is snapshotted.
        val links = Collections.synchronizedList(mutableListOf<ExtractorLink>())
        val subs = Collections.synchronizedList(mutableListOf<SubtitleFile>())
        val result = Engine.guarded(
            minOf(api.loadLinksTimeoutMs ?: REFRESH_TIMEOUT_MS, REFRESH_TIMEOUT_MS),
        ) {
            api.loadLinks(
                data,
                false,
                { sub -> runCatching { subs.add(sub) } },
                { link -> runCatching { links.add(link) } },
            )
        }
        if (result.isFailure) {
            logWarning(TAG, "refreshLink(): ${record.apiName} failed for id=$id: ${result.exceptionOrNull()?.message}")
            return LinkRefresh.FAILED
        }
        val usable = synchronized(links) { links.toList() }
            .filter { it.type == ExtractorLinkType.VIDEO || it.type == ExtractorLinkType.M3U8 }
        if (usable.isEmpty()) {
            logWarning(TAG, "refreshLink(): no usable link from ${record.apiName} for id=$id")
            return LinkRefresh.FAILED
        }
        // A provider can return several mirrors for the same episode. The official
        // CloudStream walks that list and moves to the next one when a link fails;
        // before this, a refresh that kept handing back the same dead mirror could
        // not get through even when a working one was on offer. Links already tried
        // for this record are skipped, and the list is reset once all have been used.
        val tried = (record.triedLinkUrls + record.linkUrl).distinct()
        val untried = usable.filterNot { it.url in tried }
        val pool = untried.ifEmpty { usable }
        // The same server when the provider still offers it, otherwise the best of the
        // same container so a half-written file stays continuable.
        val picked = pool.firstOrNull { it.name == record.linkName }
            ?: pool.filter { (it.type == ExtractorLinkType.M3U8) == record.isHls }.maxByOrNull { it.quality }
            ?: pool.maxByOrNull { it.quality }
            ?: return LinkRefresh.FAILED
        val hls = picked.type == ExtractorLinkType.M3U8
        val containerChanged = hls != record.isHls
        // A fresh link that serves a different container is a different plan, not a
        // resume. With nothing written it is a clean start; with hours on disk it must
        // not be spliced, and it must not silently start over either. It fails with the
        // reason, and the retry he presses builds a new generation from zero.
        val planChanged = containerChanged && (record.receivedBytes > 0L || record.hlsSegment > 0)
        if (containerChanged) {
            record.fileUri?.let { DownloadLocations.delete(this, it) }
        }
        val freshSub = synchronized(subs) { subs.toList() }.let { list ->
            list.firstOrNull { it.lang.equals(record.subLang, ignoreCase = true) } ?: list.firstOrNull()
        }
        DownloadStore.update(this, id) { d ->
            d.copy(
                linkUrl = picked.url,
                linkName = picked.name,
                quality = picked.quality,
                headers = picked.getAllHeaders(),
                streamType = if (hls) "hls" else "direct",
                linkRefreshedAt = System.currentTimeMillis(),
                triedLinkUrls = if (untried.isEmpty()) listOf(picked.url) else (tried + picked.url),
                fileUri = if (containerChanged) null else d.fileUri,
                receivedBytes = if (containerChanged) 0L else d.receivedBytes,
                totalBytes = if (containerChanged) 0L else d.totalBytes,
                hlsSegment = if (containerChanged) 0 else d.hlsSegment,
                hlsSegmentOffset = if (containerChanged) 0L else d.hlsSegmentOffset,
                hlsInitWritten = if (containerChanged) false else d.hlsInitWritten,
                directPieces = if (containerChanged) 0 else d.directPieces,
                directPieceOffset = if (containerChanged) 0L else d.directPieceOffset,
                subUrl = freshSub?.url ?: d.subUrl,
                subLang = freshSub?.lang ?: d.subLang,
                subtitleUri = if (freshSub != null) null else d.subtitleUri,
                lastProgressAt = System.currentTimeMillis(),
                error = null,
            )
        }
        DownloadStore.flush(this)
        Log.d(TAG, "refreshLink(): id=$id now uses server '${picked.name}', containerChanged=$containerChanged, planChanged=$planChanged")
        return if (planChanged) LinkRefresh.PLAN_CHANGED else LinkRefresh.REFRESHED
    }

    private enum class LinkRefresh { REFRESHED, FAILED, PLAN_CHANGED }

    /**
     * A foreground service does not keep the CPU awake on its own: with the screen
     * off a transfer can sit between packets and look stuck. The lock is renewed on
     * every pump and dropped as soon as the queue goes idle.
     */
    private fun holdWakeLock() {
        val manager = getSystemService(PowerManager::class.java) ?: return
        val lock = wakeLock ?: manager
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kodastream:downloads")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        if (!lock.isHeld) lock.acquire(WAKE_LOCK_TIMEOUT_MS)
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    /** One file of bytes: streams to the target and resumes with HTTP Range. */
    private suspend fun downloadDirect(id: String, job: Job?) {
        val record = DownloadStore.find(this, id) ?: return
        val resume = record.receivedBytes > 0
        markStage(id, "storage")
        val target = bounded("ensureTarget") {
            DownloadLocations.ensureTarget(this, record, fresh = !resume)
        } ?: throw StorageTimeoutException("ensureTarget")
        var uri = target.uri ?: throw TargetFileException(target.failure)
        markStage(id, "transfer")
        var startOffset = if (resume) DownloadLocations.fileLength(this, uri) else 0L

        val client = clientFor(record)
        val connections = effectiveConnections(
            configured = directConcurrency(AppPrefs.downloadSegmentConcurrency(this)),
            runningDownloads = synchronized(active) { active.size },
        )
        if (connections > 1) {
            // One small range request decides whether this server can serve the
            // file in parallel pieces at all.
            val probe = probeRange(client, record)
            val resumingPieces = record.directPieceSize > 0L &&
                record.directPieces > 0 &&
                record.directTotal == probe.total
            if (shouldSegmentDirect(probe.supported, probe.total, connections) &&
                (startOffset == 0L || resumingPieces)
            ) {
                val pool = segmentClient(client, connections)
                val finished = try {
                    downloadDirectSegmented(
                        id = id,
                        job = job,
                        uri = uri,
                        record = record,
                        pool = pool,
                        total = probe.total,
                        connections = connections,
                        tempDir = directTempDir(id),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // A network failure is not the pool's fault and not a reason to
                    // throw work away: keep the staged pieces and let the queue park
                    // and come back to them.
                    if (isNetworkError(t)) throw t
                    // Anything else: drop the staged pieces and finish on one
                    // connection instead of failing the download.
                    logWarning(TAG, "Multi-connection download failed (${t.message}); falling back to one connection")
                    directTempDir(id).deleteRecursively()
                    DownloadStore.update(this, id) { d ->
                        d.copy(directPieces = 0, directPieceOffset = 0L, directPieceSize = 0L, directTotal = 0L)
                    }
                    false
                }
                if (finished) return
                // Whatever reached the file is a valid prefix; carry on from it.
                startOffset = DownloadLocations.fileLength(this, uri)
                DownloadStore.update(this, id) { d -> d.copy(receivedBytes = startOffset) }
            }
        }

        val headers = safeHeaders(record.headers)
        val request = Request.Builder()
            .url(record.linkUrl)
            .headers(headers.toHeaders())
            .apply {
                if (headers.keys.none { it.equals("user-agent", ignoreCase = true) }) {
                    header("User-Agent", USER_AGENT)
                }
                if (startOffset > 0) header("Range", "bytes=$startOffset-")
            }
            .build()

        runDownloadCall(id, client, request) { response ->
            if (isServerOverload(response.code)) throw ServerOverloadException(response.code)
            val decision = resumeDecision(
                startOffset = startOffset,
                responseCode = response.code,
                contentRange = response.header("Content-Range"),
                contentLength = response.body?.contentLength() ?: -1L,
            )
            if (decision == ResumeAction.ERROR) throw httpFailure(response.code)

            if (decision == ResumeAction.RESTART_FROM_ZERO) {
                logWarning("DownloadService", "Server ignored Range, restarting from 0")
                DownloadLocations.delete(this, uri)
                val again = DownloadLocations.ensureTarget(this, record, fresh = true)
                uri = again.uri ?: throw TargetFileException(again.failure)
                startOffset = 0L
                DownloadStore.update(this, id) { d -> d.copy(restartedFromZero = true) }
            }

            val directType = response.body?.contentType()?.toString()?.lowercase().orEmpty()
            if (directType.startsWith("text/html") || directType.startsWith("application/json")) {
                throw IOException("Not media: $directType")
            }
            val contentLength = response.body?.contentLength() ?: -1L
            val partial = response.code == 206
            val total = when {
                partial && contentLength >= 0 -> startOffset + contentLength
                contentLength >= 0 -> contentLength
                record.totalBytes > 0 -> record.totalBytes
                else -> 0L
            }

            // Enough room? When the size is unknown, demand a 100MB cushion.
            val free = DownloadLocations.freeBytes(this)
            val remaining = if (total > 0) total - startOffset else 100L * 1024 * 1024
            if (DownloadLocations.shouldBlockForSpace(free, remaining)) throw NotEnoughSpaceException()

            DownloadStore.update(this, id) { d ->
                d.copy(fileUri = uri, receivedBytes = startOffset, totalBytes = total)
            }

            val input = response.body?.byteStream() ?: throw IOException("Empty body")
            var received = startOffset
            var lastPublish = System.currentTimeMillis()
            var lastPublishBytes = startOffset
            var rate = 0L
            try {
                DownloadLocations.openOutput(this, uri, append = startOffset > 0).use { output ->
                    // An append stream that truncated on open would splice the tail of the
                    // file over its own head; check the length the file really has now.
                    if (startOffset > 0 && DownloadLocations.fileLength(this, uri) < startOffset) {
                        throw IOException("Storage truncated the file on open")
                    }
                    val buffer = ByteArray(512 * 1024)
                    while (true) {
                        checkAlive(job)
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        received += read
                        val now = System.currentTimeMillis()
                        if (now - lastPublish > 900) {
                            // The rate is measured from the bytes this loop
                            // already counts, so no extra polling is needed.
                            rate = smoothedBytesPerSecond(
                                previous = rate,
                                deltaBytes = received - lastPublishBytes,
                                elapsedMs = now - lastPublish,
                            )
                            lastPublish = now
                            lastPublishBytes = received
                            DownloadStore.updateProgress(this, id, received, total, bytesPerSecond = rate)
                            notifyProgress()
                        }
                    }
                    output.flush()
                }
            } catch (t: Throwable) {
                // Persist exactly what reached the file so the retry resumes
                // there instead of losing the last progress tick.
                DownloadStore.update(this, id) { d ->
                    d.copy(receivedBytes = DownloadLocations.fileLength(this@DownloadService, uri))
                }
                throw t
            }
            // A short body must retry, not pass as a finished download.
            if (contentLength >= 0 && received < startOffset + contentLength) {
                throw IOException("Incomplete download: $received/${startOffset + contentLength} bytes")
            }
            DownloadStore.updateProgress(this, id, received, total)
        }
    }

    private class Segment(
        val url: String,
        val key: Pair<String, String>?,
        /** EXT-X-BYTERANGE length, or -1 when the segment is the whole resource. */
        val rangeLength: Long = -1L,
        val rangeOffset: Long = 0L,
    )

    /** An HLS stream: fetch the playlist, download every segment (AES-128 aware), append to one .ts file. */
    private suspend fun downloadHls(id: String, job: Job?) {
        val record = DownloadStore.find(this, id) ?: return
        val resume = record.hlsSegment > 0 || record.hlsInitWritten
        markStage(id, "storage")
        val target = bounded("ensureTarget") {
            DownloadLocations.ensureTarget(this, record, fresh = !resume)
        } ?: throw StorageTimeoutException("ensureTarget")
        val uri = target.uri ?: throw TargetFileException(target.failure)

        markStage(id, "playlist")
        val playlistUrl = record.linkUrl
        var text = fetchText(playlistUrl, record)
        var mediaPlaylistUrl = playlistUrl
        var variantBits = 0L
        if (text.contains("#EXT-X-STREAM-INF")) {
            val variantUrl = selectDownloadVariant(text, playlistUrl)
                ?: throw NoAudioVariantException()
            variantBits = variantBandwidth(text, playlistUrl, variantUrl)
            mediaPlaylistUrl = variantUrl
            text = fetchText(variantUrl, record)
        }

        var mediaSequence = 0L
        var currentKey: Pair<String, String>? = null
        // A byterange tag belongs to the next segment line; an offset left out means
        // "straight after the previous range of the same resource".
        var pendingRangeLength = -1L
        var pendingRangeOffset = 0L
        var nextRangeOffset = 0L
        val segments = ArrayList<Segment>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith("#EXT-X-MEDIA-SEQUENCE") ->
                    mediaSequence = trimmed.substringAfter(":").toLongOrNull() ?: 0

                trimmed.startsWith("#EXT-X-KEY") -> {
                    // METHOD=NONE ends encryption for the segments that follow. It is a
                    // valid tag, not an unsupported format.
                    when {
                        trimmed.contains("METHOD=NONE") -> currentKey = null
                        trimmed.contains("METHOD=AES-128") -> {
                            val keyUri = Regex("URI=\"([^\"]+)\"").find(trimmed)?.groupValues?.get(1) ?: ""
                            val iv = Regex("IV=0[xX]([0-9a-fA-F]+)").find(trimmed)?.groupValues?.get(1) ?: ""
                            currentKey = absolute(mediaPlaylistUrl, keyUri) to iv
                        }
                        else -> throw IOException(getString(R.string.download_unsupported))
                    }
                }

                trimmed.startsWith("#EXT-X-BYTERANGE") -> {
                    val spec = trimmed.substringAfter(":", "").trim()
                    val length = spec.substringBefore('@').trim().toLongOrNull()
                    if (length != null && length > 0L) {
                        pendingRangeLength = length
                        pendingRangeOffset = spec.substringAfter('@', "").trim().toLongOrNull()
                            ?: nextRangeOffset
                    }
                }

                trimmed.isNotEmpty() && !trimmed.startsWith("#") -> {
                    segments.add(
                        Segment(
                            url = absolute(mediaPlaylistUrl, trimmed),
                            key = currentKey,
                            rangeLength = pendingRangeLength,
                            rangeOffset = pendingRangeOffset,
                        ),
                    )
                    if (pendingRangeLength > 0L) {
                        nextRangeOffset = pendingRangeOffset + pendingRangeLength
                        pendingRangeLength = -1L
                        pendingRangeOffset = 0L
                    }
                }
            }
        }
        if (segments.isEmpty()) throw IOException("No segments in the playlist")

        val mapUri = extractMapUri(text)
        val initUrl = mapUri?.let { absolute(mediaPlaylistUrl, it) }

        val free = DownloadLocations.freeBytes(this)
        if (DownloadLocations.shouldBlockForSpace(free, 50L * 1024 * 1024)) throw NotEnoughSpaceException()

        // The playlist is the resume identity. A segment number only means something
        // inside the playlist it was counted in, so the fingerprint covers every segment
        // in order with its key and byte range, plus the init segment.
        val playlistKey = hlsPlaylistFingerprint(
            mediaSequence = mediaSequence,
            initUri = initUrl,
            parts = segments.map { segment ->
                "${segment.url}|${segment.key?.first.orEmpty()}|${segment.key?.second.orEmpty()}|" +
                    "${segment.rangeLength}@${segment.rangeOffset}"
            },
        )
        val samePlaylist = record.hlsPlaylistKey.isBlank() || record.hlsPlaylistKey == playlistKey
        DownloadStore.update(this, id) { d ->
            d.copy(fileUri = uri, hlsTotal = segments.size, hlsPlaylistKey = playlistKey)
        }

        // The playlist states how long the stream runs and how fast it is
        // encoded, so the size is known before the first segment arrives
        // instead of only at the end. It is an estimate - flagged as one -
        // because the segments are variable bitrate.
        val expectedBytes = expectedHlsBytes(
            durationSeconds = playlistDurationSeconds(text),
            bitsPerSecond = playlistBitsPerSecond(text, variantBits),
        )
        if (expectedBytes > 0L) {
            DownloadStore.update(this, id) { d ->
                d.copy(totalBytes = expectedBytes, totalBytesApproximate = true)
            }
        }

        // The segment index on its own is not a safe resume point: the process
        // can die after a segment's bytes reached the file but before the index
        // was saved, and resuming from the stale index would append that segment
        // a second time. The saved offset is the file length that belongs to the
        // index, so a resume cuts everything past it and fetches that segment
        // again instead of duplicating it.
        val plan = if (resume && samePlaylist) {
            planHlsResume(
                committedSegment = record.hlsSegment,
                committedOffset = record.hlsSegmentOffset,
                actualLength = DownloadLocations.fileLength(this, uri),
            )
        } else if (resume) {
            // The provider handed back a different playlist: the saved segment is not the
            // same piece of video any more. Start the file again rather than splice two
            // streams, and say so instead of pretending nothing happened.
            Log.w(TAG, "downloadHls(): playlist changed for id=$id, starting the file again")
            DownloadStore.update(this, id) { d -> d.copy(restartedFromZero = true) }
            HlsResumePlan(startIndex = 0, truncateTo = 0L, rewriteInit = true)
        } else {
            HlsResumePlan(startIndex = 0, truncateTo = 0L, rewriteInit = false)
        }
        var index = plan.startIndex
        var receivedBytes = plan.truncateTo
        var initDone = record.hlsInitWritten && !plan.rewriteInit && plan.truncateTo > 0L
        if (resume) {
            if (DownloadLocations.fileLength(this, uri) != plan.truncateTo) {
                DownloadLocations.truncate(this, uri, plan.truncateTo)
            }
            DownloadStore.update(this, id) { d ->
                d.copy(
                    receivedBytes = plan.truncateTo,
                    hlsSegment = plan.startIndex,
                    hlsInitWritten = initDone,
                    bytesPerSecond = 0L,
                )
            }
            DownloadStore.flush(this)
        }

        // Segments are fetched ahead of the append cursor by a bounded pool and
        // appended the moment the next one in playlist order has landed. There
        // is no window to wait for: fetchers keep filling the lookahead while
        // the appender writes, so the network stays busy through an append and
        // the append never waits for a segment that is still in flight.
        markStage(id, "segments")
        val concurrency = effectiveConnections(
            configured = segmentConcurrency(AppPrefs.downloadSegmentConcurrency(this)),
            runningDownloads = synchronized(active) { active.size },
        )
        val tempDir = segmentTempDir(id)
        tempDir.deleteRecursively()
        val keyCache = HashMap<String, ByteArray>()
        val client = clientFor(record)
        val segmentPool = if (concurrency > 1) segmentClient(client, concurrency) else null
        val service = this

        // The resume point is written on a clock, not on every segment. One
        // write is a full synchronous serialization of the download list, and
        // the debounced store write already lands at most every two seconds, so
        // committing per segment bought almost no freshness for hundreds of
        // writes an episode. The saved point is always at or behind the bytes on
        // disk: a kill re-fetches the second or two that were not committed
        // instead of duplicating a segment.
        var lastCommitAt = 0L
        var lastCommitSegment = index
        fun commitResumePoint(atSegment: Int, atOffset: Long) {
            lastCommitAt = System.currentTimeMillis()
            lastCommitSegment = atSegment
            DownloadStore.updateProgress(
                context = service,
                id = id,
                bytes = atOffset,
                total = 0L,
                hlsSegment = atSegment,
                hlsSegmentOffset = atOffset,
            )
            DownloadStore.flush(service)
        }

        var rate = 0L
        try {
            DownloadLocations.openOutput(this, uri, append = plan.truncateTo > 0L).use { output ->
                // A provider that opens an append stream by truncating the file would
                // leave a short file that still looks whole. Check before writing.
                if (plan.truncateTo > 0L && DownloadLocations.fileLength(this, uri) < plan.truncateTo) {
                    throw IOException("Storage truncated the file on open (${DownloadLocations.fileLength(this, uri)} of ${plan.truncateTo})")
                }
                if (initUrl != null && !initDone && index == 0) {
                    checkAlive(job)
                    val initBytes = fetchBytesWith(client, initUrl, record)
                    output.write(initBytes)
                    output.flush()
                    receivedBytes += initBytes.size
                    initDone = true
                    DownloadStore.updateProgress(
                        context = this,
                        id = id,
                        bytes = receivedBytes,
                        total = 0L,
                        hlsSegment = 0,
                        hlsInitWritten = true,
                        hlsSegmentOffset = receivedBytes,
                    )
                    DownloadStore.flush(this)
                }

                var pooled = segmentPool != null
                if (pooled && segmentPool != null) {
                    try {
                    // Rolling pipeline. [index] is the append cursor and the
                    // lookahead slides with it, so there is no batch boundary to
                    // idle at. A segment that lands out of order waits in
                    // [staged] until the cursor reaches it; nothing is written
                    // to the target out of playlist order.
                    val staged = ConcurrentHashMap<Int, File>()
                    val signals = HashMap<Int, CompletableDeferred<Unit>>()
                    val permits = Semaphore(concurrency)
                    var scheduled = index
                    var sampleBytes = receivedBytes
                    var sampleAt = System.currentTimeMillis()
                    coroutineScope {
                        while (index < segments.size) {
                            checkAlive(job)
                            val lookaheadEnd = segmentWindowEnd(index, segments.size, concurrency)
                            while (scheduled < lookaheadEnd) {
                                val segmentIndex = scheduled++
                                val signal = CompletableDeferred<Unit>()
                                signals[segmentIndex] = signal
                                launch(Dispatchers.IO) {
                                    try {
                                        val file = File(tempDir, segmentTempName(segmentIndex))
                                        var attempt = 0
                                        while (true) {
                                            try {
                                                permits.withPermit {
                                                    checkAlive(job)
                                                    fetchSegmentToFile(
                                                        client = segmentPool,
                                                        record = record,
                                                        segment = segments[segmentIndex],
                                                        index = segmentIndex,
                                                        mediaSequence = mediaSequence,
                                                        keyCache = keyCache,
                                                        file = file,
                                                    )
                                                }
                                                break
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: ServerOverloadException) {
                                                // The host is overloaded, not this
                                                // one segment: the download-level
                                                // backoff owns that case.
                                                throw e
                                            } catch (t: Throwable) {
                                                // One slow or flaky segment retries
                                                // in place. It never drops the rest
                                                // of the episode to one connection.
                                                attempt++
                                                if (attempt >= SEGMENT_ATTEMPTS) throw t
                                                delay(segmentRetryDelayMs(attempt))
                                            }
                                        }
                                        staged[segmentIndex] = file
                                        signal.complete(Unit)
                                    } catch (e: CancellationException) {
                                        signal.completeExceptionally(e)
                                        throw e
                                    } catch (t: Throwable) {
                                        signal.completeExceptionally(t)
                                        throw t
                                    }
                                }
                            }

                            // Wait for the one segment the file needs next; the
                            // rest keep downloading while it lands.
                            signals.getValue(index).await()
                            val run = readyRunLength(index, segments.size) { staged.containsKey(it) }
                            // The run is fixed before the first write: the cursor
                            // moves inside this loop, and reading it per file made
                            // every staged segment after the first jump ahead, so
                            // the file got one run of segments and then a hole
                            // while the cursor still reached the end.
                            val appends = stagedAppendOrder(
                                windowStart = index,
                                stagedCount = run,
                                total = segments.size,
                            )
                            for (append in appends) {
                                checkAlive(job)
                                if (shouldCommitResume(
                                        segmentsSince = append.segmentIndex - lastCommitSegment,
                                        sinceCommitMs = System.currentTimeMillis() - lastCommitAt,
                                    )
                                ) {
                                    commitResumePoint(append.segmentIndex, receivedBytes)
                                }
                                val file = staged.remove(append.segmentIndex) ?: continue
                                signals.remove(append.segmentIndex)
                                receivedBytes += appendSegmentFile(output, file)
                                file.delete()
                                index = append.segmentIndex + 1
                                DownloadStore.updateProgress(
                                    context = service,
                                    id = id,
                                    bytes = receivedBytes,
                                    total = 0L,
                                    hlsSegment = index,
                                    hlsSegmentOffset = receivedBytes,
                                )
                            }
                            if (appends.isNotEmpty()) {
                                rate = smoothedBytesPerSecond(
                                    previous = rate,
                                    deltaBytes = receivedBytes - sampleBytes,
                                    elapsedMs = System.currentTimeMillis() - sampleAt,
                                )
                                sampleBytes = receivedBytes
                                sampleAt = System.currentTimeMillis()
                                DownloadStore.updateProgress(
                                    context = service,
                                    id = id,
                                    bytes = receivedBytes,
                                    total = 0L,
                                    bytesPerSecond = rate,
                                )
                                notifyProgress()
                            }
                        }
                    }
                    commitResumePoint(segments.size, receivedBytes)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ServerOverloadException) {
                        // The host is overloaded, not the pool: the download-level backoff owns it.
                        throw e
                    } catch (t: Throwable) {
                        // One bad segment used to unwind the whole download and spend an
                        // attempt. Now the staged files are dropped and the same run
                        // finishes on one connection, so a flaky link degrades instead of
                        // failing. Anything that stops the single connection too still
                        // reaches the retry loop, which parks it until the link is back.
                        logWarning(TAG, "Segment pool failed (${t.message}); continuing on one connection")
                        tempDir.deleteRecursively()
                        pooled = false
                    }
                }
                if (!pooled) {
                    // One connection: fetch and append a segment at a time.
                    while (index < segments.size) {
                        checkAlive(job)
                        if (shouldCommitResume(
                                segmentsSince = index - lastCommitSegment,
                                sinceCommitMs = System.currentTimeMillis() - lastCommitAt,
                            )
                        ) {
                            commitResumePoint(index, receivedBytes)
                        }
                        val segment = segments[index]
                        val segmentStartedAt = System.currentTimeMillis()
                        val bytes = fetchSegmentBytes(client, record, segment, index, mediaSequence, keyCache)
                        output.write(bytes)
                        output.flush()
                        index++
                        receivedBytes += bytes.size
                        rate = smoothedBytesPerSecond(
                            previous = rate,
                            deltaBytes = bytes.size.toLong(),
                            elapsedMs = System.currentTimeMillis() - segmentStartedAt,
                        )
                        DownloadStore.updateProgress(
                            context = service,
                            id = id,
                            bytes = receivedBytes,
                            total = 0L,
                            hlsSegment = index,
                            hlsSegmentOffset = receivedBytes,
                            bytesPerSecond = rate,
                        )
                        notifyProgress()
                    }
                    commitResumePoint(segments.size, receivedBytes)
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /** Where the pieces of a multi-connection direct download wait for their turn. */
    private fun directTempDir(id: String): File =
        File(File(filesDir, "direct_parts"), id.hashCode().toString())

    /**
     * One byte with a Range header: 206 plus a Content-Range total means the
     * server can serve this file in pieces. A 200 means it ignored the range,
     * and the body is closed unread.
     */
    private fun probeRange(client: OkHttpClient, record: DownloadStore.Download): RangeProbe {
        val request = Request.Builder()
            .url(record.linkUrl)
            .headers(safeHeaders(record.headers).toHeaders())
            .apply {
                if (record.headers.keys.none { it.equals("user-agent", ignoreCase = true) }) {
                    header("User-Agent", USER_AGENT)
                }
                header("Range", "bytes=0-0")
            }
            .build()
        return try {
            runDownloadCall(record.id, client, request) { response ->
                if (isServerOverload(response.code)) throw ServerOverloadException(response.code)
                if (response.code == 206) {
                    val total = response.header("Content-Range")
                        ?.substringAfterLast('/')
                        ?.trim()
                        ?.toLongOrNull()
                        ?: -1L
                    val acceptRanges = response.header("Accept-Ranges")
                        ?.contains("bytes", ignoreCase = true) == true
                    RangeProbe(supported = acceptRanges && total > 0L, total = total)
                } else {
                    val total = response.body?.contentLength() ?: -1L
                    RangeProbe(supported = false, total = total)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // A dropped connection says nothing about the server's range support.
            // Pretending it did made the downloader fall through to a single
            // connection with no resume state, and start the file again.
            if (isNetworkError(t)) throw t
            RangeProbe(supported = false, total = -1L)
        }
    }

    /** Fetches one byte range into [file]; throws unless the server sends exactly that range. */
    private fun fetchRangeToFile(
        client: OkHttpClient,
        record: DownloadStore.Download,
        range: ByteRange,
        file: File,
    ) {
        runDownloadCall(record.id, client, requestForRange(record, range)) { response ->
            if (isServerOverload(response.code)) throw ServerOverloadException(response.code)
            if (response.code != 206) throw IOException("Range not honoured: HTTP ${response.code}")
            val declared = contentRangeStart(response.header("Content-Range"))
            if (declared != range.start) {
                throw IOException("Range started at $declared, asked for ${range.start}")
            }
            val body = response.body ?: throw IOException("Empty body")
            var written = 0L
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                    }
                }
            }
            if (written != range.length) throw IOException("Short range: $written/${range.length} bytes")
        }
    }

    private fun requestForRange(record: DownloadStore.Download, range: ByteRange): Request =
        Request.Builder()
            .url(record.linkUrl)
            .headers(safeHeaders(record.headers).toHeaders())
            .apply {
                if (record.headers.keys.none { it.equals("user-agent", ignoreCase = true) }) {
                    header("User-Agent", USER_AGENT)
                }
                header("Range", "bytes=${range.start}-${range.end}")
            }
            .build()

    /** Fetches one round of pieces into cache files with the shared pool; throws if any fails. */
    private suspend fun stagePieces(
        job: Job?,
        client: OkHttpClient,
        record: DownloadStore.Download,
        dir: File,
        firstPiece: Int,
        ranges: List<ByteRange>,
    ): List<File> = coroutineScope {
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Cannot create the piece cache")
        val staged = ranges.mapIndexed { offset, range ->
            async(Dispatchers.IO) {
                checkAlive(job)
                val file = File(dir, "piece_${firstPiece + offset}.part")
                fetchRangeToFile(client, record, range, file)
                file
            }
        }
        staged.awaitAll()
    }

    /**
     * A direct file over several Range connections: pieces are staged in cache
     * files and appended to the target in order, so the target is still written
     * sequentially. Returns true when the file is complete; false means the
     * caller should carry on with one connection.
     */
    private suspend fun downloadDirectSegmented(
        id: String,
        job: Job?,
        uri: String,
        record: DownloadStore.Download,
        pool: OkHttpClient,
        total: Long,
        connections: Int,
        tempDir: File,
    ): Boolean {
        val pieceSize = directPieceSize(total, connections)
        if (pieceSize <= 0L) return false
        val actual = DownloadLocations.fileLength(this, uri)
        val plan = planDirectResume(
            recordedPieces = record.directPieces,
            recordedOffset = record.directPieceOffset,
            recordedTotal = record.directTotal,
            recordedPieceSize = record.directPieceSize,
            actualLength = actual,
            total = total,
        ) ?: return false

        val free = DownloadLocations.freeBytes(this)
        if (DownloadLocations.shouldBlockForSpace(free, (total - plan.truncateTo).coerceAtLeast(0L))) {
            throw NotEnoughSpaceException()
        }

        if (actual != plan.truncateTo) DownloadLocations.truncate(this, uri, plan.truncateTo)
        var received = plan.truncateTo
        var pieceIndex = plan.startPiece
        DownloadStore.update(this, id) { d ->
            d.copy(
                receivedBytes = received,
                totalBytes = total,
                directPieces = pieceIndex,
                directPieceOffset = received,
                directPieceSize = pieceSize,
                directTotal = total,
                bytesPerSecond = 0L,
            )
        }
        DownloadStore.flush(this)

        tempDir.deleteRecursively()
        var rate = 0L
        try {
            DownloadLocations.openOutput(this, uri, append = received > 0L).use { output ->
                if (received > 0L && DownloadLocations.fileLength(this, uri) < received) {
                    throw IOException("Storage truncated the file on open")
                }
                while (true) {
                    checkAlive(job)
                    val ranges = (0 until connections).mapNotNull { offset ->
                        pieceRange(total, pieceSize, pieceIndex + offset)
                    }
                    if (ranges.isEmpty()) break
                    val windowStartedAt = System.currentTimeMillis()
                    val windowBytesBefore = received
                    val staged = stagePieces(
                        job = job,
                        client = pool,
                        record = record,
                        dir = tempDir,
                        firstPiece = pieceIndex,
                        ranges = ranges,
                    )
                    for (i in staged.indices) {
                        checkAlive(job)
                        // The resume point is on disk before the bytes go in, the
                        // same discipline the sequential paths use.
                        DownloadStore.updateProgress(
                            context = this,
                            id = id,
                            bytes = received,
                            total = total,
                            directPieces = pieceIndex,
                            directPieceOffset = received,
                        )
                        DownloadStore.flush(this)
                        received += appendSegmentFile(output, staged[i])
                        staged[i].delete()
                        pieceIndex++
                        DownloadStore.updateProgress(
                            context = this,
                            id = id,
                            bytes = received,
                            total = total,
                            directPieces = pieceIndex,
                            directPieceOffset = received,
                        )
                    }
                    rate = smoothedBytesPerSecond(
                        previous = rate,
                        deltaBytes = received - windowBytesBefore,
                        elapsedMs = System.currentTimeMillis() - windowStartedAt,
                    )
                    DownloadStore.updateProgress(this, id, received, total, bytesPerSecond = rate)
                    notifyProgress()
                }
                output.flush()
            }
        } finally {
            tempDir.deleteRecursively()
        }

        if (received != total) throw IOException("Incomplete download: $received/$total bytes")
        DownloadStore.updateProgress(this, id, received, total)
        return true
    }

    /** Where parallel segments wait before they are appended in order. */
    private fun segmentTempDir(id: String): File =
        File(File(filesDir, "hls_segments"), id.hashCode().toString())

    /**
     * A client for the segment pool: same connection pool, interceptors and
     * signed headers as the player's, with its own dispatcher so the pool is
     * bounded and one host never gets more than [MAX_SEGMENT_REQUESTS_PER_HOST]
     * connections at a time.
     */
    private fun segmentClient(base: OkHttpClient, concurrency: Int): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = concurrency
            maxRequestsPerHost = segmentPerHostCap(concurrency)
        }
        return base.newBuilder().dispatcher(dispatcher).build()
    }

    /** Copies one staged segment into the target file; returns the bytes written. */
    private fun appendSegmentFile(output: OutputStream, file: File): Long {
        var written = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                written += read
            }
        }
        output.flush()
        return written
    }

    /**
     * One segment, decrypted when the playlist gave it a key. The AES key is
     * fetched once per playlist and reused, not once per segment.
     */
    private fun fetchSegmentBytes(
        client: OkHttpClient,
        record: DownloadStore.Download,
        segment: Segment,
        index: Int,
        mediaSequence: Long,
        keyCache: MutableMap<String, ByteArray>,
    ): ByteArray {
        val raw = fetchBytesWith(client, segment.url, record)
        val key = segment.key ?: return raw
        val (keyUrl, ivHex) = key
        val keyBytes = synchronized(keyCache) {
            keyCache.getOrPut(keyUrl) { fetchBytesWith(client, keyUrl, record) }
        }
        if (keyBytes.size != 16) throw IOException("Bad AES key length ${keyBytes.size}")
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            IvParameterSpec(segmentIv(ivHex, mediaSequence + index)),
        )
        return cipher.doFinal(raw)
    }

    /**
     * The IV a segment is decrypted with: the playlist's own when it states one,
     * otherwise the segment's media sequence number, big endian.
     */
    private fun segmentIv(ivHex: String, sequence: Long): ByteArray =
        if (ivHex.isNotBlank()) {
            ivHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        } else {
            ByteArray(16).also { buffer ->
                var n = sequence
                for (i in 15 downTo 0) {
                    buffer[i] = (n and 0xFF).toByte()
                    n = n shr 8
                }
            }
        }

    /**
     * One segment straight into its cache file. The body is copied block by
     * block and an encrypted one is decrypted through a cipher stream, so no
     * segment is ever held whole in memory - which is what lets several of them
     * be in flight on a phone.
     */
    private fun fetchSegmentToFile(
        client: OkHttpClient,
        record: DownloadStore.Download,
        segment: Segment,
        index: Int,
        mediaSequence: Long,
        keyCache: MutableMap<String, ByteArray>,
        file: File,
    ) {
        // A byte range inside an encrypted segment needs the cipher state of everything
        // before it, which this downloader does not keep. Refuse it rather than write
        // garbage that still looks like a finished file.
        if (segment.rangeLength > 0L && segment.key != null) {
            throw IOException(getString(R.string.download_unsupported))
        }
        val cipher = segment.key?.let { (keyUrl, ivHex) ->
            val keyBytes = synchronized(keyCache) {
                keyCache.getOrPut(keyUrl) { fetchBytesWith(client, keyUrl, record) }
            }
            // AES-128 is exactly 16 bytes. Anything else is a challenge page or a
            // rotated key, and decrypting with it would write garbage into the file.
            if (keyBytes.size != 16) throw IOException("Bad AES key length ${keyBytes.size}")
            Cipher.getInstance("AES/CBC/NoPadding").apply {
                init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(keyBytes, "AES"),
                    IvParameterSpec(segmentIv(ivHex, mediaSequence + index)),
                )
            }
        }
        var declaredLength = -1L
        val request = requestFor(segment.url, client, record.headers).newBuilder().apply {
            if (segment.rangeLength > 0L) {
                val end = segment.rangeOffset + segment.rangeLength - 1L
                header("Range", "bytes=${segment.rangeOffset}-$end")
            }
        }.build()
        runDownloadCall(record.id, client, request) { response ->
            if (!response.isSuccessful) throw httpFailure(response.code)
            if (segment.rangeLength > 0L) {
                if (response.code != 206) throw IOException("Byte range not honoured: HTTP ${response.code}")
                val start = contentRangeStart(response.header("Content-Range"))
                if (start != null && start != segment.rangeOffset) {
                    throw IOException("Byte range started at $start, asked for ${segment.rangeOffset}")
                }
            }
            val body = response.body ?: throw IOException("Empty body")
            declaredLength = body.contentLength()
            // A host that answers a segment request with its own error page is not
            // serving media: appending it would leave a hole that still looks whole.
            val mediaType = body.contentType()?.toString()?.lowercase().orEmpty()
            if (mediaType.startsWith("text/html") ||
                mediaType.startsWith("application/json") ||
                mediaType.startsWith("text/plain")
            ) {
                throw IOException("Not media: $mediaType")
            }
            body.byteStream().use { raw ->
                val input = if (cipher == null) raw else CipherInputStream(raw, cipher)
                file.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                    }
                }
                if (input !== raw) input.close()
            }
        }
        // An empty or truncated body is not a segment: appending it would leave
        // a hole in the file that still looks like a complete download.
        if (file.length() == 0L) throw IOException("Empty segment $index")
        if (declaredLength >= 0 && file.length() != declaredLength) {
            throw IOException("Short segment $index: ${file.length()}/$declaredLength")
        }
    }

    /** Saves the provider's subtitle beside the video, same folder, same name. */
    private fun downloadSubtitle(id: String) {
        val record = DownloadStore.find(this, id) ?: return
        try {
            val subUrl = record.subUrl ?: return
            val bytes = fetchBytes(subUrl, record)
            val ext = subUrl.substringBefore('?').substringAfterLast('.', "").lowercase()
            val safeExt = if (ext in setOf("srt", "ass", "ssa", "vtt", "ttml")) ext else "vtt"
            val mime = when (safeExt) {
                "srt" -> "application/x-subrip"
                "ass", "ssa" -> "text/x-ssa"
                "ttml" -> "application/ttml+xml"
                else -> "text/vtt"
            }
            // "<video base>.<language>.<ext>", next to its video.
            val langSuffix = record.subLang
                ?.replace(Regex("[^A-Za-z0-9]"), "")
                ?.lowercase()
                ?.take(8)
                ?.ifBlank { null }
                ?: "sub"
            val subName = record.fileName.substringBeforeLast('.') + "." + langSuffix + "." + safeExt
            val folder = record.folderUri ?: DownloadLocations.resolveFolder(this, record) ?: return

            val uri: String? = if (folder.startsWith("content://")) {
                // fromSingleUri cannot create files - resolve through the tree.
                DownloadLocations.createFileInFolder(this, folder, subName, mime)?.also { created ->
                    DownloadLocations.openOutput(this, created, append = false).use { it.write(bytes) }
                }
            } else {
                val dir = File(Uri.parse(folder).path!!)
                dir.mkdirs()
                val file = File(dir, subName)
                file.delete()
                file.writeBytes(bytes)
                Uri.fromFile(file).toString()
            }
            if (uri != null) {
                DownloadStore.update(this, id) { it.copy(subtitleUri = uri) }
            }
        } catch (_: Throwable) {
            // A missing subtitle never fails the video download.
        }
    }

    private fun downloadPoster(id: String) {
        val record = DownloadStore.find(this, id) ?: return
        try {
            val bytes = fetchBytes(record.posterUrl ?: return, record)
            // Thumbnails live in the app's own storage; the user's download
            // folder holds only video files.
            val dir = File(filesDir, "download_posters").apply { mkdirs() }
            val file = File(dir, "${record.id.hashCode()}.jpg")
            file.writeBytes(bytes)
            DownloadStore.update(this, id) { it.copy(posterUri = Uri.fromFile(file).toString()) }
        } catch (_: Throwable) {
        }
    }

    // ---- small helpers ----

    private fun requestFor(url: String, http: OkHttpClient, headers: Map<String, String>): Request =
        Request.Builder()
            .url(url)
            .headers(safeHeaders(headers).toHeaders())
            .apply {
                if (headers.keys.none { it.equals("user-agent", ignoreCase = true) }) {
                    header("User-Agent", USER_AGENT)
                }
            }
            .build()

    private fun fetchText(url: String, record: DownloadStore.Download): String =
        runDownloadCall(record.id, clientFor(record), requestFor(url, clientFor(record), record.headers)) { response ->
            if (!response.isSuccessful) throw httpFailure(response.code)
            response.body?.string() ?: throw IOException("Empty body")
        }

    private fun fetchBytes(url: String, record: DownloadStore.Download): ByteArray =
        fetchBytesWith(clientFor(record), url, record)

    private fun fetchBytesWith(client: OkHttpClient, url: String, record: DownloadStore.Download): ByteArray =
        runDownloadCall(record.id, client, requestFor(url, client, record.headers)) { response ->
            if (!response.isSuccessful) throw httpFailure(response.code)
            response.body?.bytes() ?: throw IOException("Empty body")
        }

    private fun absolute(base: String, relative: String): String = try {
        URI(base).resolve(relative).toString()
    } catch (_: Throwable) {
        relative
    }

    private fun isOnWifi(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            return manager.allNetworks.any { net ->
                val netCaps = manager.getNetworkCapabilities(net)
                netCaps != null &&
                    netCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    netCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }
        return false
    }

    private fun actionPending(action: String, titleRes: Int, icon: Int): NotificationCompat.Action =
        NotificationCompat.Action(
            icon,
            getString(titleRes),
            PendingIntent.getService(
                this,
                action.hashCode(),
                Intent(this, DownloadService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )

    private fun buildNotification(): Notification {
        val all = DownloadStore.current(this)
        val running = all.filter { it.state == DownloadStore.STATE_DOWNLOADING }
        val queued = all.count { it.state == DownloadStore.STATE_QUEUED }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentTitle(getString(R.string.download_notification_channel))

        val wifiOnly = AppPrefs.downloadWifiOnly(this)
        val onWifi = isOnWifi()
        val notifState = resolveDownloadNotificationState(
            hasRunning = running.isNotEmpty(),
            hasQueued = queued > 0,
            wifiOnly = wifiOnly,
            onWifi = onWifi,
            hasNetwork = hasInternet(),
        )

        when (notifState) {
            DownloadNotificationState.WAITING_FOR_WIFI -> {
                val first = running.firstOrNull() ?: all.firstOrNull { it.state == DownloadStore.STATE_QUEUED }
                if (first != null) {
                    builder.setContentTitle(first.title)
                }
                builder.setContentText(getString(R.string.download_waiting_wifi))
            }
            DownloadNotificationState.WAITING_FOR_NETWORK -> {
                val first = running.firstOrNull() ?: all.firstOrNull { it.state == DownloadStore.STATE_QUEUED }
                if (first != null) {
                    builder.setContentTitle(first.title)
                }
                builder.setContentText(getString(R.string.download_waiting_network))
            }
            DownloadNotificationState.DOWNLOADING -> {
                val first = running.first()
                val fraction = first.progressFraction
                builder.setContentTitle(first.title)
                    .setProgress(100, (fraction.coerceAtLeast(0f) * 100).toInt(), fraction < 0f)
                    .setContentText(getString(R.string.download_notification_count, running.size + queued))
            }
            DownloadNotificationState.QUEUED,
            DownloadNotificationState.IDLE -> {
                builder.setContentText(getString(R.string.download_queued))
            }
        }

        if (running.isNotEmpty() || queued > 0) {
            builder.addAction(
                actionPending(
                    ACTION_PAUSE_ALL,
                    R.string.download_notification_pause_all,
                    android.R.drawable.ic_media_pause,
                ),
            )
            // No delete action here: a notification button is one stray tap away and
            // deleting is irreversible. Stopping the queue is what a notification needs
            // to offer; deleting lives in the app, where it asks first.
        }
        return builder.build()
    }

    /** Progress-tick notification: same content, but at most one rebuild every two seconds. */
    private fun notifyProgress() {
        val now = System.currentTimeMillis()
        if (now - lastNotificationAt < NOTIFICATION_MIN_INTERVAL_MS) return
        lastNotificationAt = now
        updateNotification()
    }

    private fun updateNotification() {
        // Pumps run whether or not the visible state moved, so the notification is only
        // rebuilt when what it says actually changes.
        val signature = notificationSignature()
        if (signature == lastNotificationSignature) return
        lastNotificationSignature = signature
        lastNotificationAt = System.currentTimeMillis()
        try {
            notifications.notify(NOTIFICATION_ID, buildNotification())
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS denied: the work continues, unseen.
        }
    }

    /** What the notification would say right now, cheap enough to compute on every pump. */
    private fun notificationSignature(): String {
        val all = DownloadStore.current(this)
        val running = all.filter { it.state == DownloadStore.STATE_DOWNLOADING }
        val queued = all.count { it.state == DownloadStore.STATE_QUEUED }
        val state = resolveDownloadNotificationState(
            hasRunning = running.isNotEmpty(),
            hasQueued = queued > 0,
            wifiOnly = AppPrefs.downloadWifiOnly(this),
            onWifi = isOnWifi(),
            hasNetwork = hasInternet(),
        )
        val first = running.firstOrNull() ?: all.firstOrNull { it.state == DownloadStore.STATE_QUEUED }
        val percent = first?.progressFraction?.takeIf { it >= 0f }?.let { (it * 100).toInt() } ?: -1
        return "$state|${running.size}|$queued|${first?.id}|$percent"
    }
}

enum class ResumeAction {
    APPEND,
    RESTART_FROM_ZERO,
    ERROR
}

/**
 * Pure helper for deciding how to resume or start a direct download based on the
 * initial file offset and the server's HTTP response code.
 */
internal fun resumeDecision(
    startOffset: Long,
    responseCode: Int,
    contentRange: String? = null,
    contentLength: Long = -1L,
): ResumeAction {
    if (startOffset < 0L) return ResumeAction.ERROR
    return when {
        responseCode == 416 -> ResumeAction.RESTART_FROM_ZERO
        startOffset == 0L && responseCode == 200 -> ResumeAction.APPEND
        startOffset == 0L && responseCode == 206 ->
            // A ranged answer to a whole-file request still has to begin at zero.
            if (contentRangeStart(contentRange) == 0L) ResumeAction.APPEND else ResumeAction.ERROR
        startOffset > 0L && responseCode == 200 -> ResumeAction.RESTART_FROM_ZERO
        startOffset > 0L && responseCode == 206 -> {
            val start = contentRangeStart(contentRange)
            when {
                // A 206 that does not say where it starts cannot be spliced anywhere.
                start == null -> ResumeAction.ERROR
                start != startOffset -> ResumeAction.ERROR
                contentLength >= 0L && !contentRangeMatches(contentRange, start, contentLength) ->
                    ResumeAction.ERROR
                else -> ResumeAction.APPEND
            }
        }
        else -> ResumeAction.ERROR
    }
}

/** The first byte a `Content-Range: bytes X-Y/Z` header claims, or null when unreadable. */
internal fun contentRangeStart(header: String?): Long? {
    val spec = header?.substringAfter("bytes", "")?.trim().orEmpty()
    if (spec.isEmpty()) return null
    val range = spec.substringBefore('/')
    val start = range.substringBefore('-').trim().toLongOrNull() ?: return null
    return if (start >= 0L) start else null
}

/** True when the declared range is exactly the bytes the body should carry. */
internal fun contentRangeMatches(header: String?, start: Long, contentLength: Long): Boolean {
    val spec = header?.substringAfter("bytes", "")?.trim().orEmpty()
    if (spec.isEmpty()) return false
    val range = spec.substringBefore('/')
    val from = range.substringBefore('-').trim().toLongOrNull() ?: return false
    val to = range.substringAfter('-', "").trim().toLongOrNull() ?: return false
    if (from != start) return false
    if (to < from) return false
    return (to - from + 1L) == contentLength
}

/** True when a failed attempt left more on disk than the previous failure did. */
internal fun downloadAdvanced(lastBytes: Long, lastSegment: Int, bytes: Long, segment: Int): Boolean =
    bytes > lastBytes || segment > lastSegment

/**
 * A small in-memory breaker per host, so a server that is failing for everyone does
 * not get probed by every episode in the queue. After five consecutive failures the host rests for a minute; one success closes it again.
 * It is deliberately not persisted: a restart should try again.
 */
internal object HostBreaker {
    /** Consecutive failures that open a host's breaker, and how long it stays open. */
    private const val THRESHOLD = 3
    private const val OPEN_MS = 60_000L

    private val failures = HashMap<String, Int>()
    private val openUntil = HashMap<String, Long>()

    /** The host of a URL, without the www prefix, or "" when it cannot be parsed. */
    fun hostOf(url: String): String = try {
        URI(url).host?.lowercase()?.removePrefix("www.").orEmpty()
    } catch (_: Throwable) {
        ""
    }

    @Synchronized
    fun remaining(host: String): Long {
        if (host.isEmpty()) return 0L
        return ((openUntil[host] ?: 0L) - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    @Synchronized
    fun fail(host: String) {
        if (host.isEmpty()) return
        val count = (failures[host] ?: 0) + 1
        if (count >= THRESHOLD) {
            openUntil[host] = System.currentTimeMillis() + OPEN_MS
            failures.remove(host)
        } else {
            failures[host] = count
        }
    }

    @Synchronized
    fun succeed(host: String) {
        if (host.isEmpty()) return
        failures.remove(host)
        openUntil.remove(host)
    }
}

/**
 * True for the failures a lost, flapping or suspended link produces. These are
 * worth waiting out rather than spending the attempt budget on, and they are the
 * ones that must never leave a download marked failed.
 */
/** A call the app closed on purpose: OkHttp reports it as a plain IOException. */
internal fun isCancelledError(t: Throwable): Boolean {
    val text = t.message?.lowercase().orEmpty()
    return text.contains("canceled") || text.contains("cancelled")
}

/** The server was reachable but stopped answering in time. */
internal fun isTimeoutError(t: Throwable): Boolean {
    var cause: Throwable? = t
    var depth = 0
    while (cause != null && depth < 5) {
        if (cause is java.net.SocketTimeoutException) return true
        cause = cause.cause
        depth++
    }
    val text = t.message?.lowercase().orEmpty()
    return text.contains("timeout") || text.contains("timed out")
}

/** The bytes could not be written where they belong. Retrying the same place will not help. */
internal fun isStorageError(t: Throwable): Boolean {
    var cause: Throwable? = t
    var depth = 0
    while (cause != null && depth < 5) {
        if (cause is java.io.FileNotFoundException) return true
        val text = cause.message?.lowercase().orEmpty()
        if (text.contains("no space left") ||
            text.contains("enospc") ||
            text.contains("read-only file system") ||
            text.contains("permission denied") ||
            text.contains("failed to write") ||
            text.contains("is a directory")
        ) {
            return true
        }
        cause = cause.cause
        depth++
    }
    return false
}

internal fun isNetworkError(t: Throwable): Boolean {
    var cause: Throwable? = t
    var depth = 0
    while (cause != null && depth < 5) {
        when (cause) {
            is UnknownHostException,
            is SocketException,
            is InterruptedIOException,
            is SSLException,
            is EOFException,
            is java.net.ConnectException,
            is java.net.NoRouteToHostException -> return true
            else -> {
                // Okio reports a connection cut mid-body as a bare IOException, so
                // the message is the only signal there is. Reading that as a real
                // failure is what threw a partial file away when the network dropped.
                val text = cause.message?.lowercase().orEmpty()
                if (text.contains("unexpected end of stream") ||
                    text.contains("connection reset") ||
                    text.contains("broken pipe") ||
                    text.contains("connection abort") ||
                    text.contains("failed to connect") ||
                    text.contains("timeout")
                ) {
                    return true
                }
            }
        }
        cause = cause.cause
        depth++
    }
    return false
}

/** One small range request tells us whether a direct file can come in pieces. */
internal class RangeProbe(val supported: Boolean, val total: Long)

/** Below this size a direct file is not worth splitting. */
internal const val MIN_SEGMENTED_BYTES = 8L * 1024 * 1024L

/** Pieces smaller than this make the bookkeeping cost more than it saves. */
internal const val MIN_DIRECT_PIECE_BYTES = 4L * 1024 * 1024L

/** Direct-file connections: the shared setting allows up to eight. */
internal const val MAX_DIRECT_CONNECTIONS = 8

/** Pieces per connection in one round, so the pool does not idle between rounds. */
internal const val DIRECT_PIECES_PER_CONNECTION = 2

/** A half-open byte range, inclusive on both ends like HTTP Range. */
internal data class ByteRange(val start: Long, val end: Long) {
    val length: Long get() = end - start + 1L
}

/**
 * How many connections one download may open right now. Two downloads each opening four
 * connections to the same host is eight requests at once, and a host that answers that
 * with 502s then looks "overloaded" to a queue that caused it itself. While more than one
 * download is running, each keeps to a single connection.
 */
internal fun effectiveConnections(configured: Int, runningDownloads: Int): Int =
    if (runningDownloads > 1) 1 else configured.coerceAtLeast(1)

internal fun directConcurrency(configured: Int): Int =
    configured.coerceIn(1, MAX_DIRECT_CONNECTIONS)

/** True when this file can be fetched over several connections. */
internal fun shouldSegmentDirect(acceptRanges: Boolean, total: Long, connections: Int): Boolean =
    acceptRanges && total >= MIN_SEGMENTED_BYTES && directConcurrency(connections) > 1

/**
 * Size of one piece: the file split into two rounds of [connections] pieces,
 * never smaller than [MIN_DIRECT_PIECE_BYTES].
 */
internal fun directPieceSize(total: Long, connections: Int): Long {
    if (total <= 0L) return 0L
    val pieces = directConcurrency(connections) * DIRECT_PIECES_PER_CONNECTION
    val size = (total + pieces - 1L) / pieces
    return size.coerceAtLeast(MIN_DIRECT_PIECE_BYTES)
}

/** The range of piece [index], or null once the file is used up. */
internal fun pieceRange(total: Long, pieceSize: Long, index: Int): ByteRange? {
    if (total <= 0L || pieceSize <= 0L || index < 0) return null
    val start = pieceSize * index.toLong()
    if (start >= total) return null
    val end = minOf(start + pieceSize, total) - 1L
    return ByteRange(start, end)
}

/**
 * Where a multi-connection download has to continue. Null means the recorded
 * state cannot be trusted, and the caller resumes on one connection instead.
 */
internal data class DirectResumePlan(val startPiece: Int, val truncateTo: Long)

internal fun planDirectResume(
    recordedPieces: Int,
    recordedOffset: Long,
    recordedTotal: Long,
    recordedPieceSize: Long,
    actualLength: Long,
    total: Long,
): DirectResumePlan? {
    if (recordedPieces <= 0 && recordedOffset <= 0L) return DirectResumePlan(0, 0L)
    if (recordedPieceSize <= 0L) return null
    // A different total means a different layout: the recorded boundaries mean
    // nothing now, so the single-connection resume takes over.
    if (recordedTotal != total) return null
    if (actualLength < recordedOffset) return null
    return DirectResumePlan(recordedPieces.coerceAtLeast(0), recordedOffset.coerceAtLeast(0L))
}

/** Segment fetches in flight per download; 1 keeps the old sequential path. */
internal const val MAX_SEGMENT_CONCURRENCY = 6

/** The segment pool never opens more than this many connections to one host. */
internal const val MAX_SEGMENT_REQUESTS_PER_HOST = 4

/** Clamps the configured pool size into the range the downloader supports. */
internal fun segmentConcurrency(configured: Int): Int = configured.coerceIn(1, MAX_SEGMENT_CONCURRENCY)

/** Per-host connection cap for the segment pool. */
internal fun segmentPerHostCap(concurrency: Int): Int =
    segmentConcurrency(concurrency).coerceAtMost(MAX_SEGMENT_REQUESTS_PER_HOST)

/**
 * End (exclusive) of one parallel window: two segments staged per permit, so
 * the pool does not idle while the append catches up.
 */
internal fun segmentWindowEnd(index: Int, total: Int, concurrency: Int): Int =
    minOf(index + segmentConcurrency(concurrency) * 2, total)

/**
 * How many segments in a row, starting at [cursor], are already staged. The
 * appender writes exactly this run: fetches finish out of order, appends never
 * do, so the target stays a contiguous prefix of the playlist.
 */
internal fun readyRunLength(cursor: Int, total: Int, isStaged: (Int) -> Boolean): Int {
    var run = 0
    while (cursor + run < total && isStaged(cursor + run)) run++
    return run
}

/** How many appended segments may pass before the resume point is written again. */
internal const val HLS_COMMIT_SEGMENTS = 8

/** How long the resume point may stay unwritten while segments keep landing. */
internal const val HLS_COMMIT_INTERVAL_MS = 2_000L

/** Attempts one segment gets inside the pool before the download itself retries. */
internal const val SEGMENT_ATTEMPTS = 4

/**
 * Whether the resume point is due for a synchronous write. Committing less often
 * is safe - the saved point stays at or behind the file, so a kill re-fetches
 * what was not committed instead of duplicating a segment - and far cheaper
 * than a full store serialization per segment.
 */
internal fun shouldCommitResume(segmentsSince: Int, sinceCommitMs: Long): Boolean =
    segmentsSince >= HLS_COMMIT_SEGMENTS || sinceCommitMs >= HLS_COMMIT_INTERVAL_MS

/** Backoff before the next attempt at one segment: 0.5s, 1s, 2s, 4s, capped at 8s. */
internal fun segmentRetryDelayMs(attempt: Int): Long =
    (500L shl (attempt - 1).coerceIn(0, 4)).coerceAtMost(8_000L)

/**
 * One staged segment and where it goes: [segmentIndex] is the playlist slot it
 * belongs to, [position] its place in the staged list.
 */
internal data class StagedAppend(val segmentIndex: Int, val position: Int)

/**
 * The order a staged window is appended in, fixed before the first write: one
 * entry per staged file, playlist order, starting at [windowStart]. Skipping a
 * staged file here leaves a hole in the file while the cursor still walks past
 * the end of the playlist, so the download finishes short and looks complete.
 */
internal fun stagedAppendOrder(windowStart: Int, stagedCount: Int, total: Int): List<StagedAppend> =
    (0 until stagedCount)
        .map { offset -> StagedAppend(segmentIndex = windowStart + offset, position = offset) }
        .filter { it.segmentIndex < total }

/** Cache file name for one staged segment. */
internal fun segmentTempName(index: Int): String = "$index.part"

/** How long the playlist says the stream runs: the sum of its segment durations. */
internal fun playlistDurationSeconds(playlistText: String): Double =
    playlistText.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("#EXTINF:") }
        .sumOf { line ->
            line.removePrefix("#EXTINF:").substringBefore(',').trim().toDoubleOrNull() ?: 0.0
        }

/**
 * The stream's bitrate in bits per second: the media playlist's own
 * `#EXT-X-BITRATE` when it states one, otherwise the bandwidth the master
 * playlist advertised for the variant that is being downloaded.
 */
internal fun playlistBitsPerSecond(playlistText: String, fallbackBits: Long): Long {
    val declared = playlistText.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.startsWith("#EXT-X-BITRATE:") }
        ?.removePrefix("#EXT-X-BITRATE:")
        ?.trim()
        ?.toLongOrNull()
        ?.times(1000L)
    return declared ?: fallbackBits.coerceAtLeast(0L)
}

/** The size the playlist implies: how long it runs at the bitrate it declares. */
internal fun expectedHlsBytes(durationSeconds: Double, bitsPerSecond: Long): Long {
    if (durationSeconds <= 0.0 || bitsPerSecond <= 0L) return 0L
    return (durationSeconds * bitsPerSecond / 8.0).toLong()
}

/** The BANDWIDTH the master playlist lists for [variantUrl], or 0 when it is not there. */
internal fun variantBandwidth(masterText: String, baseUrl: String, variantUrl: String): Long {
    var pending = 0L
    for (line in masterText.lineSequence()) {
        val trimmed = line.trim()
        if (trimmed.startsWith("#EXT-X-STREAM-INF")) {
            pending = Regex("BANDWIDTH=(\\d+)").find(trimmed)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        } else if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
            val resolved = try {
                URI(baseUrl).resolve(trimmed).toString()
            } catch (_: Throwable) {
                trimmed
            }
            if (resolved == variantUrl) return pending
            pending = 0L
        }
    }
    return 0L
}

/**
 * Smooths a download rate for display: the newest sample gets a quarter of the
 * weight, so the number does not jump between progress ticks. Pure, so it is
 * testable without a device.
 */
internal fun smoothedBytesPerSecond(previous: Long, deltaBytes: Long, elapsedMs: Long): Long {
    if (deltaBytes <= 0L || elapsedMs <= 0L) return previous.coerceAtLeast(0L)
    val instant = deltaBytes * 1000L / elapsedMs
    if (previous <= 0L) return instant
    return ((previous * 3L) + instant) / 4L
}

/**
 * Where an interrupted HLS download has to continue, and how much of the file
 * survives. [truncateTo] is the length the file must be cut back to before the
 * first segment is fetched again; [startIndex] is the first segment still
 * missing; [rewriteInit] says the file was reset, so the init segment has to be
 * written again too.
 */
internal data class HlsResumePlan(
    val startIndex: Int,
    val truncateTo: Long,
    val rewriteInit: Boolean,
)

/**
 * Works out the resume point of an interrupted HLS download.
 *
 * [committedSegment] and [committedOffset] are the pair saved to disk before a
 * segment was appended, so the file can legitimately hold a partial segment
 * past [committedOffset]: those bytes are dropped. A record with no offset was
 * written by an older version and keeps the old behaviour of trusting the file,
 * except when the file holds bytes the record cannot explain at all.
 */
internal fun planHlsResume(
    committedSegment: Int,
    committedOffset: Long,
    actualLength: Long,
): HlsResumePlan {
    val segment = committedSegment.coerceAtLeast(0)
    val offset = committedOffset.coerceAtLeast(0L)
    val actual = actualLength.coerceAtLeast(0L)
    if (offset <= 0L) {
        // No committed boundary: an older record. Nothing but the init segment
        // can be in the file while the index still says zero segments, so those
        // bytes are unexplained and the download starts over.
        if (segment == 0 && actual > 0L) return HlsResumePlan(0, 0L, rewriteInit = true)
        return HlsResumePlan(segment, actual, rewriteInit = false)
    }
    // The record is ahead of the file: nothing on disk can be trusted.
    if (actual < offset) return HlsResumePlan(0, 0L, rewriteInit = true)
    return HlsResumePlan(segment, offset, rewriteInit = false)
}

/**
 * Extracts the URI attribute from the first #EXT-X-MAP tag in the playlist.
 * Used for fMP4 HLS streams that require an initialization segment before media segments.
 * Returns null if no #EXT-X-MAP tag or valid URI attribute is found.
 */
internal fun extractMapUri(playlistText: String): String? {
    for (line in playlistText.lineSequence()) {
        val trimmed = line.trim()
        if (trimmed.startsWith("#EXT-X-MAP")) {
            val uri = Regex("""\bURI\s*=\s*"([^"]+)"""").find(trimmed)?.groupValues?.get(1)
            if (!uri.isNullOrEmpty()) {
                return uri
            }
        }
    }
    return null
}

/**
 * Pure helper for selecting the best HLS variant to download.
 * Filters for standalone-playable variants (declares or muxes audio, non-trickplay),
 * selecting the highest resolution tie-broken by averageBitrate (then peakBitrate).
 * Returns null when the playlist is not a master playlist, and also when no
 * variant carries audio: the official CloudStream refuses that case rather than
 * saving a silent file, and a silent episode is worse than an error he can see.
 */
internal fun selectDownloadVariant(playlistText: String, baseUrl: String): String? {
    val parsed = try {
        HlsPlaylistParser.parse(baseUrl, playlistText)
    } catch (_: Throwable) {
        null
    }

    if (parsed != null && parsed.variants.isNotEmpty()) {
        val standalone = parsed.variants.filter { it.isPlayableStandalone(parsed) }
        val chosen = if (standalone.isEmpty()) {
            logWarning("DownloadService", "No standalone-playable HLS variant (none carries audio); refusing the download")
            null
        } else {
            standalone.maxWithOrNull(
                compareBy<HlsPlaylistParser.Variant>(
                    { v ->
                        if (v.format.width > 0 && v.format.height > 0) {
                            v.format.width.toLong() * v.format.height.toLong()
                        } else {
                            0L
                        }
                    },
                    { it.format.averageBitrate },
                    { it.format.peakBitrate }
                )
            )
        }
        return chosen?.let { extractVariantUrl(it) }
    }

    if (playlistText.contains("#EXT-X-STREAM-INF")) {
        logWarning("DownloadService", "HlsPlaylistParser found no variants; falling back to regex highest bandwidth")
        val lines = playlistText.lines().filter { it.isNotBlank() }
        var best: Pair<Long, String>? = null
        for (i in lines.indices) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val variant = lines.getOrNull(i + 1) ?: continue
                if (variant.startsWith("#")) continue
                val bandwidth = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                if (best == null || bandwidth > best.first) best = bandwidth to variant
            }
        }
        return best?.second?.let {
            try {
                URI(baseUrl).resolve(it).toString()
            } catch (_: Throwable) {
                it
            }
        }
    }

    return null
}

private fun logWarning(tag: String, message: String) {
    try {
        Log.w(tag, message)
    } catch (_: Throwable) {
        println("WARNING $tag: $message")
    }
}

private fun extractVariantUrl(variant: HlsPlaylistParser.Variant): String? {
    try {
        val method = variant.javaClass.methods.firstOrNull { it.name == "getUrl" }
        val result = method?.invoke(variant)?.toString()
        if (!result.isNullOrBlank()) return result
    } catch (_: Throwable) {
    }
    return Regex("""url=([^,\)]+)""").find(variant.toString())?.groupValues?.get(1)
}

enum class DownloadNotificationState {
    IDLE,
    WAITING_FOR_WIFI,
    WAITING_FOR_NETWORK,
    DOWNLOADING,
    QUEUED,
}

/**
 * Pure helper to resolve the foreground notification display state based on running/queued counts
 * and Wi-Fi gating conditions.
 */
internal fun resolveDownloadNotificationState(
    hasRunning: Boolean,
    hasQueued: Boolean,
    wifiOnly: Boolean,
    onWifi: Boolean,
    hasNetwork: Boolean = true,
): DownloadNotificationState {
    if (wifiOnly && !onWifi && (hasRunning || hasQueued)) {
        return DownloadNotificationState.WAITING_FOR_WIFI
    }
    if (!hasNetwork && (hasRunning || hasQueued)) {
        return DownloadNotificationState.WAITING_FOR_NETWORK
    }
    if (hasRunning) {
        return DownloadNotificationState.DOWNLOADING
    }
    if (hasQueued) {
        return DownloadNotificationState.QUEUED
    }
    return DownloadNotificationState.IDLE
}

/**
 * Pure helper to check if downloads should be blocked waiting for Wi-Fi.
 */
internal fun shouldBlockForWifi(wifiOnly: Boolean, onWifi: Boolean): Boolean =
    wifiOnly && !onWifi

/**
 * Pure helper deciding if a network availability/capability change event should trigger pump().
 * If wifiOnly is true, only networks with TRANSPORT_WIFI trigger pump().
 * If wifiOnly is false, any active network event triggers pump().
 */
internal fun shouldTriggerPumpOnNetworkEvent(wifiOnly: Boolean, hasWifi: Boolean): Boolean =
    !wifiOnly || hasWifi

/**
 * Pure helper calculating how many downloads can be started given the concurrency limit
 * and currently active job count.
 */
internal fun calculateAvailableSlots(maxConcurrent: Int, activeCount: Int): Int =
    (maxConcurrent - activeCount).coerceAtLeast(0)

/**
 * Pure helper filtering queued downloads to pick candidates ready to start:
 * only items with STATE_QUEUED and not already in the active jobs set,
 * limited to availableSlots.
 *
 * The store keeps records newest-first, which is right for the list on screen and
 * wrong for the queue: taking from the front started the last episode added. The
 * queue walks itself in [queuedOrder] instead.
 */
internal fun selectQueuedCandidates(
    queued: List<DownloadStore.Download>,
    activeIds: Set<String>,
    availableSlots: Int,
): List<DownloadStore.Download> {
    if (availableSlots <= 0) return emptyList()
    return queued
        .filter { it.state == DownloadStore.STATE_QUEUED && it.id !in activeIds }
        .sortedWith(queuedOrder)
        .take(availableSlots)
}

/**
 * The order the queue is walked in: whatever was queued first starts first, and a
 * batch queued in the same millisecond falls back to season and episode number.
 */
internal val queuedOrder: Comparator<DownloadStore.Download> =
    compareBy(
        { it.createdAt },
        { it.season ?: 0 },
        { it.episode ?: 0 },
        { it.id },
    )

/**
 * Pure helper to determine if an HTTP status code indicates server overload / rate limiting.
 */
internal fun isServerOverload(code: Int): Boolean = code == 502 || code == 503 || code == 429

/**
 * Pure helper for exponential backoff delay (in seconds) based on overload retry attempt.
 * Retry 1: 5s, Retry 2: 10s, Retry 3: 20s.
 */
/**
 * A stable identity for a media playlist: its media sequence, its length and the first
 * and last segment. A resume point measured in one playlist cannot be applied to
 * another, so the two keys are compared before any segment index is trusted.
 */
internal fun hlsPlaylistFingerprint(mediaSequence: Long, initUri: String?, parts: List<String>): String {
    if (parts.isEmpty()) return ""
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    digest.update("$mediaSequence|${initUri.orEmpty()}".toByteArray())
    for (part in parts) {
        digest.update(0x1F.toByte())
        digest.update(part.toByteArray())
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
}

internal fun serverOverloadBackoffDelaySeconds(attempt: Int): Int = when (attempt) {
    1 -> 5
    2 -> 10
    3 -> 20
    else -> 20
}

/**
 * Pure helper for the error message shown when server overload retries are exhausted.
 */
internal fun serverOverloadErrorMessage(code: Int): String =
    "Server busy (HTTP $code). Tap retry to try this episode again."

/**
 * The calls each download has open, keyed by download id. Cancelling the coroutine
 * never closes a blocking execute(), so a pause has to cancel the call itself. Doing
 * that through the client's dispatcher would be wrong: every client built from the
 * app's base client shares one dispatcher, and closing it would kill the other
 * download and the video he is watching. Cancelling the calls by id cannot.
 */
/** What the watchdog decides about one download that is supposed to be running. */
internal enum class WatchdogVerdict { OK, NO_JOB, STUCK }

/**
 * A download that has written nothing for [firstByteDeadlineMs], or has stopped advancing
 * for [stallDeadlineMs], is stuck. If no live job is behind the record it only needs to go
 * back in the queue; if a job is there and silent, it has to be pulled out.
 */
internal fun watchdogVerdict(
    receivedBytes: Long,
    hlsSegment: Int,
    lastProgressAt: Long,
    now: Long,
    hasLiveJob: Boolean,
    firstByteDeadlineMs: Long = 90_000L,
    stallDeadlineMs: Long = 5L * 60L * 1_000L,
): WatchdogVerdict {
    val since = if (lastProgressAt > 0L) lastProgressAt else now
    val quietFor = now - since
    val nothingYet = receivedBytes <= 0L && hlsSegment <= 0
    val deadline = if (nothingYet) firstByteDeadlineMs else stallDeadlineMs
    if (quietFor < deadline) return WatchdogVerdict.OK
    return if (hasLiveJob) WatchdogVerdict.STUCK else WatchdogVerdict.NO_JOB
}

internal class DownloadCalls {
    /** One open call: the handle is what untrack needs, the lambda is how it closes. */
    class Handle internal constructor(internal val close: () -> Unit)

    private val calls = HashMap<String, MutableList<Handle>>()

    fun track(id: String, close: () -> Unit): Handle {
        val handle = Handle(close)
        synchronized(this) { calls.getOrPut(id) { mutableListOf() }.add(handle) }
        return handle
    }

    fun untrack(id: String, handle: Handle) {
        synchronized(this) {
            val list = calls[id] ?: return
            list.removeAll { it === handle }
            if (list.isEmpty()) calls.remove(id)
        }
    }

    /** Closes exactly this download's calls, and leaves every other one running. */
    fun cancel(id: String) {
        val open = synchronized(this) { calls.remove(id) } ?: return
        open.forEach { handle -> runCatching { handle.close() } }
    }

    /** How many calls this download has open; used by the tests. */
    fun openCount(id: String): Int = synchronized(this) { calls[id]?.size ?: 0 }
}
