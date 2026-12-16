package com.tello.hub.client

import com.tello.hub.config.AppConfig
import com.tello.hub.config.ClientConfig
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.GraphicsEnvironment
import java.awt.GridLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicReference
import javax.swing.BorderFactory
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.WindowConstants

fun main(args: Array<String>) {
    val config = AppConfig.clientFrom(args)

    if (GraphicsEnvironment.isHeadless()) {
        System.err.println("El cliente gráfico necesita un entorno de escritorio.")
        return
    }

    val connection = TelloClientConnection(config)
    val result = connection.connect()

    if (!result.success) {
        JOptionPane.showMessageDialog(
            null,
            "No se pudo conectar con el broker:\n${result.message}\n\n" +
                "Comprueba que el servidor esté arrancado en ${config.host}:${config.port}.",
            "Tello Mission Control Hub",
            JOptionPane.ERROR_MESSAGE
        )
        connection.close()
        return
    }

    SwingUtilities.invokeLater {
        VentanaControlTello(connection, config).isVisible = true
    }
}

private class VentanaControlTello(
    private val connection: TelloClientConnection,
    private val config: ClientConfig
) : JFrame("Control Total Tello SDK 2.0 - ${config.username}") {

    companion object {
        private const val VELOCIDAD = 40
        private const val INTERVALO_MOVIMIENTO_MS = 250
    }

    private val token = AtomicReference<String?>(null)
    private val teclasPulsadas = linkedSetOf<Int>()
    private var procesoVideo: Process? = null

    private val etiquetaBateria = JLabel("Batería: Consultando...", SwingConstants.CENTER)
    private val etiquetaEstado = JLabel(
        "Estado: conectado por TLS a ${config.host}:${config.port} como ${config.username}. Pulsa Enter para pedir turno.",
        SwingConstants.CENTER
    )
    private val etiquetaCola = JLabel("Cola: -", SwingConstants.CENTER)
    private val etiquetaTelemetria = JLabel("Telemetría: -", SwingConstants.CENTER)
    private val areaRegistro = JTextArea(8, 60)

    private val temporizadorMovimiento = Timer(INTERVALO_MOVIMIENTO_MS) {
        enviarMovimientoPulsado()
    }

    init {
        defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        minimumSize = Dimension(660, 520)
        size = Dimension(760, 600)

        construirInterfaz()
        configurarTeclado()
        configurarVentana()
        iniciarEscucha()
        temporizadorMovimiento.start()
    }

    private fun construirInterfaz() {
        val fondo = Color(18, 22, 28)
        contentPane.background = fondo
        contentPane.layout = BorderLayout()

        val cabecera = JPanel(GridLayout(0, 1, 3, 3)).apply {
            background = fondo
            border = BorderFactory.createEmptyBorder(12, 16, 8, 16)
            add(JLabel("Usuario: ${config.username}   |   Broker TLS: ${config.host}:${config.port}").styled(Color(220, 230, 240), 14, true))
            add(etiquetaEstado.styled(Color(160, 230, 180), 14, false))
            add(etiquetaCola.styled(Color(180, 200, 230), 13, false))
            add(etiquetaTelemetria.styled(Color(230, 220, 160), 13, false))
            add(etiquetaBateria.styled(Color(230, 220, 160), 14, true))
        }

        val instrucciones = JLabel(
            "<html><center><b>Haz clic aquí y usa el teclado:</b><br><br>" +
                "<b>Enter</b> = Pedir turno | <b>Retroceso</b> = Liberar turno<br>" +
                "<b>T</b> = Despegar (Takeoff) | <b>G</b> = Aterrizar (Land) | <b>ESPACIO</b> = Emergencia<br>" +
                "<b>W / S</b> = Adelante / Atrás | <b>A / D</b> = Izquierda / Derecha<br>" +
                "<b>Flecha Arriba / Abajo</b> = Subir / Bajar | <b>Q / E</b> = Girar Izquierda / Derecha<br>" +
                "<b>I / K / J / L</b> = Flip Adelante / Atrás / Izq / Der<br>" +
                "<b>C / V</b> = Encender / Apagar Cámara</center></html>",
            SwingConstants.CENTER
        ).apply {
            isFocusable = false
            font = Font(Font.SANS_SERIF, Font.PLAIN, 14)
            foreground = Color(225, 235, 245)
            background = Color(28, 34, 42)
            border = BorderFactory.createEmptyBorder(14, 16, 14, 16)
            isOpaque = true
        }

        areaRegistro.apply {
            isEditable = false
            isFocusable = false
            font = Font(Font.MONOSPACED, Font.PLAIN, 12)
            background = Color(10, 13, 18)
            foreground = Color(190, 205, 220)
            border = BorderFactory.createEmptyBorder(8, 10, 8, 10)
        }

        val panelRegistro = JPanel(BorderLayout()).apply {
            background = fondo
            border = BorderFactory.createEmptyBorder(0, 16, 14, 16)
            add(JScrollPane(areaRegistro).apply { isFocusable = false }, BorderLayout.CENTER)
        }

        contentPane.add(cabecera, BorderLayout.NORTH)
        contentPane.add(instrucciones, BorderLayout.CENTER)
        contentPane.add(panelRegistro, BorderLayout.SOUTH)

        contentPane.isFocusable = true
        contentPane.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent?) {
                contentPane.requestFocusInWindow()
            }
        })
    }

    private fun configurarVentana() {
        addWindowListener(object : WindowAdapter() {
            override fun windowOpened(e: WindowEvent?) {
                contentPane.requestFocusInWindow()
            }

            override fun windowClosing(e: WindowEvent?) {
                cerrarVentana()
            }
        })
    }

    private fun configurarTeclado() {
        contentPane.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (!teclasPulsadas.add(e.keyCode)) {
                    return
                }

                when (e.keyCode) {
                    KeyEvent.VK_ENTER -> pedirTurno()
                    KeyEvent.VK_BACK_SPACE -> liberarTurno()

                    KeyEvent.VK_T -> enviarComando("takeoff")
                    KeyEvent.VK_G -> enviarComando("land")
                    KeyEvent.VK_SPACE -> enviarComando("emergency")

                    KeyEvent.VK_W, KeyEvent.VK_S, KeyEvent.VK_A, KeyEvent.VK_D,
                    KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_Q, KeyEvent.VK_E -> enviarMovimientoPulsado()

                    KeyEvent.VK_I -> enviarComando("flip f")
                    KeyEvent.VK_K -> enviarComando("flip b")
                    KeyEvent.VK_J -> enviarComando("flip l")
                    KeyEvent.VK_L -> enviarComando("flip r")

                    KeyEvent.VK_C -> enviarComando("streamon")
                    KeyEvent.VK_V -> {
                        enviarComando("streamoff")
                        detenerVideo()
                    }
                }
            }

            override fun keyReleased(e: KeyEvent) {
                teclasPulsadas.remove(e.keyCode)
            }
        })
    }

    private fun iniciarEscucha() {
        connection.startListening(
            onLine = { line ->
                SwingUtilities.invokeLater { procesarLinea(line) }
            },
            onError = { error ->
                SwingUtilities.invokeLater {
                    mostrarEstado("Desconectado: ${error.message}", esError = true)
                }
            }
        )
    }

    private fun procesarLinea(line: String) {
        when {
            line.startsWith("AUTH_OK:", ignoreCase = true) -> {
                mostrarEstado("Autenticado. Pulsa Enter para pedir turno.")
            }

            line.startsWith("QUEUE:", ignoreCase = true) -> {
                etiquetaCola.text = formatearCola(line.removePrefix("QUEUE:"))
            }

            line.startsWith("TELEMETRY:", ignoreCase = true) -> {
                actualizarTelemetria(line.removePrefix("TELEMETRY:"))
            }

            line.startsWith("GRANTED:", ignoreCase = true) -> {
                val partes = line.split(':', limit = 3)
                val nuevoToken = partes.getOrNull(1)
                if (nuevoToken.isNullOrBlank()) {
                    mostrarEstado("Respuesta GRANTED inválida.", esError = true)
                } else {
                    token.set(nuevoToken)
                    mostrarEstado("TURNO CONCEDIDO. Ya puedes pilotar (expira: ${partes.getOrNull(2) ?: "?"}).")
                }
            }

            line.startsWith("REVOKED:", ignoreCase = true) -> {
                token.set(null)
                teclasPulsadas.clear()
                mostrarEstado("Turno revocado: ${line.substringAfter(':')}", esError = true)
            }

            line.equals("RELEASED", ignoreCase = true) -> {
                token.set(null)
                teclasPulsadas.clear()
                mostrarEstado("Turno liberado.")
            }

            line.startsWith("OK:", ignoreCase = true) -> {
                val resto = line.removePrefix("OK:")
                val comando = resto.substringBefore(':', missingDelimiterValue = resto)
                val detalle = resto.substringAfter(':', missingDelimiterValue = "")

                if (esMovimiento(comando)) {
                    etiquetaEstado.text = "Estado: orden ejecutada: $comando -> $detalle"
                } else {
                    mostrarEstado("Orden ejecutada: $comando -> $detalle")
                }

                if (comando.equals("streamon", ignoreCase = true)) {
                    iniciarVideo()
                }
            }

            line.startsWith("ERROR:", ignoreCase = true) -> {
                mostrarEstado(line.removePrefix("ERROR:"), esError = true)
            }

            line.equals("PONG", ignoreCase = true) -> {
                mostrarEstado("Broker activo.")
            }

            else -> registrar(line)
        }
    }

    private fun enviarMovimientoPulsado() {
        if (!isActive || token.get().isNullOrBlank()) {
            return
        }

        val comando = when {
            KeyEvent.VK_W in teclasPulsadas -> "forward $VELOCIDAD"
            KeyEvent.VK_S in teclasPulsadas -> "back $VELOCIDAD"
            KeyEvent.VK_A in teclasPulsadas -> "left $VELOCIDAD"
            KeyEvent.VK_D in teclasPulsadas -> "right $VELOCIDAD"
            KeyEvent.VK_UP in teclasPulsadas -> "up $VELOCIDAD"
            KeyEvent.VK_DOWN in teclasPulsadas -> "down $VELOCIDAD"
            KeyEvent.VK_Q in teclasPulsadas -> "ccw $VELOCIDAD"
            KeyEvent.VK_E in teclasPulsadas -> "cw $VELOCIDAD"
            else -> null
        }

        if (comando != null) {
            enviarComando(comando)
        }
    }

    private fun pedirTurno() {
        if (token.get() != null) {
            mostrarEstado("Ya tienes el turno.")
            return
        }

        if (connection.requestControl()) {
            mostrarEstado("Solicitando turno...")
        } else {
            mostrarEstado("No se pudo enviar la solicitud de turno.", esError = true)
        }
    }

    private fun liberarTurno() {
        val actual = token.get()
        if (actual == null) {
            mostrarEstado("No tienes ningún turno.")
            return
        }

        if (connection.releaseControl(actual)) {
            token.set(null)
            teclasPulsadas.clear()
            mostrarEstado("Liberando turno...")
        } else {
            mostrarEstado("No se pudo liberar el turno.", esError = true)
        }
    }

    private fun enviarComando(comando: String) {
        val actual = token.get()
        if (actual.isNullOrBlank()) {
            mostrarEstado("Sin turno: pulsa Enter para pedir el control.", esError = true)
            return
        }

        if (!connection.sendFlightCommand(actual, comando)) {
            mostrarEstado("No se pudo enviar '$comando'.", esError = true)
        }
    }

    private fun iniciarVideo() {
        if (procesoVideo?.isAlive == true) {
            return
        }

        try {
            procesoVideo = ProcessBuilder(
                "ffplay", "-fflags", "nobuffer", "-flags", "low_delay",
                "-framedrop", "-probesize", "32", "udp://0.0.0.0:11111"
            ).inheritIO().start()
            registrar("Cámara: ffplay iniciado.")
        } catch (exception: Exception) {
            println("Error al abrir ffplay: ${exception.message}")
            registrar("No se pudo abrir ffplay: ${exception.message}")
        }
    }

    private fun detenerVideo() {
        procesoVideo?.let { proceso ->
            if (proceso.isAlive) {
                proceso.destroy()
            }
        }
        procesoVideo = null
    }

    private fun cerrarVentana() {
        val actual = token.get()
        if (actual != null) {
            connection.sendFlightCommand(actual, "streamoff")
            connection.releaseControl(actual)
            token.set(null)
        }

        teclasPulsadas.clear()
        detenerVideo()
        temporizadorMovimiento.stop()
        connection.close()
        dispose()
    }

    private fun actualizarTelemetria(json: String) {
        val bateria = jsonValue(json, "battery")
        val altura = jsonValue(json, "heightCm")
        val temperatura = jsonValue(json, "temperatureC")
        val velocidad = jsonValue(json, "speed")

        etiquetaBateria.text = "Batería: ${bateria ?: "-"}%"
        etiquetaTelemetria.text =
            "Altura: ${altura ?: "-"} cm   Temp: ${temperatura ?: "-"} °C   Vel: ${velocidad ?: "-"}"
    }

    private fun formatearCola(json: String): String {
        val activo = Regex("\"active\"\\s*:\\s*\\{[^}]*\"username\"\\s*:\\s*\"([^\"]+)\"")
            .find(json)
            ?.groupValues
            ?.get(1)

        val bloqueEspera = Regex("\"waiting\"\\s*:\\s*\\[(.*?)]")
            .find(json)
            ?.groupValues
            ?.get(1)
            .orEmpty()

        val esperando = Regex("\"username\"\\s*:\\s*\"([^\"]+)\"")
            .findAll(bloqueEspera)
            .map { it.groupValues[1] }
            .toList()

        val textoActivo = activo ?: "libre"
        val textoEspera = if (esperando.isEmpty()) "ninguno" else esperando.joinToString(", ")
        return "Cola: piloto activo = $textoActivo | esperando = ${esperando.size} ($textoEspera)"
    }

    private fun jsonValue(json: String, key: String): String? {
        val match = Regex("\"$key\"\\s*:\\s*([^,}]+)").find(json) ?: return null
        val value = match.groupValues[1].trim()
        return if (value == "null") null else value.trim('"')
    }

    private fun esMovimiento(comando: String): Boolean {
        val base = comando.substringBefore(' ').trim().lowercase()
        return base in setOf("forward", "back", "left", "right", "up", "down", "cw", "ccw")
    }

    private fun mostrarEstado(texto: String, esError: Boolean = false) {
        etiquetaEstado.text = "Estado: $texto"
        etiquetaEstado.foreground = if (esError) Color(255, 120, 120) else Color(160, 230, 180)
        registrar(texto)
    }

    private fun registrar(texto: String) {
        areaRegistro.append(texto + "\n")
        areaRegistro.caretPosition = areaRegistro.document.length
    }

    private fun JLabel.styled(color: Color, size: Int, bold: Boolean): JLabel = apply {
        foreground = color
        font = Font(Font.SANS_SERIF, if (bold) Font.BOLD else Font.PLAIN, size)
    }
}
