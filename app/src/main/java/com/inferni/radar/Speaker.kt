package com.inferni.radar

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/** Beeps and speech. Music is turned down while it talks. */
class Speaker(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes).build()
    private val tones = try { ToneGenerator(AudioManager.STREAM_MUSIC, 90) } catch (e: RuntimeException) { null }
    private var ready = false
    private var waiting: String? = null
    private var tts: TextToSpeech? = null
    private var number = 0
    @Volatile private var latest = ""
    var on = true

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.apply {
                    language = Locale.UK
                    setAudioAttributes(attributes)
                    setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String) {}
                        override fun onDone(id: String) = finished(id)
                        @Deprecated("Deprecated in Java") override fun onError(id: String) = finished(id)
                        override fun onStop(id: String, interrupted: Boolean) = finished(id)
                    })
                }
                ready = true
                waiting?.let(::say)
                waiting = null
            } else {
                Log.w("Radar", "No speech engine on this phone")
                Hub.say("No voice on this phone: beeps only")
            }
        }
    }

    private fun finished(id: String) { if (id == latest) audio.abandonAudioFocusRequest(focus) }

    fun say(text: String) {
        if (!on) return
        Log.i("Radar", "SAY $text")
        if (!ready) { waiting = text; return }
        latest = "r${++number}"
        audio.requestAudioFocus(focus)
        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, latest) != TextToSpeech.SUCCESS) audio.abandonAudioFocusRequest(focus)
    }

    fun beep(urgent: Boolean) {
        if (on) tones?.startTone(if (urgent) ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD else ToneGenerator.TONE_PROP_BEEP, if (urgent) 400 else 120)
    }

    fun close() { audio.abandonAudioFocusRequest(focus); tts?.shutdown(); tones?.release() }
}
