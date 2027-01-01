package org.koitharu.kotatsu.reader.ui.epub.translation

import android.content.Context
import android.content.res.ColorStateList
import android.text.InputType
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.applyNormalFieldColors
import org.koitharu.kotatsu.core.ui.applyNormalInputColors
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.time.ZonedDateTime

internal class TranslationUsagePanel(
	context: Context,
	private val store: NovelTranslationUsage,
	private val lookup: suspend (NovelAiTranslationConfiguration) -> Unit,
) : LinearLayout(context) {
	private val visuals = NovelTranslationSheetVisuals(context)
	private val summary = visuals.label("", 13f, subdued = true)
	private val limit = TextInputEditText(context).apply {
		applyNormalInputColors()
		setTextColor(visuals.onSurface)
		backgroundTintList = ColorStateList.valueOf(visuals.languagePickerAccent)
		if (android.os.Build.VERSION.SDK_INT >= 29) textCursorDrawable?.mutate()?.setTint(visuals.languagePickerAccent)
		inputType = InputType.TYPE_CLASS_NUMBER
		setSingleLine()
		isSaveEnabled = false
	}
	private val refresh = MaterialButton(context).apply {
		visuals.styleButton(this, NovelTranslationSheetVisuals.ButtonKind.SECONDARY)
		setText(R.string.translation_check_quota)
	}
	private val scope = MainScope()
	private var load: Job? = null
	private var query: Job? = null
	private var bound: NovelAiTranslationConfiguration? = null
	private var loadedLimit: Long? = null

	init {
		orientation = VERTICAL
		background = visuals.cardBackground()
		val padding = visuals.dp(12)
		setPadding(padding, padding, padding, padding)
		addView(visuals.label(context.getString(R.string.translation_usage_title)))
		addView(summary)
		addView(TextInputLayout(context).apply {
			applyNormalFieldColors()
			defaultHintTextColor = ColorStateList.valueOf(visuals.muted)
			hintTextColor = ColorStateList.valueOf(visuals.languagePickerAccent)
			boxStrokeColor = visuals.languagePickerAccent
			hint = context.getString(R.string.translation_daily_limit)
			addView(limit)
		})
		addView(refresh)
	}

	fun bind(config: NovelAiTranslationConfiguration, savedKey: Boolean) {
		val keepLimit = bound?.translationFingerprint() == config.translationFingerprint()
		load?.cancel()
		query?.cancel()
		bound = config
		if (!keepLimit) {
			loadedLimit = null
			limit.setText("")
			limit.isEnabled = false
		}
		refresh.isVisible = savedKey && store.canShowAccount() && config.canQueryQuota()
		refresh.isEnabled = true
		summary.setText(R.string.translation_usage_unavailable)
		if (!config.hasRequiredModel() || config.validatedBase() == null) return
		fun loadTotals() {
			load?.cancel()
			load = scope.launch {
				while (true) {
					val totals = withContext(Dispatchers.IO) { store.read(config) }
					if (totals != null && loadedLimit == null) {
						loadedLimit = totals.limit
						limit.setText(totals.limit.takeIf { it > 0 }?.toString().orEmpty())
						limit.isEnabled = true
					}
					val quota = if (savedKey) store.quota(config) else null
					summary.text = usageText(config.provider, totals, quota)
					val now = ZonedDateTime.now(config.provider.usageZone())
					val tomorrow = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
					val next = minOf(tomorrow, quota?.expires ?: tomorrow)
					delay((next - System.currentTimeMillis()).coerceIn(500, 60_000))
				}
			}
		}
		loadTotals()
		refresh.setOnClickListener {
			query = scope.launch {
				refresh.isEnabled = false
				val result = runCatchingCancellable { lookup(config) }
				refresh.isEnabled = true
				loadTotals()
				result.exceptionOrNull()?.let {
					android.widget.Toast.makeText(context, it.translationFeedback().text(context), android.widget.Toast.LENGTH_LONG).show()
				}
			}
		}
	}

	private fun usageText(provider: NovelAiProvider, totals: TranslationTotals?, quota: ProviderQuota?): String {
		val lines = mutableListOf<String>()
		fun line(id: Int, vararg values: Any) { lines.add(context.getString(id, *values)) }
		if (totals != null) {
			line(R.string.translation_device_count, totals.requests, provider.usageZone().id)
			if (totals.reports > 0) {
				if (provider == NovelAiProvider.DEEPL) line(R.string.translation_characters, totals.characters)
				else line(R.string.translation_tokens, totals.input, totals.output)
			}
			if (totals.requests > totals.reports) line(R.string.translation_missing_reports, totals.requests - totals.reports)
			if (totals.limit > 0) line(R.string.translation_estimate, totals.remaining, totals.limit)
		}
		if (quota == null) line(R.string.translation_usage_unavailable)
		else {
			line(R.string.translation_official)
			quota.requests?.let { line(R.string.translation_requests_left, it) }
			quota.tokens?.let { line(R.string.translation_tokens_left, it) }
			quota.input?.let { line(R.string.translation_input_left, it) }
			quota.output?.let { line(R.string.translation_output_left, it) }
			quota.characters?.let { line(R.string.translation_characters_left, it) }
			quota.balance?.let { line(R.string.translation_balance, it) }
		}
		return lines.joinToString("\n")
	}

	fun saveLimit(config: NovelAiTranslationConfiguration, done: () -> Unit) {
		val raw = limit.text.toString().trim()
		val value = if (raw.isEmpty()) 0L else raw.toLongOrNull()
		if (value == null || value !in 0..Int.MAX_VALUE.toLong()) {
			limit.error = context.getString(R.string.translation_invalid_limit)
			return
		}
		if (loadedLimit == null || (loadedLimit == value && (value == 0L || config.credentialVersion == bound?.credentialVersion)) ||
			config.translationFingerprint() != bound?.translationFingerprint()) {
			done()
			return
		}
		scope.launch {
			val stored = withContext(Dispatchers.IO) { store.update(config) { it.copy(limit = value) } }
			if (stored != null) done() else limit.error = context.getString(R.string.translation_limit_save_failed)
		}
	}

	fun close() = scope.cancel()
}
