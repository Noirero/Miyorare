package org.koitharu.kotatsu.scrobbling.discord

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R

internal const val RPC_SERVICE = "com.discord.socialsdk.rpc.IDiscordRpcService"
private const val RPC_CALLBACK = "com.discord.socialsdk.rpc.IDiscordRpcCallback"
private const val RPC_CONNECTION = "com.discord.socialsdk.rpc.IDiscordRpcConnection"

// A stuck transaction cannot be interrupted. Bound concurrency across reconnects too.
internal val discordBinderIo = Dispatchers.IO.limitedParallelism(4)

@Suppress("DEPRECATION")
internal fun Context.discordProviders(): List<DiscordProvider> =
	packageManager.queryIntentServices(Intent(RPC_SERVICE), 0)
		.mapNotNull { it.serviceInfo }
		.filter { it.exported && it.enabled }
		.map {
			val app = it.applicationInfo
			val label = runCatching { app.loadLabel(packageManager).toString().lineSequence().first().trim() }
				.getOrNull().orEmpty().take(60).ifBlank { it.packageName }
			DiscordProvider(it.packageName, it.name, app.uid, label)
		}
		.sortedBy { it.packageName }
		.distinctBy { it.packageName }

internal class DiscordCallback(
	private val uid: Int,
	private val onFrame: (String) -> Unit,
	private val onClose: (Int) -> Unit,
) : Binder() {
	init {
		attachInterface(null, RPC_CALLBACK)
	}

	override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
		if (code == INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags)
		if (getCallingUid() != uid) return false
		data.enforceInterface(RPC_CALLBACK)
		when (code) {
			FIRST_CALL_TRANSACTION -> onFrame(data.readString() ?: return false)
			FIRST_CALL_TRANSACTION + 1 -> {
				val reasonCode = data.readInt()
				data.readString() // Discard the remote reason; only coarse codes leave this boundary.
				onClose(reasonCode)
			}
			else -> return false
		}
		reply?.writeNoException()
		return true
	}
}

private inline fun <T> IBinder.call(
	descriptor: String,
	code: Int,
	write: Parcel.() -> Unit,
	read: Parcel.() -> T,
): T {
	val data = Parcel.obtain()
	val reply = Parcel.obtain()
	try {
		data.writeInterfaceToken(descriptor)
		data.write()
		check(transact(code, data, reply, 0))
		if (reply.dataAvail() > 0) reply.readException()
		return reply.read()
	} finally {
		reply.recycle()
		data.recycle()
	}
}

internal fun IBinder.openDiscordConnection(applicationId: Long, callback: IBinder): IBinder =
	call(RPC_SERVICE, IBinder.FIRST_CALL_TRANSACTION, {
		writeLong(applicationId)
		writeString("1")
		writeStrongBinder(callback)
	}, { checkNotNull(readStrongBinder()) })

internal fun IBinder.sendDiscordFrame(frame: String) =
	call(RPC_CONNECTION, IBinder.FIRST_CALL_TRANSACTION, { writeString(frame) }, {})

internal fun IBinder.closeDiscordConnection() =
	call(RPC_CONNECTION, IBinder.FIRST_CALL_TRANSACTION + 1, {}, {})

internal class DiscordBinding(
	private val context: Context,
	private val scope: CoroutineScope,
	private val provider: DiscordProvider,
	private val listener: DiscordLink.Listener,
) : DiscordLink, ServiceConnection {
	private val component = ComponentName(provider.packageName, provider.serviceName)
	@Volatile private var connection: IBinder? = null
	private var opening: Job? = null
	private var closed = false

	override fun bind(): Boolean = context.bindService(
		Intent(RPC_SERVICE).setComponent(component), this, Context.BIND_AUTO_CREATE,
	)

	override fun onServiceConnected(name: ComponentName, service: IBinder) {
		scope.launch {
			if (closed || name != component || opening != null) return@launch
			val callback = DiscordCallback(provider.uid, listener::frame, listener::closed)
			// A synchronous remote open must not block the READY deadline or an unbind.
			opening = scope.launch(discordBinderIo) {
				val remote = runCatching {
					service.openDiscordConnection(context.getString(R.string.discord_app_id).toLong(), callback)
				}.getOrNull()
				scope.launch {
					when {
						remote == null -> listener.closed(0)
						closed || connection != null -> scope.launch(discordBinderIo) {
							runCatching { remote.closeDiscordConnection() }
						}
						else -> {
							connection = remote
							listener.opened()
						}
					}
				}
			}
		}
	}

	override fun onServiceDisconnected(name: ComponentName) = listener.closed(0)
	override fun onBindingDied(name: ComponentName) = listener.closed(0)
	override fun onNullBinding(name: ComponentName) = listener.closed(0)

	override fun send(frame: String) = checkNotNull(connection).sendDiscordFrame(frame)

	override fun ping() = connection?.pingBinder() == true

	override fun unbind() {
		closed = true
		opening?.cancel()
		context.unbindService(this)
	}

	override fun close() {
		val remote = connection
		connection = null
		remote?.closeDiscordConnection()
	}
}
