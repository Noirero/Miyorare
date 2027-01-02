package org.koitharu.kotatsu.reader.ui.ocr

import android.app.Dialog
import android.content.Context
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.MenuProvider
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.davemorrissey.labs.subscaleview.ImageSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelAiProtocol
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelAiTranslationEngine
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSecrets
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationResultCache
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSemanticCache
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSettings
import org.koitharu.kotatsu.reader.ui.epub.translation.allowedForTranslation
import org.koitharu.kotatsu.reader.ui.epub.translation.hasRequiredModel
import org.koitharu.kotatsu.reader.ui.epub.translation.novelTranslationDigest
import org.koitharu.kotatsu.reader.ui.epub.translation.translationFeedback
import org.koitharu.kotatsu.reader.ui.epub.translation.validatedBase
import org.koitharu.kotatsu.reader.ui.pager.standard.PageHolder
import java.io.File

internal class OcrMenu(
	private val host: Context,
	private val owner: LifecycleOwner,
	private val current: () -> PageHolder?,
	private val privateSpace: () -> Boolean,
	private val privateAccess: () -> PrivateFavouritesSession.Access,
) : MenuProvider, DefaultLifecycleObserver {
	private var active: Session? = null
	private var dialog: Dialog? = null
	private var job: Job? = null
	private var privateCache: PrivateOcrCache? = null
	private var revocation: Job? = null
	private val normal by lazy { caches.getOrPut(host.noBackupFilesDir) { normalOcrCache(host.noBackupFilesDir) } }

	init {
		owner.lifecycle.addObserver(this)
		owner.lifecycleScope.launch { removeOldPrivateResults(host.noBackupFilesDir) }
	}

	override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
		menu.add(Menu.NONE, R.id.action_manga_ocr, Menu.NONE, R.string.ocr_off)
	}

	override fun onPrepareMenu(menu: Menu) {
		menu.findItem(R.id.action_manga_ocr)?.apply {
			isVisible = current() != null
			setTitle(if (active?.layer != null) R.string.ocr_on else R.string.ocr_off)
		}
	}

	override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
		if (menuItem.itemId != R.id.action_manga_ocr) return false
		val holder = current() ?: return true
		if (!PageRecognition.supported) {
			message(R.string.ocr_unsupported_abi)
			return true
		}
		val session = active
		if (session != null && session.valid()) {
			session.options()
		} else {
			stop()
			val state = holder.shownForOcr()
			val uri = (state?.source as? ImageSource.Uri)?.uri
			if (state == null || uri == null) {
				message(R.string.ocr_unavailable)
				return true
			}
			val view = holder.ocrView
			val page = PageImage(uri, view.sWidth, view.sHeight, state.crop.left, state.crop.top)
			val isPrivate = privateSpace()
			val data = holder.boundData ?: return true
			val memory = if (isPrivate) unlockedCache() ?: return true else null
			val fresh = Session(holder, page, memory) {
				current() === holder && holder.boundData === data && holder.shownForOcr() === state &&
					view.isAttachedToWindow && isPrivate == privateSpace() && memory?.isOpen() != false
			}
			active = fresh
			fresh.options()
		}
		return true
	}

	private fun unlockedCache(): PrivateOcrCache? {
		privateCache?.takeIf { it.isOpen() }?.let { return it }
		val access = privateAccess()
		if (!access.isValid()) return null
		val cache = PrivateOcrCache(access::isValid)
		privateCache = cache
		revocation?.cancel()
		revocation = owner.lifecycleScope.launch {
			cache.watch(access)
			if (active?.memory === cache) stop()
		}
		return cache
	}

	override fun onPause(owner: LifecycleOwner) {
		privateCache?.close()
		privateCache = null
		revocation?.cancel()
		revocation = null
		stop()
	}

	private fun stop() {
		job?.cancel()
		job = null
		dialog?.dismiss()
		dialog = null
		active?.close()
		active = null
	}

	private fun message(id: Int) = panel(host.getString(id), android.R.string.ok to ::stop)

	private fun panel(text: String, vararg actions: Pair<Int, () -> Unit>) {
		dialog?.dismiss()
		val colors = OcrColors(host, privateSpace())
		val window = Dialog(host)
		window.requestWindowFeature(Window.FEATURE_NO_TITLE)
		window.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
		val column = LinearLayout(host).apply {
			orientation = LinearLayout.VERTICAL
			val gap = (16 * resources.displayMetrics.density).toInt()
			setPadding(gap, gap, gap, gap)
			setBackgroundColor(colors.surface)
			addView(TextView(host).apply {
				this.text = text
				textSize = 16f
				setTextColor(colors.ink)
				importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
				isSaveEnabled = false
			})
		}
		for ((id, action) in actions) {
			column.addView(Button(host).apply {
				setText(id)
				isAllCaps = false
				setTextColor(colors.onAccent)
				backgroundTintList = android.content.res.ColorStateList.valueOf(colors.accent)
				setOnClickListener {
					window.dismiss()
					if (active?.valid() == false) stop() else action()
				}
			}, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
		}
		window.setContentView(ScrollView(host).apply { addView(column) })
		window.setOnCancelListener { stop() }
		dialog = window
		window.show()
	}

	private inner class Session(
		val holder: PageHolder, val page: PageImage, val memory: PrivateOcrCache?, val valid: () -> Boolean,
	) : ViewTreeObserver.OnPreDrawListener {
		private val view = holder.ocrView
		private val observer = view.viewTreeObserver
		private val isPrivate = memory != null
		private val cache: NovelTranslationResultCache get() = memory ?: normal
		private var blocks = emptyList<Block>()
		private var script = Script.ENGLISH
		private var translated = false
		var layer: OcrLayer? = null
			private set

		init {
			observer.addOnPreDrawListener(this)
		}

		override fun onPreDraw(): Boolean {
			if (!valid() && active === this) stop()
			return true
		}

		fun close() {
			if (observer.isAlive) observer.removeOnPreDrawListener(this)
			layer?.let { view.overlay.remove(it) }
			layer = null
			blocks = emptyList()
		}

		fun options() {
			if (blocks.isEmpty()) {
				panel(host.getString(R.string.ocr_choose),
					R.string.ocr_vertical to { start(Script.VERTICAL) },
					R.string.ocr_horizontal to { start(Script.JAPANESE) },
					R.string.ocr_latin to { start(Script.ENGLISH) },
					R.string.ocr_clear to ::clear,
					android.R.string.cancel to ::stop)
			} else {
				val text = blocks.mapIndexed { i, b -> "${i + 1}. ${b.text}" }.joinToString("\n\n")
				val show = R.string.ocr_show to { show(blocks, translated) }
				val off = R.string.ocr_disable to ::stop
				if (translated) panel(text, show, off)
				else panel(text, R.string.ocr_translate to ::prepareTranslation, show, off)
			}
		}

		private fun work(label: Int, action: suspend () -> Unit) {
			panel(host.getString(label), android.R.string.cancel to ::stop)
			job = owner.lifecycleScope.launch {
				try {
					action()
				} catch (e: CancellationException) {
					throw e
				} catch (_: LinkageError) {
					if (active === this@Session) message(R.string.ocr_unavailable)
				} catch (e: Exception) {
					if (active !== this@Session) return@launch
					when (label) {
						R.string.ocr_sending -> panel(e.translationFeedback().text(host), android.R.string.ok to ::stop)
						R.string.ocr_downloading -> message(R.string.ocr_model_error)
						R.string.ocr_clearing -> message(R.string.ocr_cache_error)
						else -> message(R.string.ocr_unavailable)
					}
				}
			}
		}

		private fun clear() = work(R.string.ocr_clearing) {
			if (memory != null) {
				memory.clear()
			} else {
				normal.clear()
				check(normal.entryCount() == 0)
			}
			message(R.string.ocr_cleared)
		}

		private fun start(model: Script) = work(R.string.ocr_reading) {
			script = model
			if (PageRecognition.available(host, model)) {
				recognize()
			} else {
				panel(host.getString(R.string.ocr_download_prompt, model.bytes),
					R.string.ocr_download to {
						work(R.string.ocr_downloading) {
							PageRecognition.install(host, model)
							recognize()
						}
					}, android.R.string.cancel to ::stop)
			}
		}

		private suspend fun recognize() {
			if (!valid()) return stop()
			panel(host.getString(R.string.ocr_reading), android.R.string.cancel to ::stop)
			val found = PageRecognition.read(host, page, script)
			if (!valid()) return stop()
			if (found.isEmpty()) return message(R.string.ocr_empty)
			show(found, false)
			options()
		}

		private fun show(result: List<Block>, isTranslation: Boolean) {
			dialog?.dismiss()
			dialog = null
			if (!valid()) return stop()
			blocks = result
			translated = isTranslation
			layer?.let { view.overlay.remove(it) }
			layer = OcrLayer(view, result, OcrColors(host, isPrivate), translated, valid).also {
				it.setBounds(0, 0, view.width, view.height)
				view.overlay.add(it)
			}
		}

		private fun prepareTranslation() = work(R.string.ocr_checking) {
			val settings = NovelTranslationSettings(host)
			val selection = settings.currentSelection()
			val config = selection.aiConfiguration
			if (config == null || config.provider.protocol == NovelAiProtocol.DEEPL) return@work message(R.string.ocr_setup)
			val endpoint = config.validatedBase()
			if (endpoint == null || !endpoint.allowedForTranslation || !config.hasRequiredModel()) {
				return@work message(R.string.novel_translation_ai_setup_required)
			}
			val data = holder.boundData ?: return@work stop()
			val identity = novelTranslationDigest(data.id.toString(), data.chapterId.toString(), data.index.toString(),
				data.url, script.code)
			val consent = PageConsent(isPrivate, identity, selection)
			val batch = OcrPage(blocks, consent)
			if (!batch.fitsRequest) return@work message(R.string.ocr_too_long)
			val hit = cache.read(batch.key)
			if (!valid()) return@work stop()
			if (hit != null) return@work show(batch.decode(hit), true)
			val prompt = if (isPrivate) R.string.ocr_private_consent else R.string.ocr_consent
			panel(host.getString(prompt, config.provider.displayName, endpoint.host, selection.targetLanguage),
				R.string.ocr_send to {
					work(R.string.ocr_sending) send@{
						if (!valid() || settings.currentSelection() != selection) return@send stop()
						val reply = withContext(Dispatchers.IO) {
							batch.translate(consent, NovelAiTranslationEngine(client, NovelTranslationSecrets(host), config))
						}
						if (!valid()) return@send stop()
						val result = batch.decode(reply)
						show(result, true)
						if (!cache.write(batch.key, reply)) message(R.string.ocr_cache_error)
					}
				}, android.R.string.cancel to ::stop)
		}
	}

	private companion object {
		val client by lazy { OkHttpClient.Builder().retryOnConnectionFailure(false).build() }
		private val caches = mutableMapOf<File, NovelTranslationSemanticCache>()
	}
}
