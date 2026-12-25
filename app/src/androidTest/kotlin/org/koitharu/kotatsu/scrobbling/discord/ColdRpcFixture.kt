package org.koitharu.kotatsu.scrobbling.discord

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import org.json.JSONObject

/** Runs in the test APK's own process. Only synthetic test frames are accepted. */
class ColdRpcFixture : Service() {
	override fun onBind(intent: Intent): IBinder = object : Binder() {
		override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
			if (code != 1) return false
			if (packageManager.checkSignatures(Binder.getCallingUid(), Process.myUid()) != PackageManager.SIGNATURE_MATCH) {
				return false
			}
			data.enforceInterface("com.discord.socialsdk.rpc.IDiscordRpcService")
			if (data.readLong() != 1444242650067894303L || data.readString() != "1") return false
			val callback = data.readStrongBinder() ?: return false
			deliver(callback, """{"evt":"READY"}""")
			checkNotNull(reply).writeNoException()
			reply.writeStrongBinder(connection(callback))
			return true
		}
	}

	private fun connection(callback: IBinder) = object : Binder() {
		override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
			data.enforceInterface("com.discord.socialsdk.rpc.IDiscordRpcConnection")
			if (code == 1) {
				val frame = JSONObject(data.readString() ?: return false)
				val activity = frame.getJSONObject("args").optJSONObject("activity")
				if (activity != null) {
					if (frame.getString("cmd") != "SET_ACTIVITY" || activity.getString("details") != "Sample") return false
					val nonce = frame.getString("nonce")
					deliver(callback, JSONObject().put("cmd", "SET_ACTIVITY").put("nonce", nonce)
						.put("data", JSONObject()).toString())
				}
			} else if (code != 2) return false
			reply?.writeNoException()
			return true
		}
	}

	private fun deliver(callback: IBinder, message: String) {
		val parcel = Parcel.obtain()
		try {
			parcel.writeInterfaceToken("com.discord.socialsdk.rpc.IDiscordRpcCallback")
			parcel.writeString(message)
			callback.transact(1, parcel, null, IBinder.FLAG_ONEWAY)
		} finally {
			parcel.recycle()
		}
	}
}
