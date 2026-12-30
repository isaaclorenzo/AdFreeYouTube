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

    private val adDomains: Set<String> by lazy {
        AdDomainFilter.loadFromAssets(this)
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
        }.apply { isInterrupted = false; start() }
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
            // Asumimos DNS sobre UDP (lo que usa Android para la resolución normal)
            if (packet.size < 12) continue

            val question = DnsParser.questionName(packet)
            val response = if (question != null && adDomains.matches(question)) {
                DnsParser.nxdomainResponse(packet)
            } else {
                // Reenviar al resolver upstream
                val sendPacket = DatagramPacket(packet, packet.size, upstreamAddress, 53)
                upstream.send(sendPacket)
                val receiveBuffer = ByteArray(2048)
                val receivePacket = DatagramPacket(receiveBuffer, receiveBuffer.size)
                upstream.soTimeout = 3000
                try {
                    upstream.receive(receivePacket)
                } catch (e: Exception) {
                    // Sin respuesta: contestar NXDOMAIN para no dejar colgados a los apps
                    if (question != null) DnsParser.nxdomainResponse(packet) else null
                }?.let {
                    val data = receiveBuffer.copyOfRange(0, receivePacket.length)
                    // Reescribir para que parezca enviada desde nuestra IP VPN
                    DnsParser.fixSourcePort(data, packet)
                }
            }

            if (response != null) {
                try {
                    output.write(response)
                    output.flush()
                } catch (e: Exception) {
                    break
                }
            }
        }
        upstream.close()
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