package com.kodastream.app.ui.fx

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.provider.Settings
import com.kodastream.app.R
import com.kodastream.app.data.AppPrefs
import com.kodastream.app.fx.FxPolicy
import com.kodastream.app.fx.RingerMode

/**
 * The one tap sound: a single preloaded SoundPool stream.
 *
 * Loading is asynchronous and happens once, playback is one play() call with
 * no allocation, and nothing here reads the disk after [preload]. Every play
 * re-checks the switches and the phone's own state, so a change in settings or
 * a drop into silent mode takes effect on the next tap.
 */
object FxSound {
    private const val MAX_STREAMS = 2
    private const val VOLUME = 0.6f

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
        soundPool.setOnLoadCompleteListener { _, _, status -> ready = status == 0 }
        soundId = soundPool.load(context.applicationContext, R.raw.tap, 1)
        pool = soundPool
    }

    /** Plays the tap, if the switches and the phone both allow it. */
    fun play(context: Context) {
        val settings = AppPrefs.fx(context)
        if (!settings.soundEnabled) return
        if (!FxPolicy.soundAllowed(settings, ringerMode(context), touchSoundsEnabled(context))) return
        val soundPool = pool ?: return
        if (!ready) return
        soundPool.play(soundId, VOLUME, VOLUME, 1, 0, 1f)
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

    /**
     * The system's own touch-sounds switch. Read per tap rather than cached:
     * it can be changed in the phone's settings while the app is open, and one
     * settings read costs less than a wrong sound.
     */
    private fun touchSoundsEnabled(context: Context): Boolean =
        runCatching {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.SOUND_EFFECTS_ENABLED,
                1,
            ) != 0
        }.getOrDefault(true)
}
