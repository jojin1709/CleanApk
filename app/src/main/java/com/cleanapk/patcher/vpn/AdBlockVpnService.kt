package com.cleanapk.patcher.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

data class NetworkShieldStats(
    val isRunning: Boolean = false,
    val totalQueries: Long = 0L,
    val blockedCount: Long = 0L,
    val recentBlocked: List<String> = emptyList()
)

/**
 * On-device local DNS sinkhole `VpnService` (no root required) with per-app split tunneling.
 */
class AdBlockVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunInterface: ParcelFileDescriptor? = null
    private var loopJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopShield()
            return START_NOT_STICKY
        }
        startShield()
        return START_STICKY
    }

    override fun onDestroy() {
        stopShield()
        scope.cancel()
        super.onDestroy()
    }

    private fun startShield() {
        if (tunInterface != null) return

        val builder = Builder()
            .setSession("CleanApk Network Shield")
            .addAddress("10.1.10.1", 32)
            .addDnsServer("10.1.10.2")
            .addRoute("10.1.10.2", 32)
            .setMtu(1500)

        runCatching { builder.addDisallowedApplication(packageName) }

        val excluded = getExcludedPackages(this)
        for (pkg in excluded) {
            runCatching { builder.addDisallowedApplication(pkg) }
        }

        val pfd = builder.establish() ?: return
        tunInterface = pfd
        _stats.update { it.copy(isRunning = true) }

        loopJob = scope.launch {
            runDnsLoop(pfd)
        }
    }

    private fun stopShield() {
        loopJob?.cancel()
        loopJob = null
        runCatching { tunInterface?.close() }
        tunInterface = null
        _stats.update { it.copy(isRunning = false) }
        stopSelf()
    }

    private fun runDnsLoop(pfd: ParcelFileDescriptor) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val packet = ByteArray(32767)

        while (scope.isActive && tunInterface != null) {
            val len = runCatching { input.read(packet) }.getOrElse { -1 }
            if (len <= 0) {
                if (len < 0) break
                continue
            }

            val version = (packet[0].toInt() ushr 4) and 0xF
            if (version != 4 || len < 28) continue
            val ihl = (packet[0].toInt() and 0xF) * 4
            if (ihl < 20 || len < ihl + 8) continue
            val proto = packet[9].toInt() and 0xFF
            if (proto != 17) continue

            val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
            if (dstPort != 53) continue

            val dnsStart = ihl + 8
            val dnsLen = len - dnsStart
            if (dnsLen < 12) continue

            val dnsPayload = packet.copyOfRange(dnsStart, len)
            val qname = parseDnsQname(dnsPayload)

            _stats.update { it.copy(totalQueries = it.totalQueries + 1) }

            val responseDns = if (qname != null && isBlockedDomain(qname)) {
                _stats.update { s ->
                    val updatedRecent = (listOf(qname) + s.recentBlocked).distinct().take(25)
                    s.copy(
                        blockedCount = s.blockedCount + 1,
                        recentBlocked = updatedRecent
                    )
                }
                buildNxDomainResponse(dnsPayload)
            } else {
                forwardDnsQuery(dnsPayload)
            }

            if (responseDns != null) {
                val replyPacket = buildIpv4UdpReply(
                    requestPacket = packet,
                    ihl = ihl,
                    dnsResponse = responseDns
                )
                runCatching { output.write(replyPacket) }
            }
        }
    }

    private fun forwardDnsQuery(query: ByteArray): ByteArray? {
        val upstreams = listOf("1.1.1.1", "8.8.8.8")
        for (ip in upstreams) {
            val result = runCatching {
                DatagramSocket().use { socket ->
                    protect(socket)
                    socket.soTimeout = 2500
                    val addr = InetAddress.getByName(ip)
                    socket.send(DatagramPacket(query, query.size, addr, 53))
                    val respBuf = ByteArray(4096)
                    val respPkt = DatagramPacket(respBuf, respBuf.size)
                    socket.receive(respPkt)
                    respBuf.copyOf(respPkt.length)
                }
            }.getOrNull()
            if (result != null) return result
        }
        return null
    }

    private fun buildNxDomainResponse(query: ByteArray): ByteArray {
        val resp = query.copyOf()
        if (resp.size >= 4) {
            resp[2] = (resp[2].toInt() or 0x80).toByte()
            resp[3] = 0x83.toByte()
        }
        return resp
    }

    private fun buildIpv4UdpReply(
        requestPacket: ByteArray,
        ihl: Int,
        dnsResponse: ByteArray
    ): ByteArray {
        val udpLen = 8 + dnsResponse.size
        val totalLen = 20 + udpLen
        val out = ByteArray(totalLen)

        out[0] = 0x45
        out[1] = 0x00
        out[2] = (totalLen ushr 8).toByte()
        out[3] = (totalLen and 0xFF).toByte()
        out[4] = requestPacket[4]
        out[5] = requestPacket[5]
        out[6] = 0x40
        out[7] = 0x00
        out[8] = 64
        out[9] = 17
        System.arraycopy(requestPacket, 16, out, 12, 4)
        System.arraycopy(requestPacket, 12, out, 16, 4)

        val ipSum = computeIpChecksum(out, 0, 20)
        out[10] = (ipSum ushr 8).toByte()
        out[11] = (ipSum and 0xFF).toByte()

        out[20] = requestPacket[ihl + 2]
        out[21] = requestPacket[ihl + 3]
        out[22] = requestPacket[ihl]
        out[23] = requestPacket[ihl + 1]
        out[24] = (udpLen ushr 8).toByte()
        out[25] = (udpLen and 0xFF).toByte()
        out[26] = 0x00
        out[27] = 0x00

        System.arraycopy(dnsResponse, 0, out, 28, dnsResponse.size)
        return out
    }

    private fun computeIpChecksum(buf: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        while (i < offset + length) {
            val word = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
            sum += word
            if ((sum and 0xFFFF_0000L) != 0L) {
                sum = (sum and 0xFFFFL) + (sum ushr 16)
            }
            i += 2
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    private fun parseDnsQname(dns: ByteArray): String? {
        if (dns.size <= 13) return null
        val sb = StringBuilder()
        var pos = 12
        while (pos < dns.size) {
            val labelLen = dns[pos].toInt() and 0xFF
            if (labelLen == 0) break
            if ((labelLen and 0xC0) != 0) break
            pos++
            if (pos + labelLen > dns.size) return null
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(dns, pos, labelLen, Charsets.US_ASCII))
            pos += labelLen
        }
        return if (sb.isEmpty()) null else sb.toString().lowercase()
    }

    private fun isBlockedDomain(domain: String): Boolean {
        return BLOCKED_DOMAINS.any { blocked ->
            domain == blocked || domain.endsWith(".$blocked")
        }
    }

    companion object {
        const val ACTION_START = "com.cleanapk.patcher.vpn.START"
        const val ACTION_STOP = "com.cleanapk.patcher.vpn.STOP"

        private const val PREFS_NAME = "cleanapk_vpn_prefs"
        private const val KEY_EXCLUDED = "excluded_packages"

        private val _stats = MutableStateFlow(NetworkShieldStats())
        val stats: StateFlow<NetworkShieldStats> = _stats.asStateFlow()

        fun getExcludedPackages(context: Context): Set<String> {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return prefs.getStringSet(KEY_EXCLUDED, emptySet())?.toSet() ?: emptySet()
        }

        fun setExcludedPackages(context: Context, packages: Set<String>) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putStringSet(KEY_EXCLUDED, packages).apply()
        }

        private val BLOCKED_DOMAINS = setOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "app-measurement.com",
            "admob.com",
            "applovin.com",
            "applvn.com",
            "unity3d.com",
            "unityads.unity3d.com",
            "inmobi.com",
            "ironsrc.com",
            "appsflyer.com",
            "adjust.com",
            "mixpanel.com",
            "crashlytics.com",
            "vungle.com",
            "qq.com"
        )
    }
}
