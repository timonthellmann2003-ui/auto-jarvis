package de.autojarvis.bridge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import de.autojarvis.Einstellungen
import de.autojarvis.Entdeckung
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Läuft auf dem Handy im Hintergrund.
 *
 * Hält die Bluetooth-Verbindung zum OBD-Adapter und öffnet einen TCP-Server auf Port 35000.
 * Alles, was das Radio per WLAN schickt, geht 1:1 an den Adapter und zurück.
 * Damit verhält sich das Handy wie ein WLAN-OBD-Adapter.
 */
class BridgeService : Service() {

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val KANAL = "bruecke"

        @Volatile var status: String = "Gestoppt"
            private set
        @Volatile var laeuft = false
            private set

        fun start(c: Context) {
            val i = Intent(c, BridgeService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, BridgeService::class.java))
        }
    }

    @Volatile private var aktiv = false
    private var server: ServerSocket? = null
    @Volatile private var bt: BluetoothSocket? = null
    @Volatile private var aktuellesRadio: Socket? = null
    @Volatile private var verbundenSeit = 0L
    private var letzteBenachrichtigung: String? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var pinHelfer: PinHelfer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(KANAL, "OBD-Brücke", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = benachrichtigung(if (aktiv) status else "Startet …")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(1, n)
        }
        if (!aktiv) {
            aktiv = true
            laeuft = true
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "autojarvis:bruecke")
                .apply { acquire() }
            pinHelfer = PinHelfer.anmelden(this)
            thread(name = "bruecke-server") { serverSchleife() }
            thread(name = "bruecke-ruf") { rufSchleife() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        aktiv = false
        laeuft = false
        setzeStatus("Gestoppt")
        try { server?.close() } catch (_: IOException) {}
        schliesseBt()
        PinHelfer.abmelden(this, pinHelfer)
        pinHelfer = null
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    /** Ruft alle 2 Sekunden ins WLAN, damit das Radio das Handy findet. */
    private fun rufSchleife() {
        try {
            Entdeckung.sendeSocket().use { socket ->
                while (aktiv) {
                    Entdeckung.rufe(socket)
                    Thread.sleep(2000)
                }
            }
        } catch (_: Exception) {}
    }

    private fun serverSchleife() {
        while (aktiv) {
            try {
                ServerSocket().use { s ->
                    s.reuseAddress = true
                    s.bind(InetSocketAddress(Einstellungen.PORT))
                    server = s
                    setzeStatus("Wartet auf Radio (Port ${Einstellungen.PORT})")
                    while (aktiv) {
                        val radio = s.accept()
                        bedieneRadio(radio)
                    }
                }
            } catch (e: IOException) {
                if (aktiv) {
                    setzeStatus("Serverfehler: ${e.message}")
                    try { Thread.sleep(3000) } catch (_: InterruptedException) {}
                }
            }
        }
    }

    /** Eine Verbindung vom Radio: Befehle an den Adapter weiterreichen, bis das Radio trennt. */
    private fun bedieneRadio(radio: Socket) {
        radio.tcpNoDelay = true
        radio.keepAlive = true
        // Das Radio fragt ständig. 45 s Stille heißt: WLAN weg. Dann Platz machen für eine neue Verbindung,
        // statt ewig auf ein totes Radio zu warten.
        radio.soTimeout = 45_000
        val adapter = try {
            verbindeBt()
        } catch (e: Exception) {
            setzeStatus("Adapter nicht erreichbar: ${e.message}")
            try { radio.getOutputStream().write("UNABLE TO CONNECT\r\r>".toByteArray()) } catch (_: IOException) {}
            radio.close()
            return
        }
        aktuellesRadio = radio
        setzeStatus("Verbunden: Radio ↔ Adapter")
        verbundenSeit = System.currentTimeMillis()
        try {
            val puffer = ByteArray(1024)
            val ein = radio.getInputStream()
            while (true) {
                val n = ein.read(puffer)
                if (n < 0) break
                adapter.outputStream.write(puffer, 0, n)
                adapter.outputStream.flush()
            }
        } catch (_: IOException) {
            // Radio weg oder Adapter weg; der Lesefaden merkt Letzteres selbst.
        } finally {
            aktuellesRadio = null
            try { radio.close() } catch (_: IOException) {}
        }
        if (aktiv) setzeStatus("Wartet auf Radio (Port ${Einstellungen.PORT})")
    }

    /** Liest dauerhaft vom Adapter und schickt alles an das gerade verbundene Radio. */
    private fun adapterLeser(socket: BluetoothSocket) {
        val puffer = ByteArray(1024)
        try {
            val ein = socket.inputStream
            while (true) {
                val n = ein.read(puffer)
                if (n < 0) break
                try {
                    aktuellesRadio?.getOutputStream()?.apply { write(puffer, 0, n); flush() }
                } catch (_: IOException) {}
            }
        } catch (_: IOException) {
        }
        if (bt === socket) {
            schliesseBt()
            try { aktuellesRadio?.close() } catch (_: IOException) {}
            if (aktiv) setzeStatus("Adapter getrennt, verbinde beim nächsten Mal neu")
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun verbindeBt(): BluetoothSocket {
        bt?.let { if (it.isConnected) return it }
        schliesseBt()
        val adresse = Einstellungen.adapterAdresse(this)
            ?: throw IOException("Kein Adapter ausgewählt")
        val btAdapter: BluetoothAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            ?: throw IOException("Kein Bluetooth")
        if (!btAdapter.isEnabled) throw IOException("Bluetooth ist aus")
        val geraet = btAdapter.getRemoteDevice(adresse)
        setzeStatus("Verbinde mit ${geraet.name ?: adresse} …")
        // Braucht ab Android 12 die Scan-Berechtigung; ohne läuft die Verbindung trotzdem.
        try { btAdapter.cancelDiscovery() } catch (_: SecurityException) {}
        // Erst ohne Kopplung versuchen: dann fragt Android gar nicht nach dem PIN.
        // Klappt das nicht, sicher verbinden (PIN gibt der PinHelfer selbst ein), zuletzt Kanal 1 direkt.
        val versuche: List<() -> BluetoothSocket> = listOf(
            { geraet.createInsecureRfcommSocketToServiceRecord(SPP_UUID) },
            { geraet.createRfcommSocketToServiceRecord(SPP_UUID) },
            {
                geraet.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    .invoke(geraet, 1) as BluetoothSocket
            }
        )
        var fehler: Exception? = null
        var socket: BluetoothSocket? = null
        for (versuch in versuche) {
            var s: BluetoothSocket? = null
            try {
                s = versuch()
                s.connect()
                socket = s
                break
            } catch (e: Exception) {
                fehler = e
                try { s?.close() } catch (_: IOException) {}
            }
        }
        if (socket == null) throw IOException(fehler?.message ?: "Verbindung fehlgeschlagen")
        bt = socket
        thread(name = "adapter-leser") { adapterLeser(socket) }
        return socket
    }

    @Synchronized
    private fun schliesseBt() {
        try { bt?.close() } catch (_: IOException) {}
        bt = null
    }

    private fun setzeStatus(text: String) {
        status = text
        if (aktiv) zeigeBenachrichtigung(text)
    }

    /** Benachrichtigung nur erneuern, wenn sich der Text ändert. */
    @Synchronized
    private fun zeigeBenachrichtigung(text: String) {
        if (text == letzteBenachrichtigung) return
        letzteBenachrichtigung = text
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(1, benachrichtigung(text))
    }

    private fun benachrichtigung(text: String): Notification {
        val oeffnen = PendingIntent.getActivity(
            this, 0, Intent(this, BridgeActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, KANAL) else Notification.Builder(this)
        return builder
            .setContentTitle("Auto Jarvis Brücke")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setColor(de.autojarvis.Ui.AKZENT)
            .setContentIntent(oeffnen)
            .setOngoing(true)
            .build()
    }
}
