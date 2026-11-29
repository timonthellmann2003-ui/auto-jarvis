package de.autojarvis.jarvis

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import de.autojarvis.Einstellungen
import de.autojarvis.MainActivity
import de.autojarvis.Ui
import de.autojarvis.Verbindung
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Großes Dashboard auf dem Radio. Die eigentliche Arbeit macht der [JarvisService] im Hintergrund. */
class JarvisActivity : Activity() {

    companion object {
        private const val SPRACHE_ANFRAGE = 7
    }

    private lateinit var ui: Ui
    private lateinit var punkt: View
    private lateinit var statusText: TextView
    private lateinit var chipGlaette: TextView
    private lateinit var chipNacht: TextView
    private lateinit var chipPolo: TextView
    private lateinit var leisteKnopf: TextView
    private lateinit var tacho: Tacho
    private lateinit var blitz: Schaltblitz
    private lateinit var kurve: Kurve
    private lateinit var kuehlwasser: Ui.Kachel
    private lateinit var batterie: Ui.Kachel
    private lateinit var leistung: Ui.Kachel
    private lateinit var verbrauchJetzt: Ui.Kachel
    private lateinit var reichweite: Ui.Kachel
    private lateinit var note: Ui.Kachel
    private val alleKacheln = mutableListOf<Ui.Kachel>()

    private var nachtJetzt: Boolean? = null
    private var motorLiefVorher = false

    private val handler = Handler(Looper.getMainLooper())
    private val aktualisieren = object : Runnable {
        override fun run() {
            zeigeWerte(JarvisService.fahrzeug)
            handler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        // Bildschirm bleibt an, solange das Dashboard offen ist.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.HINTERGRUND)
            setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(10))
        }
        layout.addView(baueKopf())
        layout.addView(baueMitte(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        layout.addView(baueKnoepfe())
        setContentView(layout)

        val fehlend = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) fehlend += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) fehlend += Manifest.permission.POST_NOTIFICATIONS
        if (fehlend.isNotEmpty()) requestPermissions(fehlend.toTypedArray(), 1)
        if (!Leiste.erlaubt(this)) erlaubeLeiste()

        JarvisService.start(this)
        // Start-Show: Nadeln einmal hochfegen.
        tacho.post { tacho.startShow() }
    }

    override fun onResume() {
        super.onResume()
        vollbild()
        // Falls die Leiste gerade erst erlaubt wurde.
        JarvisService.instanz?.zeigeLeiste()
        handler.post(aktualisieren)
    }

    override fun onPause() {
        handler.removeCallbacks(aktualisieren)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) vollbild()
    }

    /** Statusleiste und Navigationsleiste ausblenden: mehr Platz für die Instrumente. */
    @Suppress("DEPRECATION")
    private fun vollbild() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    // ---------- Aufbau ----------

    private fun chip(text: String, farbe: Int, gefuellt: Boolean = false, klick: (() -> Unit)? = null) = TextView(this).apply {
        this.text = text
        textSize = 12f
        typeface = Ui.SPORT_SCHMAL
        letterSpacing = 0.12f
        setTextColor(if (gefuellt) Color.BLACK else farbe)
        background = GradientDrawable().apply {
            cornerRadius = ui.dp(99).toFloat()
            if (gefuellt) setColor(farbe) else setStroke(ui.dp(1), farbe)
        }
        setPadding(ui.dp(10), ui.dp(3), ui.dp(10), ui.dp(3))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = ui.dp(8)
        }
        if (klick != null) setOnClickListener { klick() }
    }

    private fun baueKopf(): View {
        val kopf = ui.zeile().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(6))
        }
        punkt = ui.punkt()
        kopf.addView(punkt)
        kopf.addView(TextView(this).apply {
            text = "JARVIS"
            textSize = 22f
            typeface = Ui.SPORT
            setTextColor(Ui.AKZENT)
            letterSpacing = 0.12f
            setPadding(0, 0, ui.dp(14), 0)
        })
        statusText = TextView(this).apply {
            textSize = 13f
            typeface = Ui.SPORT_SCHMAL
            setTextColor(Ui.GEDAEMPFT)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        kopf.addView(statusText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        chipGlaette = chip("❄ GLÄTTE", Color.rgb(191, 230, 255), gefuellt = true)
        chipNacht = chip("☾ AUTO", Ui.GEDAEMPFT) {
            val neu = Nachtmodus.weiter(this)
            JarvisService.instanz?.sage(when (neu) { "tag" -> "Immer Tag."; "nacht" -> "Immer Nacht."; else -> "Nachtmodus automatisch." })
            zeigeWerte(JarvisService.fahrzeug)
        }
        chipPolo = chip("● HEY POLO", Ui.BLAU)
        leisteKnopf = chip("▭ LEISTE ZEIGEN", Ui.AKZENT, gefuellt = true) {
            if (!Leiste.erlaubt(this)) erlaubeLeiste()
            else JarvisService.instanz?.let { it.leisteAn = true; it.sage("Leiste ist wieder da.") }
        }
        leisteKnopf.setTextColor(Color.WHITE)
        listOf(chipGlaette, chipNacht, chipPolo, leisteKnopf).forEach { kopf.addView(it) }
        return kopf
    }

    private fun baueMitte(): View {
        val mitte = ui.zeile()

        // Links: Rundinstrumente mit Schaltblitz darüber
        val cluster = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.flaeche(Ui.KACHEL, 14)
            setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(4))
        }
        blitz = Schaltblitz(this)
        cluster.addView(blitz, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(7)).apply {
            leftMargin = ui.dp(40); rightMargin = ui.dp(40)
        })
        tacho = Tacho(this)
        cluster.addView(tacho, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        mitte.addView(cluster, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.08f).apply {
            setMargins(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5))
        })

        // Rechts: Kacheln und Verbrauchskurve
        val rechts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kuehlwasser = ui.Kachel("Kühlwasser °C", mitBalken = true)
        batterie = ui.Kachel("Batterie V", mitUnter = true)
        leistung = ui.Kachel("Leistung PS", mitBalken = true)
        verbrauchJetzt = ui.Kachel("Verbrauch", mitUnter = true)
        reichweite = ui.Kachel("Reichweite km", mitBalken = true)
        note = ui.Kachel("Spar-Note", mitUnter = true)
        alleKacheln += listOf(kuehlwasser, batterie, leistung, verbrauchJetzt, reichweite, note)
        reichweite.ansicht.setOnClickListener { tankDialog() }
        fun reihe(vararg kacheln: Ui.Kachel) = ui.zeile().apply {
            kacheln.forEach { addView(it.ansicht) }
        }
        rechts.addView(reihe(kuehlwasser, batterie, leistung), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        rechts.addView(reihe(verbrauchJetzt, reichweite, note), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val kurvenRahmen = FrameLayout(this).apply {
            background = ui.flaeche(Ui.KACHEL, 14)
            setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(4))
        }
        kurve = Kurve(this)
        kurvenRahmen.addView(kurve, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        kurvenRahmen.addView(TextView(this).apply {
            text = "VERBRAUCH · LETZTE 10 MIN"
            textSize = 11f
            typeface = Ui.SPORT_SCHMAL
            letterSpacing = 0.12f
            setTextColor(Ui.BLAU)
            setPadding(ui.dp(24), 0, 0, 0)
        })
        rechts.addView(kurvenRahmen, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(92)).apply {
            setMargins(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5))
        })
        mitte.addView(rechts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        return mitte
    }

    private fun baueKnoepfe(): View {
        fun knopf(text: String, farbe: Int, gewicht: Float = 1f, aktion: () -> Unit) =
            ui.knopf(text, farbe, aktion).apply {
                layoutParams = LinearLayout.LayoutParams(0, ui.dp(56), gewicht).apply {
                    setMargins(ui.dp(5), ui.dp(6), ui.dp(5), 0)
                }
            }
        return ui.zeile().apply {
            addView(knopf("🎤 Sprechen", Ui.AKZENT, 1.4f) { hoereZu() })
            addView(knopf("Fehler", Ui.KACHEL) { JarvisService.instanz?.pruefeFehler() })
            addView(knopf("Getankt", Ui.KACHEL) { tankDialog() })
            addView(knopf("Fahrten", Ui.KACHEL) { fahrtenDialog(statistik = false) })
            addView(knopf("Rekorde", Ui.KACHEL) { rekordeDialog() })
            addView(knopf("Mehr", Ui.KACHEL) { zeigeMehr() })
        }
    }

    // ---------- Anzeige ----------

    private fun zeigeWerte(f: Fahrzeug) {
        val jarvis = JarvisService.instanz
        val verbunden = JarvisService.verbindung == Verbindung.VERBUNDEN
        val nacht = Nachtmodus.aktiv(this)
        if (nacht != nachtJetzt) {
            nachtJetzt = nacht
            alleKacheln.forEach { it.setzeNacht(nacht) }
            tacho.nacht = nacht
            kurve.nacht = nacht
            // Nachts das Display dunkler stellen (nur solange das Dashboard offen ist).
            window.attributes = window.attributes.apply { screenBrightness = if (nacht) 0.25f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
        val modus = Nachtmodus.einstellung(this)
        val chipText = when (modus) { "tag" -> "☀ TAG"; "nacht" -> "☾ NACHT"; else -> if (nacht) "☾ NACHT · AUTO" else "☀ TAG · AUTO" }
        if (chipNacht.text.toString() != chipText) chipNacht.text = chipText

        ui.faerbePunkt(punkt, JarvisService.verbindung)
        if (statusText.text.toString() != JarvisService.status) statusText.text = JarvisService.status
        chipGlaette.visibility = if (f.glaette) View.VISIBLE else View.GONE
        chipGlaette.text = "❄ ${f.ansaugC ?: ""} °C GLÄTTE"
        chipPolo.visibility = if (jarvis?.heyPoloLaeuft == true) View.VISIBLE else View.GONE
        val leisteFehlt = !Leiste.erlaubt(this) || jarvis?.leisteAn == false
        leisteKnopf.visibility = if (leisteFehlt) View.VISIBLE else View.GONE
        if (!Leiste.erlaubt(this)) leisteKnopf.text = "▭ LEISTE ERLAUBEN" else leisteKnopf.text = "▭ LEISTE ZEIGEN"

        // Start-Show auch, wenn der Motor gerade angesprungen ist.
        if (f.motorLaeuft && !motorLiefVorher) tacho.startShow()
        motorLiefVorher = f.motorLaeuft

        val gangText = when {
            !verbunden -> ""
            f.gang != null -> if (f.schaltTipp) "${f.gang}. GANG ▲" else "${f.gang}. GANG"
            (f.tempoKmh ?: 0) < 3 && f.motorLaeuft -> "STAND"
            else -> ""
        }
        tacho.setze(f.tempoKmh, f.drehzahl, gangText, f.schaltTipp, f.schub)
        blitz.drehzahl = f.drehzahl ?: 0

        val heiss = (f.kuehlwasserC ?: 0) >= JarvisService.MOTOR_HEISS
        kuehlwasser.zeige(f.kuehlwasserC?.toString() ?: "–", heiss)
        kuehlwasser.fuelle(f.kuehlwasserC?.let { (it - 40) / 90f }, rotAb = 0.78f)

        batterie.zeige(f.spannungText() ?: "–", JarvisService.spannungWarnung(f))
        val startV = jarvis?.daten?.startSpannung
        if (startV != null) {
            val zustand = Fahrlogik.batterieZustand(startV)
            batterie.unterText("START ${Fahrzeug.komma(startV)} V · ${zustand.uppercase()}", if (zustand == "gut") Ui.GRUEN else Ui.GELB)
        } else {
            batterie.unterText(if (f.motorLaeuft) (if ((f.batterieV ?: 14.0) >= 13) "LÄDT" else "LÄDT NICHT") else "MOTOR AUS")
        }

        leistung.zeige(f.ps?.toString() ?: "–")
        leistung.fuelle(f.ps?.let { it / Fahrlogik.MAX_PS.toFloat() }, rotAb = 2f)

        if (f.schub) {
            verbrauchJetzt.zeige("0,0")
            verbrauchJetzt.hebeHervor(Ui.GRUEN)
            verbrauchJetzt.unterText("SCHUB · KEIN SPRIT", Ui.GRUEN)
        } else {
            val text = f.verbrauchAktuell?.let { Fahrzeug.komma(it) } ?: f.verbrauchLh?.let { Fahrzeug.komma(it) } ?: "–"
            verbrauchJetzt.zeige(text)
            verbrauchJetzt.hebeHervor(null)
            val einheit = if (f.verbrauchAktuell != null) "L/100" else "L/H"
            val schnitt = f.schnittFahrt?.let { Fahrzeug.komma(it) } ?: "–"
            verbrauchJetzt.unterText("$einheit · Ø FAHRT $schnitt · ${Fahrzeug.euro(f.fahrtEuro ?: 0.0)} €")
        }

        val km = f.reichweiteKm
        reichweite.zeige(km?.toString() ?: "–", km != null && km < 50)
        val tank = jarvis?.daten
        reichweite.fuelle(f.tankL?.let { (it / (tank?.tankGroesse ?: 45.0)).toFloat() }, rotAb = 2f)

        note.zeige(f.note?.toString() ?: "–")
        note.unterText(if (f.note == null) "NACH 200 M" else "VON 10 · ${Fahrzeug.komma(f.fahrtKm)} KM",
            f.note?.let { if (it >= 8) Ui.GRUEN else if (it <= 4) Ui.GELB else null })

        jarvis?.let { kurve.setze(it.verlauf()) }
    }

    // ---------- Dialoge ----------

    private fun tankDialog() {
        val jarvis = JarvisService.instanz ?: return
        val jetzt = jarvis.daten.tankJetzt()
        AlertDialog.Builder(this)
            .setTitle("Getankt")
            .setMessage(
                (jetzt?.let { "Im Tank sind noch etwa ${Fahrzeug.komma(it)} von ${jarvis.daten.tankGroesse.toInt()} Litern." }
                    ?: "Drück nach dem Tanken hier, dann rechnet Jarvis die Reichweite mit.")
            )
            .setPositiveButton("Vollgetankt") { _, _ -> jarvis.getankt(null) }
            .setNeutralButton("Liter eingeben") { _, _ ->
                val feld = EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    hint = "z. B. 20"
                }
                AlertDialog.Builder(this)
                    .setTitle("Wie viele Liter?")
                    .setView(FrameLayout(this).apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(feld) })
                    .setPositiveButton("OK") { _, _ ->
                        feld.text.toString().replace(',', '.').toDoubleOrNull()?.let { jarvis.getankt(it) }
                    }
                    .setNegativeButton("Abbrechen", null)
                    .show()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    /** Eine Zeile mit festen Spalten, z. B. für das Fahrtenbuch. */
    private fun tabellenZeile(werte: List<String>, kopf: Boolean = false, farbe: Int? = null): View = ui.zeile().apply {
        setPadding(0, ui.dp(6), 0, ui.dp(6))
        werte.forEachIndexed { i, w ->
            addView(TextView(this@JarvisActivity).apply {
                text = w
                textSize = if (kopf) 11f else 15f
                typeface = if (kopf) Ui.SPORT_SCHMAL else if (i == werte.lastIndex) Ui.SPORT else null
                letterSpacing = if (kopf) 0.12f else 0f
                setTextColor(farbe ?: if (kopf) Ui.BLAU else Ui.TEXT)
                gravity = if (i == 0) Gravity.START else Gravity.END
                maxLines = 1
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, if (i == 0) 1.6f else 1f))
        }
    }

    private fun karte(titel: String, wert: String, unter: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ui.flaeche(Ui.KACHEL_HELL, 12)
        setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10))
        addView(TextView(this@JarvisActivity).apply {
            text = titel.uppercase(); textSize = 11f; typeface = Ui.SPORT_SCHMAL; letterSpacing = 0.12f; setTextColor(Ui.BLAU)
        })
        addView(TextView(this@JarvisActivity).apply { text = wert; textSize = 28f; typeface = Ui.SPORT; setTextColor(Ui.TEXT) })
        addView(TextView(this@JarvisActivity).apply { text = unter; textSize = 12f; setTextColor(Ui.GEDAEMPFT) })
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) }
    }

    private fun fahrtenDialog(statistik: Boolean) {
        val daten = JarvisService.instanz?.daten ?: Fahrtdaten(this)
        val preis = JarvisService.instanz?.verbrauch?.preis ?: 1.79
        val inhalt = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(8))
        }
        if (!statistik) {
            val fahrten = daten.fahrten()
            if (fahrten.isEmpty()) {
                inhalt.addView(ui.text("Noch keine Fahrten. Jede Fahrt ab 300 m wird hier eingetragen.", 15f))
            } else {
                val format = SimpleDateFormat("EE dd.MM. HH:mm", Locale.GERMAN)
                inhalt.addView(tabellenZeile(listOf("Wann", "Strecke", "Dauer", "L/100", "Kosten", "Note"), kopf = true))
                fahrten.take(30).forEach { e ->
                    inhalt.addView(tabellenZeile(listOf(
                        format.format(Date(e.start)), "${Fahrzeug.komma(e.km)} km", "${e.dauerMin} min",
                        Fahrzeug.komma(e.schnitt), "${Fahrzeug.euro(e.liter * preis)} €", "${e.note}",
                    )))
                }
            }
        } else {
            val w = daten.zeitraum(7)
            val m = daten.zeitraum(30)
            inhalt.addView(ui.zeile().apply {
                addView(karte("Woche", "${Math.round(w.km)} km", "${w.fahrten} Fahrten"))
                addView(karte("Woche", "${Fahrzeug.euro(w.liter * preis)} €", "Ø ${Fahrzeug.komma(w.schnitt)} L/100"))
                addView(karte("Monat", "${Math.round(m.km)} km", "${m.fahrten} Fahrten"))
                addView(karte("Monat", "${Fahrzeug.euro(m.liter * preis)} €", "${Fahrzeug.komma(m.liter)} Liter"))
            })
            // Kilometer der letzten 7 Tage als Balken
            val tage = daten.kmLetzte7Tage()
            val max = maxOf(10.0, tage.maxOf { it.second })
            val tagFormat = SimpleDateFormat("EE", Locale.GERMAN)
            inhalt.addView(ui.zeile().apply {
                gravity = Gravity.BOTTOM
                setPadding(0, ui.dp(12), 0, 0)
                tage.forEachIndexed { i, (tag, km) ->
                    addView(LinearLayout(this@JarvisActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                        addView(TextView(this@JarvisActivity).apply { text = "${Math.round(km)}"; textSize = 11f; setTextColor(Ui.GEDAEMPFT); gravity = Gravity.CENTER })
                        addView(View(this@JarvisActivity).apply {
                            background = GradientDrawable().apply { setColor(if (i == tage.lastIndex) Ui.AKZENT else Ui.BLAU); cornerRadius = ui.dp(4).toFloat() }
                        }, LinearLayout.LayoutParams(ui.dp(26), maxOf(ui.dp(3), (ui.dp(90) * km / max).toInt())))
                        addView(TextView(this@JarvisActivity).apply {
                            text = tagFormat.format(tag.time).uppercase(); textSize = 11f; typeface = Ui.SPORT_SCHMAL; setTextColor(Ui.GEDAEMPFT); gravity = Gravity.CENTER
                        })
                    }, LinearLayout.LayoutParams(0, ui.dp(130), 1f))
                }
            })
        }
        AlertDialog.Builder(this)
            .setTitle(if (statistik) "Statistik" else "Fahrtenbuch")
            .setView(ScrollView(this).apply { addView(inhalt) })
            .setPositiveButton("Schließen", null)
            .setNeutralButton(if (statistik) "Fahrten" else "Statistik") { _, _ -> fahrtenDialog(!statistik) }
            .show()
    }

    private fun rekordeDialog() {
        val daten = JarvisService.instanz?.daten ?: Fahrtdaten(this)
        val rekorde = daten.rekorde()
        val format = SimpleDateFormat("dd.MM.yyyy", Locale.GERMAN)
        val inhalt = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8))
        }
        if (rekorde.isEmpty()) inhalt.addView(ui.text("Noch keine Rekorde. Nach der ersten Fahrt geht's los.", 15f))
        rekorde.chunked(3).forEach { gruppe ->
            inhalt.addView(ui.zeile().apply {
                gruppe.forEach { r -> addView(karte(r.name, r.wert, if (r.wann > 0) format.format(Date(r.wann)) else "")) }
                repeat(3 - gruppe.size) { addView(View(this@JarvisActivity), LinearLayout.LayoutParams(0, 1, 1f)) }
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Rekorde")
            .setView(ScrollView(this).apply { addView(inhalt) })
            .setPositiveButton("Schließen", null)
            .show()
    }

    /** Kosten nur auf Abruf: kurz anzeigen und ansagen. */
    private fun zeigeKosten() {
        val f = JarvisService.fahrzeug
        val text = Sprache.kostenSatz(f)
        JarvisService.instanz?.sage(text)
        AlertDialog.Builder(this)
            .setTitle("Kosten")
            .setMessage(
                "Diese Fahrt: ${f.fahrtEuro?.let { Fahrzeug.euro(it) + " €" } ?: "–"}" +
                    "\nLiter: ${f.fahrtLiter?.let { Fahrzeug.komma(it) } ?: "–"}" +
                    "\nPro 100 km: ${f.euroPro100?.let { Fahrzeug.euro(it) + " €" } ?: "–"}"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun loeschenFrage() {
        AlertDialog.Builder(this)
            .setTitle("Fehler löschen?")
            .setMessage("Der Fehlerspeicher wird geleert und die Motorkontrollleuchte geht aus. Das Problem selbst ist damit nicht repariert. Kommt der Fehler wieder, meldet Jarvis ihn erneut.\n\nAm besten bei Zündung an und Motor aus.")
            .setPositiveButton("Ja, löschen") { _, _ -> JarvisService.instanz?.loescheFehler() }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun erlaubeLeiste() {
        if (Build.VERSION.SDK_INT < 23) return
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: ActivityNotFoundException) {
            AlertDialog.Builder(this)
                .setMessage("Bitte in den Android-Einstellungen bei Auto Jarvis „Über anderen Apps anzeigen“ erlauben.")
                .setPositiveButton("OK", null)
                .show()
        }
    }

    // ---------- Sprechen ----------

    private fun hoereZu() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "de-DE")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Frag Jarvis …")
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, SPRACHE_ANFRAGE)
        } catch (_: ActivityNotFoundException) {
            JarvisService.instanz?.sage("Spracherkennung ist auf diesem Gerät nicht installiert.")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SPRACHE_ANFRAGE || resultCode != RESULT_OK) return
        val frage = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        val jarvis = JarvisService.instanz ?: return
        if (jarvis.beantworte(frage, bestaetigeAufBildschirm = true)) loeschenFrage()
    }

    // ---------- Mehr und Einstellungen ----------

    private fun zeigeMehr() {
        val jarvis = JarvisService.instanz
        val daten = jarvis?.daten
        val eintraege = listOf(
            "Kosten dieser Fahrt" to { zeigeKosten() },
            "Batterie-Test" to { jarvis?.sage(Sprache.batterieSatz(daten?.startSpannung)) },
            "Service: ${daten?.serviceJetzt()?.let { "fällig in ${Math.round(it)} km" } ?: "nicht eingestellt"}" to {
                jarvis?.sage(Sprache.serviceSatz(daten?.serviceJetzt()))
            },
            "„Hey Polo“ ${if (jarvis?.heyPoloAn == true) "ausschalten" else "einschalten"}" to {
                jarvis?.let { j ->
                    if (!j.heyPoloAn && Build.VERSION.SDK_INT >= 23 &&
                        checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                    ) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
                    j.heyPoloAn = !j.heyPoloAn
                }
            },
            "Start-Show" to { tacho.startShow() },
            "Fehler löschen …" to { loeschenFrage() },
            "Einstellungen" to { zeigeEinstellungen() },
            "Stimme wählen" to { waehleStimme() },
            "Ø-Verbrauch gesamt zurücksetzen" to { jarvis?.verbrauch?.setzeGesamtZurueck() },
            "Gerätemodus ändern" to {
                stopService(Intent(this, JarvisService::class.java))
                Einstellungen.setzeModus(this, null)
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            },
        )
        AlertDialog.Builder(this)
            .setTitle("Mehr")
            .setItems(eintraege.map { it.first }.toTypedArray()) { _, i -> eintraege[i].second() }
            .show()
    }

    private fun zeigeEinstellungen() {
        val prefs = getSharedPreferences("auto_jarvis", Context.MODE_PRIVATE)
        val daten = JarvisService.instanz?.daten ?: Fahrtdaten(this)
        val spalte = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
        }
        fun feld(beschriftung: String, wert: String, typ: Int): EditText {
            spalte.addView(TextView(this).apply { text = beschriftung; setTextColor(Ui.GEDAEMPFT); setPadding(0, ui.dp(8), 0, 0) })
            return EditText(this).apply {
                setText(wert)
                inputType = typ
                spalte.addView(this)
            }
        }
        val zahl = InputType.TYPE_CLASS_NUMBER
        val komma = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        val ip = feld("IP des Handys (leer = automatisch)", Einstellungen.brueckeIp(this), InputType.TYPE_CLASS_TEXT)
        val hubraum = feld("Hubraum in cm³ (Fahrzeugschein P.1)", prefs.getInt("hubraum", 1198).toString(), zahl)
        val preis = feld("Spritpreis in €/Liter", Fahrzeug.euro(prefs.getFloat("preis", 1.79f).toDouble()), komma)
        val korrektur = feld("Verbrauch-Korrektur in % (100 = keine)", Math.round(prefs.getFloat("korrektur", 1f) * 100).toString(), zahl)
        val tank = feld("Tankgröße in Litern (Polo 9N: 45)", daten.tankGroesse.toInt().toString(), zahl)
        val service = feld("Nächster Service in km (leer = aus)", daten.serviceJetzt()?.let { Math.round(it).toString() } ?: "", zahl)

        AlertDialog.Builder(this)
            .setTitle("Einstellungen")
            .setView(ScrollView(this).apply { addView(spalte) })
            .setPositiveButton("Speichern") { _, _ ->
                Einstellungen.setzeBrueckeIp(this, ip.text.toString())
                prefs.edit()
                    .putInt("hubraum", hubraum.text.toString().toIntOrNull() ?: 1198)
                    .putFloat("korrektur", (korrektur.text.toString().toIntOrNull() ?: 100) / 100f)
                    .putFloat("preis", preis.text.toString().replace(',', '.').toFloatOrNull() ?: 1.79f)
                    .putFloat("tank_groesse", (tank.text.toString().toIntOrNull() ?: 45).toFloat())
                    .apply()
                daten.setzeService(service.text.toString().toDoubleOrNull())
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun waehleStimme() {
        val jarvis = JarvisService.instanz ?: return
        val stimmen = jarvis.stimmen()
        if (stimmen.isEmpty()) {
            AlertDialog.Builder(this)
                .setMessage("Keine deutsche Offline-Stimme gefunden. Bitte in den Android-Einstellungen unter Text-in-Sprache die deutschen Sprachdaten herunterladen.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Stimme wählen (antippen zum Anhören)")
            .setItems(stimmen.toTypedArray()) { _, i -> jarvis.setzeStimme(stimmen[i]) }
            .show()
    }
}
