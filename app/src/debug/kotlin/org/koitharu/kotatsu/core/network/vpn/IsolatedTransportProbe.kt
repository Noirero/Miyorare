package org.koitharu.kotatsu.core.network.vpn

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.Parcel
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.net.InetAddress

/** Test only. Check the kernel's permission decision in a disposable isolated UID. */
class IsolatedTransportProbe : Service() {
	override fun onBind(intent: Intent): Binder? {
		if (packageName != "org.noirero.miyorare.debug" ||
			Build.HARDWARE !in setOf("ranchu", "goldfish") || Process.isApplicationUid(Process.myUid())
		) return null
		return object : Binder() {
			override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
				if (code != FIRST_CALL_TRANSACTION || reply == null) return super.onTransact(code, data, reply, flags)
				val port = data.readInt()
				check(port in 1..65535)
				val errno = try {
					val fd = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_STREAM, 0)
					try {
						Os.connect(fd, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port)
						0
					} finally {
						Os.close(fd)
					}
				} catch (error: ErrnoException) {
					error.errno
				}
				reply.writeInt(Process.myUid())
				reply.writeInt(Process.myPid())
				reply.writeInt(errno)
				return true
			}
		}
	}
}
