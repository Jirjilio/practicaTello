package com.tello.hub.security

import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

object TlsConfig {
    private const val DEFAULT_PASSWORD = "changeit"
    private const val SERVER_KEYSTORE = "/certs/server.p12"
    private const val CLIENT_TRUSTSTORE = "/certs/client-truststore.p12"

    fun serverContext(): SSLContext {
        val password = password()
        val keyStore = loadKeyStore(SERVER_KEYSTORE, password)
        val keyManagerFactory = KeyManagerFactory.getInstance(
            KeyManagerFactory.getDefaultAlgorithm()
        )
        keyManagerFactory.init(keyStore, password.toCharArray())

        return SSLContext.getInstance("TLS").apply {
            init(keyManagerFactory.keyManagers, null, null)
        }
    }

    fun clientContext(): SSLContext {
        val password = password()
        val trustStore = loadKeyStore(CLIENT_TRUSTSTORE, password)
        val trustManagerFactory = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm()
        )
        trustManagerFactory.init(trustStore)

        return SSLContext.getInstance("TLS").apply {
            init(null, trustManagerFactory.trustManagers, null)
        }
    }

    private fun loadKeyStore(resource: String, password: String): KeyStore {
        val stream = TlsConfig::class.java.getResourceAsStream(resource)
            ?: error(
                "No se encuentra $resource. " +
                    "Revisa src/main/resources/certs."
            )

        return KeyStore.getInstance("PKCS12").apply {
            stream.use { load(it, password.toCharArray()) }
        }
    }

    private fun password(): String =
        System.getenv("TELLO_KEYSTORE_PASSWORD") ?: DEFAULT_PASSWORD
}
