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
import android.text.TextUtils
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
 * Zeigt "● 87 KM/H │ 90 °C · 14,1 V · 6,4 L/100 · Ø 7,1", wird bei Warnungen rot und pulsiert,
 * und bietet "Vorlesen", wenn Fehler warten.
 * Lässt sich mit dem Finger verschieben; die Position wird gemerkt.
 */
class Leiste(
    private val c: Context,
    private val onVorlesen: () -> Unit,
    private val onSchliessen: () -> Unit,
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
        cornerRadius = ui.dp(28).toFloat()
        setStroke(ui.dp(2), Ui.AKZENT)
    }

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
        setPadding(ui.dp(4), 0, ui.dp(10), 0)
    }

    private val trenner = View(c).apply { setBackgroundColor(Color.argb(70, 255, 255, 255)) }

    private val werte = TextView(c).apply {
        textSize = 17f
        setTextColor(Ui.TEXT)
        typeface = Ui.SPORT
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = ui.dp(420)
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

    private val schliessen = TextView(c).apply {
        text = "✕"
        textSize = 18f
        setTextColor(Ui.GEDAEMPFT)
        setPadding(ui.dp(12), ui.dp(6), ui.dp(4), ui.dp(6))
        visibility = View.GONE
        setOnClickListener { onSchliessen() }
    }

    private val ansicht = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = hintergrund
        setPadding(ui.dp(14), ui.dp(6), ui.dp(16), ui.dp(6))
        addView(punkt, LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)).apply { rightMargin = ui.dp(4) })
        addView(tempo)
        addView(einheit)
        addView(trenner, LinearLayout.LayoutParams(ui.dp(1), ui.dp(26)))
        addView(werte)
        addView(vorlesen, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = ui.dp(12) })
        addView(schliessen)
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
    private var verbindung = Verbindung.AUS
    private var statusText = "JARVIS"

    init {
        verschiebbar()
        wm.addView(ansicht, params)
        // Sanft einblenden statt plötzlich aufzutauchen.
        ansicht.animate().alpha(1f).setDuration(400).start()
    }

    fun zeige(f: Fahrzeug, offeneFehler: Int) {
        setze(tempo, if (verbindung == Verbindung.VERBUNDEN) f.tempoKmh?.toString() ?: "–" else "–")

        if (verbindung == Verbindung.VERBUNDEN) {
            val teile = mutableListOf<String>()
            teile += f.kuehlwasserC?.let { "$it °C" } ?: "– °C"
            teile += f.spannungText()?.let { "$it V" } ?: "– V"
            teile += f.verbrauchText() ?: "– L/100"
            f.schnittFahrt?.let { teile += "Ø ${Fahrzeug.komma(it)}" }
            setze(werte, teile.joinToString("  ·  "))
        } else {
            setze(werte, statusText)
        }

        val warnung = verbindung == Verbindung.VERBUNDEN &&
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
            schliessen.visibility = View.VISIBLE
        } else {
            vorlesen.visibility = View.GONE
            schliessen.visibility = View.GONE
        }
    }

    /** Kurzer Status statt langer Fehlermeldung, damit die Leiste Android Auto nicht verdeckt. */
    fun zeigeStatus(v: Verbindung, kurz: String) {
        verbindung = v
        statusText = kurz
        (punkt.background as? GradientDrawable)?.setColor(Ui.punktFarbe(v))
        if (v != Verbindung.VERBUNDEN) setze(werte, kurz)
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
        punkt.setOnTouchListener(ziehen)
        tempo.setOnTouchListener(ziehen)
        einheit.setOnTouchListener(ziehen)
        werte.setOnTouchListener(ziehen)
    }
}
