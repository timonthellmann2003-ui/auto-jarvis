package de.autojarvis.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * "Hey Polo": hört dauernd zu, solange eingeschaltet.
 * Erkennt Sätze wie "Hey Polo, wie weit komme ich noch?" und gibt den Teil nach "Polo" weiter.
 * Nur "Hey Polo" allein: Jarvis sagt "Ja?" und der nächste Satz ist die Frage.
 *
 * Nutzt die Spracherkennung von Android (am besten mit deutschem Offline-Paket).
 * Läuft nur auf dem Haupt-Faden. Während Jarvis spricht, pausiert das Zuhören.
 */
class HeyPolo(
    private val c: Context,
    private val onWach: () -> Unit,
    private val onBefehl: (String) -> Unit,
) {
    private val haupt = Handler(Looper.getMainLooper())
    private var erkenner: SpeechRecognizer? = null
    private var aktiv = false
    private var pausiert = false
    private var hoertGerade = false
    private var wartetAufFrage = false

    private val neustart = Runnable { hoere() }

    fun moeglich(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(c) &&
            c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun start(): Boolean {
        if (aktiv) return true
        if (!moeglich()) return false
        aktiv = true
        erkenner = try { SpeechRecognizer.createSpeechRecognizer(c) } catch (_: Exception) { null }
        if (erkenner == null) { aktiv = false; return false }
        erkenner?.setRecognitionListener(zuhoerer)
        hoere()
        return true
    }

    fun stop() {
        aktiv = false
        haupt.removeCallbacks(neustart)
        try { erkenner?.destroy() } catch (_: Exception) {}
        erkenner = null
        hoertGerade = false
    }

    /** Solange Jarvis spricht, nicht zuhören (sonst hört er sich selbst). */
    fun pause() {
        pausiert = true
        haupt.removeCallbacks(neustart)
        if (hoertGerade) try { erkenner?.cancel() } catch (_: Exception) {}
        hoertGerade = false
    }

    fun weiter() {
        pausiert = false
        plane(300)
    }

    /** Nach "Fehler löschen? Sag Ja." usw.: der nächste Satz geht ganz an [onBefehl]. */
    fun naechsterSatzIstFrage() {
        wartetAufFrage = true
    }

    val laeuft: Boolean get() = aktiv

    private fun plane(ms: Long) {
        haupt.removeCallbacks(neustart)
        if (aktiv && !pausiert) haupt.postDelayed(neustart, ms)
    }

    private fun hoere() {
        if (!aktiv || pausiert || hoertGerade) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "de-DE")
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        try {
            erkenner?.startListening(intent)
            hoertGerade = true
        } catch (_: Exception) {
            plane(2000)
        }
    }

    private val zuhoerer = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            hoertGerade = false
            val saetze = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            verarbeite(saetze)
            plane(250)
        }

        override fun onError(error: Int) {
            hoertGerade = false
            // Niemand hat gesprochen: gleich weiter. Echte Fehler: kurz warten, um den Akku zu schonen.
            plane(
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 200
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> 1500
                    else -> 3000
                }
            )
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun verarbeite(saetze: List<String>) {
        if (saetze.isEmpty()) return
        if (wartetAufFrage) {
            wartetAufFrage = false
            onBefehl(saetze[0])
            return
        }
        // "Polo" wird manchmal als "Pollo", "Bolo" oder "Polo's" erkannt.
        val muster = Regex("""\b(polo|pollo|bolo|pulo)\b[,.!?]?\s*(.*)""", RegexOption.IGNORE_CASE)
        for (s in saetze) {
            val m = muster.find(s) ?: continue
            val rest = m.groupValues[2].trim()
            if (rest.isEmpty()) {
                wartetAufFrage = true
                onWach()
            } else {
                onBefehl(rest)
            }
            return
        }
    }
}
