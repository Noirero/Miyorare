package org.miyorare.kotatsu.runtime.network

import android.webkit.WebView
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.ProxySelector
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Function
import javax.net.SocketFactory

/**
 * Optional capability on top of data protocol v1. Only platform types cross the loader boundary.
 * An older host never attaches and keeps the pack's original network behaviour.
 */
class RuntimeNetworkControl(private val cookies: CookieJar) {
	@Volatile private var access: BooleanSupplier? = null
	private var observe: Consumer<WebView>? = null
	private val builder = OkHttpClient.Builder().cookieJar(cookies)
	private val configured = lazy(this) { builder.build() }
	val client: OkHttpClient by configured

	@Synchronized
	fun attach(
		factory: SocketFactory,
		dns: Function<String, List<InetAddress>>,
		proxy: ProxySelector,
		allowed: BooleanSupplier,
		watch: Consumer<WebView>,
	) {
		check(access == null && !configured.isInitialized())
		access = allowed
		observe = watch
		builder.socketFactory(factory).dns { dns.apply(it) }.proxySelector(proxy)
			.addInterceptor { chain ->
				requireAccess()
				val response = chain.proceed(chain.request())
				if (!allowed.asBoolean) {
					response.close()
					throw IOException("Network transfer paused")
				}
				response
			}
			.addNetworkInterceptor { chain ->
				requireAccess()
				chain.proceed(chain.request())
			}
	}

	private fun requireAccess() {
		if (access?.asBoolean == false) throw IOException("Network transfer paused")
	}

	fun track(view: WebView) { observe?.accept(view) }

	fun interrupt() {
		client.dispatcher.cancelAll()
		client.connectionPool.evictAll()
	}

	fun idle(): Boolean {
		if (client.dispatcher.runningCallsCount() != 0 || client.dispatcher.queuedCallsCount() != 0) return false
		client.connectionPool.evictAll()
		return client.connectionPool.connectionCount() == 0
	}
}
