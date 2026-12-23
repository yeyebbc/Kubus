package io.github.slopcommunistcooperative.meowmos.data.mtls

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SSLSocketFactory

/** Offers the client certificate only to servers accepted by [isTrusted]; all others get a plain TLS connection. */
internal class HostScopedSslSocketFactory(
    private val plain: SSLSocketFactory,
    private val withCertificate: SSLSocketFactory,
    private val isTrusted: (host: String, port: Int) -> Boolean,
) : SSLSocketFactory() {
    private fun factoryFor(host: String?, port: Int) =
        if (host != null && isTrusted(host, port)) withCertificate else plain

    // The variant OkHttp uses: [host] is the name from the URL.
    override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
        factoryFor(host, port).createSocket(s, host, port, autoClose)

    override fun createSocket(host: String?, port: Int): Socket = factoryFor(host, port).createSocket(host, port)

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        factoryFor(host, port).createSocket(host, port, localHost, localPort)

    override fun createSocket(host: InetAddress?, port: Int): Socket = plain.createSocket(host, port)

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        plain.createSocket(address, port, localAddress, localPort)

    override fun createSocket(): Socket = plain.createSocket()

    override fun getDefaultCipherSuites(): Array<String> = plain.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = plain.supportedCipherSuites
}

/** The servers the user signed in to or is signing in to. Hosts named inside notes are never among them. */
internal class TrustedServers {
    @Volatile private var active: Pair<String, Int>? = null
    @Volatile private var latest: Pair<String, Int>? = null

    /** The server of the current account, or null for a local account. */
    fun setActive(url: String?) {
        active = url?.let(::address)
    }

    /** The server an API client was last made for, such as the one being signed in to. */
    fun setLatest(url: String) {
        latest = address(url)
    }

    fun contains(host: String, port: Int): Boolean = (host to port).let { it == active || it == latest }

    private fun address(url: String): Pair<String, Int>? =
        url.toHttpUrlOrNull()?.takeIf { it.isHttps }?.let { it.host to it.port }
}
