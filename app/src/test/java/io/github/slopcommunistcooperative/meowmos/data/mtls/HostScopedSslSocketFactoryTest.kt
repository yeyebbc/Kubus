package io.github.slopcommunistcooperative.meowmos.data.mtls

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class HostScopedSslSocketFactoryTest {
    private class Recorder(private val name: String, private val log: MutableList<String>) : SSLSocketFactory() {
        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket {
            log += "$name $host"
            throw IOException("recorded")
        }
        override fun createSocket(host: String?, port: Int): Socket = error("Unexpected")
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = error("Unexpected")
        override fun createSocket(host: InetAddress?, port: Int): Socket = error("Unexpected")
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = error("Unexpected")
        override fun getDefaultCipherSuites() = emptyArray<String>()
        override fun getSupportedCipherSuites() = emptyArray<String>()
    }

    @Test fun okHttpOffersTheCertificateOnlyToTheAccountServer() {
        val log = mutableListOf<String>()
        val servers = TrustedServers()
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().single()
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { listener ->
            val client = OkHttpClient.Builder()
                .dns { listOf(InetAddress.getLoopbackAddress()) }
                .retryOnConnectionFailure(false)
                .sslSocketFactory(HostScopedSslSocketFactory(Recorder("plain", log), Recorder("cert", log), servers::contains), trust)
                .build()
            servers.setActive("https://Memos.example:${listener.localPort}/notes/")
            for (host in listOf("memos.example", "images.example")) {
                runCatching { client.newCall(Request.Builder().url("https://$host:${listener.localPort}/x").build()).execute() }
            }
        }
        assertEquals(listOf("cert memos.example", "plain images.example"), log.distinct())
    }

    @Test fun trustFollowsTheAccountAndTheServerBeingSignedInTo() {
        val servers = TrustedServers()
        servers.setLatest("https://a.example")
        servers.setActive("https://a.example")
        assertTrue(servers.contains("a.example", 443))
        assertFalse(servers.contains("a.example", 8443))
        servers.setLatest("https://b.example:8443")
        assertTrue(servers.contains("b.example", 8443))
        assertTrue(servers.contains("a.example", 443))
        servers.setLatest("http://c.example")
        assertFalse(servers.contains("b.example", 8443))
        assertFalse(servers.contains("c.example", 80))
        servers.setActive(null)
        assertFalse(servers.contains("a.example", 443))
    }
}
