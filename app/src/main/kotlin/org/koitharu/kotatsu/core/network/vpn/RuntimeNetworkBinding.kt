package org.koitharu.kotatsu.core.network.vpn

import android.webkit.WebView
import java.net.InetAddress
import java.net.ProxySelector
import java.util.function.BooleanSupplier
import java.util.function.Consumer
import java.util.function.Function
import javax.net.SocketFactory

/** Protocol v1 remains valid for data. Only an explicit v2 capability can attest to quiescence. */
internal class RuntimeNetworkBinding private constructor(private val port: Any?) : NetworkParticipant {
	private val cancel = port?.javaClass?.getMethod("interrupt")
	private val quiescent = port?.javaClass?.getMethod("idle")
	override val controlled get() = port != null

	override fun interrupt() { cancel?.invoke(port) }
	override fun idle() = quiescent?.invoke(port) == true

	companion object {
		fun attach(
			entry: Any,
			network: VpnDispatch,
			watch: Consumer<WebView>,
		): RuntimeNetworkBinding {
			val method = entry.javaClass.methods.firstOrNull { it.name == "networkControlV2" && it.parameterCount == 0 }
			val port = method?.let { checkNotNull(it.invoke(entry)) }
			val binding = RuntimeNetworkBinding(port)
			// If the capability exists but cannot be installed, reject this candidate through the
			// existing activation/rollback path. Never downgrade a malformed v2 to legacy.
			if (port != null) {
				port.javaClass.getMethod(
					"attach", SocketFactory::class.java, Function::class.java, ProxySelector::class.java,
					BooleanSupplier::class.java, Consumer::class.java,
				).invoke(
					port, network.socketFactory(), Function<String, List<InetAddress>> { network.resolve(it) },
					network.selector(ProxySelector.getDefault()), BooleanSupplier { network.allowed }, watch,
				)
			}
			network.register(binding)
			return binding
		}
	}
}
