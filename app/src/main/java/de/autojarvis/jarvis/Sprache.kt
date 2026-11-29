package de.autojarvis.jarvis

import de.autojarvis.obd.Dtc

/** Baut Jarvis' Sätze. Immer kurz und sachlich. */
object Sprache {

    fun begruessung(f: Fahrzeug): String {
        val teile = mutableListOf<String>()
        f.kuehlwasserC?.let { teile += "Motor $it Grad." }
        f.spannungText()?.let { teile += "Batterie $it Volt." }
        teile += fehlerSatz(f.fehler)
        return teile.joinToString(" ")
    }

    fun fehlerSatz(fehler: List<String>?): String = when {
        fehler == null -> "Fehlerspeicher nicht lesbar."
        fehler.isEmpty() -> "Keine Fehler."
        fehler.size == 1 -> "Ein Fehler: " + fehlerDetail(fehler[0])
        else -> "${fehler.size} Fehler: " + fehler.joinToString(" ") { fehlerDetail(it) }
    }

    private fun fehlerDetail(code: String) = "${Dtc.zumSprechen(code)}, ${Dtc.erklaere(code)}."

    /** Beantwortet eine gesprochene Frage. Fragen nach Fehlern lösen eine neue Abfrage am Auto aus. */
    fun antworte(frage: String, f: Fahrzeug): Antwort {
        val q = frage.lowercase()
        return when {
            (q.contains("lösch") || q.contains("losch") || q.contains("zurücksetz")) &&
                (q.contains("fehler") || q.contains("code") || q.contains("leuchte")) ->
                Antwort.FehlerLoeschen
            q.contains("fehler") || q.contains("code") || q.contains("kontrollleuchte") ->
                Antwort.FehlerLesen
            q.contains("woche") || q.contains("monat") || q.contains("statistik") ->
                Antwort.Statistik
            q.contains("rekord") || q.contains("bestzeit") ->
                Antwort.Rekorde
            q.contains("batterie") && (q.contains("zustand") || q.contains("wie ist") || q.contains("test") || q.contains("gut")) ->
                Antwort.Batterie
            q.contains("weit") || q.contains("reichweite") || q.contains("tank") ->
                Antwort.Text(reichweiteSatz(f))
            q.contains("gefahren") || q.contains("note") || q.contains("sparsam") ->
                Antwort.Text(noteSatz(f))
            q.contains("service") || q.contains("ölwechsel") || q.contains("inspektion") ->
                Antwort.Service
            q.contains("leistung") || Regex("\\bps\\b").containsMatchIn(q) ->
                Antwort.Text(f.ps?.let { "Gerade $it PS." } ?: "Leistung unbekannt.")
            q.contains("gang") ->
                Antwort.Text(f.gang?.let { "${it}. Gang." } ?: "Gang nicht erkannt.")
            q.contains("draußen") || q.contains("außen") || q.contains("glatt") ->
                Antwort.Text(f.ansaugC?.let { "Ansaugluft $it Grad." } ?: "Außentemperatur unbekannt.")
            q.contains("warm") || q.contains("temperatur") || q.contains("kühl") || q.contains("heiß") ->
                Antwort.Text(f.kuehlwasserC?.let { "Kühlwasser $it Grad." } ?: "Kühlwasser unbekannt.")
            q.contains("batterie") || q.contains("volt") || q.contains("spannung") ->
                Antwort.Text(f.spannungText()?.let { "Batterie $it Volt." } ?: "Spannung unbekannt.")
            q.contains("drehzahl") || q.contains("touren") ->
                Antwort.Text(f.drehzahl?.let { "$it Umdrehungen." } ?: "Drehzahl unbekannt.")
            q.contains("schnell") || q.contains("tempo") || q.contains("geschwindigkeit") ->
                Antwort.Text(f.tempoKmh?.let { "$it Kilometer pro Stunde." } ?: "Tempo unbekannt.")
            q.contains("kost") || q.contains("euro") || q.contains("geld") ->
                Antwort.Text(kostenSatz(f))
            q.contains("verbrauch") || q.contains("sprit") || q.contains("liter") ->
                Antwort.Text(verbrauchSatz(f))
            q.contains("status") || q.contains("alles") || q.contains("check") || q.contains("zustand") ->
                Antwort.Text(begruessung(f))
            else -> Antwort.Text("Das kann ich noch nicht.")
        }
    }

    fun kostenSatz(f: Fahrzeug): String {
        val teile = mutableListOf<String>()
        f.fahrtEuro?.let { e ->
            teile += "Diese Fahrt ${Fahrzeug.euro(e)} Euro, ${Fahrzeug.komma(f.fahrtLiter ?: 0.0)} Liter."
        }
        f.euroPro100?.let { teile += "Auf 100 Kilometer ${Fahrzeug.euro(it)} Euro." }
        return if (teile.isEmpty()) "Kosten noch unbekannt." else teile.joinToString(" ")
    }

    private fun verbrauchSatz(f: Fahrzeug): String {
        val teile = mutableListOf<String>()
        f.verbrauchAktuell?.let { teile += "Aktuell ${Fahrzeug.komma(it)} Liter auf 100." }
            ?: f.verbrauchLh?.let { teile += "Im Stand ${Fahrzeug.komma(it)} Liter pro Stunde." }
        f.schnittFahrt?.let { teile += "Diese Fahrt ${Fahrzeug.komma(it)}." }
        f.schnittGesamt?.let { teile += "Gesamt ${Fahrzeug.komma(it)}." }
        return if (teile.isEmpty()) "Verbrauch noch unbekannt." else teile.joinToString(" ")
    }

    fun reichweiteSatz(f: Fahrzeug): String {
        val km = f.reichweiteKm ?: return "Reichweite unbekannt. Bitte nach dem Tanken auf Getankt drücken."
        return "Noch etwa ${(km / 5) * 5} Kilometer." + (f.tankL?.let { " Im Tank ${Math.round(it)} Liter." } ?: "")
    }

    fun noteSatz(f: Fahrzeug): String {
        val n = f.note ?: return "Noch zu kurz für eine Note."
        return "Spar-Note $n von 10." + if (n >= 8) " Sehr sparsam." else if (n <= 4) " Sanfter fahren spart Sprit." else ""
    }

    fun serviceSatz(km: Double?): String = when {
        km == null -> "Kein Service eingestellt."
        km <= 0 -> "Service ist fällig."
        else -> "Service in ${(Math.round(km / 10) * 10)} Kilometern."
    }

    fun batterieSatz(startV: Double?): String {
        val v = startV ?: return "Noch kein Startvorgang gemessen."
        return when (Fahrlogik.batterieZustand(v)) {
            "gut" -> "Batterie gut. Beim Anlassen ${Fahrzeug.komma(v)} Volt."
            "schwächelt" -> "Batterie schwächelt. Beim Anlassen nur ${Fahrzeug.komma(v)} Volt. Bald prüfen lassen."
            else -> "Batterie schwach. Beim Anlassen nur ${Fahrzeug.komma(v)} Volt. Bitte bald tauschen."
        }
    }

    fun statistikSatz(woche: Fahrtdaten.Zeitraum, preis: Double): String =
        "Diese Woche ${Math.round(woche.km)} Kilometer in ${woche.fahrten} Fahrten, ${Fahrzeug.euro(woche.liter * preis)} Euro Sprit."

    fun rekordSatz(rekorde: List<Fahrtdaten.Rekord>): String =
        if (rekorde.isEmpty()) "Noch keine Rekorde." else rekorde.joinToString(" ") { "${it.name} ${it.wert.replace("km/h", "Kilometer pro Stunde").replace(" s", " Sekunden").replace("L/100", "Liter")}." }

    sealed class Antwort {
        data class Text(val text: String) : Antwort()
        object FehlerLesen : Antwort()
        object FehlerLoeschen : Antwort()
        object Statistik : Antwort()
        object Rekorde : Antwort()
        object Batterie : Antwort()
        object Service : Antwort()
    }
}
