package de.autojarvis.bridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import de.autojarvis.Einstellungen

/**
 * Startet die Brücke von selbst, sobald sich das Handy per Bluetooth mit dem Auto (Radio) verbindet,
 * und stoppt sie wieder, wenn die Verbindung weg ist. So muss man im Auto nichts antippen.
 */
class AutoStart : BroadcastReceiver() {

    override fun onReceive(c: Context, intent: Intent) {
        if (Einstellungen.modus(c) != Einstellungen.MODUS_BRUECKE) return
        val auto = Einstellungen.autoAdresse(c) ?: return
        val geraet: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        if (geraet?.address != auto) return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED ->
                if (Einstellungen.adapterAdresse(c) != null && !BridgeService.laeuft) {
                    try { BridgeService.start(c) } catch (_: Exception) {}
                }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> BridgeService.stop(c)
        }
    }
}

/**
 * Gibt den PIN des OBD-Adapters selbst ein, wenn Android danach fragt.
 * Wird nur angemeldet, solange die Brücke läuft oder der Brücken-Bildschirm offen ist.
 */
class PinHelfer : BroadcastReceiver() {

    companion object {
        fun anmelden(c: Context): PinHelfer {
            val h = PinHelfer()
            val filter = IntentFilter(BluetoothDevice.ACTION_PAIRING_REQUEST).apply {
                priority = IntentFilter.SYSTEM_HIGH_PRIORITY - 1
            }
            if (Build.VERSION.SDK_INT >= 33) {
                c.registerReceiver(h, filter, Context.RECEIVER_EXPORTED)
            } else {
                c.registerReceiver(h, filter)
            }
            return h
        }

        fun abmelden(c: Context, h: PinHelfer?) {
            if (h == null) return
            try { c.unregisterReceiver(h) } catch (_: Exception) {}
        }
    }

    @SuppressLint("MissingPermission")
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_PAIRING_REQUEST) return
        val geraet: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        if (geraet == null || geraet.address != Einstellungen.adapterAdresse(c)) return
        val variante = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, BluetoothDevice.ERROR)
        if (variante != BluetoothDevice.PAIRING_VARIANT_PIN) return
        try {
            if (geraet.setPin(Einstellungen.adapterPin(c).toByteArray())) {
                // Dialog unterdrücken, wenn Android das zulässt (klappt nicht auf jedem Handy).
                try { abortBroadcast() } catch (_: Exception) {}
            }
        } catch (_: SecurityException) {
        }
    }
}
