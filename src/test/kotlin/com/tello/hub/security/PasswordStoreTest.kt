package com.tello.hub.security

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class PasswordStoreTest {
    @Test
    fun `las credenciales demo se validan y una incorrecta se rechaza`() {
        val directory = Files.createTempDirectory("tello-password-test")
        val file = directory.resolve("users.properties")
        val store = PasswordStore(file)

        assertTrue(store.verify("pilot", "tello123"))
        assertTrue(store.verify("observer", "observer123"))
        assertFalse(store.verify("pilot", "incorrecta"))
        assertFalse(store.verify("desconocido", "tello123"))
    }

    @Test
    fun `el archivo no guarda la contrasena en claro`() {
        val directory = Files.createTempDirectory("tello-password-test")
        val file = directory.resolve("users.properties")
        PasswordStore(file)

        val content = Files.readString(file)
        assertFalse(content.contains("tello123"))
        assertFalse(content.contains("observer123"))
    }
}
