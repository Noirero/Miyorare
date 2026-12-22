package org.koitharu.kotatsu.local.data.input

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Android 8 retains a native PDFium error across documents and threads. Only this isolated
 * process is retired after a parser failure. No source path or grant is transferred to it. */
class OreoPdfService : Service() {
	private var document: PdfRenderer? = null

	private val worker = object : IOreoPdfDocument.Stub() {
		override fun openDocument(input: ParcelFileDescriptor): Int {
			return try {
				document = PdfRenderer(input)
				requireNotNull(document).pageCount
			} catch (e: SecurityException) {
				input.close()
				PROTECTED
			} catch (e: Exception) {
				input.close()
				UNREADABLE
			}
		}

		override fun renderPage(index: Int, maxEdge: Int): Bitmap? = try {
			require(maxEdge in 1..2560)
			LocalPdfCache.renderNativePage(requireNotNull(document), index, maxEdge)
		} catch (e: Exception) {
			null
		}

		override fun closeDocument(): Boolean {
			val previous = document
			document = null
			return try {
				previous?.close()
				true
			} catch (e: Exception) {
				false
			}
		}

		override fun retire() {
			check(!Process.isApplicationUid(Process.myUid()))
			Process.killProcess(Process.myPid())
		}
	}

	override fun onBind(intent: Intent): IBinder = worker

	override fun onDestroy() {
		worker.closeDocument()
		super.onDestroy()
	}

	companion object {
		private const val PROTECTED = -1
		private const val UNREADABLE = -2
		private class DocumentFailure(val status: Int) : IOException()
		private val sessionLock = Any()

		internal fun <T> read(context: Context, descriptor: ParcelFileDescriptor, block: (LocalPdfCache.PageDocument) -> T): T =
			synchronized(sessionLock) {
				check(Looper.getMainLooper() != Looper.myLooper()) { "PDF source must be opened off the main thread" }
				val ready = CountDownLatch(1)
				val died = CountDownLatch(1)
				var binder: IBinder? = null
				val connection = object : ServiceConnection {
					override fun onServiceConnected(name: ComponentName, service: IBinder) {
						binder = service
						ready.countDown()
					}
					override fun onServiceDisconnected(name: ComponentName) {
						died.countDown()
						ready.countDown()
					}
					override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
				}
				if (!context.bindService(Intent(context, OreoPdfService::class.java), connection, Context.BIND_AUTO_CREATE)) {
					throw IOException("Cannot start the Android PDF renderer")
				}
				try {
					if (!ready.await(15, TimeUnit.SECONDS)) throw IOException("Android PDF renderer startup timed out")
					val remote = IOreoPdfDocument.Stub.asInterface(binder) ?: throw IOException("Android PDF renderer unavailable")
					val death = IBinder.DeathRecipient { died.countDown() }
					remote.asBinder().linkToDeath(death, 0)
					try {
						val count = remote.openDocument(descriptor)
						if (count < 0) throw DocumentFailure(count)
						try {
							block(object : LocalPdfCache.PageDocument {
								override val pageCount = count
								override fun render(index: Int, maxEdge: Int): Bitmap = remote.renderPage(index, maxEdge)
									?: throw DocumentFailure(UNREADABLE)
							})
						} finally {
							if (!remote.closeDocument()) throw DocumentFailure(UNREADABLE)
						}
					} catch (e: DocumentFailure) {
						// Wait until the failed native state is gone before the next book can bind.
						remote.retire()
						if (!died.await(5, TimeUnit.SECONDS)) throw IOException("Android PDF renderer recovery timed out", e)
						val message = if (e.status == PROTECTED) "This PDF uses password protection or unsupported security"
							else "This PDF is damaged or cannot be opened"
						throw IOException(message, e)
					} finally {
						if (remote.asBinder().isBinderAlive) remote.asBinder().unlinkToDeath(death, 0)
					}
				} catch (e: RemoteException) {
					throw IOException("Android could not read this PDF", e)
				} finally {
					context.unbindService(connection)
				}
			}
	}
}
