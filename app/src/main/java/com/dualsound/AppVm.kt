package com.dualsound

import android.app.Application
import android.bluetooth.BluetoothDevice
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.roundToInt

class AppVm(app: Application) : AndroidViewModel(app) {
    val bt = BtMonitor(app)
    private val prefs = app.getSharedPreferences("ds", 0)
    val clock = Clock()
    val out1 = OutSpec("Caixa 1"); val out2 = OutSpec("Caixa 2")
    private var pcm: Pcm? = null
    private var engine: Engine? = null
    private var pausedMs = 0L

    var spk1 by mutableStateOf<BluetoothDevice?>(null)
    var spk2 by mutableStateOf<BluetoothDevice?>(null)
    var trackName by mutableStateOf("Nenhuma música carregada")
    var playing by mutableStateOf(false)
    var posMs by mutableLongStateOf(0L)
    var durMs by mutableLongStateOf(0L)
    var seeking by mutableStateOf(false)
    var gain by mutableFloatStateOf(1f)
    var vol1 by mutableFloatStateOf(1f)
    var vol2 by mutableFloatStateOf(1f)
    var extra1 by mutableIntStateOf(0)
    var extra2 by mutableIntStateOf(0)
    var lat1 by mutableStateOf(if (prefs.contains("lat1")) prefs.getFloat("lat1", 0f) else null)
    var lat2 by mutableStateOf(if (prefs.contains("lat2")) prefs.getFloat("lat2", 0f) else null)
    var dualLocal by mutableStateOf(true)
    var busy by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var testText by mutableStateOf("")
    var probeText by mutableStateOf("")
    var syncText by mutableStateOf("Parado")
    var syncWarn by mutableStateOf(false)
    var diag by mutableStateOf<List<Row>>(emptyList())
    var netRole by mutableIntStateOf(0)   // 0 nenhum, 1 mestre, 2 seguidor
    var netInfo by mutableStateOf("")
    var netLog by mutableStateOf<List<String>>(emptyList())
    private var master: NetMaster? = null
    private var follower: NetFollower? = null

    private fun log(s: String) { netLog = (netLog + s).takeLast(8) }

    fun load(uri: Uri) {
        loading = true; trackName = "Decodificando…"
        thread {
            try {
                val p = PcmDecoder.decode(getApplication(), uri)
                pcm = p; durMs = p.durationMs; pausedMs = 0; posMs = 0
                trackName = (uri.lastPathSegment ?: "música").substringAfterLast('/') + " (%d:%02d)".format(p.durationMs / 60000, p.durationMs / 1000 % 60)
            } catch (e: Exception) { trackName = "Erro ao decodificar: ${e.message}" }
            loading = false
        }
    }

    fun select(n: Int, d: BluetoothDevice) { if (n == 1) spk1 = d else spk2 = d }

    /** Atraso por caixa = (maior latência − latência da caixa) + ajuste fino. */
    fun recompute() {
        out1.device = bt.outputFor(spk1); out2.device = bt.outputFor(spk2)
        out1.volume = vol1; out2.volume = vol2
        var d1 = extra1; var d2 = extra2
        val a = lat1; val b = lat2
        if (netRole == 0 && a != null && b != null) { val mx = max(a, b); d1 += (mx - a).roundToInt(); d2 += (mx - b).roundToInt() }
        out1.delayMs = d1; out2.delayMs = d2
    }

    private fun localOuts() = if (netRole == 0 && dualLocal) listOf(out1, out2) else listOf(out1)

    fun play() {
        val p = pcm ?: return
        if (netRole == 2) { log("Seguidor: o mestre controla a reprodução."); return }
        thread {
            recompute(); engine?.stop()
            val e = Engine(p, clock).also { it.gain = gain }; engine = e
            val ref = clock.masterNow() + 600_000_000L
            e.start(localOuts(), pausedMs, ref)
            master?.broadcast("G $ref $pausedMs ${p.durationMs} F")
            playing = true
        }
    }

    fun pause() {
        thread {
            pausedMs = engine?.positionMs() ?: 0
            engine?.stop(); master?.broadcast("S"); playing = false
        }
    }

    fun seekTo(ms: Long) { pausedMs = ms; seeking = false; if (playing) play() else posMs = ms }

    /** Chamado pela UI a cada ~200 ms. */
    fun tick() {
        val e = engine
        if (playing && e != null && !seeking) {
            posMs = e.positionMs()
            if (e.finished || posMs >= durMs - 50) { playing = false; pausedMs = 0; posMs = 0 }
        }
        out1.volume = vol1; out2.volume = vol2; e?.gain = gain
        val deg = e?.degraded
        syncWarn = deg != null
        syncText = when {
            e == null || !playing -> "Parado"
            deg != null -> deg
            else -> "Erro vs. relógio: C1 %.1f ms".format(out1.errorMs) +
                (if (localOuts().size == 2) " | C2 %.1f ms" .format(out2.errorMs) else "") +
                "\nSubexecuções (underruns): ${out1.underruns}/${out2.underruns}\n" +
                "(isso NÃO mede o atraso interno do Bluetooth; use Calibrar/Teste)"
        }
        netInfo = when (netRole) {
            1 -> "Mestre em ${NetUtil.localIp()}:${NetUtil.PORT} — ${master?.count ?: 0} seguidor(es)"
            2 -> follower?.let { if (it.synced) "Relógio sincronizado: RTT mín %.1f ms, dispersão %.1f ms".format(it.rttMs, it.spreadMs) else "Sincronizando relógio…" } ?: ""
            else -> ""
        }
    }

    /** solo: 0 = ambas, 1 = só Caixa 1, 2 = só Caixa 2. saveSlot: grava a latência medida (calibração). */
    fun clickTest(solo: Int, saveSlot: Int = 0) {
        if (busy) return
        busy = true; testText = "Gravando 13 s… fique em silêncio, microfone perto das caixas."
        thread {
            recompute()
            val rec = Rec(13); val rt = thread { rec.run() }
            Thread.sleep(400)
            val e = Engine(Clicks.pcm, clock)
            val ref = clock.masterNow() + 1_000_000_000L
            val outs = when {
                master != null -> if (solo == 2) emptyList() else listOf(out1)
                solo == 1 -> listOf(out1); solo == 2 -> listOf(out2)
                dualLocal -> listOf(out1, out2); else -> listOf(out1)
            }
            if (outs.isNotEmpty()) e.start(outs, 0, ref)
            if (master != null && solo != 1) master?.broadcast("G $ref 0 10000 C")
            rt.join(); e.stop(); master?.broadcast("S")
            val nom = Clicks.nominalFrames().map { ref + it * 1_000_000_000L / Clicks.SR - clock.offsetNanos }
            val res = Analyzer.analyze(rec, nom, pairMode = solo == 0)
            var txt = res.text
            e.degraded?.let { txt += "\n⚠ $it" }
            if (saveSlot in 1..2 && res.medianMs != null) {
                val v = res.medianMs.toFloat()
                prefs.edit().putFloat("lat$saveSlot", v).apply()
                if (saveSlot == 1) lat1 = v else lat2 = v
                txt += "\nSalvo como referência da Caixa $saveSlot."
            }
            testText = txt; busy = false
        }
    }

    /** Sonda real: tenta mandar dois AudioTracks para duas saídas A2DP distintas e lê getRoutedDevice(). */
    fun probe() {
        thread {
            bt.refresh()
            val a = bt.a2dpOutputs(); val conn = bt.connected.value.size
            if (a.size < 2) {
                probeText = "O Android expôs ${a.size} saída(s) A2DP ao app (perfil A2DP: $conn caixa(s) conectada(s)). " +
                    "Com menos de 2 saídas visíveis não há como apontar dois AudioTracks para caixas diferentes. " +
                    "Use o modo Rede (2 aparelhos) ou os recursos nativos das caixas."
                return@thread
            }
            out1.device = a[0]; out2.device = a[1]; out1.volume = 0.05f; out2.volume = 0.05f
            val e = Engine(Clicks.pcm, clock)
            e.start(listOf(out1, out2), 0, clock.masterNow() + 300_000_000L)
            Thread.sleep(1800)
            val same = out1.routedId == out2.routedId
            probeText = "Caixa 1 pedida: ${a[0].productName} → roteada: ${out1.routedName}\n" +
                "Caixa 2 pedida: ${a[1].productName} → roteada: ${out2.routedName}\n" +
                (if (same) "RESULTADO: as duas saídas caíram no MESMO dispositivo — roteamento independente não funcionou."
                 else "RESULTADO: dispositivos diferentes. Rode o Teste de cliques para medir a sincronia real.")
            e.stop(); recompute()
        }
    }

    fun runDiag() { diag = Diagnostics.run(getApplication(), bt) }

    fun startMaster() {
        stopNet(); clock.offsetNanos = 0; netRole = 1
        val m = NetMaster(clock, ::log); master = m
        thread { try { m.start() } catch (e: Exception) { log("Erro: ${e.message}") } }
    }

    fun startFollower(ip: String) {
        stopNet(); netRole = 2
        val f = NetFollower(ip.trim(), clock, ::onNetCmd, ::log); follower = f
        thread { try { f.start() } catch (e: Exception) { log("Erro: ${e.message}") } }
    }

    fun stopNet() { master?.stop(); follower?.stop(); master = null; follower = null; netRole = 0; clock.offsetNanos = 0 }

    private fun onNetCmd(m: List<String>) {
        when (m[0]) {
            "G" -> {
                val ref = m[1].toLong(); val pos = m[2].toLong(); val dur = m[3].toLong(); val kind = m[4]
                val p = if (kind == "C") Clicks.pcm else pcm
                if (p == null) { log("Carregue a MESMA música neste aparelho."); return }
                if (kind == "F" && kotlin.math.abs(p.durationMs - dur) > 500) log("Atenção: duração difere do mestre (${p.durationMs} vs $dur ms).")
                recompute(); engine?.stop()
                val e = Engine(p, clock).also { it.gain = gain }; engine = e
                e.start(listOf(out1), pos, ref); playing = kind == "F"
            }
            "S" -> { engine?.stop(); playing = false }
        }
    }
}
