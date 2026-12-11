package com.dualsound

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.*
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat

data class Row(val label: String, val value: String, val ok: Boolean? = null)

@SuppressLint("MissingPermission")
fun BluetoothDevice.nm(): String = try { name ?: address } catch (e: SecurityException) { address }

class BtMonitor(private val ctx: Context) {
    val bonded = mutableStateOf<List<BluetoothDevice>>(emptyList())
    val connected = mutableStateOf<List<BluetoothDevice>>(emptyList())
    val outputs = mutableStateOf<List<AudioDeviceInfo>>(emptyList())
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val adapter: BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private var a2dp: BluetoothA2dp? = null
    private var started = false

    @SuppressLint("MissingPermission")
    fun start() {
        if (started) return
        if (Build.VERSION.SDK_INT >= 31 &&
            ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        started = true
        adapter?.getProfileProxy(ctx, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { a2dp = proxy as BluetoothA2dp; refresh() }
            override fun onServiceDisconnected(profile: Int) { a2dp = null; refresh() }
        }, BluetoothProfile.A2DP)
        val f = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED); addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(ctx, object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { refresh() }
        }, f, ContextCompat.RECEIVER_EXPORTED)
        am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(d: Array<out AudioDeviceInfo>?) { refresh() }
            override fun onAudioDevicesRemoved(d: Array<out AudioDeviceInfo>?) { refresh() }
        }, null)
        refresh()
    }

    @SuppressLint("MissingPermission")
    fun refresh() {
        try {
            bonded.value = adapter?.bondedDevices?.toList() ?: emptyList()
            connected.value = a2dp?.connectedDevices ?: emptyList()
        } catch (e: SecurityException) { }
        outputs.value = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
    }

    fun a2dpOutputs() = outputs.value.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
    fun outputFor(d: BluetoothDevice?): AudioDeviceInfo? =
        d?.let { x -> a2dpOutputs().firstOrNull { it.address == x.address } }
    fun isConnected(d: BluetoothDevice?) = d != null && connected.value.any { it.address == d.address }

    fun openSettings() {
        ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

object Diagnostics {
    private fun yn(b: Boolean) = if (b) "Sim" else "Não"

    @SuppressLint("MissingPermission")
    fun run(ctx: Context, bt: BtMonitor): List<Row> {
        val r = mutableListOf<Row>()
        r += Row("Aparelho", "${Build.MANUFACTURER} ${Build.MODEL}")
        r += Row("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        val ad = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        if (ad == null) { r += Row("Bluetooth", "Indisponível", false); return r }
        r += Row("Bluetooth ligado", yn(ad.isEnabled), ad.isEnabled)
        r += Row("BLE PHY 2M (recurso do BT 5.0+)", yn(ad.isLe2MPhySupported), ad.isLe2MPhySupported)
        if (Build.VERSION.SDK_INT >= 33) {
            val le = ad.isLeAudioSupported() == BluetoothStatusCodes.FEATURE_SUPPORTED
            val br = ad.isLeAudioBroadcastSourceSupported() == BluetoothStatusCodes.FEATURE_SUPPORTED
            r += Row("LE Audio (reportado pelo sistema)", yn(le), le)
            r += Row("Transmissão LE Audio / Auracast", yn(br), br)
        } else r += Row("LE Audio", "Android < 13: indisponível", false)
        val pm = ctx.packageManager
        r += Row("Áudio de baixa latência (flag)", yn(pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY)))
        val am = ctx.getSystemService(AudioManager::class.java)
        r += Row("Taxa nativa de saída", am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) ?: "?")
        r += Row("Frames por buffer nativo", am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER) ?: "?")
        bt.refresh()
        r += Row("Caixas A2DP conectadas (perfil)", "${bt.connected.value.size}: " +
            bt.connected.value.joinToString { it.nm() }.ifEmpty { "nenhuma" })
        val outs = bt.a2dpOutputs()
        r += Row("Saídas A2DP visíveis ao app", "${outs.size}", outs.size >= 2)
        r += Row("Latência A2DP", "Sem API pública. Meça na aba Calibrar (microfone).")
        return r
    }
}
