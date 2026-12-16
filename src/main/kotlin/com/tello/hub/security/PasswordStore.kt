package com.tello.hub.security

import com.tello.hub.util.Log
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Properties

/**
 * Almacen de usuarios con contrasenas protegidas mediante SHA-256 + salt.
 *
 * Formato del archivo:
 *   username=saltHex:hashHex
 *
 * La contrasena nunca se guarda en claro. El hash se calcula sobre
 * saltHex + password, tal como exige el enunciado.
 */
class PasswordStore(
    private val file: Path = Paths.get("data", "users.properties")
) {
    private val users = linkedMapOf<String, StoredPassword>()

    init {
        Files.createDirectories(file.toAbsolutePath().parent)
        if (Files.notExists(file)) {
            createDefaultUsers()
        }
        load()
    }

    fun verify(username: String, password: String): Boolean {
        val stored = users[username] ?: return false
        val calculated = hash(password, stored.saltHex)
        return MessageDigest.isEqual(
            stored.hashHex.toByteArray(StandardCharsets.UTF_8),
            calculated.toByteArray(StandardCharsets.UTF_8)
        )
    }

    fun usernames(): Set<String> = users.keys.toSet()

    private fun createDefaultUsers() {
        val properties = Properties()
        properties["pilot"] = encodedPassword("tello123")
        properties["observer"] = encodedPassword("observer123")

        Files.newOutputStream(file).use { output ->
            properties.store(output, "Tello Mission Control Hub - usuarios demo")
        }

        Log.warn(
            "AUTH",
            "Creado $file con usuarios demo. pilot/tello123 y observer/observer123."
        )
    }

    private fun load() {
        val properties = Properties()
        Files.newInputStream(file).use { properties.load(it) }

        for (username in properties.stringPropertyNames()) {
            val encoded = properties.getProperty(username) ?: continue
            val separator = encoded.indexOf(':')
            if (separator <= 0 || separator >= encoded.lastIndex) {
                Log.warn("AUTH", "Entrada de usuario invalida: $username")
                continue
            }

            val salt = encoded.substring(0, separator)
            val hash = encoded.substring(separator + 1)
            users[username] = StoredPassword(salt, hash)
        }

        if (users.isEmpty()) {
            Log.error("AUTH", "El archivo $file no contiene usuarios validos.")
        }
    }

    private fun encodedPassword(password: String): String {
        val salt = randomSalt()
        return "$salt:${hash(password, salt)}"
    }

    private fun randomSalt(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.toHex()
    }

    private fun hash(password: String, saltHex: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(saltHex.toByteArray(StandardCharsets.UTF_8))
        digest.update(password.toByteArray(StandardCharsets.UTF_8))
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString(separator = "") { byte ->
        "%02x".format(byte)
    }

    private data class StoredPassword(
        val saltHex: String,
        val hashHex: String
    )
}
