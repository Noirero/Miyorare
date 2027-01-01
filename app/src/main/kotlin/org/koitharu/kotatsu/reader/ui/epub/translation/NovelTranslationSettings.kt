package org.koitharu.kotatsu.reader.ui.epub.translation

import org.koitharu.kotatsu.favourites.data.FavouriteSpace

import android.content.Context

internal data class NovelTranslationPresentationMigration(
	val bilingual: Boolean,
	val version: Int,
	val shouldPersist: Boolean,
)

/**
 * Presentation policy is deliberately independent from translation/cache identity.
 *
 * Version 0 shipped Bilingual as the implicit default and also persisted that implicit value on the
 * first translation. That means an old stored `true` cannot reliably be distinguished from an
 * explicit user choice. Version 1 therefore performs one compatibility reset to Translated Only;
 * subsequent explicit Bilingual choices are preserved normally.
 */
internal object NovelTranslationPresentationPolicy {
	const val CURRENT_VERSION = 1
	val defaultDisplayMode: NovelTranslationDisplayMode = NovelTranslationDisplayMode.TRANSLATED_ONLY
	val defaultBilingual: Boolean = false

	fun migrate(storedVersion: Int, storedBilingual: Boolean?): NovelTranslationPresentationMigration {
		if (storedVersion >= CURRENT_VERSION) {
			return NovelTranslationPresentationMigration(
				bilingual = storedBilingual ?: defaultBilingual,
				version = storedVersion,
				shouldPersist = false,
			)
		}
		return NovelTranslationPresentationMigration(
			bilingual = defaultBilingual,
			version = CURRENT_VERSION,
			shouldPersist = true,
		)
	}
}

internal data class NovelTranslationLegacyProviderMigration(
	val engine: NovelTranslationEngineKind,
	val provider: NovelAiProvider,
)

internal fun legacyBuiltInProviderMigration(
	storedProviderId: String?,
	lastRemoteProviderId: String?,
): NovelTranslationLegacyProviderMigration? {
	if (storedProviderId != LEGACY_BUILT_IN_PROVIDER_ID) return null
	return NovelTranslationLegacyProviderMigration(
		engine = NovelTranslationEngineKind.ONLINE,
		provider = NovelAiProvider.fromId(lastRemoteProviderId),
	)
}

private const val LEGACY_BUILT_IN_PROVIDER_ID = "built_in"

/**
 * Lightweight Novel translation preferences.
 *
 * These preferences intentionally live outside AppSettings: translation providers are optional and
 * must not add work to application startup. Secrets are never stored here; see
 * [NovelTranslationSecrets].
 */
class NovelTranslationSettings(context: Context, private val space: FavouriteSpace) {

	internal val applicationContext: Context = context.applicationContext
	internal val buttonPreferences by lazy { TranslationButtonPreferences(applicationContext, space) }
	internal val isPrivate get() = space == FavouriteSpace.PRIVATE
	private val prefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

	init {
		migrateRemovedBuiltInStateIfNeeded()
		migratePresentationPolicyIfNeeded()
	}

	/** Manual translation defaults to visible text; automatic scope is configured separately per novel. */
	var manualScope: NovelTranslationScope
		get() = NovelTranslationScope.fromId(prefs.getString(KEY_MANUAL_SCOPE, null))
		set(value) = prefs.edit().putString(KEY_MANUAL_SCOPE, value.id).apply()

	var engine: NovelTranslationEngineKind
		get() = NovelTranslationEngineKind.fromId(prefs.getString(KEY_ENGINE, null))
		set(value) = prefs.edit().putString(KEY_ENGINE, value.id).apply()

	var provider: NovelAiProvider
		get() = NovelAiProvider.fromId(prefs.getString(KEY_PROVIDER, null))
		set(value) = prefs.edit().putString(KEY_PROVIDER, value.id).apply()

	var sourceLanguage: String
		get() = prefs.getString(KEY_SOURCE_LANGUAGE, LANGUAGE_AUTO) ?: LANGUAGE_AUTO
		set(value) = prefs.edit().putString(KEY_SOURCE_LANGUAGE, value.ifBlank { LANGUAGE_AUTO }).apply()

	var targetLanguage: String
		get() = prefs.getString(KEY_TARGET_LANGUAGE, DEFAULT_TARGET_LANGUAGE) ?: DEFAULT_TARGET_LANGUAGE
		set(value) = prefs.edit().putString(KEY_TARGET_LANGUAGE, value.ifBlank { DEFAULT_TARGET_LANGUAGE }).apply()

	/** Presentation preference only; it deliberately does not participate in semantic cache identity. */
	var bilingual: Boolean
		get() = prefs.getBoolean(KEY_BILINGUAL, NovelTranslationPresentationPolicy.defaultBilingual)
		set(value) = prefs.edit()
			.putBoolean(KEY_BILINGUAL, value)
			.putInt(KEY_PRESENTATION_POLICY_VERSION, NovelTranslationPresentationPolicy.CURRENT_VERSION)
			.apply()

	fun isAutoTranslateEnabled(mangaId: Long): Boolean =
		mangaId > 0L && prefs.getBoolean(autoTranslateKey(mangaId), false)

	/**
	 * Each novel needs a fresh opt-in after an AI provider, endpoint or key change.
	 */
	fun isAutoTranslateActive(mangaId: Long, selection: NovelTranslationSelection = currentSelection()): Boolean {
		if (!isAutoTranslateEnabled(mangaId)) return false
		val saved = prefs.getString(autoTranslateBindingKey(mangaId), null) ?: return false
		return saved == NovelAutoTranslationPolicy.providerBinding(selection.engine, selection.aiConfiguration)
	}

	/** Legacy opt-ins without a stored mode remain chapter-scoped. */
	fun autoTranslateMode(mangaId: Long, selection: NovelTranslationSelection = currentSelection()): NovelAutoTranslationMode =
		if (!isAutoTranslateActive(mangaId, selection)) NovelAutoTranslationMode.OFF
		else NovelAutoTranslationMode.fromStored(prefs.getString(autoTranslateModeKey(mangaId), null))

	fun setAutoTranslateMode(mangaId: Long, mode: NovelAutoTranslationMode) {
		if (mangaId <= 0L) return
		prefs.edit().apply {
			val enabled = mode != NovelAutoTranslationMode.OFF
			putBoolean(autoTranslateKey(mangaId), enabled)
			if (enabled) {
				putString(autoTranslateModeKey(mangaId), mode.id)
				val selection = currentSelection()
				val binding = NovelAutoTranslationPolicy.providerBinding(selection.engine, selection.aiConfiguration)
				putString(autoTranslateBindingKey(mangaId), binding)
			} else {
				remove(autoTranslateBindingKey(mangaId))
			}
		}.apply()
	}

	/** Existing callers only disable automatic translation or enable the historical chapter mode. */
	fun setAutoTranslateEnabled(mangaId: Long, enabled: Boolean) =
		setAutoTranslateMode(mangaId, if (enabled) NovelAutoTranslationMode.CHAPTER else NovelAutoTranslationMode.OFF)

	internal fun manualSelection(): NovelTranslationSelection = currentSelection().copy(scope = manualScope)

	internal fun validLanguagePair(): Boolean =
		sourceLanguage == LANGUAGE_AUTO || !sourceLanguage.equals(targetLanguage, ignoreCase = true)

	fun currentSelection(): NovelTranslationSelection {
		val selectedEngine = engine
		return NovelTranslationSelection(
			engine = selectedEngine,
			sourceLanguage = sourceLanguage,
			targetLanguage = targetLanguage,
			style = style,
			contextAware = selectedEngine == NovelTranslationEngineKind.AI && contextAware,
			displayMode = if (bilingual) NovelTranslationDisplayMode.BILINGUAL else NovelTranslationPresentationPolicy.defaultDisplayMode,
			aiConfiguration = if (selectedEngine == NovelTranslationEngineKind.AI) NovelAiTranslationConfiguration.from(this) else null,
		)
	}

	/** Models are provider-scoped so changing providers never reuses a different provider's model. */
	var model: String
		get() = model(provider)
		set(value) = setModel(provider, value)

	fun model(provider: NovelAiProvider): String =
		prefs.getString(providerKey(KEY_MODEL_PREFIX, provider), "").orEmpty()

	fun setModel(provider: NovelAiProvider, value: String) {
		prefs.edit().putString(providerKey(KEY_MODEL_PREFIX, provider), value.trim()).apply()
	}

	/**
	 * Optional provider-scoped override for accounts/regions that use a different endpoint.
	 * Empty means [NovelAiProvider.defaultBaseUrl].
	 */
	var baseUrlOverride: String
		get() = baseUrlOverride(provider)
		set(value) = setBaseUrlOverride(provider, value)

	fun baseUrlOverride(provider: NovelAiProvider): String =
		prefs.getString(providerKey(KEY_BASE_URL_PREFIX, provider), "").orEmpty()

	fun setBaseUrlOverride(provider: NovelAiProvider, value: String) {
		prefs.edit().putString(providerKey(KEY_BASE_URL_PREFIX, provider), value.trim()).apply()
	}

	var style: NovelTranslationStyle
		get() = NovelTranslationStyle.fromId(prefs.getString(KEY_STYLE, null))
		set(value) = prefs.edit().putString(KEY_STYLE, value.id).apply()

	var contextAware: Boolean
		get() = prefs.getBoolean(KEY_CONTEXT_AWARE, false)
		set(value) = prefs.edit().putBoolean(KEY_CONTEXT_AWARE, value).apply()

	/** DeepL free and paid accounts use different hosts. */
	var deeplFreeApi: Boolean
		get() = prefs.getBoolean(KEY_DEEPL_FREE, true)
		set(value) = prefs.edit().putBoolean(KEY_DEEPL_FREE, value).apply()

	/** Only an effective change should interrupt automatic translation. */
	internal fun saveAiSettings(config: NovelAiTranslationConfiguration, style: NovelTranslationStyle, contextAware: Boolean): Boolean {
		val current = NovelAiTranslationConfiguration.from(this)
		val sameOptions = if (config.provider.supportsPromptOptions) {
			current.model == config.provider.normalizedTranslationModel(config.model) &&
				this.style == style && this.contextAware == contextAware
		} else {
			current.deeplFreeApi == config.deeplFreeApi
		}
		if (current.provider == config.provider && current.credentialVersion == config.credentialVersion &&
			current.resolvedBaseUrl.translationBase() == config.resolvedBaseUrl.translationBase() && sameOptions
		) return false

		prefs.edit().apply {
			putString(KEY_PROVIDER, config.provider.id)
			putString(providerKey(KEY_CREDENTIAL_VERSION_PREFIX, config.provider), config.credentialVersion)
			putString(providerKey(KEY_MODEL_PREFIX, config.provider), config.model)
			putString(providerKey(KEY_BASE_URL_PREFIX, config.provider), config.baseUrlOverride)
			if (config.provider.protocol == NovelAiProtocol.DEEPL) {
				putBoolean(KEY_DEEPL_FREE, config.deeplFreeApi)
			} else {
				putString(KEY_STYLE, style.id)
				putBoolean(KEY_CONTEXT_AWARE, contextAware)
			}
		}.apply()
		return true
	}

	internal fun credentialVersion(provider: NovelAiProvider): String =
		prefs.getString(providerKey(KEY_CREDENTIAL_VERSION_PREFIX, provider), null).orEmpty()

	private fun migrateRemovedBuiltInStateIfNeeded() {
		if (prefs.getBoolean(KEY_BUILT_IN_REMOVAL_MIGRATED, false)) return
		val migration = legacyBuiltInProviderMigration(
			storedProviderId = prefs.getString(KEY_PROVIDER, null),
			lastRemoteProviderId = prefs.getString(LEGACY_KEY_LAST_REMOTE_AI_PROVIDER, null),
		)
		prefs.edit().apply {
			if (migration != null) {
				putString(KEY_ENGINE, migration.engine.id)
				putString(KEY_PROVIDER, migration.provider.id)
			}
			remove(LEGACY_KEY_LAST_REMOTE_AI_PROVIDER)
			putBoolean(KEY_BUILT_IN_REMOVAL_MIGRATED, true)
		}.apply()
		applicationContext.deleteSharedPreferences(LEGACY_OFFLINE_MODELS_PREFS_NAME)
	}

	private fun migratePresentationPolicyIfNeeded() {
		val migration = NovelTranslationPresentationPolicy.migrate(
			storedVersion = prefs.getInt(KEY_PRESENTATION_POLICY_VERSION, 0),
			storedBilingual = if (prefs.contains(KEY_BILINGUAL)) {
				prefs.getBoolean(KEY_BILINGUAL, NovelTranslationPresentationPolicy.defaultBilingual)
			} else {
				null
			},
		)
		if (!migration.shouldPersist) return
		prefs.edit()
			.putBoolean(KEY_BILINGUAL, migration.bilingual)
			.putInt(KEY_PRESENTATION_POLICY_VERSION, migration.version)
			.apply()
	}

	private fun providerKey(prefix: String, provider: NovelAiProvider) = "$prefix${provider.id}"
	// Legacy consent has no owner. Leave it inert until the reader opts in within each space.
	private fun autoTranslateKey(mangaId: Long) = "$KEY_AUTO_TRANSLATE_PREFIX${space.dbValue}_$mangaId"
	private fun autoTranslateBindingKey(mangaId: Long) = "$KEY_AUTO_TRANSLATE_BINDING_PREFIX${space.dbValue}_$mangaId"
	private fun autoTranslateModeKey(mangaId: Long) = "$KEY_AUTO_TRANSLATE_MODE_PREFIX${space.dbValue}_$mangaId"

	companion object {
		const val LANGUAGE_AUTO = "auto"
		const val DEFAULT_TARGET_LANGUAGE = "id"

		private const val PREFS_NAME = "novel_translation"
		private const val LEGACY_OFFLINE_MODELS_PREFS_NAME = "novel_translation_offline_models"
		private const val KEY_ENGINE = "engine"
		private const val KEY_MANUAL_SCOPE = "manual_scope"
		private const val KEY_PROVIDER = "provider"
		private const val LEGACY_KEY_LAST_REMOTE_AI_PROVIDER = "last_remote_ai_provider"
		private const val KEY_BUILT_IN_REMOVAL_MIGRATED = "built_in_removal_migrated"
		private const val KEY_SOURCE_LANGUAGE = "source_language"
		private const val KEY_TARGET_LANGUAGE = "target_language"
		private const val KEY_BILINGUAL = "bilingual"
		private const val KEY_PRESENTATION_POLICY_VERSION = "presentation_policy_version"
		private const val KEY_AUTO_TRANSLATE_PREFIX = "auto_translate_"
		private const val KEY_AUTO_TRANSLATE_BINDING_PREFIX = "auto_translate_binding_"
		private const val KEY_AUTO_TRANSLATE_MODE_PREFIX = "auto_translate_mode_"
		private const val KEY_MODEL_PREFIX = "model_"
		private const val KEY_BASE_URL_PREFIX = "base_url_"
		private const val KEY_CREDENTIAL_VERSION_PREFIX = "credential_version_"
		private const val KEY_STYLE = "style"
		private const val KEY_CONTEXT_AWARE = "context_aware"
		private const val KEY_DEEPL_FREE = "deepl_free_api"
	}
}

/** OFF is per-novel disabled. A previously enabled novel without a saved mode uses CHAPTER. */
enum class NovelAutoTranslationMode(val id: String) {
	OFF("off"),
	CHAPTER("chapter"),
	PAGE("page");

	companion object {
		fun fromStored(value: String?): NovelAutoTranslationMode =
			entries.firstOrNull { it.id == value && it != OFF } ?: CHAPTER
	}
}

enum class NovelTranslationScope(val id: String) {
	PAGE("page"),
	CHAPTER("chapter");

	companion object {
		fun fromId(value: String?): NovelTranslationScope = entries.firstOrNull { it.id == value } ?: PAGE
	}
}

enum class NovelTranslationEngineKind(val id: String) {
	ONLINE("online"),
	AI("ai");

	companion object {
		fun fromId(value: String?): NovelTranslationEngineKind = entries.firstOrNull { it.id == value } ?: ONLINE
	}
}

enum class NovelTranslationStyle(val id: String) {
	NATURAL("natural"),
	LITERAL("literal"),
	NOVEL("novel");

	companion object {
		fun fromId(value: String?): NovelTranslationStyle = entries.firstOrNull { it.id == value } ?: NATURAL
	}
}

enum class NovelAiProtocol {
	OPENAI_COMPATIBLE,
	ANTHROPIC,
	DEEPL,
}

/**
 * Provider registry. Model names are intentionally not hard-coded here because providers rotate
 * models frequently. The UI should discover models when possible and always allow manual entry.
 */
enum class NovelAiProvider(
	val id: String,
	val displayName: String,
	val protocol: NovelAiProtocol,
	val defaultBaseUrl: String,
	val supportsModelDiscovery: Boolean,
) {
	OPENAI(
		id = "openai",
		displayName = "OpenAI",
		protocol = NovelAiProtocol.OPENAI_COMPATIBLE,
		defaultBaseUrl = "https://api.openai.com/v1",
		supportsModelDiscovery = true,
	),
	GEMINI(
		id = "gemini",
		displayName = "Gemini",
		protocol = NovelAiProtocol.OPENAI_COMPATIBLE,
		defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
		supportsModelDiscovery = true,
	),
	CLAUDE(
		id = "claude",
		displayName = "Claude",
		protocol = NovelAiProtocol.ANTHROPIC,
		defaultBaseUrl = "https://api.anthropic.com/v1",
		supportsModelDiscovery = false,
	),
	DEEPL(
		id = "deepl",
		displayName = "DeepL",
		protocol = NovelAiProtocol.DEEPL,
		defaultBaseUrl = "https://api-free.deepl.com/v2",
		supportsModelDiscovery = false,
	),
	XAI(
		id = "xai",
		displayName = "Grok / xAI",
		protocol = NovelAiProtocol.OPENAI_COMPATIBLE,
		defaultBaseUrl = "https://api.x.ai/v1",
		supportsModelDiscovery = true,
	),
	QWEN(
		id = "qwen",
		displayName = "Qwen",
		protocol = NovelAiProtocol.OPENAI_COMPATIBLE,
		// International shared endpoint. Workspace-specific/other-region accounts can override it.
		defaultBaseUrl = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
		supportsModelDiscovery = true,
	),
	GLM(
		id = "glm",
		displayName = "GLM",
		protocol = NovelAiProtocol.OPENAI_COMPATIBLE,
		defaultBaseUrl = "https://open.bigmodel.cn/api/paas/v4",
		supportsModelDiscovery = true,
	),
	KIMI(
		id = "kimi",
		displayName = "Kimi",
		protocol = NovelAiProtocol.OPENAI_COMPATIBLE,
		defaultBaseUrl = "https://api.moonshot.cn/v1",
		supportsModelDiscovery = true,
	),
	CUSTOM(
		id = "custom",
		displayName = "Custom / OpenAI-compatible",
		protocol = NovelAiProtocol.OPENAI_COMPATIBLE,
		defaultBaseUrl = "",
		supportsModelDiscovery = true,
	);

	companion object {
		fun fromId(value: String?): NovelAiProvider = entries.firstOrNull { it.id == value } ?: GEMINI
	}
}
