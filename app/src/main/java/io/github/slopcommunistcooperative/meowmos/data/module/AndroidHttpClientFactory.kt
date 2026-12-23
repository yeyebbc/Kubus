package io.github.slopcommunistcooperative.meowmos.data.module

import io.github.slopcommunistcooperative.meowmos.data.api.MemosV0Api
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV0ApiClient
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1Api
import io.github.slopcommunistcooperative.meowmos.data.api.MemosV1ApiClient
import io.github.slopcommunistcooperative.meowmos.data.api.createAndroidKtorEngine
import io.github.slopcommunistcooperative.meowmos.data.api.createMemosHttpClient
import io.github.slopcommunistcooperative.meowmos.data.mtls.MtlsManager
import io.github.slopcommunistcooperative.meowmos.data.platform.PlatformHttpClientFactory
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidHttpClientFactory @Inject constructor(
    private val baseOkHttpClient: OkHttpClient,
) : PlatformHttpClientFactory {

    @Volatile
    var activeOkHttpClient: OkHttpClient = baseOkHttpClient
        private set

    override fun createMemosV0Api(host: String, accessToken: String?): MemosV0Api {
        MtlsManager.trustedServers.setLatest(host)
        val client = buildClientForHost(host, accessToken)
        val httpClient = createMemosHttpClient(
            engine = createAndroidKtorEngine(client),
            host = host,
            accessToken = null,
            enableCalVerPathRewrite = false,
        )
        return MemosV0ApiClient(httpClient)
    }

    override fun createMemosV1Api(host: String, accessToken: String?): MemosV1Api {
        MtlsManager.trustedServers.setLatest(host)
        val client = buildClientForHost(host, accessToken)
        val httpClient = createMemosHttpClient(
            engine = createAndroidKtorEngine(client),
            host = host,
            accessToken = null,
            enableCalVerPathRewrite = true,
        )
        return MemosV1ApiClient(httpClient)
    }

    override fun onActiveAccountChanged(host: String?, accessToken: String?) {
        MtlsManager.trustedServers.setActive(host)
        activeOkHttpClient = if (host.isNullOrBlank()) {
            baseOkHttpClient
        } else {
            buildClientForHost(host, accessToken)
        }
    }

    private fun buildClientForHost(host: String, accessToken: String?): OkHttpClient {
        if (accessToken.isNullOrBlank()) return baseOkHttpClient
        return baseOkHttpClient.newBuilder()
            .addNetworkInterceptor { chain ->
                var request = chain.request()
                if (shouldAttachAccessToken(request.url, host)) {
                    request = request.newBuilder()
                        .addHeader("Authorization", "Bearer $accessToken")
                        .build()
                }
                chain.proceed(request)
            }
            .build()
    }

    private fun shouldAttachAccessToken(requestUrl: HttpUrl, host: String): Boolean {
        val baseUrl = host.toHttpUrlOrNull() ?: return false
        return requestUrl.scheme == baseUrl.scheme &&
            requestUrl.host == baseUrl.host &&
            requestUrl.port == baseUrl.port
    }
}
