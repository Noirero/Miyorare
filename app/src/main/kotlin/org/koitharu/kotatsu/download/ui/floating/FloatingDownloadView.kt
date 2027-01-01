package org.koitharu.kotatsu.download.ui.floating

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.widget.Button
import androidx.appcompat.R as appcompatR
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import org.koitharu.kotatsu.core.nav.router
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as materialR
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import java.text.NumberFormat

internal data class DownloadBadgeColors(
	val surface: Int,
	val content: Int,
	val accent: Int,
	val onAccent: Int,
	val track: Int,
	val error: Int,
) {
	companion object {
		fun resolve(context: Context) = resolve { context.getThemeColor(it) }

		fun resolve(color: (Int) -> Int) = DownloadBadgeColors(
			surface = color(materialR.attr.colorSurface),
			content = color(materialR.attr.colorOnSurface),
			accent = color(appcompatR.attr.colorPrimary),
			onAccent = color(materialR.attr.colorOnPrimary),
			track = color(materialR.attr.colorOutlineVariant),
			error = color(appcompatR.attr.colorError),
		)
	}
}

internal class FloatingDownloadView(activity: FragmentActivity) : View(activity) {
	internal val badgeColors = DownloadBadgeColors.resolve(context)
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
	private val ring = RectF()
	private val number = NumberFormat.getIntegerInstance(resources.configuration.locales[0])
	private val percentage = NumberFormat.getPercentInstance(resources.configuration.locales[0])
	private val icons = mapOf(
		R.drawable.ic_download to ContextCompat.getDrawable(context, R.drawable.ic_download)?.mutate(),
		R.drawable.ic_pause to ContextCompat.getDrawable(context, R.drawable.ic_pause)?.mutate(),
		R.drawable.ic_check to ContextCompat.getDrawable(context, R.drawable.ic_check)?.mutate(),
		R.drawable.ic_alert_outline to ContextCompat.getDrawable(context, R.drawable.ic_alert_outline)?.mutate(),
	)
	private var badge: DownloadBadge? = null
	private var arrowStart = 0L
	private var sweep = 0f
	private var ringAnimator: ValueAnimator? = null

	init {
		id = R.id.floating_download
		isFocusable = true
		setOnClickListener { activity.router.openDownloads() }
		importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
		elevation = dp(6f)
	}

	override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

	fun display(summary: DownloadBadge?) {
		if (badge == summary) return
		val last = badge
		badge = summary
		ringAnimator?.cancel()
		val target = (summary?.percent ?: 0) * 3.6f
		if (motionEnabled() && last?.percent != null && summary?.percent != null && isShown) {
			ringAnimator = ValueAnimator.ofFloat(sweep, target).apply {
				duration = 24
				addUpdateListener {
					sweep = it.animatedValue as Float
					invalidate()
				}
				start()
			}
		} else {
			sweep = target
		}
		if (last?.percent != null || summary == null) arrowStart = 0L
		contentDescription = summary?.let(::label)
		invalidate()
	}

	private fun label(summary: DownloadBadge): String {
		val count = number.format(summary.count)
		val status = when (summary.status) {
			DownloadBadgeStatus.ACTIVE -> R.string.floating_download_active
			DownloadBadgeStatus.PAUSED -> R.string.floating_download_paused
			DownloadBadgeStatus.FAILED -> R.string.floating_download_failed
			DownloadBadgeStatus.COMPLETE -> R.string.floating_download_complete
		}
		val text = context.getString(status, count)
		return if (summary.percent != null && summary.status != DownloadBadgeStatus.COMPLETE) {
			context.getString(R.string.floating_download_description_progress, text, number.format(summary.percent))
		} else {
			context.getString(R.string.floating_download_description, text)
		}
	}

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		val summary = badge ?: return
		val center = width / 2f
		val radius = center - dp(5f)
		val stroke = dp(3f)
		paint.style = Paint.Style.FILL
		paint.color = if (isPressed || isFocused) ColorUtils.blendARGB(badgeColors.surface, badgeColors.accent, 0.14f) else badgeColors.surface
		canvas.drawCircle(center, center, radius, paint)
		paint.style = Paint.Style.STROKE
		paint.strokeWidth = stroke
		paint.strokeCap = Paint.Cap.ROUND
		ring.set(center - radius, center - radius, center + radius, center + radius)
		paint.color = badgeColors.track
		canvas.drawOval(ring, paint)
		val motion = motionEnabled()
		if (!motion) sweep = (summary.percent ?: 0) * 3.6f
		paint.color = if (summary.status == DownloadBadgeStatus.FAILED) badgeColors.error else badgeColors.accent
		canvas.drawArc(ring, -90f, sweep, false, paint)

		paint.style = Paint.Style.FILL
		when (summary.status) {
			DownloadBadgeStatus.COMPLETE -> drawIcon(canvas, R.drawable.ic_check, center, center, badgeColors.content)
			DownloadBadgeStatus.PAUSED -> drawStatus(canvas, R.drawable.ic_pause, summary, center, badgeColors.content)
			DownloadBadgeStatus.FAILED -> drawStatus(canvas, R.drawable.ic_alert_outline, summary, center, badgeColors.error)
			DownloadBadgeStatus.ACTIVE -> {
				if (summary.percent != null) {
					drawText(canvas, percentage.format(summary.percent / 100.0), center, center, badgeColors.content, dp(16f), radius * 1.65f)
				} else {
					val now = android.os.SystemClock.uptimeMillis()
					if (arrowStart == 0L || !motion) arrowStart = now
					val offset = if (motion) dp(2f) * kotlin.math.sin((now - arrowStart) * (Math.PI / 600)).toFloat() else 0f
					drawIcon(canvas, R.drawable.ic_download, center, center + offset, badgeColors.content)
					if (motion && isShown && hasWindowFocus()) postInvalidateOnAnimation()
				}
			}
		}
		if (summary.count > 0) {
			val badgeCenter = if (layoutDirection == LAYOUT_DIRECTION_RTL) dp(12f) else width - dp(12f)
			paint.color = badgeColors.accent
			canvas.drawCircle(badgeCenter, dp(12f), dp(11f), paint)
			drawText(canvas, number.format(summary.count), badgeCenter, dp(12f), badgeColors.onAccent, dp(11f), dp(20f))
		}
	}

	override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
		super.onWindowFocusChanged(hasWindowFocus)
		invalidate()
	}

	override fun onDetachedFromWindow() {
		ringAnimator?.cancel()
		super.onDetachedFromWindow()
	}

	private fun drawStatus(canvas: Canvas, icon: Int, badge: DownloadBadge, center: Float, tint: Int) {
		val value = badge.percent
		drawIcon(canvas, icon, center, if (value == null) center else center - dp(8f), tint)
		if (value != null) drawText(canvas, percentage.format(value / 100.0), center, center + dp(10f), badgeColors.content, dp(12f), center)
	}

	private fun drawIcon(canvas: Canvas, icon: Int, x: Float, y: Float, tint: Int) {
		val half = dp(10f)
		icons[icon]?.apply {
			setTint(tint)
			setBounds((x - half).toInt(), (y - half).toInt(), (x + half).toInt(), (y + half).toInt())
			draw(canvas)
		}
	}

	private fun drawText(canvas: Canvas, text: String, x: Float, y: Float, tint: Int, size: Float, maxWidth: Float) {
		paint.color = tint
		paint.textAlign = Paint.Align.CENTER
		paint.textSize = size * resources.configuration.fontScale
		val measured = paint.measureText(text)
		if (measured > maxWidth) paint.textSize *= maxWidth / measured
		canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2f, paint)
	}

	private fun dp(value: Float) = value * resources.displayMetrics.density

	private fun motionEnabled() = context.isAnimationsEnabled && ValueAnimator.areAnimatorsEnabled()
}
