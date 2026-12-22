package org.koitharu.kotatsu.core.network.vpn

import android.net.Network
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Process owner. The PDF service has an isolated UID and does not initialize networking. */
internal object VpnNetwork {
	val gate = VpnDispatch()
	val policy by lazy { VpnSessionPolicy(CoroutineScope(SupervisorJob() + Dispatchers.Main), network = gate) }
	val pages by lazy { VpnPages(gate) }

	// Called at the host OkHttp dispatch boundary, including clients built independently
	// by extensions. Do not change the original client, its credentials, TLS or cookies.
	@JvmStatic fun controlled(client: OkHttpClient): OkHttpClient = gate.manage(client)
}

internal fun Network.asVpnRoute(live: () -> Boolean) =
	VpnRoute(socketFactory, { getAllByName(it).toList() }, live)

/** WebView has no dispatcher or pool API. Only touch live views on the UI thread. */
internal class VpnPages(private val network: VpnDispatch) : NetworkParticipant {
	private val views = WeakHashMap<WebView, Boolean>()
	private val pending = AtomicInteger()
	private val main by lazy { Handler(Looper.getMainLooper()) }

	init { network.register(this) }

	fun track(view: WebView) {
		if (!views.containsKey(view)) views[view] = view.settings.blockNetworkLoads
		if (!network.allowed) stop(view)
	}

	fun forget(view: WebView) { views.remove(view) }

	private fun stop(view: WebView) {
		view.settings.blockNetworkLoads = true
		view.stopLoading()
	}

	private fun onMain(block: () -> Unit) {
		if (Looper.getMainLooper() == Looper.myLooper()) return block()
		pending.incrementAndGet()
		main.post {
			try { block() } finally { pending.decrementAndGet() }
		}
	}

	override fun interrupt() = onMain {
		for (view in views.liveKeys()) stop(view)
	}

	override fun resume() = onMain {
		for (view in views.liveKeys()) {
			if (!network.allowed) break
			val blocked = views[view] ?: continue
			view.settings.blockNetworkLoads = blocked
		}
	}

	override fun idle() = pending.get() == 0
}
