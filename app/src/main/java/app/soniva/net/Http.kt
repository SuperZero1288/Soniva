package app.soniva.net

import android.content.Context
import android.os.Build
import android.util.Log
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

object Http {
    private const val TAG = "Http"
    lateinit var client: OkHttpClient
        private set
    lateinit var streamClient: OkHttpClient
        internal set

    fun init(ctx: Context) {
        val specs = listOf(
            ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS).tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2).build(),
            ConnectionSpec.COMPATIBLE_TLS,
            ConnectionSpec.CLEARTEXT
        )
        val legacyTls = if (Build.VERSION.SDK_INT < 25) buildLegacyModernTls(ctx) else null
        val apiDisp = Dispatcher().apply { maxRequests = 48; maxRequestsPerHost = 10 }
        val streamDisp = Dispatcher().apply { maxRequests = 32; maxRequestsPerHost = 12 }
        client = OkHttpClient.Builder()
            .dispatcher(apiDisp)
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .connectionSpecs(specs)
            .apply { if (legacyTls != null) sslSocketFactory(legacyTls.first, legacyTls.second) }
            .cache(Cache(File(ctx.cacheDir, "http"), 20L * 1024 * 1024))
            .build()
        // Dedicated dispatcher + connection pool so image fetches never starve audio chunk startups
        streamClient = OkHttpClient.Builder()
            .dispatcher(streamDisp)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .connectionSpecs(specs)
            .apply { if (legacyTls != null) sslSocketFactory(legacyTls.first, legacyTls.second) }
            .build()
    }

    /**
     * Supplements Android 4.0–7.0's outdated system CA store with official modern Root CAs
     * (ISRG Root X1/X2, GTS Root R1/R4, GlobalSign ECC R4, DigiCert G2) while preserving full X.509 verification.
     */
    private fun buildLegacyModernTls(ctx: Context): Pair<SSLSocketFactory, X509TrustManager>? = try {
        val alg = TrustManagerFactory.getDefaultAlgorithm()
        val sysTmf = TrustManagerFactory.getInstance(alg).apply { init(null as KeyStore?) }
        val sysTm = sysTmf.trustManagers.filterIsInstance<X509TrustManager>().first()

        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        val cf = CertificateFactory.getInstance("X.509")
        ctx.assets.open("certs/modern_roots.pem").use { inp ->
            cf.generateCertificates(inp).forEachIndexed { idx, cert ->
                ks.setCertificateEntry("modern_$idx", cert)
            }
        }
        val extraTmf = TrustManagerFactory.getInstance(alg).apply { init(ks) }
        val extraTm = extraTmf.trustManagers.filterIsInstance<X509TrustManager>().first()

        val composite = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                sysTm.checkClientTrusted(chain, authType)
            }
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                try {
                    sysTm.checkServerTrusted(chain, authType)
                } catch (e: CertificateException) {
                    extraTm.checkServerTrusted(chain, authType)
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> =
                sysTm.acceptedIssuers + extraTm.acceptedIssuers
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(composite), null) }
        ssl.socketFactory to composite
    } catch (t: Throwable) {
        Log.w(TAG, "legacy TLS roots fallback", t)
        null
    }

    val desktopUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    val deviceInfo get() = "Android ${Build.VERSION.RELEASE}; ${Build.MODEL}"
}
