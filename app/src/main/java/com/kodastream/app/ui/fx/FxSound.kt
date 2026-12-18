package com.kodastream.app.ui.fx

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.util.Log
import com.kodastream.app.R
import com.kodastream.app.data.AppPrefs
import com.kodastream.app.fx.FxPlayResult
import com.kodastream.app.fx.FxPolicy
import com.kodastream.app.fx.RingerMode

/**
 * The one tap sound: a single preloaded SoundPool stream.
 *
 * Loading is asynchronous and happens once, playback is one play() call with
 * no allocation, and nothing here reads the disk after [preload]. Every play
 * re-checks the switches and the phone's ringer mode, so a change in settings
 * or a drop into silent mode takes effect on the next tap.
 *
 * The system touch-sounds setting is deliberately not part of the rule: it is
 * off by default on many phones, and the app has its own switch for this.
 */
object FxSound {
    private const val TAG = "FxSound"
    private const val MAX_STREAMS = 2
    private const val VOLUME = 0.7f

    private var pool: SoundPool? = null
    private var soundId = 0
    private var ready = false

    /** Loads the sound once; safe to call on every composition. */
    fun preload(context: Context) {
        if (pool != null) return
        val soundPool = SoundPool.Builder()
            .setMaxStreams(MAX_STREAMS)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .build()
        soundPool.setOnLoadCompleteListener { _, sampleId, status ->
            ready = status == 0
            if (!ready) Log.w(TAG, "tap sample $sampleId failed to load, status $status")
        }
        soundId = soundPool.load(context.applicationContext, R.raw.tap, 1)
        pool = soundPool
    }

    /** Plays the tap, and says what happened so the settings page can explain. */
    fun play(context: Context): FxPlayResult {
        val settings = AppPrefs.fx(context)
        when (val policy = FxPolicy.soundResult(settings, ringerMode(context))) {
            FxPlayResult.OFF, FxPlayResult.SILENT -> return policy
            FxPlayResult.PLAYED -> Unit
            FxPlayResult.NOT_READY -> return policy
        }
        // The activity can be recreated while the process lives on; load again
        // rather than staying silent for the rest of the session.
        if (pool == null) preload(context)
        val soundPool = pool ?: return FxPlayResult.NOT_READY
        if (!ready) {
            Log.w(TAG, "tap asked for before the sample finished loading")
            return FxPlayResult.NOT_READY
        }
        soundPool.play(soundId, VOLUME, VOLUME, 1, 0, 1f)
        return FxPlayResult.PLAYED
    }

    /** Frees the pool with the screen that owned it. */
    fun release() {
        pool?.release()
        pool = null
        soundId = 0
        ready = false
    }

    private fun ringerMode(context: Context): RingerMode =
        when (runCatching {
            context.getSystemService(AudioManager::class.java)?.ringerMode
        }.getOrNull()) {
            AudioManager.RINGER_MODE_SILENT -> RingerMode.SILENT
            AudioManager.RINGER_MODE_VIBRATE -> RingerMode.VIBRATE
            else -> RingerMode.NORMAL
        }
}
