package org.koitharu.kotatsu.download.ui.floating

import android.graphics.Point
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import kotlin.math.roundToInt

@OptIn(ExperimentalCoroutinesApi::class)
internal class FloatingDownloadHost(
	private val activity: FragmentActivity,
	root: View,
	private val settings: AppSettings,
	private val badges: Flow<DownloadBadge?>,
	private val pageAllowsBadge: () -> Boolean,
) {
	private val content = activity.findViewById<FrameLayout>(android.R.id.content)
	private val density = root.resources.displayMetrics.density
	private val size = dp(68) + dp(((root.resources.configuration.fontScale - 1f).coerceIn(0f, 1f) * 20).roundToInt())
	private var badge: FloatingDownloadView? = null
	private val candidate = Rect()
	private val bounds = Rect()
	private val listener = ViewTreeObserver.OnGlobalLayoutListener(::position)
	private val windowOrigin = Point()
	private val observer = activity.lifecycleScope.launch {
		activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
			try {
				showSetting().flatMapLatest { show -> if (show) badges else flowOf(null) }.collect { state ->
					if (state == null) {
						hide()
					} else {
						val view = badge ?: FloatingDownloadView(activity).also { added ->
							badge = added
							added.isVisible = false
							content.addView(added, FrameLayout.LayoutParams(size, size, Gravity.BOTTOM or Gravity.END))
							content.viewTreeObserver.addOnGlobalLayoutListener(listener)
							position()
						}
						view.display(state)
					}
				}
			} finally {
				hide()
			}
		}
	}

	fun dispose() {
		observer.cancel()
		hide()
	}

	private fun showSetting() = callbackFlow {
		val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
			if (key == AppSettings.KEY_SHOW_FLOATING_DOWNLOAD) trySend(settings.showFloatingDownload)
		}
		settings.subscribe(listener)
		trySend(settings.showFloatingDownload)
		awaitClose { settings.unsubscribe(listener) }
	}.distinctUntilChanged()

	private fun hide() {
		val view = badge ?: return
		badge = null
		content.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(listener)
		content.removeView(view)
	}

	private fun position() {
		val view = badge ?: return
		val insets = ViewCompat.getRootWindowInsets(content)
		if (!pageAllowsBadge() || insets?.isVisible(WindowInsetsCompat.Type.ime()) == true ||
			content.width < size + dp(16)
		) {
			view.isVisible = false
			return
		}
		val bars = insets?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
		val rtl = content.layoutDirection == View.LAYOUT_DIRECTION_RTL
		val end = dp(8) + (if (rtl) bars?.left else bars?.right).orEmptyInset()
		val left = if (rtl) end else content.width - end - size
		var bottom = content.height - dp(8) - bars?.bottom.orEmptyInset()
		if (!content.getGlobalVisibleRect(bounds, windowOrigin)) return
		val obstacles = obstacles(content).mapNotNull { obstacle ->
			if (!obstacle.getGlobalVisibleRect(bounds)) return@mapNotNull null
			Rect(bounds).also { rect ->
				rect.offset(-windowOrigin.x, -windowOrigin.y)
			}
		}.sortedByDescending { it.bottom }
		for (obstacle in obstacles) {
			candidate.set(left, bottom - size, left + size, bottom)
			if (Rect.intersects(candidate, obstacle)) bottom = obstacle.top - dp(8)
		}
		view.isVisible = bottom - size >= bars?.top.orEmptyInset() + dp(8)
		val params = view.layoutParams as FrameLayout.LayoutParams
		val margin = content.height - bottom
		if (view.isVisible && (params.bottomMargin != margin || params.marginEnd != end)) {
			params.bottomMargin = margin
			params.marginEnd = end
			view.layoutParams = params
		}
	}

	private fun obstacles(view: View): Sequence<View> = sequence {
		if (!view.isShown || view === badge) return@sequence
		when {
			view.id == R.id.bottomNav || view.id == R.id.toolbar_docked ||
				view.id == R.id.button_translate || view.id == R.id.button_timer ||
				view is FloatingActionButton || view is ExtendedFloatingActionButton ||
				view is Snackbar.SnackbarLayout -> yield(view)
			view is ViewGroup && view !is androidx.recyclerview.widget.RecyclerView ->
				for (child in view.children) yieldAll(obstacles(child))
		}
	}

	private fun dp(value: Int) = (value * density).roundToInt()

	private fun Int?.orEmptyInset() = this ?: 0
}
