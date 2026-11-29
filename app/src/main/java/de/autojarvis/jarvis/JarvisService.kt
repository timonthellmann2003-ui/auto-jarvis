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
    private var begruesst = false
    private var warnungHeiss = false
    private var warnungLaden = false
    private var warnungBatterie = false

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
    lateinit var verbrauch: Verbrauch
        private set
    @Volatile private var gefundeneIp: String? = null
    @Volatile private var gefundenUm = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instanz = this
        verbrauch = Verbrauch(this)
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
        leiste?.entferne()
        tts?.shutdown()
        gibFokusFrei()
        super.onDestroy()
    }

    /** Leiste anzeigen, sobald die Overlay-Berechtigung da ist. */
    fun zeigeLeiste() {
        if (leiste == null && Leiste.erlaubt(this)) {
            leiste = Leiste(this, onVorlesen = { liesFehlerVor() }, onSchliessen = { offeneFehler = emptyList(); aktualisiereLeiste() })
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
            if (runde % 5 == 0) {
                obd.leseModus01("05")?.let { f = f.copy(kuehlwasserC = it.getOrNull(0)?.minus(40)) }
                obd.leseSpannung()?.let { f = f.copy(batterieV = it) }
                if (!hatLuftmasse) obd.leseModus01("0F")?.getOrNull(0)?.let { luftC = it - 40 }
            }

            // Verbrauch
            var lh: Double? = null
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
                val kPa = obd.leseModus01("0B")?.getOrNull(0)
                val n = f.drehzahl
                if (kPa != null && n != null) {
                    lh = verbrauch.ausSaugrohrdruck(kPa, n, luftC)
                    druckFehler = 0
                } else if (kPa == null && ++druckFehler >= 3) {
                    hatDruck = false
                    setzeStatus(Verbindung.VERBUNDEN, "Verbunden · Verbrauch über ${quelle()}", "Verbunden")
                }
            }
            val jetzt = System.currentTimeMillis()
            if (lh != null) {
                val (fahrt, gesamt) = verbrauch.addiere(lh, f.tempoKmh ?: 0, (jetzt - letzteZeit) / 1000.0)
                val preis = verbrauch.preis
                f = f.copy(
                    verbrauchLh = lh, schnittFahrt = fahrt, schnittGesamt = gesamt,
                    fahrtLiter = verbrauch.fahrtLiter, fahrtEuro = verbrauch.fahrtLiter * preis,
                    euroPro100 = (gesamt ?: fahrt)?.let { it * preis },
                )
            }
            letzteZeit = jetzt

            if (!begruesst) {
                val fehler = try { obd.leseFehlercodes() } catch (_: Exception) { null }
                f = f.copy(fehler = fehler)
                begruesst = true
                begruesse(fehler)
            } else if (fehlerAnfrage.getAndSet(false)) {
                val fehler = try { obd.leseFehlercodes() } catch (_: Exception) { null }
                f = f.copy(fehler = fehler)
                sage(Sprache.fehlerSatz(fehler))
            }
            fahrzeug = f
            pruefeWarnungen(f)
            aktualisiereLeiste()
            runde++
            val rest = RUNDE_MIN_MS - (System.currentTimeMillis() - rundeStart)
            if (rest > 0) schlafe(rest)
        }
    }

    /** Kurze Rückmeldung beim Start. Fehler werden erst nach Bestätigung aufgezählt. */
    private fun begruesse(fehler: List<String>?) {
        when {
            fehler == null -> sage("Fehlerspeicher nicht lesbar.")
            fehler.isEmpty() -> sage("Alles in Ordnung.")
            else -> {
                offeneFehler = fehler
                val anzahl = if (fehler.size == 1) "Ein Fehler" else "${fehler.size} Fehler"
                sage("$anzahl gefunden. Vorlesen?") { hoereAufJa() }
            }
        }
    }

    fun liesFehlerVor() {
        val fehler = offeneFehler
        offeneFehler = emptyList()
        aktualisiereLeiste()
        if (fehler.isNotEmpty()) sage(Sprache.fehlerSatz(fehler))
    }

    fun pruefeFehler() = fehlerAnfrage.set(true)

    private fun pruefeWarnungen(f: Fahrzeug) {
        val t = f.kuehlwasserC
        if (t != null) {
            if (t >= MOTOR_HEISS && !warnungHeiss) {
                warnungHeiss = true
                sage("Achtung, Motor zu heiß: $t Grad.")
            } else if (t < MOTOR_WIEDER_OK) warnungHeiss = false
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

    // ---------- Sprache ----------

    /** Spricht einen Satz. [danach] läuft, wenn der Satz zu Ende gesprochen ist. */
    fun sage(text: String, danach: (() -> Unit)? = null) = haupt.post {
        if (!ttsBereit) {
            wartendeAnsagen += text to danach
            return@post
        }
        val id = "ansage-${ansageNummer++}"
        if (danach != null) nachAnsage[id] = danach
        if (laufendeAnsagen++ == 0) holeFokus()
        val ok = tts?.speak(text, TextToSpeech.QUEUE_ADD, null, id) == TextToSpeech.SUCCESS
        if (!ok) ansageFertig(id, mitAktion = false)
    }

    /** Läuft auf dem Haupt-Faden, wenn ein Satz zu Ende ist. */
    private fun ansageFertig(id: String?, mitAktion: Boolean = true) {
        val danach = id?.let { nachAnsage.remove(it) }
        if (laufendeAnsagen > 0 && --laufendeAnsagen == 0) gibFokusFrei()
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
        getSharedPreferences("auto_jarvis", Context.MODE_PRIVATE).edit().putString("stimme", name).apply()
        waehleStimme()
        sage("Jarvis bereit.")
    }

    /**
     * Männliche Stimme: gespeicherte Wahl, sonst eine bekannte männliche Google-Stimme (deb, deg),
     * dazu etwas tiefer gestellt.
     */
    private fun waehleStimme() {
        val t = tts ?: return
        val gewaehlt = getSharedPreferences("auto_jarvis", Context.MODE_PRIVATE).getString("stimme", null)
        try {
            val deutsch = t.voices.orEmpty().filter { it.locale.language == "de" && !it.isNetworkConnectionRequired }
            val stimme = deutsch.firstOrNull { it.name == gewaehlt }
                ?: listOf("deb", "deg", "male").firstNotNullOfOrNull { m -> deutsch.firstOrNull { it.name.contains(m, true) } }
            if (stimme != null) t.setVoice(stimme)
        } catch (_: Exception) {}
        t.setPitch(0.85f)
    }

    /** Hört kurz zu, ob "Ja" gesagt wird. Klappt das nicht, bleibt der Knopf "Vorlesen" in der Leiste. */
    private fun hoereAufJa() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        val erkenner = try { SpeechRecognizer.createSpeechRecognizer(this) } catch (_: Exception) { return }
        erkenner.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val worte = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                if (worte.any { w -> w.lowercase().let { it.contains("ja") || it.contains("vorlesen") || it.contains("okay") } }) {
                    liesFehlerVor()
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
            .setColor(de.autojarvis.Ui.AKZENT)
            .setContentIntent(oeffnen)
            .setOngoing(true)
            .build()
    }
}
