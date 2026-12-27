package app.soniva.net

import app.soniva.SonivaRuntime
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import java.io.File
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

object Http {
    lateinit var client: OkHttpClient
        private set
    lateinit var streamClient: OkHttpClient

    fun init(cacheDir: File, sslConfig: Pair<SSLSocketFactory, X509TrustManager>? = null) {
        val specs = listOf(
            ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS).tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2).build(),
            ConnectionSpec.COMPATIBLE_TLS,
            ConnectionSpec.CLEARTEXT,
        )
        val apiDisp = Dispatcher().apply { maxRequests = 48; maxRequestsPerHost = 10 }
        val streamDisp = Dispatcher().apply { maxRequests = 32; maxRequestsPerHost = 12 }
        val httpCacheDir = File(cacheDir, "http").apply { mkdirs() }
        client = OkHttpClient.Builder()
            .dispatcher(apiDisp)
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .connectionSpecs(specs)
            .apply { if (sslConfig != null) sslSocketFactory(sslConfig.first, sslConfig.second) }
            .cache(Cache(httpCacheDir, 20L * 1024 * 1024))
            .build()
        // Dedicated dispatcher + connection pool so image fetches never starve audio chunk startups
        streamClient = OkHttpClient.Builder()
            .dispatcher(streamDisp)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .connectionSpecs(specs)
            .apply { if (sslConfig != null) sslSocketFactory(sslConfig.first, sslConfig.second) }
            .build()
    }

    val desktopUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    val deviceInfo: String get() = SonivaRuntime.platform.deviceInfo
}
