package org.koitharu.kotatsu.core.network.vpn.lab

import android.content.Context
import android.net.Network
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.network.CurlLoggingInterceptor
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.scrobbling.common.data.awaitTrackerDetails
import org.koitharu.kotatsu.scrobbling.common.data.trackerDetailsClient
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.TimeUnit

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface LabClients {
	@BaseHttpClient fun base(): OkHttpClient
	@MangaHttpClient fun manga(): OkHttpClient
	fun images(): ImageLoader
}

/**
 * Transport probes, not real accounts, packs, remote downloads or a claim about all their callers.
 * Use the app's base and manga clients, tracker transport and Coil. The independent client is a
 * control for extensions with their own networking. The download exercises a Range request only.
 */
internal class RouteProbes(private val context: Context, private val report: (String) -> Unit) {
	private val clients = EntryPointAccessors.fromApplication(context, LabClients::class.java)
	private val webViews = mutableListOf<WebView>()

	fun stopWeb() {
		webViews.forEach { it.stopLoading(); it.destroy() }
		webViews.clear()
	}

	private fun web(): WebView = WebView(context).also {
		webViews.add(it)
		it.settings.cacheMode = WebSettings.LOAD_NO_CACHE
		it.settings.allowFileAccess = false
		it.settings.allowContentAccess = false
		it.webViewClient = WebViewClient()
	}

	suspend fun run(phase: String, network: Network?, socketPin: Boolean, isolatedDns: Boolean) = coroutineScope {
		// Load independent pages so blocking the top-level URL cannot hide a subresource bypass.
		web().loadUrl(Probe.WEB.url(phase))
		web().loadDataWithBaseURL(
			Probe.WEB.url(phase),
			"<img src='${Probe.IMAGE.url(phase)}'><iframe src='${Probe.REDIRECT.url(phase)}'></iframe>",
			"text/html", "utf-8", null,
		)
		for (probe in Probe.entries) {
			if (probe in setOf(Probe.WEB, Probe.IMAGE, Probe.REDIRECT, Probe.TARGET)) continue
			if (probe == Probe.IPV6 && network == null) continue
			if (probe == Probe.DNS && !isolatedDns) continue
			launch(Dispatchers.IO) {
				val result = try {
					when (probe) {
						Probe.IPV4 -> Socket().use {
							if (socketPin) checkNotNull(network).bindSocket(it)
							it.connect(InetSocketAddress("10.0.2.2", probe.port), 1800)
							"connected"
						}
						// IPv6 has no host-side direct control. DNS needs the separate isolated observer.
						Probe.IPV6 -> checkNotNull(network).socketFactory.createSocket().use {
							it.connect(InetSocketAddress("2001:db8::2", probe.port), 1800)
							"connected"
						}
						Probe.DNS -> {
							val query = "miyo-${phase.replace('/', '-')}-${System.nanoTime().toULong()}.test."
							if (socketPin) checkNotNull(network).getAllByName(query) else InetAddress.getAllByName(query)
							"resolved"
						}
						Probe.COIL -> {
							val request = ImageRequest.Builder(context).data(probe.url(phase))
								.size(16, 16).memoryCachePolicy(CachePolicy.DISABLED)
								.diskCachePolicy(CachePolicy.DISABLED).build()
							val response = withTimeoutOrNull(3500) { clients.images().execute(request) }
							if (response is SuccessResult) "decoded" else "no image"
						}
						else -> http(probe, phase, network.takeIf { socketPin })
					}
				} catch (cancelled: CancellationException) {
					throw cancelled
				} catch (error: Exception) {
					error.javaClass.simpleName
				}
				report("${probe.name} $result")
			}
		}
		delay(4000)
		stopWeb()
	}

	private suspend fun http(probe: Probe, phase: String, pin: Network?): String {
		val transport = when (probe) {
			Probe.MANGA, Probe.DOWNLOAD -> clients.manga()
			Probe.TRACKER -> trackerDetailsClient(clients.base())
			Probe.UPDATE -> clients.base()
			Probe.INDEPENDENT, Probe.PACK -> OkHttpClient()
			else -> error("No HTTP transport for $probe")
		}
		val client = transport.newBuilder().apply {
			// Fresh sockets, never old pooled connections or proxy credentials.
			interceptors().removeAll { it is CurlLoggingInterceptor }
			proxy(Proxy.NO_PROXY)
			proxyAuthenticator(Authenticator.NONE)
			authenticator(Authenticator.NONE)
			cookieJar(CookieJar.NO_COOKIES)
			cache(null)
			connectionPool(ConnectionPool())
			followRedirects(false)
			retryOnConnectionFailure(false)
			callTimeout(2500, TimeUnit.MILLISECONDS)
			if (pin != null) {
				socketFactory(pin.socketFactory)
				dns { host -> pin.getAllByName(host).toList() }
			}
		}.build()
		val request = Request.Builder().url(probe.url(phase)).apply {
			if (probe == Probe.DOWNLOAD) header("Range", "bytes=1-")
		}.build()
		return client.newCall(request).awaitTrackerDetails { "HTTP ${it.code}" }
	}
}
