package de.autojarvis

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Kleine Helfer, um Oberflächen ohne XML zu bauen. Sportliches, dunkles Design fürs Auto. */
class Ui(private val c: Context) {

    companion object {
        val HINTERGRUND = Color.rgb(8, 8, 11)
        val KACHEL = Color.rgb(20, 20, 25)
        val KACHEL_HELL = Color.rgb(32, 32, 39)
        val RAND = Color.rgb(44, 44, 52)
        val TEXT = Color.rgb(245, 245, 247)
        val GEDAEMPFT = Color.rgb(140, 140, 150)
        val AKZENT = Color.rgb(228, 24, 36)
        val WARNUNG = Color.rgb(200, 16, 24)
        val BLAU = Color.rgb(30, 170, 255)
        val GRUEN = Color.rgb(40, 210, 110)
        val GELB = Color.rgb(255, 190, 40)

        /** Schmale, kursive Schrift wie auf Rennsport-Anzeigen. */
        val SPORT: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC)
        val SPORT_SCHMAL: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)

        /** Farbe für den Verbindungspunkt. */
        fun punktFarbe(v: Verbindung): Int = when (v) {
            Verbindung.VERBUNDEN -> GRUEN
            Verbindung.VERBINDE -> GELB
            Verbindung.GETRENNT -> AKZENT
            Verbindung.AUS -> GEDAEMPFT
        }
    }

    fun dp(wert: Int): Int = (wert * c.resources.displayMetrics.density).toInt()

    fun spalte(): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(HINTERGRUND)
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }

    fun zeile(): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
    }

    fun scroll(inhalt: View): ScrollView = ScrollView(c).apply {
        setBackgroundColor(HINTERGRUND)
        isFillViewport = true
        addView(inhalt)
    }

    fun titel(text: String): TextView = TextView(c).apply {
        this.text = text.uppercase()
        textSize = 30f
        setTextColor(TEXT)
        typeface = SPORT
        letterSpacing = 0.05f
        setPadding(0, 0, 0, dp(4))
    }

    /** Roter Strich unter Überschriften. */
    fun strich(): View = View(c).apply {
        background = GradientDrawable().apply { setColor(AKZENT); cornerRadius = dp(2).toFloat() }
        layoutParams = LinearLayout.LayoutParams(dp(56), dp(4)).apply { bottomMargin = dp(14) }
    }

    fun text(text: String, groesse: Float = 18f): TextView = TextView(c).apply {
        this.text = text
        textSize = groesse
        setTextColor(TEXT)
        setLineSpacing(0f, 1.15f)
        setPadding(0, dp(4), 0, dp(4))
    }

    /** Abgerundete Fläche, z. B. für Karten. */
    fun flaeche(farbe: Int = KACHEL, radius: Int = 14, rand: Int? = RAND): GradientDrawable =
        GradientDrawable().apply {
            setColor(farbe)
            cornerRadius = dp(radius).toFloat()
            if (rand != null) setStroke(dp(1), rand)
        }

    /** Karte mit Innenabstand, z. B. für den Status auf dem Handy. */
    fun karte(): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = flaeche()
        setPadding(dp(16), dp(12), dp(16), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8); bottomMargin = dp(8) }
    }

    /** Kleiner farbiger Punkt (grün = verbunden, gelb = verbindet, rot = getrennt). */
    fun punkt(): View = View(c).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(GEDAEMPFT) }
        layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(10) }
    }

    fun faerbePunkt(punkt: View, v: Verbindung) {
        (punkt.background as? GradientDrawable)?.setColor(punktFarbe(v))
    }

    /** Knopf mit Antipp-Welle, damit man sieht, dass er gedrückt wurde. */
    fun knopf(text: String, farbe: Int = AKZENT, aktion: () -> Unit): Button = Button(c).apply {
        this.text = text.uppercase()
        textSize = 17f
        isAllCaps = false
        letterSpacing = 0.08f
        typeface = SPORT
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(Color.WHITE)
        stateListAnimator = null
        background = welle(farbe)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(60)
        ).apply { topMargin = dp(10) }
        setOnClickListener { aktion() }
    }

    fun welle(farbe: Int, radius: Int = 12): RippleDrawable {
        val form = flaeche(farbe, radius, if (farbe == AKZENT || farbe == WARNUNG) null else RAND)
        return RippleDrawable(ColorStateList.valueOf(Color.argb(90, 255, 255, 255)), form, null)
    }

    /** Dünner Balken, der anzeigt, wie weit ein Wert ausgeschlagen ist (wie ein Drehzahlband). */
    class Balken(c: Context) : View(c) {
        var anteil = 0f
            set(wert) {
                val neu = wert.coerceIn(0f, 1f)
                if (neu != field) { field = neu; invalidate() }
            }
        var farbe = BLAU
            set(wert) { if (wert != field) { field = wert; invalidate() } }

        private val stift = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rechteck = RectF()

        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            stift.color = Color.argb(40, 255, 255, 255)
            rechteck.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawRoundRect(rechteck, r, r, stift)
            if (anteil > 0f) {
                stift.color = farbe
                rechteck.set(0f, 0f, width * anteil, height.toFloat())
                canvas.drawRoundRect(rechteck, r, r, stift)
            }
        }
    }

    /**
     * Große Anzeige für einen Wert, z. B. "KÜHLWASSER 90".
     * Optional mit Balken darunter. Bei Warnung wird die Kachel rot.
     */
    inner class Kachel(beschriftung: String, mitBalken: Boolean = false, gross: Boolean = false, mitUnter: Boolean = false) {
        private val hintergrund = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(KACHEL_HELL, KACHEL)
        ).apply {
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), RAND)
        }
        private var warnungJetzt: Boolean? = null

        private val titel = TextView(c).apply {
            text = beschriftung.uppercase()
            textSize = 12f
            letterSpacing = 0.12f
            typeface = SPORT_SCHMAL
            setTextColor(BLAU)
            gravity = Gravity.CENTER
            maxLines = 1
        }

        val wert: TextView = TextView(c).apply {
            text = "–"
            textSize = if (gross) 64f else 40f
            setTextColor(TEXT)
            typeface = SPORT
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        val balken: Balken? = if (mitBalken) Balken(c) else null

        /** Kleine Zeile unter dem Wert, z. B. "Ø Fahrt 6,4" oder "3. Gang". */
        val unter: TextView? = if (mitUnter) TextView(c).apply {
            textSize = 12f
            letterSpacing = 0.06f
            typeface = SPORT_SCHMAL
            setTextColor(GEDAEMPFT)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        } else null
        private var nacht = false
        private var hervorgehoben: Int? = null

        fun unterText(text: String, farbe: Int? = null) {
            val u = unter ?: return
            if (u.text.toString() != text) u.text = text
            u.setTextColor(farbe ?: if (nacht) Color.rgb(140, 40, 40) else GEDAEMPFT)
        }

        /** Nachts rote Schrift statt weißer. */
        fun setzeNacht(n: Boolean) {
            if (n == nacht) return
            nacht = n
            faerbeWert()
            titel.setTextColor(if (n) Color.rgb(140, 40, 40) else BLAU)
        }

        /** Wert z. B. grün färben (Schub); null = normal. */
        fun hebeHervor(farbe: Int?) {
            if (farbe == hervorgehoben) return
            hervorgehoben = farbe
            faerbeWert()
        }

        private fun faerbeWert() {
            wert.setTextColor(hervorgehoben ?: if (nacht) Color.rgb(255, 70, 70) else TEXT)
        }

        val ansicht: LinearLayout = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = hintergrund
            setPadding(dp(10), dp(10), dp(10), dp(12))
            addView(titel)
            addView(wert, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            balken?.let {
                addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6)).apply {
                    leftMargin = dp(6); rightMargin = dp(6)
                })
            }
            unter?.let { addView(it) }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, if (gross) 2f else 1f).apply {
                setMargins(dp(5), dp(5), dp(5), dp(5))
            }
        }

        /** Nur ändern, was sich wirklich geändert hat: spart Rechenzeit und verhindert Flackern. */
        fun zeige(text: String, warnung: Boolean = false) {
            if (wert.text.toString() != text) wert.text = text
            if (warnung == warnungJetzt) return
            warnungJetzt = warnung
            if (warnung) {
                hintergrund.setColors(intArrayOf(AKZENT, WARNUNG))
                hintergrund.setStroke(dp(1), AKZENT)
            } else {
                hintergrund.setColors(intArrayOf(KACHEL_HELL, KACHEL))
                hintergrund.setStroke(dp(1), RAND)
            }
        }

        /** Balken füllen: [anteil] von 0 bis 1. Ab [rotAb] wird er rot. */
        fun fuelle(anteil: Float?, rotAb: Float = 0.85f) {
            val b = balken ?: return
            b.anteil = anteil ?: 0f
            b.farbe = if ((anteil ?: 0f) >= rotAb) AKZENT else BLAU
        }
    }
}

/** Zustand der Verbindung zum Auto, für Punkt und Leiste. */
enum class Verbindung { AUS, VERBINDE, VERBUNDEN, GETRENNT }
