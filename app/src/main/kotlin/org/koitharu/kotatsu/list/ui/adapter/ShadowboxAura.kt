package org.koitharu.kotatsu.list.ui.adapter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.ColorUtils
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.ui.MiyorareCustomBackgroundStore

/** One binding per holder. Never use the previous book's colour as a placeholder. */
internal class ShadowboxAura(private val edge: FavouritesCoverBorder) {
	internal data class Key(val mangaId: Long, val url: String)
	internal class Cache : LinkedHashMap<Key, Int>(128, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Int>?) = size > 128
	}
	private var key: Key? = null
	private var job: Job? = null

	fun bind(next: Key?) {
		if (next == key) return
		key = next
		reset()
	}

	fun reset() {
		job?.cancel()
		job = null
		edge.setAura(NEUTRAL)
	}

	fun loaded(result: SuccessResult, loader: ImageLoader) {
		val identity = key ?: return
		job?.cancel()
		job = CoroutineScope(Dispatchers.Main.immediate).launch {
			val color = withContext(worker) {
				cache.getOrPut(identity) {
					try {
						val sample = sample(result, loader) ?: return@getOrPut NEUTRAL
						val dominant = MiyorareCustomBackgroundStore.extractDominantPalette(sample, NEUTRAL).first()
						soften(dominant)
					} catch (_: Exception) {
						NEUTRAL
					}
				}
			}
			if (key == identity) edge.setAura(color)
		}
	}

	companion object {
		const val NEUTRAL = 0xff919aa6.toInt()
		// Serial access coalesces concurrent successes. No bitmap is retained by the LRU.
		private val worker = Dispatchers.Default.limitedParallelism(1)
		private val cache = Cache()

		internal fun soften(color: Int): Int {
			val hsl = FloatArray(3)
			ColorUtils.colorToHSL(color, hsl)
			if (color == NEUTRAL || hsl[1] < 0.14f || hsl[2] !in 0.08f..0.94f) return NEUTRAL
			hsl[1] = hsl[1].coerceIn(0.42f, 0.68f)
			hsl[2] = hsl[2].coerceIn(0.54f, 0.69f)
			return ColorUtils.HSLToColor(hsl)
		}

		private fun sample(result: SuccessResult, loader: ImageLoader): Bitmap? {
			val image = result.image
			if (image is BitmapImage) {
				val small = Bitmap.createScaledBitmap(image.bitmap, 72, 160, true)
				return if (small.config == Bitmap.Config.HARDWARE) small.copy(Bitmap.Config.ARGB_8888, false) else small
			}
			// Animated drawables are owned by the UI. Decode only a sampled still of cached bytes.
			val key = result.diskCacheKey ?: result.request.diskCacheKey ?: return null
			return loader.diskCache?.openSnapshot(key)?.use { snapshot ->
				val path = snapshot.data.toString()
				val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
				BitmapFactory.decodeFile(path, options)
				if (options.outWidth <= 0 || options.outHeight <= 0) return@use null
				options.inJustDecodeBounds = false
				while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 320) {
					options.inSampleSize *= 2
				}
				BitmapFactory.decodeFile(path, options)
			}
		}
	}
}
