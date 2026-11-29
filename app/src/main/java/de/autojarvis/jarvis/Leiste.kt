package de.autojarvis.jarvis

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import de.autojarvis.Ui
import de.autojarvis.Verbindung

/**
 * Kleine schwebende Leiste über allen Apps (auch über Android Auto).
 * Oben ein Schaltblitz, darunter "● 87 KM/H [3▲] │ 90 °C · 14,1 V · 6,4 L/100 · 320 km  ✕".
 * Wird bei Warnungen rot und pulsiert, bietet "Vorlesen", wenn Fehler warten.
 * Mit dem ✕ verschwindet sie; auf dem Dashboard holt man sie wieder.
 * Lässt sich mit dem Finger verschieben; die Position wird gemerkt.
 */
class Leiste(
    private val c: Context,
    private val onVorlesen: () -> Unit,
    private val onSpaeter: () -> Unit,
    private val onAusblenden: () -> Unit,
) {
    companion object {
        fun erlaubt(c: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c)
    }

    private val ui = Ui(c)
    private val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = c.getSharedPreferences("auto_jarvis", Context.MODE_PRIVATE)

    private val normal = Color.argb(215, 8, 8, 11)
    private val hintergrund = GradientDrawable().apply {
        setColor(normal)
        cornerRadius = ui.dp(30).toFloat()
        setStroke(ui.dp(2), Ui.AKZENT)
    }

    private val blitz = Schaltblitz(c)

    /** Grün = verbunden, gelb = verbindet, rot = keine Verbindung. */
    private val punkt = View(c).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.GEDAEMPFT) }
    }

    /** Tempo groß vorne, wie ein Tacho. Feste Breite, damit die Leiste beim Zählen nicht springt. */
    private val tempo = TextView(c).apply {
        textSize = 30f
        setTextColor(Ui.TEXT)
        typeface = Ui.SPORT
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        includeFontPadding = false
        text = "–"
        minWidth = ui.dp(52)
    }

    private val einheit = TextView(c).apply {
        textSize = 11f
        setTextColor(Ui.AKZENT)
        typeface = Ui.SPORT_SCHMAL
        letterSpacing = 0.1f
        text = "KM/H"
        setPadding(ui.dp(4), 0, ui.dp(8), 0)
    }

    private val gangHintergrund = GradientDrawable().apply { cornerRadius = ui.dp(6).toFloat(); setColor(Color.argb(30, 255, 255, 255)) }
    private val gang = TextView(c).apply {
        textSize = 16f
        typeface = Ui.SPORT
        setTextColor(Ui.TEXT)
        background = gangHintergrund
        setPadding(ui.dp(7), ui.dp(1), ui.dp(7), ui.dp(1))
        text = "–"
    }

    private val trenner = View(c).apply { setBackgroundColor(Color.argb(70, 255, 255, 255)) }

    private val werte = TextView(c).apply {
        textSize = 17f
        setTextColor(Ui.TEXT)
        typeface = Ui.SPORT
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = ui.dp(440)
        setPadding(ui.dp(10), 0, 0, 0)
        text = "JARVIS"
    }

    private val vorlesen = TextView(c).apply {
        textSize = 16f
        setTextColor(Color.WHITE)
        typeface = Ui.SPORT
        background = ui.welle(Ui.AKZENT, 20)
        setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8))
        visibility = View.GONE
        setOnClickListener { onVorlesen() }
    }

    private val spaeter = TextView(c).apply {
        text = "SPÄTER"
        textSize = 13f
        typeface = Ui.SPORT_SCHMAL
        letterSpacing = 0.08f
        setTextColor(Color.rgb(220, 220, 225))
        background = ui.welle(Color.argb(40, 255, 255, 255), 20)
        setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
        visibility = View.GONE
        setOnClickListener { onSpaeter() }
    }

    /** ✕: Leiste ausblenden. Groß genug zum Treffen während der Fahrt. */
    private val weg = TextView(c).apply {
        text = "✕"
        textSize = 16f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = ui.welle(Color.argb(40, 255, 255, 255), 20)
        contentDescription = "Leiste ausblenden"
        setOnClickListener { onAusblenden() }
    }

    private val zeile = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(punkt, LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)).apply { rightMargin = ui.dp(4) })
        addView(tempo)
        addView(einheit)
        addView(gang, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = ui.dp(10) })
        addView(trenner, LinearLayout.LayoutParams(ui.dp(1), ui.dp(26)))
        addView(werte)
        addView(vorlesen, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = ui.dp(12) })
        addView(spaeter, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = ui.dp(8) })
        addView(weg, LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)).apply { leftMargin = ui.dp(10) })
    }

    private val ansicht = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = hintergrund
        setPadding(ui.dp(14), ui.dp(6), ui.dp(8), ui.dp(6))
        addView(blitz, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(4)).apply {
            leftMargin = ui.dp(16); rightMargin = ui.dp(24); bottomMargin = ui.dp(4)
        })
        addView(zeile)
        alpha = 0f
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        // Standard: oben rechts. x zählt hier vom rechten Rand.
        gravity = Gravity.TOP or Gravity.END
        x = prefs.getInt("leiste_rechts_x", ui.dp(8))
        y = prefs.getInt("leiste_rechts_y", ui.dp(8))
    }

    /** Langsames Pulsieren, solange eine Warnung anliegt. */
    private val puls = ObjectAnimator.ofFloat(ansicht, View.ALPHA, 1f, 0.55f).apply {
        duration = 600
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
    }

    private var warnungJetzt = false
    private var nachtJetzt: Boolean? = null
    private var verbindung = Verbindung.AUS
    private var statusText = "JARVIS"
    private var letzterWerteText: CharSequence = ""

    init {
        verschiebbar()
        wm.addView(ansicht, params)
        // Sanft einblenden statt plötzlich aufzutauchen.
        ansicht.animate().alpha(1f).setDuration(400).start()
    }

    fun zeige(f: Fahrzeug, offeneFehler: Int) {
        val verbunden = verbindung == Verbindung.VERBUNDEN
        val nacht = Nachtmodus.aktiv(c)
        if (nacht != nachtJetzt) {
            nachtJetzt = nacht
            tempo.setTextColor(Nachtfarben.text(nacht))
            werte.setTextColor(Nachtfarben.text(nacht))
        }
        setze(tempo, if (verbunden) f.tempoKmh?.toString() ?: "–" else "–")
        blitz.drehzahl = if (verbunden) f.drehzahl ?: 0 else 0

        setze(gang, if (verbunden) f.gang?.let { if (f.schaltTipp) "$it ▲" else "$it" } ?: "–" else "–")
        gangHintergrund.setColor(if (f.schaltTipp && verbunden) Ui.GELB else Color.argb(30, 255, 255, 255))
        gang.setTextColor(if (f.schaltTipp && verbunden) Color.BLACK else Nachtfarben.text(nacht))

        if (verbunden) {
            val t = SpannableStringBuilder()
            fun teil(text: String, farbe: Int? = null) {
                if (t.isNotEmpty()) t.append("  ·  ")
                val start = t.length
                t.append(text)
                if (farbe != null) t.setSpan(ForegroundColorSpan(farbe), start, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (f.glaette) teil("❄", Ui.BLAU)
            val temp = f.kuehlwasserC?.let { "$it °C" } ?: "– °C"
            if (f.kalt) teil("$temp KALT", Ui.BLAU) else teil(temp)
            teil(f.spannungText()?.let { "$it V" } ?: "– V")
            if (f.schub) teil("SCHUB 0,0", Ui.GRUEN) else teil(f.verbrauchText() ?: "– L/100")
            f.reichweiteKm?.let { teil("$it km", if (it < 50) Ui.AKZENT else null) }
            if (t.toString() != letzterWerteText.toString()) { werte.text = t; letzterWerteText = t }
        } else {
            setze(werte, statusText)
            letzterWerteText = statusText
        }

        val warnung = verbunden &&
            ((f.kuehlwasserC ?: 0) >= JarvisService.MOTOR_HEISS || JarvisService.spannungWarnung(f))
        if (warnung != warnungJetzt) {
            warnungJetzt = warnung
            hintergrund.setColor(if (warnung) Ui.WARNUNG else normal)
            hintergrund.setStroke(ui.dp(2), if (warnung) Color.WHITE else Ui.AKZENT)
            if (warnung) puls.start() else { puls.cancel(); ansicht.alpha = 1f }
        }

        if (offeneFehler > 0) {
            setze(vorlesen, if (offeneFehler == 1) "1 FEHLER · VORLESEN" else "$offeneFehler FEHLER · VORLESEN")
            vorlesen.visibility = View.VISIBLE
            spaeter.visibility = View.VISIBLE
        } else {
            vorlesen.visibility = View.GONE
            spaeter.visibility = View.GONE
        }
    }

    /** Kurzer Status statt langer Fehlermeldung, damit die Leiste Android Auto nicht verdeckt. */
    fun zeigeStatus(v: Verbindung, kurz: String) {
        verbindung = v
        statusText = kurz
        (punkt.background as? GradientDrawable)?.setColor(Ui.punktFarbe(v))
        if (v != Verbindung.VERBUNDEN) { setze(werte, kurz); letzterWerteText = kurz }
    }

    fun entferne() {
        puls.cancel()
        try { wm.removeView(ansicht) } catch (_: Exception) {}
    }

    /** Text nur setzen, wenn er sich geändert hat: sonst misst Android die Leiste jedes Mal neu. */
    private fun setze(t: TextView, text: String) {
        if (t.text.toString() != text) t.text = text
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun verschiebbar() {
        val schwelle = ViewConfiguration.get(c).scaledTouchSlop
        var startX = 0
        var startY = 0
        var fingerX = 0f
        var fingerY = 0f
        var zieht = false
        val ziehen = View.OnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    fingerX = e.rawX; fingerY = e.rawY
                    zieht = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - fingerX
                    val dy = e.rawY - fingerY
                    if (!zieht && Math.abs(dx) + Math.abs(dy) > schwelle) zieht = true
                    if (zieht) {
                        params.x = (startX - dx.toInt()).coerceAtLeast(0)
                        params.y = (startY + dy.toInt()).coerceAtLeast(0)
                        try { wm.updateViewLayout(ansicht, params) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (zieht) prefs.edit().putInt("leiste_rechts_x", params.x).putInt("leiste_rechts_y", params.y).apply()
                    true
                }
                else -> false
            }
        }
        listOf(punkt, tempo, einheit, gang, werte, blitz).forEach { it.setOnTouchListener(ziehen) }
    }
}
