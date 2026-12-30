package com.adfreeyoutube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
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
 *
 * Por la VPN solo pasa el tráfico hacia [VPN_DNS]; el resto sale por la red normal.
 */
class AdBlockVpnService : VpnService() {

    @Volatile
    private var vpnInterface: ParcelFileDescriptor? = null

    @Volatile
    private var running = false

    private val adFilter: AdDomainFilter by lazy {
        AdDomainFilter(AdDomainFilter.loadFromAssets(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopBlocking()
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
        val iface = try {
            Builder()
                .addAddress(VPN_ADDRESS, 32)
                // El DNS debe ser distinto de la IP de la interfaz: si no, el kernel
                // entrega las consultas en local y nunca llegan al TUN
                .addDnsServer(VPN_DNS)
                .addRoute(VPN_DNS, 32)
                // Sin esto Android corta el tráfico IPv6 de la app filtrada
                .allowFamily(OsConstants.AF_INET6)
                .setSession(getString(R.string.app_name))
                .addAllowedApplication("com.google.android.youtube")
                .establish()
        } catch (e: Exception) {
            null
        }
        if (iface == null) {
            stopBlocking()
            return
        }
        vpnInterface = iface

        Thread {
            try {
                runDnsLoop(iface)
            } catch (e: Exception) {
                // La interfaz se cerró o falló: se limpia abajo
            } finally {
                iface.close()
                if (vpnInterface === iface) stopBlocking()
            }
        }.start()
    }

    /**
     * Cierra la VPN. Hay que cerrar la interfaz de forma explícita: mientras está abierta,
     * el sistema mantiene enlazado el servicio y stopService()/stopSelf() no lo destruyen.
     */
    private fun stopBlocking() {
        running = false
        vpnInterface?.close()
        vpnInterface = null
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun runDnsLoop(iface: ParcelFileDescriptor) {
        val input = FileInputStream(iface.fileDescriptor)
        val output = FileOutputStream(iface.fileDescriptor)
        val buffer = ByteArray(BUFFER_SIZE)
        val pollFd = StructPollfd().apply {
            fd = iface.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }

        DatagramSocket().use { upstream ->
            upstream.soTimeout = UPSTREAM_TIMEOUT_MS
            while (running && vpnInterface === iface) {
                // El TUN no es bloqueante: se espera con límite para no gastar CPU
                // y para poder salir cuando se desactiva el bloqueo
                if (Os.poll(arrayOf(pollFd), POLL_TIMEOUT_MS) == 0) continue
                val length = input.read(buffer)
                if (length <= 0) continue

                val request = IpUdpPacket.parseDnsRequest(buffer.copyOf(length)) ?: continue
                val question = DnsParser.questionName(request.dns)
                val answer = if (question != null && adFilter.matches(question)) {
                    DnsParser.nxdomainResponse(request.dns)
                } else {
                    // Sin respuesta: contestar NXDOMAIN para no dejar colgada a la app
                    queryUpstream(upstream, request.dns) ?: DnsParser.nxdomainResponse(request.dns)
                }
                if (answer.isNotEmpty()) {
                    output.write(IpUdpPacket.buildDnsResponse(answer, request))
                }
            }
        }
    }

    /** Reenvía la consulta al resolver público; null si no responde o no hay red. */
    private fun queryUpstream(socket: DatagramSocket, query: ByteArray): ByteArray? = try {
        socket.send(DatagramPacket(query, query.size, InetAddress.getByName(UPSTREAM_DNS), 53))
        val packet = DatagramPacket(ByteArray(BUFFER_SIZE), BUFFER_SIZE)
        var answer: ByteArray? = null
        while (answer == null) {
            packet.length = BUFFER_SIZE
            socket.receive(packet)
            val data = packet.data.copyOf(packet.length)
            // Descarta respuestas atrasadas de consultas anteriores (otro ID)
            if (data.size >= 12 && data[0] == query[0] && data[1] == query[1]) answer = data
        }
        answer
    } catch (e: Exception) {
        null
    }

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
        vpnInterface?.close()
        vpnInterface = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.adfreeyoutube.ACTION_STOP"
        private const val VPN_ADDRESS = "10.211.0.1"
        private const val VPN_DNS = "10.211.0.2"
        private const val UPSTREAM_DNS = "8.8.8.8"
        private const val UPSTREAM_TIMEOUT_MS = 3000
        private const val POLL_TIMEOUT_MS = 500
        private const val BUFFER_SIZE = 4096
        private const val CHANNEL_ID = "adfree_yt_channel"
        private const val NOTIFICATION_ID = 1
    }
}
