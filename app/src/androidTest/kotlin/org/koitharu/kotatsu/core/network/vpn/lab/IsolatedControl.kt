package org.koitharu.kotatsu.core.network.vpn.lab

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.system.OsConstants
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Never terminate the instrumentation process. Observe the isolated worker's Binder death. */
internal fun verifyIsolation(context: Context) {
	check(Build.VERSION.SDK_INT == 35 && Build.HARDWARE in setOf("ranchu", "goldfish"))
	val pm = context.packageManager
	val name = ComponentName(context, "org.koitharu.kotatsu.core.network.vpn.IsolatedTransportProbe")
	val original = pm.getComponentEnabledSetting(name)
	check(original == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
	val main = Process.myPid()
	val local = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
	ServerSocket(0, 2, local).use { server ->
		server.soTimeout = 3000
		// The listener really is reachable from this UID before and after the worker exits.
		fun positive() {
			Socket(local, server.localPort).use { server.accept().close() }
		}
		positive()
		pm.setComponentEnabledSetting(name, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
		try {
			val previous = mutableSetOf<Int>()
			repeat(2) { index ->
				val ready = CompletableFuture<IBinder>()
				val dead = CountDownLatch(1)
				val connection = object : ServiceConnection {
					override fun onServiceConnected(name: ComponentName, service: IBinder) { ready.complete(service) }
					override fun onServiceDisconnected(name: ComponentName) = Unit
				}
				val start = SystemClock.elapsedRealtime()
				check(context.bindIsolatedService(Intent().setComponent(name), Context.BIND_AUTO_CREATE,
					"vpnProbe$index", context.mainExecutor, connection))
				try {
					val binder = ready.get(15, TimeUnit.SECONDS)
					binder.linkToDeath({ dead.countDown() }, 0)
					val input = Parcel.obtain()
					val reply = Parcel.obtain()
					try {
						input.writeInt(server.localPort)
						check(binder.transact(IBinder.FIRST_CALL_TRANSACTION, input, reply, 0))
						check(reply.readInt() != Process.myUid())
						val pid = reply.readInt()
						check(pid != main && previous.add(pid))
						val errno = reply.readInt()
						check(errno == OsConstants.EACCES || errno == OsConstants.EPERM) { "Unexpected socket outcome $errno" }
						evidence("isolated worker $index socket permission denied in ${SystemClock.elapsedRealtime() - start} ms")
					} finally {
						input.recycle()
						reply.recycle()
					}
				} finally {
					context.unbindService(connection)
				}
				check(dead.await(15, TimeUnit.SECONDS)) { "No Binder death after unbinding isolated service" }
				check(Process.myPid() == main)
				evidence("isolated worker $index died, instrumentation survived, elapsed=${SystemClock.elapsedRealtime() - start} ms")
			}
			positive()
		} finally {
			pm.setComponentEnabledSetting(name, original, PackageManager.DONT_KILL_APP)
		}
	}
}
