package de.autojarvis.jarvis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import de.autojarvis.Einstellungen
import de.autojarvis.Entdeckung
import de.autojarvis.Ui
import de.autojarvis.Verbindung
import de.autojarvis.obd.ObdClient
import java.io.IOException
import java.net.Inet4Address
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import kotlin.concurrent.thread

/**
 * Jarvis auf dem Radio, läuft dauerhaft im Hintergrund.
 * Liest die Werte über die Brücke, spricht Ansagen und zeigt die schwebende Leiste über Android Auto.
 */
class JarvisService : Service() {

    companion object {
        private const val KANAL = "jarvis"
        const val MOTOR_HEISS = 110
        private const val MOTOR_WIEDER_OK = 105
        const val LADESPANNUNG_MIN = 13.0
        const val BATTERIE_MIN = 12.0
        /** So lange dauert eine Abfragerunde mindestens, damit der Faden nicht leer durchdreht (spart Akku). */
        private const val RUNDE_MIN_MS = 300L
        /** Kurve: 120 Punkte, alle 5 s einer = 10 Minuten. */
        private const val KURVE_PUNKTE = 120
        private const val KURVE_TAKT_MS = 5000L

        @Volatile var fahrzeug = Fahrzeug()
            private set
        @Volatile var status = "Gestoppt"
            private set
        @Volatile var verbindung = Verbindung.AUS
            private set
        @Volatile var instanz: JarvisService? = null
            private set

        fun start(c: Context) {
            val i = Intent(c, JarvisService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun spannungWarnung(f: Fahrzeug): Boolean {
            val v = f.batterieV ?: return false
            return if (f.motorLaeuft) v < LADESPANNUNG_MIN else v < BATTERIE_MIN
        }
    }

    private val haupt = Handler(Looper.getMainLooper())
    @Volatile private var aktiv = false
    private val fehlerAnfrage = AtomicBoolean(false)
    private val loeschAnfrage = AtomicBoolean(false)
    private var begruesst = false
    private var warnungHeiss = false
    private var warnungLaden = false
    private var warnungBatterie = false
    private var kaltGesagt = false
    private var warKalt = false
    private var glaetteGeprueft = false
    @Volatile private var tankGewarnt = false

    /** Gefundene Fehler, die noch auf "Vorlesen" warten. */
    @Volatile var offeneFehler: List<String> = emptyList()
        private set

    private var tts: TextToSpeech? = null
    private var ttsBereit = false
    private val wartendeAnsagen = mutableListOf<Pair<String, (() -> Unit)?>>()
    /** Was nach welchem Satz passieren soll (z. B. nach "Vorlesen?" auf "Ja" hören). */
    private val nachAnsage = HashMap<String, () -> Unit>()
    private var ansageNummer = 0
    private var laufendeAnsagen = 0
    private lateinit var audio: AudioManager
    private var fokusAnfrage: AudioFocusRequest? = null
    private var letzteBenachrichtigung: String? = null
    private var leiste: Leiste? = null
    private var heyPolo: HeyPolo? = null
    /** Wartet nach einer Ja-Frage auf die Antwort über "Hey Polo". */
    private var wennJa: (() -> Unit)? = null
    lateinit var verbrauch: Verbrauch
        private set
    lateinit var daten: Fahrtdaten
        private set
    @Volatile private var gefundeneIp: String? = null
    @Volatile private var gefundenUm = 0L

    /** Verbrauchskurve der letzten 10 Minuten. */
    private val kurve = ArrayDeque<Float>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instanz = this
        verbrauch = Verbrauch(this)
        daten = Fahrtdaten(this)
        // Eine Fahrt vom letzten Mal, die nicht sauber beendet wurde (Radio einfach aus): jetzt eintragen.
        daten.laufend?.let { if (System.currentTimeMillis() - it.zuletzt > 5 * 60_000) daten.fahrtBeenden() }
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= 26) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(NotificationChannel(KANAL, "Jarvis", NotificationManager.IMPORTANCE_LOW))
        }
        val n = benachrichtigung("Startet …")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(1, n)
        }
        tts = TextToSpeech(this) { s ->
            if (s == TextToSpeech.SUCCESS) {
                tts?.setLanguage(Locale.GERMAN)
                // Als Navigationsansage abspielen: Musik wird kurz leiser statt übertönt.
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                waehleStimme()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) {
                        haupt.post { ansageFertig(id) }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        haupt.post { ansageFertig(id, mitAktion = false) }
                    }
                })
                ttsBereit = true
                val warten = wartendeAnsagen.toList()
                wartendeAnsagen.clear()
                warten.forEach { (text, danach) -> sage(text, danach) }
            }
        }
        zeigeLeiste()
        if (heyPoloAn) starteHeyPolo()
        aktiv = true
        thread(name = "obd") { obdSchleife() }
        thread(name = "entdeckung") { lauscheAufBruecke() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        zeigeLeiste()
        return START_STICKY
    }

    override fun onDestroy() {
        aktiv = false
        instanz = null
        verbrauch.speichere()
        daten.speichereLaufend()
        leiste?.entferne()
        heyPolo?.stop()
        tts?.shutdown()
        gibFokusFrei()
        super.onDestroy()
    }

    private val prefs get() = getSharedPreferences("auto_jarvis", Context.MODE_PRIVATE)

    // ---------- Leiste ----------

    /** Hat Timon die Leiste mit dem X weggeklickt? Dann bleibt sie weg, bis er sie auf dem Dashboard holt. */
    var leisteAn: Boolean
        get() = prefs.getBoolean("leiste_an", true)
        set(wert) {
            prefs.edit().putBoolean("leiste_an", wert).apply()
            if (wert) zeigeLeiste() else { leiste?.entferne(); leiste = null }
        }

    /** Leiste anzeigen, sobald die Overlay-Berechtigung da ist. */
    fun zeigeLeiste() {
        if (leiste == null && leisteAn && Leiste.erlaubt(this)) {
            leiste = Leiste(
                this,
                onVorlesen = { liesFehlerVor() },
                onSpaeter = { offeneFehler = emptyList(); aktualisiereLeiste() },
                onAusblenden = {
                    leisteAn = false
                    sage("Leiste ausgeblendet. Auf dem Dashboard holst du sie wieder.")
                },
            )
            leiste?.zeigeStatus(verbindung, kurzStatus)
            aktualisiereLeiste()
        }
    }

    // ---------- OBD ----------

    /**
     * Verbinden, abfragen, bei Abbruch neu verbinden.
     * Die Pause zwischen Versuchen wächst (3, 6, 12 … bis 20 s), damit das Radio nicht dauernd sucht,
     * wenn das Auto aus ist. Sobald es einmal geklappt hat, geht es wieder schnell.
     */
    private fun obdSchleife() {
        var pause = 3000L
        while (aktiv) {
            var client: ObdClient? = null
            try {
                setzeStatus(Verbindung.VERBINDE, "Suche Handy …", "Suche Handy …")
                val (ip, fabrik) = findeBruecke()
                    ?: throw IOException("Handy nicht gefunden. Läuft die Brücke, und sind beide im selben WLAN?")
                setzeStatus(Verbindung.VERBINDE, "Verbinde mit Brücke $ip …", "Verbinde …")
                client = ObdClient(fabrik)
                client.verbinde(ip, Einstellungen.PORT)
                setzeStatus(Verbindung.VERBINDE, "Verbinde mit dem Auto …", "Verbinde mit Auto …")
                client.initialisiere()
                pause = 3000L
                abfragen(client)
            } catch (e: Exception) {
                fahrzeug = fahrzeug.ohneLiveWerte()
                aktualisiereLeiste()
                setzeStatus(Verbindung.GETRENNT, "Keine Verbindung: ${e.message}", kurzerFehler(e))
                // Länger als 3 Minuten nichts vom Auto: Fahrt ist vorbei.
                daten.laufend?.let { if (System.currentTimeMillis() - it.zuletzt > 3 * 60_000) beendeFahrt(ansagen = false) }
                schlafe(pause)
                pause = (pause * 2).coerceAtMost(20_000L)
            } finally {
                client?.trenne()
            }
        }
        setzeStatus(Verbindung.AUS, "Gestoppt", "Gestoppt")
    }

    private fun schlafe(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    /** Ein paar Worte für die Leiste statt der langen Meldung. */
    private fun kurzerFehler(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("Handy nicht gefunden") -> "Handy nicht gefunden"
            m.contains("antwortet nicht") || m.contains("UNABLE", true) -> "Auto antwortet nicht"
            m.contains("Zeitüberschreitung") -> "Auto antwortet nicht"
            m.contains("refused", true) || m.contains("ECONNREFUSED") -> "Brücke aus?"
            else -> "Keine Verbindung"
        }
    }

    /** Fragt die Werte reihum ab. K-Line ist langsam, darum Tempo/Drehzahl/Druck oft, den Rest seltener. */
    private fun abfragen(obd: ObdClient) {
        val pids = obd.unterstuetzt
        var hatLuftmasse = if (pids.isNotEmpty()) 0x10 in pids else obd.leseModus01("10") != null
        var hatDruck = pids.isEmpty() || 0x0B in pids
        var druckFehler = 0
        fun quelle() = when {
            hatLuftmasse -> "Luftmasse"
            hatDruck -> "Saugrohrdruck"
            else -> "nicht verfügbar"
        }
        setzeStatus(Verbindung.VERBUNDEN, "Verbunden · Verbrauch über ${quelle()}", "Verbunden")
        var luftC = 20
        var stilleRunden = 0
        var letzteZeit = System.currentTimeMillis()
        var runde = 0
        // Für 0–100, harte Beschleunigung und Motor-aus-Erkennung
        var vorherKmh = 0
        var vorherZeit = letzteZeit
        var sprintStart: Long? = null
        var letzterRuck = 0L
        var motorAusSeit: Long? = null
        // Batterie-Test: Spannung bei Zündung an (Ruhe) und tiefster Wert beim Anlassen
        var ruheV: Double? = null
        var tiefsterV: Double? = null
        var motorLiefVorher = fahrzeug.motorLaeuft
        var letzterKurvenPunkt = 0L

        while (aktiv) {
            val rundeStart = System.currentTimeMillis()
            var f = fahrzeug
            val tempoRoh = obd.leseModus01("0D")
            val drehzahlRoh = obd.leseModus01("0C")
            tempoRoh?.let { f = f.copy(tempoKmh = it.getOrNull(0)) }
            drehzahlRoh?.let { if (it.size >= 2) f = f.copy(drehzahl = (it[0] * 256 + it[1]) / 4) }
            // Antwortet das Auto gar nicht mehr (Zündung aus), neu verbinden statt endlos weiterzufragen.
            if (tempoRoh == null && drehzahlRoh == null) {
                if (++stilleRunden >= 8) throw IOException("Auto antwortet nicht mehr")
            } else stilleRunden = 0

            // Solange der Motor steht, Spannung jede Runde lesen: so sehen wir den Einbruch beim Anlassen.
            if (!f.motorLaeuft || runde % 5 == 0) {
                obd.leseSpannung()?.let { v ->
                    f = f.copy(batterieV = v)
                    if (!f.motorLaeuft) {
                        if (v >= 11.5 && (drehzahlRoh != null && f.drehzahl == 0)) ruheV = v
                        if (ruheV != null) tiefsterV = minOf(tiefsterV ?: v, v)
                    }
                }
            }
            if (runde % 5 == 0) {
                obd.leseModus01("05")?.let { f = f.copy(kuehlwasserC = it.getOrNull(0)?.minus(40)) }
                obd.leseModus01("0F")?.getOrNull(0)?.let { luftC = it - 40; f = f.copy(ansaugC = luftC) }
            }

            // Verbrauch
            var lh: Double? = null
            var kPa: Int? = null
            if (hatLuftmasse) {
                val gProS = obd.leseModus01("10")?.takeIf { it.size >= 2 }?.let { (it[0] * 256 + it[1]) / 100.0 }
                if (gProS == null || (gProS <= 0.0 && f.motorLaeuft)) {
                    // Keine Antwort oder 0 bei laufendem Motor: kein echter Luftmassenmesser, also über den Druck rechnen.
                    hatLuftmasse = false
                    setzeStatus(Verbindung.VERBUNDEN, "Verbunden · Verbrauch über ${quelle()}", "Verbunden")
                } else {
                    lh = verbrauch.ausLuftmasse(gProS)
                }
            }
            if (!hatLuftmasse && hatDruck) {
                kPa = obd.leseModus01("0B")?.getOrNull(0)
                val n = f.drehzahl
                if (kPa != null && n != null) {
                    lh = verbrauch.ausSaugrohrdruck(kPa, n, luftC)
                    druckFehler = 0
                } else if (kPa == null && ++druckFehler >= 3) {
                    hatDruck = false
                    setzeStatus(Verbindung.VERBUNDEN, "Verbunden · Verbrauch über ${quelle()}", "Verbunden")
                }
            }
            val schub = Fahrlogik.istSchub(f.tempoKmh, f.drehzahl, kPa)
            if (schub) lh = 0.0
            if (!f.motorLaeuft && lh != null) lh = 0.0

            val jetzt = System.currentTimeMillis()
            val sekunden = (jetzt - letzteZeit) / 1000.0
            val kmh = f.tempoKmh ?: 0
            if (lh != null) {
                val (fahrt, gesamt) = verbrauch.addiere(lh, kmh, sekunden)
                val preis = verbrauch.preis
                f = f.copy(
                    verbrauchLh = lh, schnittFahrt = fahrt, schnittGesamt = gesamt,
                    fahrtLiter = verbrauch.fahrtLiter, fahrtEuro = verbrauch.fahrtLiter * preis,
                    euroPro100 = (gesamt ?: fahrt)?.let { it * preis },
                )
            }

            // Fahrt, Tank und Service mitzählen
            if (f.motorLaeuft && daten.laufend == null) {
                daten.fahrtStarten()
                verbrauch.neueFahrt()
            }
            if (sekunden in 0.0..10.0) {
                daten.zaehle((lh ?: 0.0) * sekunden / 3600, kmh * sekunden / 3600)
            }
            val gang = Fahrlogik.gang(f.tempoKmh, f.drehzahl)
            val ps = lh?.let { Fahrlogik.ps(it) }
            daten.laufend?.let { lf ->
                if (f.motorLaeuft) {
                    lf.takte++
                    if ((f.drehzahl ?: 0) > 3500) lf.hochTakte++
                    lf.maxKmh = maxOf(lf.maxKmh, kmh)
                    if (ps != null) lf.maxPs = maxOf(lf.maxPs, ps)
                    // Harte Beschleunigung: mehr als 10 km/h pro Sekunde (höchstens einmal je 3 s gezählt)
                    val dt = (jetzt - vorherZeit) / 1000.0
                    if (dt > 0.2 && (kmh - vorherKmh) / dt > 10 && jetzt - letzterRuck > 3000) {
                        lf.ruck++; letzterRuck = jetzt
                    }
                }
            }
            val schnitt = f.schnittGesamt ?: f.schnittFahrt
            f = f.copy(
                schub = schub, gang = gang, ps = ps,
                schaltTipp = Fahrlogik.schaltTipp(gang, f.drehzahl, f.kuehlwasserC),
                tankL = daten.tankJetzt(), reichweiteKm = daten.reichweite(schnitt),
                note = daten.laufend?.note(), fahrtKm = daten.laufend?.km ?: 0.0,
            )

            // 0 auf 100: Zeit ab Stillstand, beim Erreichen von 100 zwischen zwei Messungen genau gerechnet.
            if (kmh == 0) sprintStart = jetzt
            else if (sprintStart != null) {
                if (kmh < vorherKmh - 5) sprintStart = null
                else if (kmh >= 100 && vorherKmh < 100) {
                    val anteil = (100.0 - vorherKmh) / (kmh - vorherKmh).coerceAtLeast(1)
                    val ziel = vorherZeit + (jetzt - vorherZeit) * anteil
                    val s = (ziel - sprintStart) / 1000.0
                    sprintStart = null
                    if (s in 4.0..30.0) {
                        val neu = daten.neueSprintZeit(s)
                        sage("0 auf 100 in ${Fahrzeug.komma(s)} Sekunden." +
                            if (neu) " Neue Bestzeit!" else daten.bestzeit100?.let { " Bestzeit ${Fahrzeug.komma(it)}." } ?: "")
                    }
                }
            }

            // Batterie-Test: Motor ist gerade angesprungen
            if (f.motorLaeuft && !motorLiefVorher) {
                val ruhe = ruheV
                val tief = tiefsterV
                if (ruhe != null && tief != null && tief < ruhe - 0.5) {
                    daten.startSpannung = tief
                    if (Fahrlogik.batterieZustand(tief) != "gut") sage(Sprache.batterieSatz(tief))
                }
                ruheV = null; tiefsterV = null
            }
            motorLiefVorher = f.motorLaeuft

            // Motor aus nach einer Fahrt: Fahrt abschließen und Bilanz ansagen.
            if (!f.motorLaeuft && drehzahlRoh != null) {
                if (motorAusSeit == null) motorAusSeit = jetzt
                else if (jetzt - motorAusSeit > 8000 && daten.laufend != null) beendeFahrt(ansagen = true)
            } else motorAusSeit = null

            // Kurve alle 5 s
            if (jetzt - letzterKurvenPunkt >= KURVE_TAKT_MS) {
                letzterKurvenPunkt = jetzt
                val wert = when {
                    schub -> 0f
                    f.verbrauchAktuell != null -> f.verbrauchAktuell!!.toFloat()
                    else -> (f.verbrauchLh ?: 0.0).toFloat()
                }
                synchronized(kurve) {
                    kurve.addLast(wert.coerceIn(0f, 30f))
                    while (kurve.size > KURVE_PUNKTE) kurve.removeFirst()
                }
            }

            if (!begruesst) {
                val fehler = try { obd.leseFehlercodes() } catch (_: Exception) { null }
                f = f.copy(fehler = fehler)
                begruesst = true
                begruesse(fehler)
            } else if (loeschAnfrage.getAndSet(false)) {
                val ok = try { obd.loescheFehlercodes() } catch (_: Exception) { false }
                val fehler = try { obd.leseFehlercodes() } catch (_: Exception) { null }
                f = f.copy(fehler = fehler)
                offeneFehler = emptyList()
                sage(if (ok) "Fehlerspeicher gelöscht." else "Löschen hat nicht geklappt. Motor aus, Zündung an, dann nochmal.")
            } else if (fehlerAnfrage.getAndSet(false)) {
                val fehler = try { obd.leseFehlercodes() } catch (_: Exception) { null }
                f = f.copy(fehler = fehler)
                sage(Sprache.fehlerSatz(fehler))
            }

            // Glätte: nur beim kalten Motor, dann ist die Ansaugluft ungefähr die Außenluft.
            if (!glaetteGeprueft && f.ansaugC != null && f.kuehlwasserC != null) {
                glaetteGeprueft = true
                if (f.kuehlwasserC!! < 50 && f.ansaugC!! < 3) {
                    f = f.copy(glaette = true)
                    sage("Achtung, Glättegefahr. Außen etwa ${f.ansaugC} Grad.")
                }
            }

            fahrzeug = f
            pruefeWarnungen(f)
            aktualisiereLeiste()
            vorherKmh = kmh
            vorherZeit = jetzt
            letzteZeit = jetzt
            runde++
            val rest = RUNDE_MIN_MS - (System.currentTimeMillis() - rundeStart)
            if (rest > 0) schlafe(rest)
        }
    }

    private fun beendeFahrt(ansagen: Boolean) {
        val (e, rekorde) = daten.fahrtBeenden() ?: return
        verbrauch.speichere()
        if (!ansagen) return
        var satz = "Fahrt beendet. ${Fahrzeug.komma(e.km)} Kilometer, ${Fahrzeug.euro(e.liter * verbrauch.preis)} Euro. Spar-Note ${e.note} von 10."
        if (rekorde.isNotEmpty()) satz += " Neuer Rekord: ${rekorde.joinToString(", ")}!"
        sage(satz)
    }

    /** Kurze Rückmeldung beim Start. Fehler werden erst nach Bestätigung aufgezählt. */
    private fun begruesse(fehler: List<String>?) {
        when {
            fehler == null -> sage("Fehlerspeicher nicht lesbar.")
            fehler.isEmpty() -> sage("Alles in Ordnung.")
            else -> {
                offeneFehler = fehler
                val anzahl = if (fehler.size == 1) "Ein Fehler" else "${fehler.size} Fehler"
                sage("$anzahl gefunden. Vorlesen?") { fragJa { liesFehlerVor() } }
            }
        }
        val service = daten.serviceJetzt()
        if (service != null && service < 1000) sage(Sprache.serviceSatz(service))
    }

    fun liesFehlerVor() {
        val fehler = offeneFehler
        offeneFehler = emptyList()
        aktualisiereLeiste()
        if (fehler.isNotEmpty()) sage(Sprache.fehlerSatz(fehler))
    }

    fun pruefeFehler() = fehlerAnfrage.set(true)

    /** Nach Bestätigung auf dem Bildschirm oder per "Ja". */
    fun loescheFehler() = loeschAnfrage.set(true)

    fun getankt(liter: Double?) {
        daten.getankt(liter)
        tankGewarnt = false
        val km = daten.reichweite(fahrzeug.schnittGesamt ?: fahrzeug.schnittFahrt)
        val wie = if (liter == null) "Vollgetankt." else "${Math.round(liter)} Liter getankt."
        sage(wie + (km?.let { " Reichweite etwa ${(it / 10) * 10} Kilometer." } ?: ""))
    }

    fun verlauf(): FloatArray = synchronized(kurve) { kurve.toFloatArray() }

    private fun pruefeWarnungen(f: Fahrzeug) {
        val t = f.kuehlwasserC
        if (t != null) {
            if (t >= MOTOR_HEISS && !warnungHeiss) {
                warnungHeiss = true
                sage("Achtung, Motor zu heiß: $t Grad.")
            } else if (t < MOTOR_WIEDER_OK) warnungHeiss = false
            // Warmlauf
            if (f.motorLaeuft && t < 60 && !kaltGesagt) {
                kaltGesagt = true; warKalt = true
                sage("Motor kalt. Bitte schonend fahren.")
            }
            if (warKalt && t >= 70) {
                warKalt = false
                sage("Motor warm.")
            }
        }
        val km = f.reichweiteKm
        if (km != null && km < 50 && !tankGewarnt) {
            tankGewarnt = true
            sage("Tank fast leer. Noch etwa ${(km / 5) * 5} Kilometer.")
        }
        val v = f.batterieV ?: return
        if (f.motorLaeuft) {
            if (v < LADESPANNUNG_MIN && !warnungLaden) {
                warnungLaden = true
                sage("Achtung, Ladespannung niedrig: ${f.spannungText()} Volt. Lichtmaschine prüfen.")
            } else if (v >= LADESPANNUNG_MIN + 0.4) warnungLaden = false
        } else if (v < BATTERIE_MIN && !warnungBatterie) {
            warnungBatterie = true
            sage("Batterie schwach: ${f.spannungText()} Volt.")
        } else if (v >= BATTERIE_MIN + 0.4) warnungBatterie = false
    }

    /** Hört auf den Ruf der Brücke, damit das Radio das Handy in jedem WLAN findet. */
    private fun lauscheAufBruecke() {
        @Suppress("DEPRECATION")
        val sperre = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createMulticastLock("autojarvis").apply { setReferenceCounted(false); acquire() }
        try {
            Entdeckung.empfangsSocket().use { socket ->
                while (aktiv) {
                    val ip = try { Entdeckung.lausche(socket, 2000) } catch (_: Exception) { null }
                    if (ip != null) {
                        gefundeneIp = ip
                        gefundenUm = System.currentTimeMillis()
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            sperre.release()
        }
    }

    /**
     * Findet das Handy. Reihenfolge: von Hand eingetragene IP, dann der Ruf der Brücke,
     * dann das Gateway des WLANs (im Handy-Hotspot ist das Handy das Gateway).
     */
    private fun findeBruecke(): Pair<String, SocketFactory>? {
        val manuell = Einstellungen.brueckeIp(this)
        if (manuell.isNotEmpty()) return manuell to SocketFactory.getDefault()

        // Kurz auf den Ruf warten, falls er noch nicht kam.
        repeat(6) {
            if (System.currentTimeMillis() - gefundenUm < 15_000) gefundeneIp?.let { return it to SocketFactory.getDefault() }
            Thread.sleep(500)
        }

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        val wlan = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        val fabrik = wlan?.socketFactory ?: SocketFactory.getDefault()
        val gateway = wlan?.let { cm.getLinkProperties(it) }?.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress
        if (gateway != null) return gateway to fabrik

        @Suppress("DEPRECATION")
        val g = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).dhcpInfo?.gateway ?: 0
        if (g == 0) return null
        val ip = "${g and 0xFF}.${(g shr 8) and 0xFF}.${(g shr 16) and 0xFF}.${(g shr 24) and 0xFF}"
        return ip to fabrik
    }

    // ---------- Fragen beantworten ----------

    /**
     * Beantwortet eine gesprochene Frage, egal ob über den Knopf "Sprechen" oder "Hey Polo".
     * [bestaetigeAufBildschirm]: Fehler löschen wird auf dem Bildschirm bestätigt (Dashboard offen).
     * Gibt true zurück, wenn das Dashboard die Löschen-Frage zeigen soll.
     */
    fun beantworte(frage: String, bestaetigeAufBildschirm: Boolean): Boolean {
        val q = frage.lowercase()
        wennJa?.let { aktion ->
            wennJa = null
            if (q.contains("ja") || q.contains("okay") || q.contains("vorlesen") || q.contains("los")) { aktion(); return false }
        }
        if (offeneFehler.isNotEmpty() && (q == "ja" || q.contains("vorlesen"))) {
            liesFehlerVor()
            return false
        }
        when (val antwort = Sprache.antworte(frage, fahrzeug)) {
            is Sprache.Antwort.Text -> sage(antwort.text)
            Sprache.Antwort.FehlerLesen -> pruefeFehler()
            Sprache.Antwort.FehlerLoeschen -> {
                if (bestaetigeAufBildschirm) { sage("Bitte auf dem Bildschirm bestätigen."); return true }
                sage("Fehlerspeicher wirklich löschen? Sag Ja.") { fragJa { loescheFehler() } }
            }
            Sprache.Antwort.Statistik -> sage(Sprache.statistikSatz(daten.zeitraum(7), verbrauch.preis))
            Sprache.Antwort.Rekorde -> sage(Sprache.rekordSatz(daten.rekorde()))
            Sprache.Antwort.Batterie -> sage(Sprache.batterieSatz(daten.startSpannung))
            Sprache.Antwort.Service -> sage(Sprache.serviceSatz(daten.serviceJetzt()))
        }
        return false
    }

    // ---------- Hey Polo ----------

    var heyPoloAn: Boolean
        get() = prefs.getBoolean("hey_polo", false)
        set(wert) {
            prefs.edit().putBoolean("hey_polo", wert).apply()
            if (wert) {
                if (starteHeyPolo()) sage("Hey Polo ist an.")
                else sage("Hey Polo geht nicht. Mikrofon erlauben und deutsche Spracherkennung installieren.")
            } else {
                heyPolo?.stop(); heyPolo = null
                sage("Hey Polo ist aus.")
            }
        }

    val heyPoloLaeuft: Boolean get() = heyPolo?.laeuft == true

    private fun starteHeyPolo(): Boolean {
        if (heyPolo?.laeuft == true) return true
        val h = HeyPolo(
            this,
            onWach = { sage("Ja?") },
            onBefehl = { text -> beantworte(text, bestaetigeAufBildschirm = false) },
        )
        heyPolo = h
        return h.start()
    }

    // ---------- Sprache ----------

    /** Spricht einen Satz. [danach] läuft, wenn der Satz zu Ende gesprochen ist. */
    fun sage(text: String, danach: (() -> Unit)? = null) = haupt.post {
        if (!ttsBereit) {
            wartendeAnsagen += text to danach
            return@post
        }
        val id = "ansage-${ansageNummer++}"
        if (danach != null) nachAnsage[id] = danach
        if (laufendeAnsagen++ == 0) { holeFokus(); heyPolo?.pause() }
        val ok = tts?.speak(text, TextToSpeech.QUEUE_ADD, null, id) == TextToSpeech.SUCCESS
        if (!ok) ansageFertig(id, mitAktion = false)
    }

    /** Läuft auf dem Haupt-Faden, wenn ein Satz zu Ende ist. */
    private fun ansageFertig(id: String?, mitAktion: Boolean = true) {
        val danach = id?.let { nachAnsage.remove(it) }
        if (laufendeAnsagen > 0 && --laufendeAnsagen == 0) { gibFokusFrei(); heyPolo?.weiter() }
        if (mitAktion) danach?.invoke()
    }

    /** Musik von Android Auto kurz leiser stellen, solange Jarvis spricht. */
    private fun holeFokus() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                val anfrage = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .build()
                fokusAnfrage = anfrage
                audio.requestAudioFocus(anfrage)
            } else {
                @Suppress("DEPRECATION")
                audio.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            }
        } catch (_: Exception) {}
    }

    private fun gibFokusFrei() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                fokusAnfrage?.let { audio.abandonAudioFocusRequest(it) }
                fokusAnfrage = null
            } else {
                @Suppress("DEPRECATION")
                audio.abandonAudioFocus(null)
            }
        } catch (_: Exception) {}
    }

    /** Deutsche Stimmen, die ohne Internet funktionieren. */
    fun stimmen(): List<String> = try {
        tts?.voices.orEmpty()
            .filter { it.locale.language == "de" && !it.isNetworkConnectionRequired }
            .map { it.name }
            .sorted()
    } catch (_: Exception) {
        emptyList()
    }

    fun setzeStimme(name: String) {
        prefs.edit().putString("stimme", name).apply()
        waehleStimme()
        sage("Jarvis bereit.")
    }

    /**
     * Männliche Stimme: gespeicherte Wahl, sonst eine bekannte männliche Google-Stimme (deb, deg),
     * dazu etwas tiefer gestellt.
     */
    private fun waehleStimme() {
        val t = tts ?: return
        val gewaehlt = prefs.getString("stimme", null)
        try {
            val deutsch = t.voices.orEmpty().filter { it.locale.language == "de" && !it.isNetworkConnectionRequired }
            val stimme = deutsch.firstOrNull { it.name == gewaehlt }
                ?: listOf("deb", "deg", "male").firstNotNullOfOrNull { m -> deutsch.firstOrNull { it.name.contains(m, true) } }
            if (stimme != null) t.setVoice(stimme)
        } catch (_: Exception) {}
        t.setPitch(0.85f)
    }

    /**
     * Wartet auf "Ja". Läuft "Hey Polo", hört das sowieso zu. Sonst kurz eigene Erkennung starten.
     * Klappt das nicht, bleibt der Knopf "Vorlesen" in der Leiste.
     */
    private fun fragJa(aktion: () -> Unit) {
        val h = heyPolo
        if (h != null && h.laeuft) {
            wennJa = aktion
            h.naechsterSatzIstFrage()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        val erkenner = try { SpeechRecognizer.createSpeechRecognizer(this) } catch (_: Exception) { return }
        erkenner.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val worte = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                if (worte.any { w -> w.lowercase().let { it.contains("ja") || it.contains("vorlesen") || it.contains("okay") } }) {
                    aktion()
                }
                erkenner.destroy()
            }
            override fun onError(error: Int) { erkenner.destroy() }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "de-DE")
        try { erkenner.startListening(intent) } catch (_: Exception) { erkenner.destroy() }
    }

    // ---------- Anzeige ----------

    private fun aktualisiereLeiste() = haupt.post { leiste?.zeige(fahrzeug, offeneFehler.size) }

    @Volatile private var kurzStatus = "Startet …"

    private fun setzeStatus(v: Verbindung, text: String, kurz: String) {
        status = text
        verbindung = v
        kurzStatus = kurz
        zeigeBenachrichtigung(text)
        haupt.post { leiste?.zeigeStatus(v, kurz) }
    }

    /** Benachrichtigung nur erneuern, wenn sich der Text ändert. */
    @Synchronized
    private fun zeigeBenachrichtigung(text: String) {
        if (text == letzteBenachrichtigung || !aktiv) return
        letzteBenachrichtigung = text
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(1, benachrichtigung(text))
    }

    private fun benachrichtigung(text: String): Notification {
        val oeffnen = PendingIntent.getActivity(
            this, 0, Intent(this, JarvisActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, KANAL) else Notification.Builder(this)
        return builder
            .setContentTitle("Auto Jarvis")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setColor(Ui.AKZENT)
            .setContentIntent(oeffnen)
            .setOngoing(true)
            .build()
    }
}
