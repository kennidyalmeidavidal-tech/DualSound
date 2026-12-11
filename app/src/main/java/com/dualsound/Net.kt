package com.dualsound

import java.net.*
import kotlin.concurrent.thread

object NetUtil {
    const val PORT = 49555
    fun localIp(): String = try {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && it.isSiteLocalAddress }?.hostAddress ?: "?"
    } catch (e: Exception) { "?" }
}

/** Mestre: responde a pings de relógio (NTP simplificado) e envia comandos aos seguidores registrados. */
class NetMaster(private val clock: Clock, private val log: (String) -> Unit) {
    private var sock: DatagramSocket? = null
    private val followers = java.util.concurrent.CopyOnWriteArraySet<SocketAddress>()
    val count get() = followers.size

    fun start() {
        val s = DatagramSocket(NetUtil.PORT); sock = s
        thread(isDaemon = true) {
            val buf = ByteArray(256)
            while (!s.isClosed) try {
                val pk = DatagramPacket(buf, buf.size); s.receive(pk)
                val tm = clock.masterNow()
                val m = String(pk.data, 0, pk.length).split(" ")
                when (m[0]) {
                    "P" -> { val b = "R ${m[1]} $tm".toByteArray(); s.send(DatagramPacket(b, b.size, pk.socketAddress)) }
                    "H" -> { if (followers.add(pk.socketAddress)) log("Seguidor conectado: ${pk.socketAddress}") }
                }
            } catch (e: Exception) { if (!s.isClosed) log("rede: ${e.message}") }
        }
        log("Mestre ouvindo em ${NetUtil.localIp()}:${NetUtil.PORT}")
    }

    fun broadcast(msg: String) {
        val s = sock ?: return; val b = msg.toByteArray()
        thread { followers.forEach { try { s.send(DatagramPacket(b, b.size, it)) } catch (_: Exception) { } } }
    }
    fun stop() { sock?.close(); sock = null; followers.clear() }
}

/** Seguidor: estima offset do relógio do mestre (usa as amostras de menor RTT) e recebe comandos. */
class NetFollower(private val host: String, private val clock: Clock,
                  private val onCmd: (List<String>) -> Unit, private val log: (String) -> Unit) {
    private var sock: DatagramSocket? = null
    private val samples = java.util.Collections.synchronizedList(mutableListOf<LongArray>())
    @Volatile var rttMs = 0.0
    @Volatile var spreadMs = 0.0
    @Volatile var synced = false

    fun start() {
        val s = DatagramSocket(); sock = s
        s.connect(InetAddress.getByName(host), NetUtil.PORT)
        thread(isDaemon = true) {
            val buf = ByteArray(256)
            while (!s.isClosed) try {
                val pk = DatagramPacket(buf, buf.size); s.receive(pk)
                val m = String(pk.data, 0, pk.length).split(" ")
                if (m[0] == "R") { val t1 = System.nanoTime(); val t0 = m[1].toLong(); val tm = m[2].toLong()
                    samples += longArrayOf(t1 - t0, tm - (t0 + t1) / 2) } else onCmd(m)
            } catch (e: Exception) { if (!s.isClosed) log("rede: ${e.message}") }
        }
        send("H")
        thread(isDaemon = true) {
            var first = true
            while (!s.isClosed) {
                samples.clear()
                repeat(if (first) 40 else 20) { send("P ${System.nanoTime()}"); Thread.sleep(50) }
                Thread.sleep(150)
                val best = synchronized(samples) { samples.sortedBy { it[0] }.take(8) }
                if (best.size >= 4) {
                    val offs = best.map { it[1] }.sorted()
                    clock.offsetNanos = offs[offs.size / 2]
                    rttMs = best[0][0] / 1e6; spreadMs = (offs.last() - offs.first()) / 1e6; synced = true
                    if (first) log("Relógio sincronizado: RTT mín %.1f ms, dispersão %.1f ms".format(rttMs, spreadMs))
                } else if (first) log("Sem resposta do mestre ($host). Mesma rede Wi-Fi? Firewall?")
                first = false
                Thread.sleep(15_000)
            }
        }
    }
    private fun send(m: String) { val b = m.toByteArray(); try { sock?.send(DatagramPacket(b, b.size)) } catch (_: Exception) { } }
    fun stop() { sock?.close(); sock = null; synced = false; clock.offsetNanos = 0 }
}
