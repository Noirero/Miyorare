package org.koitharu.kotatsu.scrobbling.discord

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiscordBinderTest {
	private lateinit var events: MutableList<String>
	private lateinit var callback: IBinder

	@Before
	fun setUp() {
		events = mutableListOf()
		callback = callbackFor(Process.myUid())
	}

	private fun callbackFor(uid: Int) = DiscordCallback(uid, { events.add(it) }, { events.add("close:$it") })

	private fun deliver(code: Int, write: Parcel.() -> Unit): Boolean {
		val data = Parcel.obtain()
		val reply = Parcel.obtain()
		try {
			data.writeInterfaceToken("com.discord.socialsdk.rpc.IDiscordRpcCallback")
			data.write()
			val accepted = callback.transact(code, data, reply, 0)
			if (accepted) reply.readException()
			return accepted
		} finally {
			reply.recycle()
			data.recycle()
		}
	}

	@Test
	fun openMessageSendAndCloseUseTheServiceContract() {
		val connection = object : Binder() {
			override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
				data.enforceInterface("com.discord.socialsdk.rpc.IDiscordRpcConnection")
				when (code) {
					1 -> events.add("send:${data.readString()}")
					2 -> events.add("disconnect")
					else -> return false
				}
				assertEquals(0, data.dataAvail())
				checkNotNull(reply).writeNoException()
				return true
			}
		}
		val service = object : Binder() {
			override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
				assertEquals(1, code)
				data.enforceInterface("com.discord.socialsdk.rpc.IDiscordRpcService")
				assertEquals(1444242650067894303L, data.readLong())
				assertEquals("1", data.readString())
				assertEquals(callback, data.readStrongBinder())
				assertEquals(0, data.dataAvail())
				events.add("open")
				checkNotNull(reply).writeNoException()
				reply.writeStrongBinder(connection)
				return true
			}
		}
		val remote = service.openDiscordConnection(1444242650067894303L, callback)
		assertTrue(deliver(1) { writeString("READY") })
		remote.sendDiscordFrame("frame")
		remote.closeDiscordConnection()
		assertTrue(deliver(2) { writeInt(1000); writeString("ignored") })
		assertEquals(listOf("open", "READY", "send:frame", "disconnect", "close:1000"), events)
	}

	@Test
	fun anotherUidCannotSignalReadyOrClose() {
		callback = callbackFor(Process.myUid() + 1)
		assertFalse(deliver(1) { writeString("READY") })
		assertFalse(deliver(2) { writeInt(4006); writeString("ignored") })
		assertTrue(events.isEmpty())
	}
}
