package de.autojarvis.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * Alles, was über eine Fahrt hinaus gemerkt wird:
 * Tank, Service, Fahrtenbuch, Rekorde, Bestzeit 0–100 und der letzte Batterie-Test.
 * Gespeichert in den App-Einstellungen, damit nichts verloren geht, wenn das Radio ausgeht.
 */
class Fahrtdaten(c: Context) {

    private val prefs = c.getSharedPreferences("auto_jarvis", Context.MODE_PRIVATE)

    /** Ein Eintrag im Fahrtenbuch. */
    data class Eintrag(
        val start: Long, val dauerMin: Int, val km: Double, val liter: Double,
        val note: Int, val maxKmh: Int,
    ) {
        val schnitt: Double get() = if (km > 0) liter / km * 100 else 0.0
        fun json(): JSONObject = JSONObject()
            .put("start", start).put("dauer", dauerMin).put("km", km).put("l", liter)
            .put("note", note).put("max", maxKmh)

        companion object {
            fun aus(o: JSONObject) = Eintrag(
                o.optLong("start"), o.optInt("dauer"), o.optDouble("km", 0.0), o.optDouble("l", 0.0),
                o.optInt("note", 5), o.optInt("max"),
            )
        }
    }

    /** Die laufende Fahrt. Wird alle 30 s gespeichert. */
    class Laufend(
        var start: Long = System.currentTimeMillis(),
        var zuletzt: Long = System.currentTimeMillis(),
        var km: Double = 0.0,
        var liter: Double = 0.0,
        var maxKmh: Int = 0,
        var ruck: Int = 0,
        var takte: Int = 0,
        var hochTakte: Int = 0,
        var maxPs: Int = 0,
    ) {
        val hochAnteil: Double get() = if (takte > 0) hochTakte.toDouble() / takte else 0.0
        fun note(): Int? = Fahrlogik.note(liter, km, ruck, hochAnteil)

        fun json(): String = JSONObject()
            .put("start", start).put("zuletzt", zuletzt).put("km", km).put("l", liter).put("max", maxKmh)
            .put("ruck", ruck).put("takte", takte).put("hoch", hochTakte).put("ps", maxPs).toString()

        companion object {
            fun aus(text: String): Laufend? = try {
                val o = JSONObject(text)
                Laufend(
                    o.getLong("start"), o.getLong("zuletzt"), o.getDouble("km"), o.getDouble("l"), o.getInt("max"),
                    o.getInt("ruck"), o.getInt("takte"), o.getInt("hoch"), o.optInt("ps"),
                )
            } catch (_: Exception) { null }
        }
    }

    data class Zeitraum(val fahrten: Int, val km: Double, val liter: Double) {
        val schnitt: Double get() = if (km > 0) liter / km * 100 else 0.0
    }

    data class Rekord(val name: String, val wert: String, val wann: Long, val neu: Boolean = false)

    // ---------- Tank ----------

    val tankGroesse: Double get() = prefs.getFloat("tank_groesse", 45f).toDouble()

    /** Liter im Tank, null = noch nie "Getankt" gedrückt. */
    var tankL: Double?
        get() = prefs.getFloat("tank_l", -1f).toDouble().takeIf { it >= 0 }
        private set(wert) { prefs.edit().putFloat("tank_l", (wert ?: -1.0).toFloat()).apply() }

    /** [liter] = null heißt vollgetankt. */
    @Synchronized
    fun getankt(liter: Double?) {
        val jetzt = tankJetzt() ?: 0.0
        gezaehltLiter = 0.0
        tankL = if (liter == null) tankGroesse else (jetzt + liter).coerceAtMost(tankGroesse)
    }

    fun reichweite(schnittL100: Double?): Int? {
        val l = tankJetzt() ?: return null
        val s = (schnittL100 ?: 6.5).coerceIn(3.0, 20.0)
        return (l / s * 100).toInt()
    }

    // ---------- Service ----------

    /** Kilometer bis zum nächsten Service, null = nicht eingestellt. */
    val serviceKm: Double?
        get() = prefs.getFloat("service_km", Float.NaN).toDouble().takeIf { !it.isNaN() }

    @Synchronized
    fun setzeService(km: Double?) {
        gezaehlt = 0.0
        prefs.edit().putFloat("service_km", (km ?: Double.NaN).toFloat()).apply()
    }

    // ---------- Laufende Fahrt ----------

    var laufend: Laufend? = prefs.getString("fahrt_laufend", null)?.let { Laufend.aus(it) }
        private set
    private var letzteSpeicherung = 0L
    private var gezaehlt = 0.0
    private var gezaehltLiter = 0.0

    @Synchronized
    fun fahrtStarten(): Laufend = Laufend().also { laufend = it; speichereLaufend() }

    /** Kilometer und Liter seit dem letzten Aufruf: für Tank, Service und laufende Fahrt. */
    @Synchronized
    fun zaehle(liter: Double, km: Double) {
        laufend?.let { it.km += km; it.liter += liter; it.zuletzt = System.currentTimeMillis() }
        gezaehlt += km
        gezaehltLiter += liter
        if (System.currentTimeMillis() - letzteSpeicherung > 30_000) speichereLaufend()
    }

    @Synchronized
    fun speichereLaufend() {
        letzteSpeicherung = System.currentTimeMillis()
        val e = prefs.edit()
        laufend?.let { e.putString("fahrt_laufend", it.json()) } ?: e.remove("fahrt_laufend")
        // Tank und Service gesammelt abziehen, damit nicht jede Runde geschrieben wird.
        tankL?.let { e.putFloat("tank_l", (it - gezaehltLiter).coerceAtLeast(0.0).toFloat()) }
        serviceKm?.let { e.putFloat("service_km", (it - gezaehlt).toFloat()) }
        gezaehlt = 0.0
        gezaehltLiter = 0.0
        e.apply()
    }

    /** Tank jetzt, inklusive der noch nicht gespeicherten Liter. */
    fun tankJetzt(): Double? = tankL?.let { (it - gezaehltLiter).coerceAtLeast(0.0) }
    fun serviceJetzt(): Double? = serviceKm?.let { it - gezaehlt }

    /**
     * Fahrt abschließen und ins Fahrtenbuch schreiben.
     * Gibt den Eintrag und die neuen Rekorde zurück, oder null bei weniger als 300 m.
     */
    @Synchronized
    fun fahrtBeenden(): Pair<Eintrag, List<String>>? {
        val f = laufend ?: return null
        laufend = null
        speichereLaufend()
        if (f.km < 0.3) return null
        val eintrag = Eintrag(
            f.start, ((f.zuletzt - f.start) / 60_000).toInt().coerceAtLeast(1), f.km, f.liter,
            f.note() ?: 5, f.maxKmh,
        )
        val liste = fahrten().toMutableList()
        liste.add(0, eintrag)
        val arr = JSONArray()
        liste.take(300).forEach { arr.put(it.json()) }
        prefs.edit().putString("fahrten", arr.toString()).apply()
        return eintrag to pruefeRekorde(eintrag, f.maxPs)
    }

    fun fahrten(): List<Eintrag> = try {
        val arr = JSONArray(prefs.getString("fahrten", "[]"))
        (0 until arr.length()).map { Eintrag.aus(arr.getJSONObject(it)) }
    } catch (_: Exception) { emptyList() }

    fun zeitraum(tage: Int): Zeitraum {
        val grenze = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, -(tage - 1))
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.timeInMillis
        val f = fahrten().filter { it.start >= grenze }
        return Zeitraum(f.size, f.sumOf { it.km }, f.sumOf { it.liter })
    }

    /** Kilometer je Tag der letzten 7 Tage, ältester zuerst. */
    fun kmLetzte7Tage(): List<Pair<Calendar, Double>> {
        val alle = fahrten()
        return (6 downTo 0).map { zurueck ->
            val tag = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -zurueck) }
            val km = alle.filter {
                val t = Calendar.getInstance().apply { timeInMillis = it.start }
                t.get(Calendar.YEAR) == tag.get(Calendar.YEAR) && t.get(Calendar.DAY_OF_YEAR) == tag.get(Calendar.DAY_OF_YEAR)
            }.sumOf { it.km }
            tag to km
        }
    }

    // ---------- Rekorde ----------

    var bestzeit100: Double?
        get() = prefs.getFloat("rek_100", 0f).toDouble().takeIf { it > 0 }
        private set(wert) { prefs.edit().putFloat("rek_100", (wert ?: 0.0).toFloat()).putLong("rek_100_wann", System.currentTimeMillis()).apply() }

    /** Neue 0–100-Zeit eintragen. true, wenn sie eine neue Bestzeit ist. */
    fun neueSprintZeit(sekunden: Double): Boolean {
        val alt = bestzeit100
        if (alt == null || sekunden < alt) { bestzeit100 = sekunden; return true }
        return false
    }

    private fun pruefeRekorde(e: Eintrag, maxPs: Int): List<String> {
        val neu = mutableListOf<String>()
        val ed = prefs.edit()
        val jetzt = System.currentTimeMillis()
        fun besser(schluessel: String, wert: Float, groesserBesser: Boolean, name: String) {
            val alt = prefs.getFloat(schluessel, Float.NaN)
            if (alt.isNaN() || (groesserBesser && wert > alt) || (!groesserBesser && wert < alt)) {
                ed.putFloat(schluessel, wert).putLong(schluessel + "_wann", jetzt)
                if (!alt.isNaN()) neu += name
            }
        }
        besser("rek_tempo", e.maxKmh.toFloat(), true, "Höchstes Tempo")
        if (e.km >= 5) besser("rek_spar", e.schnitt.toFloat(), false, "Sparsamste Fahrt")
        besser("rek_lang", e.km.toFloat(), true, "Längste Fahrt")
        besser("rek_note", e.note.toFloat(), true, "Beste Spar-Note")
        if (maxPs > 0) besser("rek_ps", maxPs.toFloat(), true, "Meiste Leistung")
        ed.apply()
        return neu
    }

    fun rekorde(): List<Rekord> {
        fun r(schluessel: String, name: String, format: (Float) -> String): Rekord? {
            val w = prefs.getFloat(schluessel, Float.NaN)
            if (w.isNaN() || w <= 0f) return null
            return Rekord(name, format(w), prefs.getLong(schluessel + "_wann", 0))
        }
        return listOfNotNull(
            r("rek_tempo", "Höchstes Tempo") { "${it.toInt()} km/h" },
            r("rek_100", "0 auf 100") { "${Fahrzeug.komma(it.toDouble())} s" },
            r("rek_spar", "Sparsamste Fahrt") { "${Fahrzeug.komma(it.toDouble())} L/100" },
            r("rek_lang", "Längste Fahrt") { "${it.toInt()} km" },
            r("rek_note", "Beste Spar-Note") { "${it.toInt()} / 10" },
            r("rek_ps", "Meiste Leistung") { "${it.toInt()} PS" },
        )
    }

    // ---------- Batterie ----------

    var startSpannung: Double?
        get() = prefs.getFloat("start_v", 0f).toDouble().takeIf { it > 0 }
        set(wert) { prefs.edit().putFloat("start_v", (wert ?: 0.0).toFloat()).putLong("start_v_wann", System.currentTimeMillis()).apply() }
}
