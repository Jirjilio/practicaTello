package com.tello.hub.config

import kotlin.math.max

enum class BrokerMode {
    AUTO,
    REAL,
    SIMULATION
}

data class AppConfig(
    val tcpPort: Int = 9443,
    val httpPort: Int = 8080,
    val commandPort: Int = 8889,
    val telemetryPort: Int = 8890,
    val realTelloHost: String = "192.168.10.1",
    val detectionTimeoutMs: Int = 800,
    val sessionTimeoutSeconds: Long = 60,
    val telemetryLossSeconds: Long = 5,
    val usersFile: String = "data/users.properties",
    val historyLimit: Int = 1000,
    val brokerMode: BrokerMode = BrokerMode.AUTO,
    val simulateHost: String = "127.0.0.1"
) {
    companion object {
        fun from(args: Array<String> = emptyArray()): AppConfig {
            val options = parseOptions(args)
            val defaults = AppConfig()

            val mode = when (
                (options["mode"] ?: System.getenv("TELLO_MODE") ?: "auto").lowercase()
            ) {
                "real" -> BrokerMode.REAL
                "simulation", "sim", "simulator" -> BrokerMode.SIMULATION
                else -> BrokerMode.AUTO
            }

            return defaults.copy(
                tcpPort = intOption(options, "tcp-port", "TELLO_TCP_PORT", defaults.tcpPort),
                httpPort = intOption(options, "http-port", "TELLO_HTTP_PORT", defaults.httpPort),
                commandPort = intOption(options, "command-port", "TELLO_COMMAND_PORT", defaults.commandPort),
                telemetryPort = intOption(options, "telemetry-port", "TELLO_TELEMETRY_PORT", defaults.telemetryPort),
                realTelloHost = stringOption(options, "tello-host", "TELLO_HOST", defaults.realTelloHost),
                detectionTimeoutMs = intOption(options, "detect-timeout", "TELLO_DETECT_TIMEOUT_MS", defaults.detectionTimeoutMs),
                sessionTimeoutSeconds = longOption(options, "session-timeout", "TELLO_SESSION_TIMEOUT_SECONDS", defaults.sessionTimeoutSeconds),
                telemetryLossSeconds = longOption(options, "telemetry-loss", "TELLO_TELEMETRY_LOSS_SECONDS", defaults.telemetryLossSeconds),
                usersFile = stringOption(options, "users-file", "TELLO_USERS_FILE", defaults.usersFile),
                brokerMode = mode
            )
        }

        fun clientFrom(args: Array<String> = emptyArray()): ClientConfig {
            val options = parseOptions(args)
            return ClientConfig(
                host = options["host"] ?: System.getenv("TELLO_CLIENT_HOST") ?: "localhost",
                port = intOption(options, "port", "TELLO_CLIENT_PORT", 9443),
                username = options["user"] ?: System.getenv("TELLO_CLIENT_USER") ?: "pilot",
                password = options["password"] ?: System.getenv("TELLO_CLIENT_PASSWORD") ?: "tello123"
            )
        }

        private fun parseOptions(args: Array<String>): Map<String, String> {
            val result = linkedMapOf<String, String>()
            var index = 0

            while (index < args.size) {
                val current = args[index]
                if (!current.startsWith("--")) {
                    index++
                    continue
                }

                val withoutPrefix = current.substring(2)
                val equals = withoutPrefix.indexOf('=')

                if (equals >= 0) {
                    result[withoutPrefix.substring(0, equals)] = withoutPrefix.substring(equals + 1)
                    index++
                } else if (index + 1 < args.size && !args[index + 1].startsWith("--")) {
                    result[withoutPrefix] = args[index + 1]
                    index += 2
                } else {
                    result[withoutPrefix] = "true"
                    index++
                }
            }

            return result
        }

        private fun stringOption(
            options: Map<String, String>,
            option: String,
            env: String,
            default: String
        ): String = options[option] ?: System.getenv(env) ?: default

        private fun intOption(
            options: Map<String, String>,
            option: String,
            env: String,
            default: Int
        ): Int = (options[option] ?: System.getenv(env))?.toIntOrNull()?.let { max(1, it) } ?: default

        private fun longOption(
            options: Map<String, String>,
            option: String,
            env: String,
            default: Long
        ): Long = (options[option] ?: System.getenv(env))?.toLongOrNull()?.let { max(1L, it) } ?: default
    }
}

data class ClientConfig(
    val host: String,
    val port: Int,
    val username: String,
    val password: String
)

data class SimulatorConfig(
    val commandPort: Int = 8889,
    val telemetryPort: Int = 8890,
    val telemetryHost: String = "127.0.0.1"
) {
    companion object {
        fun from(args: Array<String>): SimulatorConfig {
            var commandPort = 8889
            var telemetryPort = 8890
            var telemetryHost = "127.0.0.1"

            var index = 0
            while (index < args.size) {
                when (args[index]) {
                    "--command-port" -> {
                        commandPort = args.getOrNull(index + 1)?.toIntOrNull() ?: commandPort
                        index += 2
                    }
                    "--telemetry-port" -> {
                        telemetryPort = args.getOrNull(index + 1)?.toIntOrNull() ?: telemetryPort
                        index += 2
                    }
                    "--telemetry-host" -> {
                        telemetryHost = args.getOrNull(index + 1) ?: telemetryHost
                        index += 2
                    }
                    else -> index++
                }
            }

            return SimulatorConfig(commandPort, telemetryPort, telemetryHost)
        }
    }
}
