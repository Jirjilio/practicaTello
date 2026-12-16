package com.tello.hub.network

import com.tello.hub.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

object TelloDetector {
    fun detect(host: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val address = InetAddress.getByName(host)
                val payload = "command".toByteArray(Charsets.UTF_8)
                socket.send(DatagramPacket(payload, payload.size, address, port))

                val buffer = ByteArray(256)
                val response = DatagramPacket(buffer, buffer.size)
                socket.receive(response)

                val text = String(
                    response.data,
                    response.offset,
                    response.length,
                    Charsets.UTF_8
                ).trim()

                val detected = text.equals("ok", ignoreCase = true) ||
                    text.startsWith("ok", ignoreCase = true)

                if (detected) {
                    Log.info("DETECT", "Tello real detectado en $host:$port")
                } else {
                    Log.info("DETECT", "Respuesta inesperada de $host:$port: $text")
                }

                detected
            }
        } catch (exception: Exception) {
            Log.info("DETECT", "Sin Tello real en $host:$port (${exception.message})")
            false
        }
    }
}
