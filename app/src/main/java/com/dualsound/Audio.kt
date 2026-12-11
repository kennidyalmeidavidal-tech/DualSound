package com.dualsound

import android.content.Context
import android.media.*
import android.net.Uri
import kotlin.math.*

class Pcm(val data: ShortArray, val sampleRate: Int) {
    val frames get() = data.size / 2
    val durationMs get() = frames * 1000L / sampleRate
}

object PcmDecoder {
    /** Decodifica qualquer áudio suportado pelo Android para PCM 16-bit estéreo na memória. */
    fun decode(ctx: Context, uri: Uri, maxSeconds: Int = 900): Pcm {
        val ex = MediaExtractor(); ex.setDataSource(ctx, uri, null)
        val idx = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        ex.selectTrack(idx)
        val fmt = ex.getTrackFormat(idx)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0); codec.start()
        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var out = ShortArray(sr * 2 * 60); var n = 0
        val info = MediaCodec.BufferInfo()
        var inDone = false; var outDone = false
        while (!outDone) {
            if (!inDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val sz = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (sz < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                    else { codec.queueInputBuffer(i, 0, sz, ex.sampleTime, 0); ex.advance() }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = codec.outputFormat; sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else if (o >= 0) {
                val sb = codec.getOutputBuffer(o)!!.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                val total = info.size / 2; val frames = total / ch
                if (n + frames * 2 > out.size) out = out.copyOf(max(out.size * 2, n + frames * 2))
                for (f in 0 until frames) {
                    val l = sb.get(f * ch); val r = if (ch > 1) sb.get(f * ch + 1) else l
                    out[n++] = l; out[n++] = r
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                if (n / 2 > sr * maxSeconds) outDone = true
            }
        }
        codec.stop(); codec.release(); ex.release()
        return Pcm(out.copyOf(n), sr)
    }
}

/** Relógio de referência. masterNow() está na base de tempo do "mestre". No mestre/local, offset = 0. */
class Clock { @Volatile var offsetNanos = 0L; fun masterNow() = System.nanoTime() + offsetNanos }

class OutSpec(val tag: String) {
    @Volatile var device: AudioDeviceInfo? = null
    @Volatile var delayMs = 0
    @Volatile var volume = 1f
    @Volatile var enabled = true
    @Volatile var routedName = "—"
    @Volatile var routedId = -1
    @Volatile var routedAddr = ""
    @Volatile var errorMs = 0.0
    @Volatile var underruns = 0
    @Volatile var note = ""
}

/**
 * Uma thread/AudioTrack por saída. Todas seguem o MESMO relógio de referência.
 * Antes de cada escrita: calcula em que quadro do PCM estaríamos na hora em que o dado
 * escrito agora será apresentado (agora + buffer pendente) e corrige o cursor (pula ou insere silêncio).
 * NÃO inclui a latência interna do Bluetooth (o Android não a informa): isso é o "atraso" da calibração.
 */
class Engine(val pcm: Pcm, private val clock: Clock) {
    @Volatile private var running = false
    @Volatile var finished = false
    @Volatile var gain = 1f
    @Volatile var degraded: String? = null
    private var startRef = 0L
    private var startFrame = 0L
    private val threads = mutableListOf<Thread>()

    fun expectedFrame(masterNs: Long) = startFrame + (masterNs - startRef) * pcm.sampleRate / 1_000_000_000L
    fun positionMs() = (expectedFrame(clock.masterNow()) * 1000 / pcm.sampleRate).coerceIn(0, pcm.durationMs)

    fun start(outs: List<OutSpec>, posMs: Long, startRefMaster: Long) {
        stop()
        startFrame = posMs * pcm.sampleRate / 1000; startRef = startRefMaster
        running = true; finished = false; degraded = null
        outs.forEach { o ->
            o.enabled = true; o.routedId = -1
            threads += Thread { runOut(o) }.apply { priority = Thread.MAX_PRIORITY; start() }
        }
        if (outs.size == 2) Thread {
            Thread.sleep(1200)
            val a = outs[0]; val b = outs[1]
            if (running && a.routedId != -1 && a.routedId == b.routedId) {
                b.enabled = false
                degraded = "As duas saídas foram roteadas para o MESMO dispositivo (${a.routedName}). " +
                    "Para evitar eco, só a Caixa 1 está tocando."
            }
        }.start()
    }

    fun stop() {
        running = false
        threads.forEach { try { it.join(1500) } catch (_: Exception) { } }
        threads.clear()
    }

    private fun runOut(o: OutSpec) {
        val sr = pcm.sampleRate
        val fmt = AudioFormat.Builder().setSampleRate(sr).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val bufBytes = max(minBuf, sr * 4 / 5)           // ~200 ms
        val bufFrames = bufBytes / 4
        val t = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(fmt)
            .setBufferSizeInBytes(bufBytes).setTransferMode(AudioTrack.MODE_STREAM).build()
        o.note = "preferredDevice " + (if (o.device == null) "não definido (rota padrão)" else "aceito=" + t.setPreferredDevice(o.device))
        val ts = AudioTimestamp()
        var written = 0L
        var cursor = startFrame
        val chunk = sr / 100
        val zeros = ShortArray(chunk * 2)
        val thr = sr * 3L / 1000
        var it = 0
        t.play()
        try {
            while (running && o.enabled) {
                val played = if (t.getTimestamp(ts)) ts.framePosition + (System.nanoTime() - ts.nanoTime) * sr / 1_000_000_000L
                             else (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL)
                val buffered = (written - played).coerceIn(0, bufFrames.toLong())
                val nowM = clock.masterNow() + buffered * 1_000_000_000L / sr
                val exp = expectedFrame(nowM) - o.delayMs * sr / 1000L
                val err = exp - cursor
                o.errorMs = err * 1000.0 / sr
                if (it++ % 20 == 0) {
                    t.setVolume((o.volume * gain).coerceIn(0f, 1f))
                    t.routedDevice?.let { d -> o.routedName = d.productName.toString(); o.routedId = d.id; o.routedAddr = d.address }
                    o.underruns = t.underrunCount
                }
                val w: Int
                if (err < -thr) {
                    val n = min(-err, chunk.toLong()).toInt(); w = t.write(zeros, 0, n * 2); written += n
                } else {
                    if (err > thr) cursor = exp
                    if (cursor >= pcm.frames) break
                    if (cursor < 0) {
                        val n = min(-cursor, chunk.toLong()).toInt(); w = t.write(zeros, 0, n * 2); cursor += n; written += n
                    } else {
                        val n = min(chunk.toLong(), pcm.frames - cursor).toInt()
                        w = t.write(pcm.data, (cursor * 2).toInt(), n * 2); cursor += n; written += n
                    }
                }
                if (w < 0) { o.note = "erro AudioTrack.write=$w"; break }
            }
            if (running && o.enabled && cursor >= pcm.frames) {
                Thread.sleep(bufFrames * 1000L / sr + 50); finished = true
            }
        } finally {
            try { t.stop() } catch (_: Exception) { }
            t.release()
        }
    }
}

object Clicks {
    const val SR = 48000
    const val N = 8
    const val DUR_MS = 10_000L
    fun nominalFrames() = (0 until N).map { (SR * 0.8 + it * SR).toLong() }
    val pcm: Pcm by lazy {
        val d = ShortArray(SR * 10 * 2)
        val len = SR / 500   // burst de 2 ms, 3 kHz, janela de Hann
        for (c in nominalFrames()) for (i in 0 until len) {
            val w = 0.5 - 0.5 * cos(2 * PI * i / len)
            val v = (sin(2 * PI * 3000 * i / SR) * w * 0.9 * 32767).toInt().toShort()
            d[((c + i) * 2).toInt()] = v; d[((c + i) * 2 + 1).toInt()] = v
        }
        Pcm(d, SR)
    }
}

class Rec(seconds: Int, private val sr: Int = Clicks.SR) {
    val buf = ShortArray(sr * seconds)
    @Volatile var nano0 = 0L
    @Volatile var error: String? = null
    @android.annotation.SuppressLint("MissingPermission")
    fun run() {
        try {
            val min = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val ar = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(min, sr))
            ar.startRecording(); nano0 = System.nanoTime()
            var n = 0
            while (n < buf.size) { val r = ar.read(buf, n, min(4096, buf.size - n)); if (r <= 0) break; n += r }
            ar.stop(); ar.release()
        } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
    }
}

data class TestResult(val text: String, val medianMs: Double? = null)

object Analyzer {
    fun onsetsMs(x: ShortArray, sr: Int): List<Double> {
        val w = sr / 2000; val n = x.size / w
        val e = IntArray(n) { j -> var m = 0; for (i in 0 until w) m = max(m, abs(x[j * w + i].toInt())); m }
        val noise = e.sortedArray()[n / 2]
        val thr = max(noise * 10, 800)
        val res = mutableListOf<Double>(); var last = -1000
        for (j in 0 until n) if (e[j] > thr) { if (j - last > 6) res += j * 0.5; last = j }
        return res
    }

    /** nominalLocalNs: instante nominal de cada clique (nanoTime local). */
    fun analyze(rec: Rec, nominalLocalNs: List<Long>, pairMode: Boolean): TestResult {
        rec.error?.let { return TestResult("Falha ao gravar: $it") }
        val on = onsetsMs(rec.buf, Clicks.SR).map { rec.nano0 + (it * 1e6).toLong() }
        val lats = mutableListOf<Double>(); val deltas = mutableListOf<Double>()
        for (nom in nominalLocalNs) {
            val w = on.filter { it >= nom - 50_000_000L && it <= nom + 900_000_000L }
            if (w.isEmpty()) continue
            lats += (w[0] - nom) / 1e6
            if (w.size >= 2) { val d = (w[1] - w[0]) / 1e6; if (d in 3.0..150.0) deltas += d }
        }
        if (lats.size < 5) return TestResult("Só ${lats.size}/${nominalLocalNs.size} cliques detectados. " +
            "Use ambiente silencioso, volume médio/alto e o microfone perto das caixas.")
        val s = lats.sorted(); val med = s[s.size / 2]
        val sb = StringBuilder("Cliques detectados: ${lats.size}/${nominalLocalNs.size}\n")
        sb.append("Atraso até o microfone: mediana %.1f ms (mín %.1f, máx %.1f, dispersão %.1f ms)\n".format(med, s.first(), s.last(), s.last() - s.first()))
        sb.append("Inclui latência Bluetooth + som no ar + viés fixo da captura do microfone. Só diferenças entre medições são confiáveis.\n")
        if (pairMode) {
            if (deltas.size >= 4) { val d = deltas.sorted()
                sb.append("Separação entre as duas caixas: mediana %.1f ms (%d pares, dispersão %.1f ms)".format(d[d.size / 2], d.size, d.last() - d.first()))
            } else sb.append("Não houve pares de cliques separados (diferença < ~3 ms ou uma caixa muda).")
        }
        return TestResult(sb.toString(), med)
    }
}
