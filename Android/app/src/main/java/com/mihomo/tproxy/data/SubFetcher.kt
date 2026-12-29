package com.mihomo.tproxy.data

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

data class SubResult(
    val content: String,
    val upload: Long = 0,
    val download: Long = 0,
    val total: Long = 0,
    val expire: Long = 0,
    val title: String = ""
)

object SubFetcher {
    private const val MAX_RESPONSE_BYTES = 24 * 1024 * 1024

    private const val UA = "clash-verge/v2.0.3"

    /** Accepts any server certificate. Only used when the user opts in (self-signed / intranet). */
    private val insecureSocketFactory: SSLSocketFactory by lazy {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }), SecureRandom())
        ctx.socketFactory
    }

    private val insecureHostnameVerifier = HostnameVerifier { _, _ -> true }

    private fun httpUrl(base: URL?, address: String): URL {
        val value = address.trim()
        val errorMessage = if (base == null) "请使用 HTTP 或 HTTPS 订阅地址" else "重定向协议或地址无效"
        require(value.isNotEmpty() && value.none { it.isISOControl() }) { errorMessage }
        val target = runCatching { URL(base, value) }.getOrNull()
        require(target != null && target.protocol in setOf("http", "https") &&
            target.host.isNotBlank() && target.host.none { it.isWhitespace() }) { errorMessage }
        return target
    }

    fun fetch(
        url: String,
        timeoutMs: Int = 20000,
        insecure: Boolean = false,
        maxBytes: Int = MAX_RESPONSE_BYTES
    ): SubResult {
        require(maxBytes in 1..MAX_RESPONSE_BYTES)
        var current = httpUrl(null, url)
        var redirects = 0
        while (redirects < 6) {
            val c = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "*/*")
                if (insecure && this is HttpsURLConnection) {
                    sslSocketFactory = insecureSocketFactory
                    hostnameVerifier = insecureHostnameVerifier
                }
            }
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: error("重定向地址缺失")
                    current = httpUrl(current, loc)
                    redirects++
                    continue
                }
                if (code !in 200..299) error("HTTP " + code)
                val info = c.getHeaderField("subscription-userinfo") ?: c.getHeaderField("Subscription-Userinfo") ?: ""
                val rawTitle = c.getHeaderField("content-disposition")?.let { cd ->
                    Regex("""filename\*?=(?:UTF-8''|")?([^";]+)""").find(cd)?.groupValues?.get(1)
                } ?: ""
                val title = runCatching { java.net.URLDecoder.decode(rawTitle, "UTF-8") }.getOrDefault(rawTitle)
                // 同时检查响应头和实际读取量，覆盖分块传输及透明解压。
                val tooLarge = "订阅内容超过大小限制（24 MiB），已停止下载"
                val declaredSize = c.contentLengthLong
                require(declaredSize <= maxBytes) { tooLarge }
                val text = c.inputStream.use { input ->
                    val out = ByteArrayOutputStream(if (declaredSize > 0) declaredSize.toInt() else 16 * 1024)
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(out.size() + count <= maxBytes) { tooLarge }
                        out.write(buffer, 0, count)
                    }
                    check(declaredSize < 0 || out.size().toLong() == declaredSize) { "订阅下载不完整，请重试" }
                    out.toString("UTF-8")
                }
                var up = 0L; var down = 0L; var total = 0L; var expire = 0L
                info.split(";").forEach { kv ->
                    val k = kv.substringBefore("=").trim().lowercase()
                    val v = kv.substringAfter("=", "0").trim().toLongOrNull() ?: 0L
                    when (k) {
                        "upload" -> up = v
                        "download" -> down = v
                        "total" -> total = v
                        "expire" -> expire = v
                    }
                }
                return SubResult(text, up, down, total, expire, title)
            } finally {
                runCatching { c.disconnect() }
            }
        }
        error("重定向次数过多")
    }
}
