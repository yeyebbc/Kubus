package io.github.slopcommunistcooperative.meowmos.data.platform

import io.github.slopcommunistcooperative.meowmos.data.api.MemosV0Api
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV0ApiClient
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Api
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1ApiClient
import io.github.slopcommunistcooperative.meowmos.data.api.createIosKtorEngine
import io.github.slopcommunistcooperative.meowmos.data.api.createMemosHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.Url

private class HostScopedAuthConfig {
    var host: String = ""
    var accessToken: String = ""
}

private val HostScopedAuthPlugin = createClientPlugin("HostScopedAuthPlugin", ::HostScopedAuthConfig) {
    val baseUrl = runCatching { Url(pluginConfig.host) }.getOrNull()
    val token = pluginConfig.accessToken

    on(Send) { request ->
        if (baseUrl != null && token.isNotBlank()) {
            val reqUrl = request.url.build()
            if (reqUrl.protocol.name == baseUrl.protocol.name &&
                reqUrl.host == baseUrl.host &&
                reqUrl.port == baseUrl.port
            ) {
                request.header(HttpHeaders.Authorization, "Bearer $token")
            }
        }
        proceed(request)
    }
}

class IosHttpClientFactory : PlatformHttpClientFactory {
    override fun createMemosV0Api(host: String, accessToken: String?): MemosV0Api {
        val httpClient = buildClient(host, accessToken, enableCalVerPathRewrite = false)
        return MemosV0ApiClient(httpClient)
    }

    override fun createMemosV1Api(host: String, accessToken: String?): MemosV1Api {
        val httpClient = buildClient(host, accessToken, enableCalVerPathRewrite = true)
        return MemosV1ApiClient(httpClient)
    }

    private fun buildClient(
        host: String,
        accessToken: String?,
        enableCalVerPathRewrite: Boolean,
    ): HttpClient {
        val normalizedHost = if (host.endsWith("/")) host else "$host/"
        val base = createMemosHttpClient(
            engine = createIosKtorEngine(),
            host = normalizedHost,
            accessToken = null,
            enableCalVerPathRewrite = enableCalVerPathRewrite,
        )
        if (accessToken.isNullOrBlank()) return base
        return base.config {
            install(HostScopedAuthPlugin) {
                this.host = normalizedHost
                this.accessToken = accessToken
            }
        }
    }
}
