package de.autojarvis.jarvis

import java.util.Calendar
import kotlin.math.abs
import kotlin.math.roundToInt

/** Kleine Rechnungen rund ums Fahren. Ohne Android, damit sie leicht zu prüfen sind. */
object Fahrlogik {

    /** km/h je 1000 U/min im Polo 9N 1.2 (Gang 1 bis 5), aus Übersetzung und Reifengröße 185/60 R14. */
    val GAENGE = doubleArrayOf(7.4, 13.2, 20.1, 27.7, 34.7)

    const val MAX_PS = 64

    /** Gang aus Tempo und Drehzahl. null, wenn es zu keinem Gang passt (Kupplung getreten, Stand). */
    fun gang(kmh: Int?, rpm: Int?): Int? {
        if (kmh == null || rpm == null || kmh < 8 || rpm < 700) return null
        val ist = kmh / (rpm / 1000.0)
        var best: Int? = null
        var abweichung = 1.0
        GAENGE.forEachIndexed { i, g ->
            val a = abs(ist - g) / g
            if (a < abweichung) { abweichung = a; best = i + 1 }
        }
        return if (abweichung < 0.15) best else null
    }

    /** Hochschalten spart Sprit: Motor warm, nicht im 5., Drehzahl zwischen 2800 und 4500. */
    fun schaltTipp(gang: Int?, rpm: Int?, kuehlC: Int?): Boolean =
        gang != null && gang < 5 && rpm != null && rpm in 2800..4499 && (kuehlC ?: 0) >= 70

    /** Schubabschaltung: rollt mit Gang drin und ohne Gas. Dann spritzt der Motor nichts ein. */
    fun istSchub(kmh: Int?, rpm: Int?, kPa: Int?): Boolean =
        kmh != null && rpm != null && kPa != null && kmh > 15 && rpm > 1200 && kPa <= 25

    /** Leistung grob aus dem Spritdurchfluss: Benzin 43 kJ/g, Wirkungsgrad etwa 27 %, Leerlauf abgezogen. */
    fun ps(lh: Double): Int {
        val gProS = lh * 745 / 3600
        val kw = gProS * 43 * 0.27 - 2
        return (kw * 1.36).coerceIn(0.0, MAX_PS.toDouble()).roundToInt()
    }

    /** Spar-Note 1 bis 10 aus Ø-Verbrauch, harten Beschleunigungen und Anteil hoher Drehzahl. */
    fun note(liter: Double, km: Double, ruck: Int, hochAnteil: Double): Int? {
        if (km < 0.2) return null
        val schnitt = liter / km * 100
        val n = 10 - (schnitt - 5.2).coerceAtLeast(0.0) * 1.1 - ruck * 0.4 - hochAnteil * 8
        return n.roundToInt().coerceIn(1, 10)
    }

    /** Wie tief die Spannung beim Anlassen fällt, zeigt den Zustand der Batterie. */
    fun batterieZustand(startV: Double): String = when {
        startV >= 10.0 -> "gut"
        startV >= 9.6 -> "schwächelt"
        else -> "schwach"
    }

    // Sonnenuntergang und -aufgang in Deutschland (Ortszeit, ungefähr), je Monat Jan..Dez.
    private val UNTERGANG = doubleArrayOf(16.6, 17.4, 18.3, 20.1, 20.9, 21.5, 21.4, 20.7, 19.6, 18.4, 16.7, 16.1)
    private val AUFGANG = doubleArrayOf(8.2, 7.5, 6.6, 6.6, 5.6, 5.0, 5.2, 6.0, 6.9, 7.7, 7.5, 8.2)

    /** Ist es draußen dunkel? Für den automatischen Nachtmodus. */
    fun istDunkel(jetzt: Calendar = Calendar.getInstance()): Boolean {
        val m = jetzt.get(Calendar.MONTH)
        val h = jetzt.get(Calendar.HOUR_OF_DAY) + jetzt.get(Calendar.MINUTE) / 60.0
        return h >= UNTERGANG[m] || h < AUFGANG[m]
    }
}
