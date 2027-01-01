package org.koitharu.kotatsu.reader.ui.epub.translation

import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.applyActionColors
import org.koitharu.kotatsu.core.ui.applyNormalChoiceColors
import org.koitharu.kotatsu.core.ui.choiceTints
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.applyNormalFieldColors
import org.koitharu.kotatsu.core.ui.applyNormalInputColors
import org.koitharu.kotatsu.core.ui.normalChoicePalette
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.util.UUID

/** Selection returned to the reader. Presentation mode is intentionally not part of cache identity. */
data class NovelTranslationSelection(
	val engine: NovelTranslationEngineKind,
	val sourceLanguage: String,
	val targetLanguage: String,
	val style: NovelTranslationStyle,
	val contextAware: Boolean,
	val displayMode: NovelTranslationDisplayMode = NovelTranslationDisplayMode.TRANSLATED_ONLY,
	val scope: NovelTranslationScope = NovelTranslationScope.CHAPTER,
	val aiConfiguration: NovelAiTranslationConfiguration? = null,
)

data class NovelTranslationSheetState(
	val displayMode: NovelTranslationDisplayMode = NovelTranslationDisplayMode.ORIGINAL,
	val hasCachedTranslation: Boolean = false,
)

private enum class NovelTranslationService {
	ONLINE,
	AI,
}

/**
 * UI-only controller for the Novel translator. It is created only when the user taps Translate, so
 * optional translation providers add no startup or idle Reader work.
 */
class NovelTranslationDialogController(
	private val fragment: Fragment,
	private val httpClient: OkHttpClient,
	private val usage: NovelTranslationUsage,
	private val state: NovelTranslationSheetState = NovelTranslationSheetState(),
	private val mangaId: Long? = null,
	private val pagedReader: Boolean = false,
	private val chapterSource: (() -> String)? = null,
	private val onRestoreOriginal: () -> Unit,
	private val onShowTranslation: (NovelTranslationDisplayMode) -> Unit = {},
	private val onAutoTranslateChanged: (Boolean) -> Unit = {},
	private val onDirectTapChanged: () -> Unit = {},
	private val onTranslate: (NovelTranslationSelection) -> Unit,
) {

	private val context get() = fragment.requireContext()
	private val settings by lazy { NovelTranslationSettings(context, usage.space) }
	private val secrets by lazy { NovelTranslationSecrets(context) }

	fun show() {
		val selectionInvocation = isActiveTextSelectionInvocation()
		val projectionActionsEnabled = state.hasCachedTranslation && !selectionInvocation
		val autoMangaId = mangaId?.takeIf { it > 0L && !selectionInvocation }
		val visuals = NovelTranslationSheetVisuals(context)
		val root = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			background = visuals.panelBackground()
			setPadding(dp(14), dp(12), dp(14), dp(14))
		}
		val scroll = ScrollView(context).apply {
			isFillViewport = false
			addView(root, matchWidth())
		}
		visuals.applyInsetPadding(scroll)

		val header = LinearLayout(context).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = android.view.Gravity.CENTER_VERTICAL
		}
		header.addView(visuals.icon(R.drawable.ic_translate_noirero))
		val heading = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
		heading.addView(visuals.label(context.getString(R.string.novel_translation_title), 21f), matchWidth())
		heading.addView(visuals.label(context.getString(R.string.novel_translation_sheet_subtitle), 12f, subdued = true), matchWidth())
		header.addView(heading, weighted())
		root.addView(header, matchWidth().apply { bottomMargin = dp(10) })

		val viewCard = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			background = visuals.cardBackground()
			setPadding(dp(9), dp(8), dp(9), dp(8))
		}
		viewCard.addView(visuals.label(context.getString(R.string.novel_translation_current_view_label), 13f))
		val segmented = LinearLayout(context).apply {
			orientation = LinearLayout.HORIZONTAL
			background = visuals.segmentBackground()
			setPadding(dp(3), dp(3), dp(3), dp(3))
		}
		val modeButtons = linkedMapOf<NovelTranslationDisplayMode, MaterialButton>()
		val options = listOf(
			NovelTranslationDisplayMode.ORIGINAL to R.string.novel_translation_state_original,
			NovelTranslationDisplayMode.TRANSLATED_ONLY to R.string.novel_translation_segment_translated,
			NovelTranslationDisplayMode.BILINGUAL to R.string.novel_translation_state_bilingual,
		)
		options.forEach { (mode, labelRes) ->
			val button = MaterialButton(context).apply { setText(labelRes); isAllCaps = false }
			segmented.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
				marginStart = dp(2)
				marginEnd = dp(2)
			})
			modeButtons[mode] = button
		}
		viewCard.addView(segmented, matchWidth().apply { topMargin = dp(5) })
		var currentMode = state.displayMode
		var selectedMode = currentMode
		fun updateCurrentState() {
			// Segmented control owns the view choice; avoid a second status row that
			// increases sheet height or contradicts the selection.
			modeButtons.forEach { (mode, button) ->
				visuals.styleButton(button, if (selectedMode == mode) {
					NovelTranslationSheetVisuals.ButtonKind.SEGMENT_SELECTED
				} else NovelTranslationSheetVisuals.ButtonKind.SEGMENT_IDLE)
				button.isSelected = selectedMode == mode
			}
		}
		root.addView(viewCard, matchWidth().apply { bottomMargin = dp(10) })
		updateCurrentState()

		root.addView(visuals.label(context.getString(R.string.novel_translation_language_pair), 14f),
			matchWidth().apply { bottomMargin = dp(4) })
		val languageRow = LinearLayout(context).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = android.view.Gravity.CENTER_VERTICAL
		}
		val sourceButton = MaterialButton(context).apply { isAllCaps = false }
		val targetButton = MaterialButton(context).apply { isAllCaps = false }
		visuals.styleButton(sourceButton, NovelTranslationSheetVisuals.ButtonKind.SELECTOR)
		visuals.styleButton(targetButton, NovelTranslationSheetVisuals.ButtonKind.SELECTOR)
		val arrow = visuals.label("→", 19f).apply { gravity = android.view.Gravity.CENTER }
		languageRow.addView(sourceButton, weighted())
		languageRow.addView(arrow, LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT))
		languageRow.addView(targetButton, weighted())
		root.addView(languageRow, matchWidth().apply { bottomMargin = dp(10) })
		val pairError = visuals.label(context.getString(R.string.novel_translation_invalid_pair), 14f).apply {
			visibility = View.GONE
			accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
		}
		root.addView(pairError, matchWidth().apply { bottomMargin = dp(10) })

		fun validLanguagePair() = settings.validLanguagePair()

		fun refreshLanguageButtons() {
			sourceButton.text = languageLabel(settings.sourceLanguage, source = true)
			targetButton.text = languageLabel(settings.targetLanguage, source = false)
			if (validLanguagePair()) pairError.visibility = View.GONE
		}
		refreshLanguageButtons()
		sourceButton.setOnClickListener {
			chooseLanguage(source = true) {
				settings.sourceLanguage = it
				refreshLanguageButtons()
			}
		}
		targetButton.setOnClickListener {
			chooseLanguage(source = false) {
				settings.targetLanguage = it
				refreshLanguageButtons()
			}
		}

		val autoModes = NovelAutoTranslationMode.entries
		val autoTranslateSelector = autoMangaId?.let { id ->
			Spinner(context).apply {
				adapter = compactSpinnerAdapter(listOf(
					context.getString(R.string.novel_translation_auto_off),
					context.getString(R.string.novel_translation_auto_chapter),
					context.getString(R.string.novel_translation_auto_page),
				), visuals.onSurface)
				setSelection(autoModes.indexOf(settings.autoTranslateMode(id)))
				minimumHeight = dp(48)
				contentDescription = context.getString(R.string.novel_translation_auto_translate_this_novel)
			}
		}

		val manualScopeSelector = if (!selectionInvocation) Spinner(context).apply {
			adapter = compactSpinnerAdapter(listOf(
				context.getString(if (pagedReader) R.string.novel_translation_scope_page else R.string.novel_translation_scope_visible),
				context.getString(R.string.novel_translation_scope_chapter),
			), visuals.onSurface)
			setSelection(if (settings.manualScope == NovelTranslationScope.PAGE) 0 else 1)
			minimumHeight = dp(48)
		} else null

		val services = NovelTranslationService.entries
		val serviceSpinner = Spinner(context).apply {
			adapter = compactSpinnerAdapter(listOf(
				context.getString(R.string.novel_translation_online),
				context.getString(R.string.novel_translation_ai),
			), visuals.onSurface)
			setSelection(services.indexOf(currentService()).coerceAtLeast(0))
			minimumHeight = dp(48)
		}
		val contextSwitch = MaterialSwitch(context).apply {
			applyNormalChoiceColors()
			contentDescription = context.getString(R.string.novel_translation_context_aware)
			isChecked = settings.contextAware
		}
		val cards = ArrayList<View>(4)
		if (autoTranslateSelector != null) cards.add(visuals.selectorCard(
			context.getString(R.string.novel_translation_auto_compact),
			R.drawable.ic_auto_fix, autoTranslateSelector,
		))
		if (manualScopeSelector != null) cards.add(visuals.selectorCard(
			context.getString(R.string.novel_translation_scope),
			R.drawable.ic_book_page, manualScopeSelector,
		))
		cards.add(visuals.toggleCard(
			context.getString(R.string.novel_translation_context_aware),
			context.getString(R.string.novel_translation_context_compact_summary),
			R.drawable.ic_auto_stories, contextSwitch,
		))
		cards.add(visuals.selectorCard(
			context.getString(R.string.novel_translation_service),
			R.drawable.ic_language, serviceSpinner,
		))

		root.addView(visuals.optionsGrid(cards), matchWidth().apply { bottomMargin = dp(4) })
		if (!selectionInvocation) {
			val prefs = settings.buttonPreferences
			val direct = MaterialSwitch(context).apply {
				contentDescription = context.getString(R.string.translation_button_direct)
				isChecked = prefs.direct
				applyNormalChoiceColors()
				context.miyorareViewPaletteFromPreferences(settings.isPrivate)?.let { palette ->
					trackTintList = choiceTints(palette.primary, palette.surfaceContainerHigh, palette.onSurface, 31)
					thumbTintList = choiceTints(palette.onPrimary, palette.onSurfaceVariant, palette.onSurface)
				}
				setOnCheckedChangeListener { _, checked ->
					prefs.direct = checked
					onDirectTapChanged()
				}
			}
			root.addView(visuals.toggleCard(
				context.getString(R.string.translation_button_direct),
				context.getString(R.string.translation_button_summary),
				R.drawable.ic_translate_noirero, direct,
			), matchWidth().apply { bottomMargin = dp(8) })
		}
		if (autoTranslateSelector != null && !pagedReader) {
			root.addView(visuals.label(context.getString(R.string.novel_translation_auto_page_requires_paged),
				11f, subdued = true), matchWidth().apply { bottomMargin = dp(5) })
		}

		val advancedButton = visuals.card(
			context.getString(R.string.novel_translation_advanced_settings),
			context.getString(R.string.novel_translation_advanced_summary),
			R.drawable.ic_settings,
			control = visuals.icon(R.drawable.ic_chevron_right),
		).apply {
			isClickable = true
			isFocusable = true
			minimumHeight = dp(58)
		}
		root.addView(advancedButton, matchWidth().apply { bottomMargin = dp(6) })

		fun selectedService(): NovelTranslationService =
			selectedServiceFromPosition(serviceSpinner.selectedItemPosition)

		fun selectedEngine(): NovelTranslationEngineKind = when (selectedService()) {
			NovelTranslationService.ONLINE -> NovelTranslationEngineKind.ONLINE
			NovelTranslationService.AI -> NovelTranslationEngineKind.AI
		}

		fun applySelectedService() {
			settings.engine = selectedEngine()
		}

		fun desiredMode(): NovelTranslationDisplayMode =
			NovelTranslationSheetModePolicy.translatedMode(selectedMode, settings.bilingual)
		fun desiredScope(): NovelTranslationScope =
			if (manualScopeSelector?.selectedItemPosition == 0) NovelTranslationScope.PAGE else NovelTranslationScope.CHAPTER

		val estimate = visuals.label("", 12f, subdued = true).apply { visibility = View.GONE }
		root.addView(estimate, matchWidth().apply { bottomMargin = dp(5) })
		var estimateJob: Job? = null
		val source by lazy { chapterSource?.invoke().orEmpty() }
		val counts = mutableMapOf<Boolean, Int>()
		var estimating: Boolean? = null
		fun updateEstimate() {
			val bilingual = desiredMode() == NovelTranslationDisplayMode.BILINGUAL
			val show = !selectionInvocation && chapterSource != null && desiredScope() == NovelTranslationScope.CHAPTER &&
				selectedService() == NovelTranslationService.AI
			if (show && estimating == bilingual) return
			estimateJob?.cancel()
			estimate.visibility = View.GONE
			estimating = bilingual.takeIf { show }
			if (!show) return
			val text = source
			estimateJob = fragment.viewLifecycleOwner.lifecycleScope.launch {
				val count = counts[bilingual] ?: withContext(Dispatchers.Default) {
					NovelTranslationSegmenter.chapterSegmentCount(text, bilingual)
				}.also { counts[bilingual] = it }
				if (count > 1) {
					estimate.text = context.getString(R.string.novel_translation_chapter_segments, count)
					estimate.visibility = View.VISIBLE
				}
			}
		}

		var updatingAutoSelector = false
		fun updateAutoUi() {
			val id = autoMangaId ?: return
			if (settings.isAutoTranslateEnabled(id) && !settings.isAutoTranslateActive(id)) {
				settings.setAutoTranslateEnabled(id, false)
				onAutoTranslateChanged(false)
			}
			updatingAutoSelector = true
			autoTranslateSelector?.setSelection(autoModes.indexOf(settings.autoTranslateMode(id)))
			updatingAutoSelector = false
		}

		fun updateServiceUi() {
			applySelectedService()
			val remoteAi = selectedService() == NovelTranslationService.AI
			val supportsContext = remoteAi && settings.provider.supportsPromptOptions
			contextSwitch.isEnabled = supportsContext
			contextSwitch.isChecked = supportsContext && settings.contextAware
			contextSwitch.alpha = if (supportsContext) 1f else 0.5f
			advancedButton.isEnabled = remoteAi
			advancedButton.alpha = if (remoteAi) 1f else 0.6f
			updateAutoUi()
			updateEstimate()
		}
		serviceSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
			override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
				updateServiceUi()
			}
			override fun onNothingSelected(parent: AdapterView<*>?) = Unit
		}
		updateServiceUi()

		autoTranslateSelector?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
			override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
				if (updatingAutoSelector) return
				val novelId = autoMangaId ?: return
				val mode = autoModes[position.coerceIn(autoModes.indices)]
				if (mode == settings.autoTranslateMode(novelId)) return
				if (mode == NovelAutoTranslationMode.PAGE && !pagedReader) {
					updateAutoUi()
					Toast.makeText(context, R.string.novel_translation_auto_page_requires_paged, Toast.LENGTH_LONG).show()
					return
				}
				applySelectedService()
				if (mode != NovelAutoTranslationMode.OFF && selectedService() == NovelTranslationService.AI && !isAiConfigured()) {
					updateAutoUi()
					Toast.makeText(context, R.string.novel_translation_auto_requires_ai_setup, Toast.LENGTH_LONG).show()
					showAiSettings()
					return
				}
				settings.setAutoTranslateMode(novelId, mode)
				if (mode != NovelAutoTranslationMode.OFF && selectedService() == NovelTranslationService.AI) {
					Toast.makeText(context, context.getString(
						R.string.novel_translation_auto_ai_note, settings.provider.displayName,
					), Toast.LENGTH_LONG).show()
				}
				onAutoTranslateChanged(mode != NovelAutoTranslationMode.OFF)
			}
			override fun onNothingSelected(parent: AdapterView<*>?) = Unit
		}

		contextSwitch.setOnCheckedChangeListener { button, checked ->
			if (button.isEnabled) settings.contextAware = checked
		}

		advancedButton.setOnClickListener {
			showAiSettings(onSettingsChanged = {
				autoMangaId?.let { id ->
					if (settings.isAutoTranslateEnabled(id)) {
						settings.setAutoTranslateEnabled(id, false)
						onAutoTranslateChanged(false)
					}
					updateAutoUi()
				}
				updateServiceUi()
			})
		}

		val primary = MaterialButton(context).apply {
			setIconResource(R.drawable.ic_auto_fix)
		}
		val toggleOriginal = MaterialButton(context).apply {
			setIconResource(R.drawable.ic_eye)
			visibility = if (projectionActionsEnabled) View.VISIBLE else View.GONE
		}
		visuals.styleButton(primary, NovelTranslationSheetVisuals.ButtonKind.PRIMARY)
		visuals.styleButton(toggleOriginal, NovelTranslationSheetVisuals.ButtonKind.SECONDARY)
		root.addView(primary, matchWidth().apply { topMargin = dp(2) })
		root.addView(toggleOriginal, matchWidth().apply { topMargin = dp(7) })

		val dialog = BottomSheetDialog(context)
		dialog.setOnDismissListener { estimateJob?.cancel() }

		fun refreshPrimaryAction() {
			updateEstimate()
			val visibleOnly = desiredScope() == NovelTranslationScope.PAGE
			primary.setText(
				when {
					selectionInvocation -> R.string.novel_translation_translate
					visibleOnly -> R.string.novel_translation_translate_page
					else -> R.string.novel_translation_translate_chapter
				},
			)
			toggleOriginal.setText(
				if (currentMode == NovelTranslationDisplayMode.ORIGINAL) {
					R.string.novel_translation_show_translation
				} else {
					R.string.novel_translation_show_original
				},
			)
		}
		manualScopeSelector?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
			override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
				settings.manualScope = desiredScope()
				refreshPrimaryAction()
			}
			override fun onNothingSelected(parent: AdapterView<*>?) = Unit
		}
		refreshPrimaryAction()

		modeButtons.forEach { (mode, button) ->
			button.setOnClickListener {
				selectedMode = mode
				if (mode != NovelTranslationDisplayMode.ORIGINAL) {
					settings.bilingual = mode == NovelTranslationDisplayMode.BILINGUAL
				}
				if (projectionActionsEnabled) {
					if (mode == NovelTranslationDisplayMode.ORIGINAL) onRestoreOriginal()
					else onShowTranslation(mode)
					currentMode = mode
				}
				updateCurrentState()
				refreshPrimaryAction()
			}
		}

		fun translateNow() {
			if (!validLanguagePair()) {
				pairError.visibility = View.VISIBLE
				scroll.smoothScrollTo(0, languageRow.top)
				return
			}
			if (!selectionInvocation) settings.manualScope = desiredScope()
			applySelectedService()
			if (selectedService() == NovelTranslationService.AI && !isAiConfigured()) {
				showAiSettings(onSaved = ::translateNow)
				return
			}
			settings.bilingual = desiredMode() == NovelTranslationDisplayMode.BILINGUAL
			onTranslate(if (selectionInvocation) settings.currentSelection() else settings.manualSelection())
			dialog.dismiss()
		}

		primary.setOnClickListener { translateNow() }
		toggleOriginal.setOnClickListener {
			if (projectionActionsEnabled) {
				if (currentMode == NovelTranslationDisplayMode.ORIGINAL) onShowTranslation(desiredMode())
				else onRestoreOriginal()
				dialog.dismiss()
			}
		}

		dialog.setContentView(scroll)
		dialog.setOnShowListener { dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED }
		dialog.show()
	}

	/**
	 * The selection ActionMode is still active while its Translate callback opens this sheet.
	 * Projection actions belong to the chapter-level sheet: disabling them here prevents a selected
	 * range in another visible chapter from accidentally toggling the chapter at currentLocator().
	 */
	private fun isActiveTextSelectionInvocation(): Boolean {
		val focused = fragment.view?.findFocus() as? TextView ?: return false
		if (focused.getTag(R.id.tag_epub_selectable_text) != true) return false
		val start = focused.selectionStart
		val end = focused.selectionEnd
		return start >= 0 && end >= 0 && start != end
	}

	private fun selectedServiceFromPosition(position: Int): NovelTranslationService =
		NovelTranslationService.entries[position.coerceIn(NovelTranslationService.entries.indices)]

	private fun currentService(): NovelTranslationService =
		if (settings.engine == NovelTranslationEngineKind.ONLINE) NovelTranslationService.ONLINE else NovelTranslationService.AI

	private fun isAiConfigured(): Boolean {
		val config = NovelAiTranslationConfiguration.from(settings)
		return config.hasRequiredModel() && secrets.get(config) != null
	}

	private fun languageLabel(code: String, source: Boolean): String {
		val choices = if (source) NovelTranslationLanguages.sourceChoices() else NovelTranslationLanguages.targetChoices()
		val known = choices.firstOrNull { it.code.equals(code, true) }
		return known?.let { "${it.name} (${it.code})" } ?: code
	}

	private fun chooseLanguage(source: Boolean, onSelected: (String) -> Unit) {
		val saved = if (source) settings.sourceLanguage else settings.targetLanguage
		NovelTranslationLanguagePicker(
			context = context,
			source = source,
			selectedCode = saved,
			onSelected = onSelected,
			onCustomLanguage = { showCustomLanguage(source, onSelected) },
		).show()
	}

	private fun showCustomLanguage(source: Boolean, onSelected: (String) -> Unit) {
		val field = TextInputLayout(context).apply {
			applyNormalFieldColors()
			hint = context.getString(R.string.novel_translation_language_code)
			setPadding(dp(20), 0, dp(20), 0)
		}
		val input = TextInputEditText(context).apply {
			applyNormalInputColors()
			setSingleLine()
			setText(
				if (source) settings.sourceLanguage.takeUnless { it == NovelTranslationSettings.LANGUAGE_AUTO }.orEmpty()
				else settings.targetLanguage,
			)
		}
		field.addView(input)
		MaterialAlertDialogBuilder(context)
			.setTitle(if (source) R.string.novel_translation_choose_source else R.string.novel_translation_choose_target)
			.setView(field)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				input.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(onSelected)
			}
			.show()
	}

	private fun showAiSettings(
		onSettingsChanged: () -> Unit = {},
		onSaved: () -> Unit = {},
	) {
		val root = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(20), dp(8), dp(20), dp(8))
		}
		val scroll = ScrollView(context).apply {
			isFillViewport = true
			addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
		}
		val providers = NovelAiProvider.entries
		val initialProvider = settings.provider
		val providerSpinner = Spinner(context).apply {
			adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, providers.map { it.displayName })
			setSelection(providers.indexOf(initialProvider).coerceAtLeast(0))
		}
		root.addLabeledView(R.string.novel_translation_provider, providerSpinner)

		val keyField = TextInputLayout(context).apply {
			applyNormalFieldColors()
			hint = context.getString(R.string.novel_translation_api_key)
		}
		val keyInput = TextInputEditText(context).apply {
			applyNormalInputColors()
			isSaveEnabled = false
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
			setSingleLine()
		}
		keyField.addView(keyInput)
		root.addView(keyField, matchWidth())
		root.addView(TextView(context).apply {
			setText(R.string.novel_translation_api_key_hint)
			setPadding(0, 0, 0, dp(8))
		})

		val modelField = TextInputLayout(context).apply {
			applyNormalFieldColors()
			hint = context.getString(R.string.novel_translation_model)
		}
		val modelInput = TextInputEditText(context).apply {
			applyNormalInputColors()
			setSingleLine()
		}
		modelField.addView(modelInput)
		root.addView(modelField, matchWidth())

		val loadModels = MaterialButton(context).apply { setText(R.string.novel_translation_model_discover) }
		context.normalChoicePalette()?.let { loadModels.applyActionColors(it, filled = true) }
		root.addView(loadModels, matchWidth())

		val baseField = TextInputLayout(context).apply {
			applyNormalFieldColors()
			hint = context.getString(R.string.novel_translation_base_url)
		}
		val baseInput = TextInputEditText(context).apply {
			applyNormalInputColors()
			setSingleLine()
		}
		baseField.addView(baseInput)
		root.addView(baseField, matchWidth())
		root.addView(TextView(context).apply { setText(R.string.novel_translation_base_url_hint) })

		val testConnection = MaterialButton(context).apply {
			setText(R.string.novel_translation_test_connection)
			NovelTranslationSheetVisuals(context).styleButton(this, NovelTranslationSheetVisuals.ButtonKind.SECONDARY)
		}
		root.addView(testConnection, matchWidth())

		val visuals = NovelTranslationSheetVisuals(context)
		val usagePanel = TranslationUsagePanel(context, usage) { config ->
			NovelAiTranslationEngine(httpClient, secrets, config, usage).refreshQuota()
		}
		root.addView(usagePanel, matchWidth())
		val styles = NovelTranslationStyle.entries
		val styleSpinner = Spinner(context).apply {
			adapter = ArrayAdapter(
				context,
				android.R.layout.simple_spinner_dropdown_item,
				listOf(
					context.getString(R.string.novel_translation_style_natural),
					context.getString(R.string.novel_translation_style_literal),
					context.getString(R.string.novel_translation_style_novel),
				),
			)
			setSelection(styles.indexOf(settings.style).coerceAtLeast(0))
		}
		val styleLabel = visuals.label(context.getString(R.string.novel_translation_style))
		root.addView(styleLabel, matchWidth())
		root.addView(styleSpinner, matchWidth())
		val styleSummary = visuals.label("", 13f, subdued = true)
		root.addView(styleSummary, matchWidth())
		styleSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
			override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
				styleSummary.setText(when (styles[position]) {
					NovelTranslationStyle.NATURAL -> R.string.translation_natural_hint
					NovelTranslationStyle.LITERAL -> R.string.translation_literal_hint
					NovelTranslationStyle.NOVEL -> R.string.translation_novel_hint
				})
			}
			override fun onNothingSelected(parent: AdapterView<*>?) = Unit
		}

		val contextSwitch = MaterialSwitch(context).apply {
			applyNormalChoiceColors()
			setText(R.string.novel_translation_context_aware)
			isChecked = settings.contextAware
		}
		root.addView(contextSwitch, matchWidth())
		root.addView(TextView(context).apply {
			setText(R.string.novel_translation_context_aware_summary)
			setPadding(0, 0, 0, dp(8))
		})

		val deeplSwitch = MaterialSwitch(context).apply {
			applyNormalChoiceColors()
			setText(R.string.novel_translation_deepl_free)
			isChecked = settings.deeplFreeApi
		}
		root.addView(deeplSwitch, matchWidth())
		root.addView(TextView(context).apply {
			setText(R.string.novel_translation_privacy_note)
			setPadding(0, dp(8), 0, 0)
		})

		fun selectedProvider(): NovelAiProvider =
			providers[providerSpinner.selectedItemPosition.coerceIn(providers.indices)]

		var hasSavedKey = false
		fun updateUsage() {
			val provider = selectedProvider()
			val saved = NovelAiTranslationConfiguration.from(settings, provider)
			val config = saved.copy(
				model = provider.normalizedTranslationModel(modelInput.text.toString()).orEmpty(),
				baseUrlOverride = baseInput.text.toString().normalizedTranslationBase(),
				deeplFreeApi = deeplSwitch.isChecked,
			)
			val bound = keyInput.text.isNullOrBlank() && config.credentialBinding() == saved.credentialBinding()
			usagePanel.bind(config, bound && hasSavedKey)
		}

		var draftContext = settings.contextAware
		fun applyProviderUi(provider: NovelAiProvider) {
			modelInput.setText(settings.model(provider))
			baseInput.setText(settings.baseUrlOverride(provider))
			keyInput.text?.clear()
			val saved = NovelAiTranslationConfiguration.from(settings, provider)
			hasSavedKey = secrets.get(saved) != null
			keyInput.hint = if (hasSavedKey) "••••••••" else null
			val usesModel = provider.protocol != NovelAiProtocol.DEEPL
			modelField.isEnabled = usesModel
			modelInput.isEnabled = usesModel
			testConnection.visibility = if (provider.supportsModelDiscovery) View.VISIBLE else View.GONE
			loadModels.isEnabled = usesModel && provider.supportsModelDiscovery
			if (contextSwitch.isEnabled) draftContext = contextSwitch.isChecked
			styleSpinner.isEnabled = provider.supportsPromptOptions
			styleSpinner.isVisible = provider.supportsPromptOptions
			styleLabel.isVisible = provider.supportsPromptOptions
			styleSummary.isVisible = provider.supportsPromptOptions
			contextSwitch.isEnabled = provider.supportsPromptOptions
			contextSwitch.isChecked = provider.supportsPromptOptions && draftContext
			deeplSwitch.isEnabled = provider == NovelAiProvider.DEEPL
			updateUsage()
		}

		providerSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
			override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
				applyProviderUi(providers[position.coerceIn(providers.indices)])
			}
			override fun onNothingSelected(parent: AdapterView<*>?) = Unit
		}
		applyProviderUi(initialProvider)
		modelInput.doAfterTextChanged { updateUsage() }
		baseInput.doAfterTextChanged { updateUsage() }
		keyInput.doAfterTextChanged { updateUsage() }
		deeplSwitch.setOnCheckedChangeListener { _, _ -> updateUsage() }

		fun draft(): NovelAiTranslationConfiguration? {
			val provider = selectedProvider()
			val baseUrl = baseInput.text?.toString().orEmpty().trim()
			val config = NovelAiTranslationConfiguration(
				provider = provider,
				model = modelInput.text?.toString().orEmpty().trim(),
				baseUrlOverride = baseUrl.normalizedTranslationBase(),
				deeplFreeApi = deeplSwitch.isChecked,
				credentialVersion = settings.credentialVersion(provider),
			)
			val endpoint = config.validatedBase()
			if (endpoint == null || (baseUrl.isNotEmpty() && config.baseUrlOverride.isEmpty())) {
				Toast.makeText(context, R.string.novel_translation_base_url_required, Toast.LENGTH_LONG).show()
				return null
			}
			if (!endpoint.allowedForTranslation) {
				Toast.makeText(context, R.string.novel_translation_cleartext, Toast.LENGTH_LONG).show()
				return null
			}
			val saved = NovelAiTranslationConfiguration.from(settings, provider)
			if (keyInput.text.isNullOrBlank() && saved.resolvedBaseUrl.translationBase() != endpoint) {
				Toast.makeText(context, R.string.novel_translation_key_new_endpoint, Toast.LENGTH_LONG).show()
				return null
			}
			return config
		}

		fun enteredKey() = keyInput.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }

		fun validKey(config: NovelAiTranslationConfiguration, input: String?): String? {
			val key = input ?: secrets.get(config)
			if (key == null) {
				Toast.makeText(context, R.string.novel_translation_ai_setup_required, Toast.LENGTH_LONG).show()
				return null
			}
			if (config.exposesKey(key)) {
				Toast.makeText(context, R.string.novel_translation_key_field_only, Toast.LENGTH_LONG).show()
				return null
			}
			return key
		}

		val dialog = MaterialAlertDialogBuilder(context)
			.setTitle(R.string.novel_translation_ai_setup)
			.setView(scroll)
			.setNegativeButton(android.R.string.cancel, null)
			.setNeutralButton(R.string.novel_translation_clear_key, null)
			.setPositiveButton(R.string.novel_translation_save, null)
			.create()
		var discovery: Job? = null
		dialog.setOnDismissListener {
			usagePanel.close()
			discovery?.cancel()
			keyInput.text?.clear()
		}
		fun checkModels(testOnly: Boolean) {
			val config = draft() ?: return
			val provider = config.provider
			if (!provider.supportsModelDiscovery) {
				Toast.makeText(context, R.string.novel_translation_model_empty, Toast.LENGTH_LONG).show()
				return
			}
			val key = validKey(config, enteredKey()) ?: return
			providerSpinner.isEnabled = false
			baseInput.isEnabled = false
			keyInput.isEnabled = false
			dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).isEnabled = false
			dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
			testConnection.isEnabled = false
			loadModels.isEnabled = false
			loadModels.setText(R.string.novel_translation_model_loading)
			discovery = fragment.viewLifecycleOwner.lifecycleScope.launch {
				val result = runCatchingCancellable {
					NovelAiTranslationEngine(httpClient, secrets, config).listModels(key)
				}
				if (!isActive || !dialog.isShowing) return@launch
				providerSpinner.isEnabled = true
				baseInput.isEnabled = true
				keyInput.isEnabled = true
				dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).isEnabled = true
				dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).isEnabled = true
				loadModels.setText(R.string.novel_translation_model_discover)
				testConnection.isEnabled = true
				loadModels.isEnabled = provider.supportsModelDiscovery
				val feedback = result.catalogFeedback(testOnly)
				if (feedback != null) {
					val detail = feedback.text(context)
					MaterialAlertDialogBuilder(context)
						.setTitle(if (testOnly) R.string.novel_translation_test_connection else R.string.novel_translation_model_discover)
						.setMessage(detail)
						.setPositiveButton(android.R.string.ok, null)
						.show()
				} else {
					val models = result.getOrThrow()
					MaterialAlertDialogBuilder(context)
						.setTitle(R.string.novel_translation_model)
						.setItems(models.toTypedArray()) { _, which -> modelInput.setText(models[which]) }
						.setNegativeButton(android.R.string.cancel, null)
						.show()
				}
			}
		}
		loadModels.setOnClickListener { checkModels(testOnly = false) }
		testConnection.setOnClickListener { checkModels(testOnly = true) }

		dialog.setOnShowListener {
			dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
				val provider = selectedProvider()
				if (!secrets.clear(provider)) {
					Toast.makeText(context, R.string.novel_translation_key_clear_failed, Toast.LENGTH_LONG).show()
					return@setOnClickListener
				}
				keyInput.text?.clear()
				keyInput.hint = null
				hasSavedKey = false
				usage.remember(NovelAiTranslationConfiguration.from(settings, provider), null)
				updateUsage()
				onSettingsChanged()
				Toast.makeText(context, R.string.novel_translation_key_cleared, Toast.LENGTH_SHORT).show()
			}
			dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
				val config = draft() ?: return@setOnClickListener
				val key = enteredKey()
				validKey(config, key) ?: return@setOnClickListener
				if (!config.hasRequiredModel()) {
					Toast.makeText(context, R.string.novel_translation_invalid_model, Toast.LENGTH_LONG).show()
					return@setOnClickListener
				}
				// Only a credential already bound to this provider, endpoint and revision can match.
				val replacement = key?.takeUnless { it == secrets.get(config) }
				val saved = config.copy(
					model = config.provider.normalizedTranslationModel(config.model).orEmpty(),
					credentialVersion = if (replacement == null) config.credentialVersion else UUID.randomUUID().toString(),
				)
				val style = styles[styleSpinner.selectedItemPosition.coerceIn(styles.indices)]
				val aware = contextSwitch.isChecked
				usagePanel.saveLimit(saved) {
					if (replacement != null && runCatching { secrets.put(saved, replacement) }.isFailure) {
						Toast.makeText(context, R.string.novel_translation_key_save_failed, Toast.LENGTH_LONG).show()
						return@saveLimit
					}
					if (settings.saveAiSettings(saved, style, aware)) onSettingsChanged()
					dialog.dismiss()
					onSaved()
				}
			}
		}
		dialog.show()
	}

	private fun LinearLayout.addLabeledView(labelRes: Int, view: View) {
		addView(TextView(context).apply { setText(labelRes); setPadding(0, dp(8), 0, dp(4)) }, matchWidth())
		addView(view, matchWidth())
	}

	private fun compactSpinnerAdapter(labels: List<String>, foreground: Int): ArrayAdapter<String> =
		object : ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, labels) {
			override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
				super.getView(position, convertView, parent).also { view ->
					(view as? TextView)?.apply {
						setSingleLine(false)
						maxLines = 3
						ellipsize = null
						textSize = 12f
						setTextColor(foreground)
					}
				}
		}.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

	private fun matchWidth() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
	private fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
	private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
}
