package com.lagradost.cloudstream3.network

import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lagradost.cloudstream3.CloudStreamApp
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CloudflareKiller : Interceptor {
    companion object {
        const val TAG = "CloudflareKiller"
        private val ERROR_CODES = listOf(403, 503)
        private val CLOUDFLARE_SERVERS = listOf("cloudflare-nginx", "cloudflare")

        fun parseCookieMap(cookie: String): Map<String, String> {
            return cookie.split(";").associate {
                val split = it.split("=", limit = 2)
                (split.getOrNull(0)?.trim() ?: "") to (split.getOrNull(1)?.trim() ?: "")
            }.filter { it.key.isNotBlank() && it.value.isNotBlank() }
        }
    }

    val savedCookies: MutableMap<String, Map<String, String>> = mutableMapOf()

    fun getCookieHeaders(url: String): Headers {
        val host = runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault("")
        val cookies = savedCookies[host]?.takeIf { it.isNotEmpty() }
            ?: savedCookies[url]?.takeIf { it.isNotEmpty() }
            ?: runCatching {
                val raw = CookieManager.getInstance().getCookie(url)
                if (!raw.isNullOrBlank()) parseCookieMap(raw) else emptyMap()
            }.getOrDefault(emptyMap())
        if (cookies.isEmpty()) return Headers.Builder().build()
        return Headers.Builder()
            .add("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            .build()
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url.toString()
        val host = request.url.host

        // Attach cached cookies if available
        val existingHeaders = getCookieHeaders(url)
        val firstReq = if (existingHeaders.size > 0 && request.header("Cookie") == null) {
            request.newBuilder().headers(
                request.headers.newBuilder().addAll(existingHeaders).build()
            ).build()
        } else {
            request
        }

        val response = chain.proceed(firstReq)
        val server = response.header("Server")?.lowercase().orEmpty()
        if (response.code !in ERROR_CODES || CLOUDFLARE_SERVERS.none { it in server }) {
            return response
        }

        val ctx = CloudStreamApp.context ?: return response
        val latch = CountDownLatch(1)
        var resolvedCookie: String? = null

        Handler(Looper.getMainLooper()).post {
            runCatching {
                val wv = WebView(ctx)
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                val userAgent = request.header("User-Agent")
                if (!userAgent.isNullOrBlank()) {
                    wv.settings.userAgentString = userAgent
                }
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, pageUrl: String?) {
                        val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                        if (!cookie.isNullOrBlank() && cookie.contains("cf_clearance")) {
                            resolvedCookie = cookie
                            wv.destroy()
                            latch.countDown()
                        }
                    }
                }
                wv.loadUrl(url)
                Handler(Looper.getMainLooper()).postDelayed({
                    if (latch.count > 0) {
                        val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                        if (!cookie.isNullOrBlank()) resolvedCookie = cookie
                        runCatching { wv.destroy() }
                        latch.countDown()
                    }
                }, 4000L)
            }.onFailure {
                latch.countDown()
            }
        }

        latch.await(5, TimeUnit.SECONDS)
        val cookieStr = resolvedCookie ?: return response
        val parsed = parseCookieMap(cookieStr)
        if (parsed.isEmpty()) return response
        savedCookies[host] = parsed
        savedCookies[url] = parsed

        response.close()
        val retryReq = request.newBuilder()
            .header("Cookie", cookieStr)
            .build()
        return chain.proceed(retryReq)
    }
}
