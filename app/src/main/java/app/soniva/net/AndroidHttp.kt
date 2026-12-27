package app.soniva.net

import android.content.Context
import android.os.Build
import android.util.Log
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Android TLS bootstrap for API 14-24 devices with outdated system CA stores. */
fun Http.init(ctx: Context) {
    val legacyTls = if (Build.VERSION.SDK_INT < 25) buildLegacyModernTls(ctx) else null
    init(ctx.cacheDir, legacyTls)
}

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
    Log.w("Http", "legacy TLS roots fallback", t)
    null
}
