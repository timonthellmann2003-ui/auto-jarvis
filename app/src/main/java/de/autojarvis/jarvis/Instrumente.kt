package de.autojarvis.jarvis

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import de.autojarvis.Ui
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Nachtmodus: "auto" (nach Sonnenuntergang), "tag" oder "nacht".
 * Auf dem Dashboard mit einem Tipp auf den NACHT-Chip umschaltbar.
 */
object Nachtmodus {
    private fun prefs(c: Context) = c.getSharedPreferences("auto_jarvis", Context.MODE_PRIVATE)
    fun einstellung(c: Context): String = prefs(c).getString("nacht_modus", "auto") ?: "auto"
    fun aktiv(c: Context): Boolean = when (einstellung(c)) {
        "tag" -> false
        "nacht" -> true
        else -> Fahrlogik.istDunkel()
    }
    /** Reihum: automatisch → immer Tag → immer Nacht → automatisch. */
    fun weiter(c: Context): String {
        val neu = when (einstellung(c)) { "auto" -> "tag"; "tag" -> "nacht"; else -> "auto" }
        prefs(c).edit().putString("nacht_modus", neu).apply()
        return neu
    }
}

/** Gemeinsame Farben für Tag und Nacht. Nachts rote Schrift, damit nichts blendet. */
object Nachtfarben {
    val TEXT_NACHT = Color.rgb(255, 70, 70)
    val GEDAEMPFT_NACHT = Color.rgb(140, 40, 40)
    fun text(nacht: Boolean) = if (nacht) TEXT_NACHT else Ui.TEXT
    fun gedaempft(nacht: Boolean) = if (nacht) GEDAEMPFT_NACHT else Ui.GEDAEMPFT
}

/**
 * Zwei Rundinstrumente: großer Tacho links, Drehzahlmesser rechts.
 * Die Nadeln laufen weich nach, statt zu springen. [startShow] fegt sie einmal hoch und zurück.
 */
class Tacho(c: Context) : View(c) {

    var tempo = 0f
    var drehzahl = 0f
    var gangText = ""
    var tipp = false
    var schub = false
    var nacht = false
        set(wert) { if (wert != field) { field = wert; invalidate() } }

    private var nadelTempo = 0f
    private var nadelRpm = 0f
    private var showStart = -1L
    private val dichte = c.resources.displayMetrics.density

    private val spur = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val strich = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * dichte }
    private val nadel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = Ui.AKZENT }
    private val glanz = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = Color.argb(70, 228, 24, 36)
    }
    private val schrift = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.SPORT_SCHMAL }
    private val zahl = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.SPORT }
    private val bogen = RectF()

    fun startShow() {
        showStart = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    /** Neue Zielwerte; die Nadeln laufen in [onDraw] dorthin. */
    fun setze(kmh: Int?, rpm: Int?, gang: String, tipp: Boolean, schub: Boolean) {
        tempo = (kmh ?: 0).toFloat()
        drehzahl = (rpm ?: 0).toFloat()
        if (gang != gangText || tipp != this.tipp || schub != this.schub) {
            gangText = gang; this.tipp = tipp; this.schub = schub
        }
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        nadelTempo += (tempo - nadelTempo) * 0.18f
        nadelRpm += (drehzahl - nadelRpm) * 0.2f
        var t = nadelTempo
        var n = nadelRpm
        var show = false
        if (showStart >= 0) {
            val p = (SystemClock.uptimeMillis() - showStart) / 1600f
            if (p >= 1f) showStart = -1 else {
                show = true
                val s = if (p < 0.5f) p * 2 else 2 - p * 2
                val e = s * s * (3 - 2 * s)
                t = e * 200f; n = e * 7000f
            }
        }
        val w = width.toFloat()
        val h = height.toFloat()
        val r1 = min(w * 0.27f, h * 0.44f)
        val r2 = r1 * 0.6f
        skala(canvas, w * 0.3f, h * 0.52f, r1, t, 200f, 20, 0f, "KM/H", t.toInt().toString(), true,
            if (show) "" else gangText, tipp) { v -> if (v % 40 == 0) v.toString() else "" }
        skala(canvas, w * 0.79f, h * 0.6f, r2, n, 7000f, 1000, 5500f, "U/MIN", ((n / 50).toInt() * 50).toString(), false,
            if (schub && !show) "SCHUB" else "", false) { v -> (v / 1000).toString() }

        val laeuft = show || kotlin.math.abs(tempo - nadelTempo) > 0.3f || kotlin.math.abs(drehzahl - nadelRpm) > 5f
        if (laeuft) postInvalidateOnAnimation()
    }

    private fun skala(
        c: Canvas, cx: Float, cy: Float, r: Float, wert: Float, max: Float, schritt: Int, rotAb: Float,
        einheit: String, mitte: String, gross: Boolean, unter: String, gelb: Boolean,
        beschriftung: (Int) -> String,
    ) {
        val start = 135f
        val bereich = 270f
        fun winkel(v: Float) = start + bereich * (v / max).coerceIn(0f, 1f)
        bogen.set(cx - r, cy - r, cx + r, cy + r)
        val textFarbe = Nachtfarben.text(nacht)
        val gedaempft = Nachtfarben.gedaempft(nacht)

        spur.strokeWidth = r * 0.075f
        spur.shader = null
        spur.color = Color.argb(22, 255, 255, 255)
        c.drawArc(bogen, start, bereich, false, spur)
        if (rotAb > 0) {
            spur.color = Color.argb(90, 228, 24, 36)
            c.drawArc(bogen, winkel(rotAb), start + bereich - winkel(rotAb), false, spur)
        }
        if (wert > 0) {
            if (rotAb > 0 && wert >= rotAb) {
                spur.color = Ui.AKZENT
            } else {
                spur.color = Color.WHITE
                spur.shader = LinearGradient(cx - r, cy, cx + r, cy,
                    intArrayOf(if (nacht) Nachtfarben.GEDAEMPFT_NACHT else Ui.BLAU, if (nacht) Nachtfarben.GEDAEMPFT_NACHT else Ui.BLAU, Ui.AKZENT),
                    floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP)
            }
            c.drawArc(bogen, start, winkel(wert) - start, false, spur)
            spur.shader = null
        }

        schrift.textSize = r * 0.12f
        var v = 0
        while (v <= max) {
            val a = Math.toRadians(winkel(v.toFloat()).toDouble())
            val ci = cos(a).toFloat()
            val si = sin(a).toFloat()
            strich.color = if (rotAb > 0 && v >= rotAb) Ui.AKZENT else gedaempft
            c.drawLine(cx + ci * r * 0.83f, cy + si * r * 0.83f, cx + ci * r * 0.9f, cy + si * r * 0.9f, strich)
            schrift.color = gedaempft
            c.drawText(beschriftung(v), cx + ci * r * 0.7f, cy + si * r * 0.7f + schrift.textSize * 0.35f, schrift)
            v += schritt
        }

        val a = Math.toRadians(winkel(wert).toDouble())
        val x1 = cx + cos(a).toFloat() * r * 0.25f
        val y1 = cy + sin(a).toFloat() * r * 0.25f
        val x2 = cx + cos(a).toFloat() * r * 0.95f
        val y2 = cy + sin(a).toFloat() * r * 0.95f
        glanz.strokeWidth = r * 0.09f
        c.drawLine(x1, y1, x2, y2, glanz)
        nadel.strokeWidth = r * 0.035f
        c.drawLine(x1, y1, x2, y2, nadel)

        zahl.color = textFarbe
        zahl.textSize = r * (if (gross) 0.5f else 0.38f)
        c.drawText(mitte, cx, cy + zahl.textSize * 0.35f, zahl)
        schrift.color = gedaempft
        schrift.textSize = r * 0.13f
        c.drawText(einheit, cx, cy + r * 0.38f, schrift)
        if (unter.isNotEmpty()) {
            schrift.color = when {
                gelb -> Ui.GELB
                unter == "SCHUB" -> Ui.GRUEN
                else -> if (nacht) Nachtfarben.TEXT_NACHT else Ui.BLAU
            }
            schrift.textSize = r * 0.15f
            c.drawText(unter, cx, cy + r * 0.7f, schrift)
        }
    }
}

/** Lichtband wie im Rennwagen: füllt sich von 2000 bis 4800 U/min, darüber blinkt alles rot. */
class Schaltblitz(c: Context) : View(c) {
    var drehzahl = 0
        set(wert) { if (wert != field) { field = wert; invalidate() } }
    private val stift = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rechteck = RectF()

    override fun onDraw(canvas: Canvas) {
        val anzahl = 12
        val luecke = height * 0.6f
        val breite = (width - luecke * (anzahl - 1)) / anzahl
        val an = (((drehzahl - 2000) / 2800f) * anzahl).toInt().coerceIn(0, anzahl)
        val blitz = drehzahl >= 4800
        val blinkAn = (SystemClock.uptimeMillis() / 90) % 2 == 0L
        for (i in 0 until anzahl) {
            stift.color = when {
                blitz -> if (blinkAn) Ui.AKZENT else Color.argb(20, 255, 255, 255)
                i < an -> if (i < 6) Ui.GRUEN else if (i < 9) Ui.GELB else Ui.AKZENT
                else -> Color.argb(20, 255, 255, 255)
            }
            val x = i * (breite + luecke)
            rechteck.set(x, 0f, x + breite, height.toFloat())
            canvas.drawRoundRect(rechteck, height / 2f, height / 2f, stift)
        }
        if (blitz) postInvalidateDelayed(90)
    }
}

/** Verbrauch der letzten 10 Minuten als Kurve mit Fläche darunter. */
class Kurve(c: Context) : View(c) {
    private var werte = FloatArray(0)
    var nacht = false
    private val dichte = c.resources.displayMetrics.density
    private val linie = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * dichte; color = Ui.BLAU; strokeJoin = Paint.Join.ROUND }
    private val flaeche = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gitter = Paint().apply { color = Color.argb(18, 255, 255, 255); strokeWidth = dichte }
    private val schrift = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.SPORT_SCHMAL; textSize = 10 * dichte }
    private val punkt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pfad = Path()

    fun setze(neu: FloatArray) {
        if (!neu.contentEquals(werte)) { werte = neu; invalidate() }
    }

    override fun onDraw(canvas: Canvas) {
        val oben = height * 0.3f
        val unten = height - 4 * dichte
        val links = 22 * dichte
        val rechts = width - 6 * dichte
        val max = 15f
        fun y(v: Float) = unten - (v.coerceIn(0f, max) / max) * (unten - oben)
        val farbe = if (nacht) Nachtfarben.TEXT_NACHT else Ui.BLAU
        schrift.color = Nachtfarben.gedaempft(nacht)
        schrift.textAlign = Paint.Align.RIGHT
        for (v in listOf(0f, 5f, 10f, 15f)) {
            canvas.drawLine(links, y(v), rechts, y(v), gitter)
            canvas.drawText(v.toInt().toString(), links - 5 * dichte, y(v) + 4 * dichte, schrift)
        }
        canvas.drawText("L/100", rechts, 12 * dichte, schrift)
        if (werte.size < 2) return
        fun x(i: Int) = links + i.toFloat() / (werte.size - 1) * (rechts - links)
        pfad.reset()
        werte.forEachIndexed { i, v -> if (i == 0) pfad.moveTo(x(i), y(v)) else pfad.lineTo(x(i), y(v)) }
        linie.color = farbe
        val flaechenPfad = Path(pfad).apply { lineTo(rechts, unten); lineTo(links, unten); close() }
        flaeche.shader = LinearGradient(0f, oben, 0f, unten,
            Color.argb(90, Color.red(farbe), Color.green(farbe), Color.blue(farbe)), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawPath(flaechenPfad, flaeche)
        canvas.drawPath(pfad, linie)
        val letzter = werte.last()
        punkt.color = if (letzter == 0f) Ui.GRUEN else Nachtfarben.text(nacht)
        canvas.drawCircle(rechts, y(letzter), 3.5f * dichte, punkt)
    }
}
