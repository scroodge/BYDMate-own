package com.bydmate.app.ui.widget

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/**
 * Short confirmation beep for quick-panel presses and widget gestures. ToneGenerator
 * is created/released per press so a silent or unavailable audio route can never leak
 * the native tone thread; all failures are swallowed — sound must not block actuation.
 */
object WidgetBeep {
    private val handler = Handler(Looper.getMainLooper())
    private var current: ToneGenerator? = null
    private var releaseRunnable: Runnable? = null

    fun play() {
        try {
            releaseRunnable?.let { handler.removeCallbacks(it) }
            current?.let { runCatching { it.release() } }
            val generator = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            generator.startTone(ToneGenerator.TONE_PROP_BEEP, 70)
            current = generator
            val release = Runnable {
                runCatching { generator.release() }
                if (current === generator) current = null
            }
            releaseRunnable = release
            handler.postDelayed(release, 180L)
        } catch (_: Throwable) {
            // No audio route / tone unavailable — silently skip.
        }
    }
}
