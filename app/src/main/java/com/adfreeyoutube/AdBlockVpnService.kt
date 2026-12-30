package com.adfreeyoutube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Servicio VPN que actúa como resolver DNS local:
 * - Las consultas a dominios de publicidad reciben NXDOMAIN (bloqueadas).
 * - El resto se reenvía a un resolver público (8.8.8.8).
 */
class AdBlockVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    private var dnsThread: Thread? = null

    @Volatile
    private var running = false

    private val adFilter: AdDomainFilter by lazy {
        AdDomainFilter(AdDomainFilter.loadFromAssets(this))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        if (!running) {
            running = true
            startDnsServer()
        }
        return START_STICKY
    }

    private fun startDnsServer() {
        val builder = Builder()
            .addAddress(VPN_ADDRESS, VPN_PREFIX)
            .addDnsServer(VPN_ADDRESS)
            .addRoute(VPN_ROUTE, VPN_ROUTE_PREFIX)
            .setSession(getString(R.string.app_name))
            .addAllowedApplication("com.google.android.youtube")

        val iface = try {
            builder.establish() ?: run { stopSelf(); return }
        } catch (e: Exception) {
            stopSelf()
            return
        }
        vpnInterface = iface

        dnsThread = Thread {
            try {
                runDnsLoop(iface)
            } finally {
                running = false
                vpnInterface?.close()
            }
        }.apply { start() }
    }

    private fun runDnsLoop(iface: ParcelFileDescriptor) {
        val input = FileInputStream(iface.fileDescriptor)
        val output = FileOutputStream(iface.fileDescriptor)
        val buffer = ByteArray(2048)
        val upstream = DatagramSocket()
        val upstreamAddress = InetAddress.getByName(UPSTREAM_DNS)

        while (running) {
            val length = try {
                input.read(buffer)
            } catch (e: Exception) {
                break
            }
            if (length <= 0) continue

            val packet = buffer.copyOfRange(0, length)
            // Lo que llega del TUN son paquetes IP/UDP, no DNS puro
            val request = parseIpUdp(packet) ?: continue

            val question = DnsParser.questionName(request.dns)
            val dnsResponse = if (question != null && adFilter.matches(question)) {
                DnsParser.nxdomainResponse(request.dns)
            } else {
                // Reenviar al resolver upstream
                val sendPacket = DatagramPacket(request.dns, request.dns.size, upstreamAddress, 53)
                upstream.send(sendPacket)
                val receiveBuffer = ByteArray(2048)
                val receivePacket = DatagramPacket(receiveBuffer, receiveBuffer.size)
                upstream.soTimeout = 3000
                try {
                    upstream.receive(receivePacket)
                    receiveBuffer.copyOfRange(0, receivePacket.length)
                } catch (e: Exception) {
                    // Sin respuesta: contestar NXDOMAIN para no dejar colgados a los apps
                    if (question != null) DnsParser.nxdomainResponse(request.dns) else null
                }
            }

            if (dnsResponse != null && dnsResponse.isNotEmpty()) {
                try {
                    output.write(buildResponseIpUdp(dnsResponse, request))
                    output.flush()
                } catch (e: Exception) {
                    break
                }
            }
        }
        upstream.close()
    }

    /** Extrae puertos UDP, IP de origen y payload DNS de un paquete IP/UDP leído del TUN. */
    private fun parseIpUdp(packet: ByteArray): UdpDnsRequest? {
        if (packet.size < 28) return null
        if ((packet[0].toInt() shr 4) and 0x0F != 4) return null // solo IPv4
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || packet.size < ihl + 8) return null
        if ((packet[9].toInt() and 0xFF) != 17) return null // solo UDP
        val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
        val srcIp = packet.copyOfRange(12, 16)
        val dns = packet.copyOfRange(ihl + 8, packet.size)
        return UdpDnsRequest(srcPort, dstPort, srcIp, dns)
    }

    /** Reconstruye el paquete IP/UDP de la respuesta DNS para escribirla al TUN. */
    private fun buildResponseIpUdp(dns: ByteArray, request: UdpDnsRequest): ByteArray {
        val udpLength = 8 + dns.size
        val totalLength = 20 + udpLength
        val ipHeader = byteArrayOf(
            0x45, 0x00, // IPv4, IHL=5
            ((totalLength shr 8) and 0xFF).toByte(), (totalLength and 0xFF).toByte(),
            0x00, 0x00, // identificador, flags/fragmentación
            0x40, 0x11, // TTL=64, protocolo=UDP(17)
            0x00, 0x00, // checksum IP (0 = aceptado en TUN)
            request.srcIp[0], request.srcIp[1], request.srcIp[2], request.srcIp[3], // destino = origen original
            0x0A, 0xD3.toByte(), 0x00, 0x01 // origen = 10.211.0.1 (VPN_ADDRESS)
        )
        val udpHeader = byteArrayOf(
            ((request.dstPort shr 8) and 0xFF).toByte(), (request.dstPort and 0xFF).toByte(), // puerto fuente (53)
            ((request.srcPort shr 8) and 0xFF).toByte(), (request.srcPort and 0xFF).toByte(), // puerto destino
            ((udpLength shr 8) and 0xFF).toByte(), (udpLength and 0xFF).toByte(),
            0x00, 0x00 // checksum UDP opcional en IPv4
        )
        return ipHeader + udpHeader + dns
    }

    private data class UdpDnsRequest(
        val srcPort: Int,
        val dstPort: Int,
        val srcIp: ByteArray,
        val dns: ByteArray
    )

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, AdBlockVpnService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.status_blocking))
            .setOngoing(true)
            .addAction(0, getString(R.string.button_off), stopIntent)
            .build()
    }

    override fun onDestroy() {
        running = false
        dnsThread?.interrupt()
        vpnInterface?.close()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.adfreeyoutube.ACTION_STOP"
        private const val VPN_ADDRESS = "10.211.0.1"
        private const val VPN_PREFIX = 12 // /12
        private const val VPN_ROUTE = "0.0.0.0"
        private const val VPN_ROUTE_PREFIX = 0
        private const val UPSTREAM_DNS = "8.8.8.8"
        private const val CHANNEL_ID = "adfree_yt_channel"
        private const val NOTIFICATION_ID = 1
    }
}