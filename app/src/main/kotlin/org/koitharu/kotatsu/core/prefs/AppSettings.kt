package org.koitharu.kotatsu.core.prefs

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import androidx.annotation.FloatRange
import androidx.annotation.IntRange
import androidx.appcompat.app.AppCompatDelegate
import androidx.collection.ArraySet
import androidx.core.content.edit
import androidx.core.os.LocaleListCompat
import androidx.documentfile.provider.DocumentFile
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.kanade.tachiyomi.util.lang.Hash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.mihon.model.ExternalRepoInfo
import org.koitharu.kotatsu.settings.sources.catalog.ExtensionInstallMode
import org.koitharu.kotatsu.settings.sources.catalog.ExtensionStoreRegistryState
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.ZoomMode
import org.koitharu.kotatsu.core.network.DoHProvider
import org.koitharu.kotatsu.core.prefs.DetailsUiMode.COMPACT
import org.koitharu.kotatsu.core.util.ext.connectivityManager
import org.koitharu.kotatsu.core.util.ext.getEnumValue
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeChanges
import org.koitharu.kotatsu.core.util.ext.putAll
import org.koitharu.kotatsu.core.util.ext.putEnumValue
import org.koitharu.kotatsu.core.util.ext.takeIfReadable
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import org.koitharu.kotatsu.explore.data.SourcesSortOrder
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteListLoadingMode
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.find
import org.koitharu.kotatsu.parsers.util.mapNotNullToSet
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.nullIfEmpty
import org.koitharu.kotatsu.reader.domain.ReaderColorFilter
import org.koitharu.kotatsu.reader.domain.ReaderCustomTint
import org.koitharu.kotatsu.reader.domain.ReaderTintBlendMode
import org.koitharu.kotatsu.search.domain.SearchResultCache
import org.koitharu.kotatsu.scrobbling.discord.DiscordActivity
import org.koitharu.kotatsu.scrobbling.discord.DiscordFailureCode
import org.koitharu.kotatsu.scrobbling.discord.DiscordFailureEntry
import org.koitharu.kotatsu.scrobbling.discord.DiscordFailureLog
import org.koitharu.kotatsu.scrobbling.discord.DiscordMemberDisplay
import org.koitharu.kotatsu.scrobbling.discord.DiscordPreferencePolicy
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceOptions
import org.koitharu.kotatsu.scrobbling.discord.DiscordPresenceProfile
import org.koitharu.kotatsu.scrobbling.discord.DiscordPrivateBehaviour
import org.koitharu.kotatsu.scrobbling.discord.DiscordRestore
import java.io.File
import java.net.Proxy
import java.util.UUID
import java.util.EnumSet
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppSettings @Inject constructor(@ApplicationContext context: Context) {

	internal val discordRestorePending = DiscordRestore.pending(context).exists() &&
		runCatching { DiscordRestore.sanitize(context) }.isFailure
	private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
	private val mangaDetailsStyleLock = ReentrantLock()
	// Serialize active download-root publication with confirmed physical removal.
	internal val downloadDestinationMutationLock = Any()
	private val discordCredentials = context.getSharedPreferences("miyorare_discord_credentials", Context.MODE_PRIVATE)
	private val discordChoice = context.getSharedPreferences("discord_provider", Context.MODE_PRIVATE)
	private val json = Json { ignoreUnknownKeys = true }
	private val onboardingInstallIdFile = File(context.noBackupFilesDir, "onboarding_install_id")
	private val connectivityManager = context.connectivityManager
	private val mangaListBadgesDefault = ArraySet(context.resources.getStringArray(R.array.values_list_badges))

	init {
		// Capture before any migration/default writes to preserve the legacy appearance default.
		val initial = prefs.all
		val hadExistingPreferencesOnInit = initial.isNotEmpty()
		purgeLegacyDiscordCredentials()
		val repairs = DiscordPreferencePolicy.repairs(initial)
		if (repairs.isNotEmpty()) prefs.edit { putAll(repairs) }
		if (!discordRestorePending && discordChoice.contains("package") && !prefs.contains(KEY_DISCORD_PROVIDER)) {
			prefs.edit { putString(KEY_DISCORD_PROVIDER, discordChoice.all["package"] as? String ?: "") }
		}
		val borderKey = MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE
		if (MiyorareFavouritesCardBorderStyle.isRetired(prefs.getString(borderKey, null))) {
			prefs.edit { putEnumValue(borderKey, MiyorareFavouritesCardBorderStyle.DEFAULT) }
		}
		if (!prefs.contains(MiyorareAppearance.KEY_DESIGN_STYLE)) {
			prefs.edit {
				putEnumValue(
					MiyorareAppearance.KEY_DESIGN_STYLE,
					if (hadExistingPreferencesOnInit) MiyorareDesignStyle.CLASSIC else MiyorareDesignStyle.MODERN,
				)
			}
		}
		if (!prefs.getBoolean(KEY_PRELOAD_POLICIES_RESET, false)) {
			prefs.edit {
				putString(KEY_PREFETCH_CONTENT, "1")
				putBoolean(KEY_PRELOAD_POLICIES_RESET, true)
			}
		}
	}
	private val onboardingInstallId by lazy {
		runCatching {
			onboardingInstallIdFile.parentFile?.mkdirs()
			if (onboardingInstallIdFile.exists()) {
				onboardingInstallIdFile.readText().trim().ifBlank { throw IllegalStateException() }
			} else {
				val value = UUID.randomUUID().toString()
				onboardingInstallIdFile.writeText(value)
				value
			}
		}.getOrElse {
			UUID.randomUUID().toString()
		}
	}

	var listMode: ListMode
		get() = prefs.getEnumValue(KEY_LIST_MODE, ListMode.GRID)
		set(value) = prefs.edit { putEnumValue(KEY_LIST_MODE, value) }

	val theme: Int
		get() = prefs.getString(KEY_THEME, null)?.toIntOrNull()
			?: AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM

	fun setTheme(mode: Int) = prefs.edit {
		putString(KEY_THEME, mode.toString())
	}

	val colorScheme: ColorScheme
		get() = prefs.getEnumValue(KEY_COLOR_THEME, ColorScheme.default)

	fun setColorScheme(value: ColorScheme) = prefs.edit {
		putEnumValue(KEY_COLOR_THEME, value)
	}

	val isAmoledTheme: Boolean
		get() = prefs.getBoolean(KEY_THEME_AMOLED, false)

	fun setAmoledTheme(enabled: Boolean) = prefs.edit {
		putBoolean(KEY_THEME_AMOLED, enabled)
	}

	val miyorareDesignStyle: MiyorareDesignStyle
		get() = prefs.getEnumValue(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN)

	val miyorareSettingsIconStyle: MiyorareSettingsIconStyle
		get() = prefs.getEnumValue(MiyorareAppearance.KEY_SETTINGS_ICON_STYLE, MiyorareSettingsIconStyle.FOLLOW_THEME)

	val miyorareFavouritesCardBorderStyle: MiyorareFavouritesCardBorderStyle
		get() = prefs.getEnumValue(
			MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE,
			MiyorareFavouritesCardBorderStyle.DEFAULT,
		)

	fun setMiyorareDesignStyle(value: MiyorareDesignStyle) = prefs.edit {
		putEnumValue(MiyorareAppearance.KEY_DESIGN_STYLE, value)
	}

	val miyorareThemePreset: MiyorareThemePreset
		get() = prefs.getEnumValue(MiyorareAppearance.KEY_THEME_PRESET, MiyorareThemePreset.MIYORARE)

	fun setMiyorareThemePreset(value: MiyorareThemePreset) = prefs.edit {
		putEnumValue(MiyorareAppearance.KEY_THEME_PRESET, value)
	}

	val miyorareModernPaletteSource: MiyorareModernPaletteSource
		get() = MiyorareModernPaletteSource.fromStoredValue(
			prefs.getString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, null),
		)

	fun setMiyorareModernPaletteSource(value: MiyorareModernPaletteSource) = prefs.edit {
		putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, value.name)
	}

	val miyorareCustomAccent: String
		get() = MiyorareAppearance.normalizeAccent(
			prefs.getString(MiyorareAppearance.KEY_CUSTOM_ACCENT, null).orEmpty(),
		) ?: MiyorareAppearance.DEFAULT_CUSTOM_ACCENT

	/** Returns false without replacing the saved accent when [value] is not #RRGGBB. */
	fun setMiyorareCustomAccent(value: String): Boolean {
		val normalized = MiyorareAppearance.normalizeAccent(value) ?: return false
		prefs.edit { putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, normalized) }
		return true
	}

	var isMiyorareCustomBackgroundColorSync: Boolean
		get() = prefs.getBoolean(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC, true)
		set(value) = prefs.edit { putBoolean(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC, value) }

	var miyorareCustomBackgroundIntensity: MiyorareCustomBackgroundIntensity
		get() = prefs.getEnumValue(
			MiyorareAppearance.KEY_CUSTOM_BACKGROUND_INTENSITY,
			MiyorareCustomBackgroundIntensity.BALANCED,
		)
		set(value) = prefs.edit { putEnumValue(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_INTENSITY, value) }

	val miyorareAdaptivePalette: MiyorareAdaptivePalette?
		get() {
			if (!isMiyorareCustomBackgroundColorSync) return null
			return MiyorareAppearance.resolveAdaptivePalette(
				primary = prefs.getString(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_PRIMARY, null),
				secondary = prefs.getString(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_SECONDARY, null),
				tertiary = prefs.getString(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_TERTIARY, null),
				intensity = miyorareCustomBackgroundIntensity,
			)
		}

	val miyorareCustomBackgroundRevision: Int
		get() = prefs.getInt(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_REVISION, 0)

	/** Reset theme-only choices while preserving list, reader, navigation and content preferences. */
	fun resetMiyorareAppearance() = prefs.edit {
		putString(SurfaceStyles.KEY, SurfaceStyles().encode())
		putEnumValue(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN)
		putEnumValue(MiyorareAppearance.KEY_SETTINGS_ICON_STYLE, MiyorareSettingsIconStyle.FOLLOW_THEME)
		putInt(MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY, MiyorareAppearance.DEFAULT_TITLE_OPACITY)
		putEnumValue(MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE, MiyorareFavouritesCardBorderStyle.DEFAULT)
		putEnumValue(MiyorareAppearance.KEY_THEME_PRESET, MiyorareThemePreset.MIYORARE)
		putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, MiyorareAppearance.DEFAULT_CUSTOM_ACCENT)
		putBoolean(MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC, true)
		putEnumValue(
			MiyorareAppearance.KEY_CUSTOM_BACKGROUND_INTENSITY,
			MiyorareCustomBackgroundIntensity.BALANCED,
		)
		putString(VisualEffectPreferences.KEY_LEVEL, VisualEffectLevel.BALANCED.name)
		putString(KEY_THEME, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM.toString())
		putEnumValue(KEY_COLOR_THEME, ColorScheme.default)
		putBoolean(KEY_THEME_AMOLED, false)
	}

	val isStatusBarHidden: Boolean
		get() = prefs.getBoolean(KEY_HIDE_STATUS_BAR, false)

	var isOnboardingCompleted: Boolean
		get() = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)
			&& prefs.getString(KEY_ONBOARDING_INSTALL_ID, null) == onboardingInstallId
		set(value) = prefs.edit {
			putBoolean(KEY_ONBOARDING_COMPLETED, value)
			if (value) {
				putString(KEY_ONBOARDING_INSTALL_ID, onboardingInstallId)
			} else {
				remove(KEY_ONBOARDING_INSTALL_ID)
			}
		}

	var mainNavItems: List<NavItem>
		get() = MainNavigationPreferences.primary(
			runCatching { prefs.getString(KEY_NAV_MAIN, null) }.getOrNull()?.split(','),
			NavItem.entries.filter { it.isAvailable(this) }.toSet(),
		)
		set(value) {
			val slots = MainNavigationPreferences.configurable(value.map { it.name })
			prefs.edit { putString(KEY_NAV_MAIN, slots.joinToString(",") { it.name }) }
		}

	var discoveryProvider: String
		get() = runCatching { prefs.getString("discovery_provider", "ANILIST") }.getOrNull() ?: "ANILIST"
		set(value) { prefs.edit { putString("discovery_provider", value) } }

	var discoveryFilter: String
		get() = runCatching { prefs.getString("discovery_filter", "ALL") }.getOrNull() ?: "ALL"
		set(value) { prefs.edit { putString("discovery_filter", value) } }

	val isNavLabelsVisible: Boolean
		get() = prefs.getBoolean(KEY_NAV_LABELS, true)

	/** Missing or malformed restored preferences retain the existing navigation appearance. */
	val isNavBackgroundSolid: Boolean
		get() = try {
			prefs.getBoolean(KEY_NAV_SOLID_BACKGROUND, false)
		} catch (_: ClassCastException) {
			false
		}

	val isNavBarPinned: Boolean
		get() = prefs.getBoolean(KEY_NAV_PINNED, false)

	/** Existing installs keep the right-hand Continue Reading button. */
	val isContinueButtonOnLeft: Boolean
		get() = prefs.getString(KEY_NAV_CONTINUE_POSITION, "RIGHT") == "LEFT"

	val isLegacyNavigationBar: Boolean
		get() = prefs.getBoolean(KEY_NAV_LEGACY, false)

	internal fun bottomNavLayout(normalModern: Boolean) = BottomNavLayout.resolve(
		normalModern, if (normalModern) prefs.readNormalNavLayout() else null, isLegacyNavigationBar,
	)

	internal val hasNormalNavLayout: Boolean
		get() = BottomNavLayout.explicit(prefs.readNormalNavLayout()) != null

	val isMainFabEnabled: Boolean
		get() = prefs.getBoolean(KEY_MAIN_FAB, true)

	/**
	 * Version name of the app update whose home screen prompt was dismissed. Stored rather than a
	 * plain flag so a newer release brings the prompt back on its own.
	 */
	var dismissedUpdateVersion: String?
		get() = prefs.getString(KEY_UPDATE_PROMPT_DISMISSED, null)
		set(value) = prefs.edit { putString(KEY_UPDATE_PROMPT_DISMISSED, value) }

	var gridSize: Int
		get() = prefs.getInt(KEY_GRID_SIZE, 100)
		set(value) = prefs.edit { putInt(KEY_GRID_SIZE, value) }

	// Global UI scale as a percent (85 = smaller, 100 = default, 115 = larger). Applied by overriding
	// densityDpi in BaseActivity.attachBaseContext, so it scales everything. It sits on top of the
	// automatic per-screen baseline there, so 100 means "the reference look" on every device.
	var uiScalePercent: Int
		get() = prefs.getInt(KEY_UI_SCALE, 100)
		set(value) = prefs.edit { putInt(KEY_UI_SCALE, value) }

	var isTitleOverCover: Boolean
		get() = prefs.getBoolean(KEY_TITLE_OVER_COVER, true)
		set(value) = prefs.edit { putBoolean(KEY_TITLE_OVER_COVER, value) }

	var isTitleTapToReadEnabled: Boolean
		get() = prefs.getBoolean(KEY_TITLE_TAP_TO_READ, false)
		set(value) = prefs.edit { putBoolean(KEY_TITLE_TAP_TO_READ, value) }

	fun getChapterReadOverrides(mangaId: Long, space: FavouriteSpace = FavouriteSpace.NORMAL): Map<Long, Boolean> {
		val key = chapterReadKey(mangaId, space)
		return prefs.getStringSet(key, emptySet()).orEmpty().mapNotNull { entry ->
			val separator = entry.lastIndexOf(':')
			if (separator <= 0) return@mapNotNull null
			val chapterId = entry.substring(0, separator).toLongOrNull() ?: return@mapNotNull null
			val isRead = when (entry.substring(separator + 1)) {
				"1" -> true
				"0" -> false
				else -> return@mapNotNull null
			}
			chapterId to isRead
		}.toMap()
	}

	fun shouldResetChapterPage(mangaId: Long, chapterId: Long, space: FavouriteSpace): Boolean =
		getChapterReadOverrides(mangaId, space)[chapterId] == false ||
			getChapterPageResetStamp(mangaId, chapterId, space.dbValue) < 0

	fun setChapterReadOverride(mangaId: Long, chapterId: Long, isRead: Boolean, space: FavouriteSpace = FavouriteSpace.NORMAL) {
		val key = chapterReadKey(mangaId, space)
		val prefix = "$chapterId:"
		val values = prefs.getStringSet(key, emptySet()).orEmpty().toMutableSet()
		values.removeAll { it.startsWith(prefix) }
		values.add(prefix + if (isRead) "1" else "0")
		prefs.edit { putStringSet(key, values) }
	}

    /**
     * Persistent page-reset generation, independent of the manual read flag.
     * Negative: a manual unread invalidated the previous page; positive: the next
     * real Reader visit has committed a fresh page. Absolute value is the generation.
     * This also protects against process death between the gesture and DB cleanup.
     */
    private fun chapterPageResetKey(mangaId: Long, chapterId: Long, space: Int): String =
        "chapter_page_reset_stamp_${mangaId}_${chapterId}_${space}"

    fun getChapterPageResetStamp(mangaId: Long, chapterId: Long, space: Int = 0): Long {
        // Normal-space fallback preserves pending reset markers from pre-release builds.
        val legacy = if (space == 0) prefs.getLong(
            "chapter_page_reset_stamp_${mangaId}_${chapterId}", 0L,
        ) else 0L
        return prefs.getLong(chapterPageResetKey(mangaId, chapterId, space), legacy)
    }

    fun markChapterPageResetPending(mangaId: Long, chapterId: Long, space: Int = 0): Long = synchronized(prefs) {
        val key = chapterPageResetKey(mangaId, chapterId, space)
        val old = getChapterPageResetStamp(mangaId, chapterId, space)
        val next = -(kotlin.math.abs(old) + 1L)
        prefs.edit { putLong(key, next) }
        next
    }

    fun completeChapterPageReset(mangaId: Long, chapterId: Long, expected: Long, space: Int = 0) {
        if (expected >= 0) return
        synchronized(prefs) {
            if (getChapterPageResetStamp(mangaId, chapterId, space) == expected) {
                prefs.edit { putLong(chapterPageResetKey(mangaId, chapterId, space), -expected) }
            }
        }
    }

	fun setChapterReadOverrides(mangaId: Long, overrides: Map<Long, Boolean>, space: FavouriteSpace = FavouriteSpace.NORMAL) {
		val key = chapterReadKey(mangaId, space)
		prefs.edit {
			if (overrides.isEmpty()) {
				remove(key)
			} else {
				putStringSet(
					key,
					overrides.mapTo(LinkedHashSet(overrides.size)) { (chapterId, isRead) ->
						"$chapterId:" + if (isRead) "1" else "0"
					},
				)
			}
		}
	}

	var isDuplicateCheckEnabled: Boolean
		get() = prefs.getBoolean(KEY_CHECK_DUPLICATES, true)
		set(value) = prefs.edit { putBoolean(KEY_CHECK_DUPLICATES, value) }

	/** Whether replacing a duplicate carries reading progress, bookmarks and trackers over. */
	var isDuplicateProgressMigrated: Boolean
		get() = prefs.getBoolean(KEY_MIGRATE_DUPLICATE_PROGRESS, true)
		set(value) = prefs.edit { putBoolean(KEY_MIGRATE_DUPLICATE_PROGRESS, value) }

	var isGridSpacingIncreased: Boolean
		get() = prefs.getBoolean(KEY_GRID_SPACING_INCREASED, false)
		set(value) = prefs.edit { putBoolean(KEY_GRID_SPACING_INCREASED, value) }

	var gridSizePages: Int
		get() = prefs.getInt(KEY_GRID_SIZE_PAGES, 100)
		set(value) = prefs.edit { putInt(KEY_GRID_SIZE_PAGES, value) }

	val isQuickFilterEnabled: Boolean
		get() = prefs.getBoolean(KEY_QUICK_FILTER, true)

	val isBackdropEnabled: Boolean
		get() = prefs.getBoolean(KEY_DETAILS_BACKDROP, true)

	var backdropBlurAmount: Int
		get() {
			val raw = prefs.getInt(KEY_DETAILS_BACKDROP_BLUR_AMOUNT, 2)
			return when {
				raw <= 0 -> 0
				raw == 1 -> 1
				else -> 2
			}
		}
		set(value) = prefs.edit { putInt(KEY_DETAILS_BACKDROP_BLUR_AMOUNT, value) }

	var historyListMode: ListMode
		get() = prefs.getEnumValue(KEY_LIST_MODE_HISTORY, listMode)
		set(value) = prefs.edit { putEnumValue(KEY_LIST_MODE_HISTORY, value) }

	var suggestionsListMode: ListMode
		get() = prefs.getEnumValue(KEY_LIST_MODE_SUGGESTIONS, listMode)
		set(value) = prefs.edit { putEnumValue(KEY_LIST_MODE_SUGGESTIONS, value) }

	var favoritesListMode: ListMode
		get() = prefs.getEnumValue(KEY_LIST_MODE_FAVORITES, listMode)
		set(value) = prefs.edit { putEnumValue(KEY_LIST_MODE_FAVORITES, value) }

	var isNsfwContentDisabled: Boolean
		get() = prefs.getBoolean(KEY_DISABLE_NSFW, false)
		set(value) {
			if (value == isNsfwContentDisabled) return
			SearchResultCache.mutatePolicy { prefs.edit { putBoolean(KEY_DISABLE_NSFW, value) } }
		}

	var appLocales: LocaleListCompat
		get() {
			val raw = prefs.getString(KEY_APP_LOCALE, null)
			return LocaleListCompat.forLanguageTags(raw)
		}
		set(value) {
			prefs.edit {
				putString(KEY_APP_LOCALE, value.toLanguageTags())
			}
		}

	var isReaderDoubleOnLandscape: Boolean
		get() = prefs.getBoolean(KEY_READER_DOUBLE_PAGES, false)
		set(value) = prefs.edit { putBoolean(KEY_READER_DOUBLE_PAGES, value) }

	var isReaderDoubleOnFoldable: Boolean
		get() = prefs.getBoolean(KEY_READER_DOUBLE_FOLDABLE, false)
		set(value) = prefs.edit { putBoolean(KEY_READER_DOUBLE_FOLDABLE, value) }

	@get:FloatRange(0.0, 1.0)
	var readerDoublePagesSensitivity: Float
		get() = prefs.getFloat(KEY_READER_DOUBLE_PAGES_SENSITIVITY, 0.5f)
		set(@FloatRange(0.0, 1.0) value) = prefs.edit { putFloat(KEY_READER_DOUBLE_PAGES_SENSITIVITY, value) }

	val readerScreenOrientation: Int
		get() = prefs.getString(KEY_READER_ORIENTATION, null)?.toIntOrNull()
			?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

	val isReaderVolumeButtonsEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_VOLUME_BUTTONS, false)

	var epubFontSize: Int
		get() = prefs.getInt(KEY_EPUB_FONT_SIZE, 100)
		set(value) = prefs.edit { putInt(KEY_EPUB_FONT_SIZE, value.coerceIn(50, 200)) }

	var epubFontFamily: String
		get() = prefs.getString(KEY_EPUB_FONT_FAMILY, "serif") ?: "serif"
		set(value) = prefs.edit { putString(KEY_EPUB_FONT_FAMILY, value) }

	/** Id of the active Font Pack, or null for the built-in font. */
	var appFontPackId: String?
		get() = prefs.getString(KEY_APP_FONT_PACK_ID, null)?.takeIf { it.isNotEmpty() }
		set(value) = prefs.edit { putString(KEY_APP_FONT_PACK_ID, value) }

	/** Id of the active Icon Pack, or null for the built-in settings icons. */
	var appIconPackId: String?
		get() = prefs.getString(KEY_APP_ICON_PACK_ID, null)?.takeIf { it.isNotEmpty() }
		set(value) = prefs.edit { putString(KEY_APP_ICON_PACK_ID, value) }

	var epubFontWeight: Int
		get() = prefs.getInt(KEY_EPUB_FONT_WEIGHT, 400).coerceIn(300, 700)
		set(value) = prefs.edit { putInt(KEY_EPUB_FONT_WEIGHT, value.coerceIn(300, 700)) }

	var epubLineHeight: Int
		get() = prefs.getInt(KEY_EPUB_LINE_HEIGHT, 160)
		set(value) = prefs.edit { putInt(KEY_EPUB_LINE_HEIGHT, value.coerceIn(100, 240)) }

	var epubParagraphSpacing: Int
		get() = prefs.getInt(KEY_EPUB_PARAGRAPH_SPACING, 0)
		set(value) = prefs.edit { putInt(KEY_EPUB_PARAGRAPH_SPACING, value.coerceIn(0, 48)) }

	var epubHorizontalPadding: Int
		get() = prefs.getInt(KEY_EPUB_HORIZONTAL_PADDING, 20)
		set(value) = prefs.edit { putInt(KEY_EPUB_HORIZONTAL_PADDING, value.coerceIn(0, 64)) }

	var epubVerticalPadding: Int
		get() = prefs.getInt(KEY_EPUB_VERTICAL_PADDING, 112).coerceIn(0, 112)
		set(value) = prefs.edit { putInt(KEY_EPUB_VERTICAL_PADDING, value.coerceIn(0, 112)) }

	var epubTextAlign: String
		get() = prefs.getString(KEY_EPUB_TEXT_ALIGN, "justify") ?: "justify"
		set(value) = prefs.edit { putString(KEY_EPUB_TEXT_ALIGN, value) }

	var epubReadingMode: String
		get() = prefs.getString(KEY_EPUB_READING_MODE, "paged_ltr") ?: "paged_ltr"
		set(value) = prefs.edit { putString(KEY_EPUB_READING_MODE, value) }

	/** Speech rate for the novel text-to-speech, 0.25f..3f where 1f is the engine default. */
	var epubTtsSpeed: Float
		get() = prefs.getFloat(KEY_EPUB_TTS_SPEED, 1f).coerceIn(0.25f, 3f)
		set(value) = prefs.edit { putFloat(KEY_EPUB_TTS_SPEED, value) }

	/** Pitch for the novel text-to-speech, 0.5f..2f where 1f is the engine default. */
	var epubTtsPitch: Float
		get() = prefs.getFloat(KEY_EPUB_TTS_PITCH, 1f).coerceIn(0.5f, 2f)
		set(value) = prefs.edit { putFloat(KEY_EPUB_TTS_PITCH, value) }

	/**
	 * Which of the offered voices is selected, as an index rather than a name: the offer is the best
	 * few voices of whatever language is being read, so the same slot keeps working in every book.
	 */
	var epubTtsVoiceIndex: Int
		get() = prefs.getInt(KEY_EPUB_TTS_VOICE, 0)
		set(value) = prefs.edit { putInt(KEY_EPUB_TTS_VOICE, value) }

	var isEpubPagedTapGesturesEnabled: Boolean
		get() = prefs.getBoolean(KEY_EPUB_PAGED_TAP_GESTURES, false)
		set(value) = prefs.edit { putBoolean(KEY_EPUB_PAGED_TAP_GESTURES, value) }

	var isEpubPublisherStyleEnabled: Boolean
		get() = prefs.getBoolean(KEY_EPUB_PUBLISHER_STYLE, false)
		set(value) = prefs.edit { putBoolean(KEY_EPUB_PUBLISHER_STYLE, value) }

	var isEpubBionicReadingEnabled: Boolean
		get() = prefs.getBoolean(KEY_EPUB_BIONIC_READING, false)
		set(value) = prefs.edit { putBoolean(KEY_EPUB_BIONIC_READING, value) }

	// "system" | "white" | "gray" | "black" | "custom" - page colors of the EPUB reader only
	var epubTheme: String
		get() = prefs.getString(KEY_EPUB_THEME, "system") ?: "system"
		set(value) = prefs.edit { putString(KEY_EPUB_THEME, value) }

	var epubCustomBackgroundColor: Int
		get() = prefs.getInt(KEY_EPUB_CUSTOM_BACKGROUND_COLOR, 0xFFFFFFFF.toInt())
		set(value) = prefs.edit { putInt(KEY_EPUB_CUSTOM_BACKGROUND_COLOR, value) }

	var epubCustomTextColor: Int
		get() = prefs.getInt(KEY_EPUB_CUSTOM_TEXT_COLOR, 0xFF1B1B1F.toInt())
		set(value) = prefs.edit { putInt(KEY_EPUB_CUSTOM_TEXT_COLOR, value) }

	var epubCustomHighlightColor: Int
		get() = prefs.getInt(KEY_EPUB_CUSTOM_HIGHLIGHT_COLOR, 0xFFFFD54F.toInt())
		set(value) = prefs.edit { putInt(KEY_EPUB_CUSTOM_HIGHLIGHT_COLOR, value) }

	var epubCustomFontName: String
		get() = prefs.getString(KEY_EPUB_CUSTOM_FONT_NAME, "").orEmpty()
		set(value) = prefs.edit { putString(KEY_EPUB_CUSTOM_FONT_NAME, value) }

	var epubCustomFontRevision: Int
		get() = prefs.getInt(KEY_EPUB_CUSTOM_FONT_REVISION, 0)
		set(value) = prefs.edit { putInt(KEY_EPUB_CUSTOM_FONT_REVISION, value) }

	val isReaderZoomButtonsEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_ZOOM_BUTTONS, false)

	val isReaderControlAlwaysLTR: Boolean
		get() = prefs.getBoolean(KEY_READER_CONTROL_LTR, false)

	val isReaderNavigationInverted: Boolean
		get() = prefs.getBoolean(KEY_READER_NAVIGATION_INVERTED, false)

	val isReaderFullscreenEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_FULLSCREEN, true)

	val isReaderOptimizationEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_OPTIMIZE, false)

	val isReaderUpscaleEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_UPSCALE, false)

	var isChapterJumpDialogEnabled: Boolean
		get() = prefs.getBoolean(KEY_CHAPTER_JUMP_DIALOG, true)
		set(value) = prefs.edit { putBoolean(KEY_CHAPTER_JUMP_DIALOG, value) }

	/**
	 * The reader bottom bar layout: every control in the user's order, paired with whether it is
	 * shown. Hidden controls keep their slot so re-enabling one puts it back where it was.
	 * Serialized as a comma-separated list of names, hidden ones prefixed with '-'.
	 */
	var readerControlsLayout: List<Pair<ReaderControl, Boolean>>
		get() {
			val stored = prefs.getString(KEY_READER_CONTROLS, null)
				?.split(',')
				?.mapNotNull { token ->
					val name = token.trim()
					val control = ReaderControl.entries.find(name.removePrefix("-")) ?: return@mapNotNull null
					control to !name.startsWith('-')
				}
				?.distinctBy { it.first }
				.orEmpty()
			val base = stored.ifEmpty { legacyReaderControlsLayout() }
			// Controls introduced by a later version are appended, hidden.
			val known = base.mapToSet { it.first }
			return base + ReaderControl.entries.filterNot { it in known }.map { it to false }
		}
		set(value) = prefs.edit {
			putString(KEY_READER_CONTROLS, value.joinToString(",") { (c, isShown) -> if (isShown) c.name else "-${c.name}" })
		}

	/** Just the controls the bar renders, left to right. */
	val readerControls: List<ReaderControl>
		get() = readerControlsLayout.mapNotNull { (control, isShown) -> control.takeIf { isShown } }

	// Pre-ordering builds stored an unordered string set under a different key; read it once so an
	// update does not silently reset a customised bar.
	private fun legacyReaderControlsLayout(): List<Pair<ReaderControl, Boolean>> {
		val legacy = runCatching {
			prefs.getStringSet(KEY_READER_CONTROLS_LEGACY, null)
		}.getOrNull()
		val shown = if (legacy != null) {
			ReaderControl.entries.filter { it.name in legacy }
		} else {
			ReaderControl.DEFAULT
		}
		return shown.map { it to true }
	}

	val isOfflineCheckDisabled: Boolean
		get() = prefs.getBoolean(KEY_OFFLINE_DISABLED, false)

	var isAllFavouritesVisible: Boolean
		get() = prefs.getBoolean(KEY_ALL_FAVOURITES_VISIBLE, true)
		set(value) = prefs.edit { putBoolean(KEY_ALL_FAVOURITES_VISIBLE, value) }

	val isTrackerEnabled: Boolean
		get() = prefs.getBoolean(KEY_TRACKER_ENABLED, true)

	val isTrackerWifiOnly: Boolean
		get() = prefs.getBoolean(KEY_TRACKER_WIFI_ONLY, false)

	val trackerFrequencyFactor: Float
		get() = prefs.getString(KEY_TRACKER_FREQUENCY, null)?.toFloatOrNull() ?: 1f

	val isTrackerNsfwDisabled: Boolean
		get() = prefs.getBoolean(KEY_TRACKER_NO_NSFW, false)

	/** Entries the tracker should not spend a network request on, see [SMART_UPDATE_SKIP_COMPLETED] etc. */
	val trackerSmartUpdateRules: Set<String>
		get() = prefs.getStringSet(KEY_TRACKER_SMART_UPDATE, null).orEmpty()

	val isFeedSwipeGesturesEnabled: Boolean
		get() = prefs.getBoolean(KEY_FEED_SWIPE_GESTURES, true)

	/** Mark the Feed tab with a plain dot instead of the exact number of unread updates. */
	val isFeedCounterAsDot: Boolean
		get() = prefs.getBoolean(KEY_FEED_COUNTER_DOT, false)

	val trackerDownloadStrategy: TrackerDownloadStrategy
		get() = prefs.getEnumValue(KEY_TRACKER_DOWNLOAD, TrackerDownloadStrategy.DISABLED)

	fun consumeLegacyTrackerDownloadStrategy(): Boolean {
		val strategy = trackerDownloadStrategy
		if (strategy != TrackerDownloadStrategy.DISABLED) {
			prefs.edit { remove(KEY_TRACKER_DOWNLOAD) }
		}
		return strategy == TrackerDownloadStrategy.DOWNLOADED
	}

	val readerAnimation: ReaderAnimation
		get() = prefs.getEnumValue(KEY_READER_ANIMATION, ReaderAnimation.DEFAULT)

	val readerBackground: ReaderBackground
		get() = prefs.getEnumValue(KEY_READER_BACKGROUND, ReaderBackground.DEFAULT)

	val defaultReaderMode: ReaderMode
		get() = prefs.getEnumValue(KEY_READER_MODE, ReaderMode.STANDARD)

	val isReaderModeDetectionEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_MODE_DETECT, true)

	var isHistoryGroupingEnabled: Boolean
		get() = prefs.getBoolean(KEY_HISTORY_GROUPING, true)
		set(value) = prefs.edit { putBoolean(KEY_HISTORY_GROUPING, value) }

	var isUpdatedGroupingEnabled: Boolean
		get() = prefs.getBoolean(KEY_UPDATED_GROUPING, true)
		set(value) = prefs.edit { putBoolean(KEY_UPDATED_GROUPING, value) }

	// A single on/off toggle now: on = show the read-percentage pill, off = no indicator.
	var progressIndicatorMode: ProgressIndicatorMode
		get() {
			val value = try {
				prefs.getString(KEY_PROGRESS_INDICATORS, null)
			} catch (e: ClassCastException) {
				null
			}
			if (value == null) {
				val legacyEnabled = try {
					prefs.getBoolean(KEY_PROGRESS_INDICATORS, true)
				} catch (e: ClassCastException) {
					true
				}
				return if (legacyEnabled) ProgressIndicatorMode.PERCENT_READ else ProgressIndicatorMode.NONE
			}
			return prefs.getEnumValue(KEY_PROGRESS_INDICATORS, ProgressIndicatorMode.PERCENT_READ)
		}
		set(value) = prefs.edit { putEnumValue(KEY_PROGRESS_INDICATORS, value) }

	val exhentaiFullTitle: Boolean get() = prefs.getBoolean(KEY_EXHENTAI_FULL_TITLE, false)

	/** AppSettings has already loaded these preferences. Never wait on a style write at entry. */
	internal fun currentMangaDetailsVisualStyleOrNull(): MangaDetailsVisualStyle? {
		if (!mangaDetailsStyleLock.tryLock()) return null
		return try {
			readMangaDetailsVisualStyle()
		} finally {
			mangaDetailsStyleLock.unlock()
		}
	}

	private fun readMangaDetailsVisualStyle(): MangaDetailsVisualStyle =
		MangaDetailsVisualStyle.fromStoredValue(try {
			prefs.getString(KEY_MANGA_DETAILS_VISUAL_STYLE, null)
		} catch (_: ClassCastException) {
			null
		})

	/** Subscribe before the initial read so a concurrent apply cannot fall between them. */
	internal fun observeMangaDetailsVisualStyle(): Flow<MangaDetailsVisualStyle> =
		callbackFlow {
			val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
				if (key == null || key == KEY_MANGA_DETAILS_VISUAL_STYLE) trySend(Unit)
			}
			prefs.registerOnSharedPreferenceChangeListener(listener)
			trySend(Unit)
			awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
		}.conflate().map {
			mangaDetailsStyleLock.withLock { readMangaDetailsVisualStyle() }
		}.distinctUntilChanged().flowOn(Dispatchers.IO)

	internal suspend fun saveMangaDetailsVisualStyle(style: MangaDetailsVisualStyle): Boolean =
		withContext(Dispatchers.IO) {
			mangaDetailsStyleLock.withLock {
				val key = KEY_MANGA_DETAILS_VISUAL_STYLE
				val previous = prefs.all[key]
				if (previous == style.id) return@withLock true
				val saved = prefs.edit().putString(key, style.id).commit()
				if (!saved) {
					// A failed commit still updates SharedPreferences in memory. Restore the
					// previous raw value before preference observers can publish the selection.
					prefs.edit {
						if (previous == null) remove(key) else putAll(mapOf(key to previous))
					}
				}
				saved
			}
		}

	var detailsUiMode: DetailsUiMode
		get() = prefs.getEnumValue(KEY_DETAILS_UI, COMPACT)
		set(value) = prefs.edit { putEnumValue(KEY_DETAILS_UI, value) }

	var incognitoModeForNsfw: TriStateOption
		get() = prefs.getEnumValue(KEY_INCOGNITO_NSFW, TriStateOption.ASK)
		set(value) = prefs.edit { putEnumValue(KEY_INCOGNITO_NSFW, value) }

	var isIncognitoModeEnabled: Boolean
		get() = prefs.getBoolean(KEY_INCOGNITO_MODE, false)
		set(value) = prefs.edit { putBoolean(KEY_INCOGNITO_MODE, value) }

	val isReaderMultiTaskEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_MULTITASK, false)

	var isChaptersReverse: Boolean
		get() = prefs.getBoolean(KEY_REVERSE_CHAPTERS, false)
		set(value) = prefs.edit { putBoolean(KEY_REVERSE_CHAPTERS, value) }

	var isChaptersGridView: Boolean
		get() = prefs.getBoolean(KEY_GRID_VIEW_CHAPTERS, false)
		set(value) = prefs.edit { putBoolean(KEY_GRID_VIEW_CHAPTERS, value) }

	val zoomMode: ZoomMode
		get() = prefs.getEnumValue(KEY_ZOOM_MODE, ZoomMode.FIT_CENTER)

	val trackSources: Set<String>
		get() = prefs.getStringSet(KEY_TRACK_SOURCES, null) ?: setOf(TRACK_FAVOURITES)

	var isAppProtectionEnabled: Boolean
		get() = prefs.getBoolean(KEY_PROTECT_APP, false)
		set(value) = prefs.edit { putBoolean(KEY_PROTECT_APP, value) }

	var appProtectionTimeout: AppProtectionTimeout
		get() = prefs.getEnumValue(KEY_PROTECT_APP_TIMEOUT, AppProtectionTimeout.INSTANT)
		set(value) = prefs.edit { putEnumValue(KEY_PROTECT_APP_TIMEOUT, value) }

	val appProtectionTimeoutMillis: Long
		get() = appProtectionTimeout.timeoutMillis

	/** Salted SHA-256 of the custom unlock PIN; null means the lock uses device/biometric auth. */
	val appPasswordHash: String?
		get() = prefs.getString(KEY_APP_PASSWORD, null)

	/** True when the app lock uses a custom PIN rather than device/biometric auth. */
	val isAppPasswordSet: Boolean
		get() = !appPasswordHash.isNullOrEmpty()

	/** Store a new unlock PIN as a salted SHA-256 hash. Never backed up (see [SENSITIVE_BACKUP_KEYS]). */
	fun setAppPassword(pin: String) {
		val salt = UUID.randomUUID().toString()
		prefs.edit {
			putString(KEY_APP_PASSWORD_SALT, salt)
			putString(KEY_APP_PASSWORD, Hash.sha256(salt + pin))
		}
	}

	fun clearAppPassword() = prefs.edit {
		remove(KEY_APP_PASSWORD)
		remove(KEY_APP_PASSWORD_SALT)
	}

	fun verifyAppPassword(pin: String): Boolean {
		val salt = prefs.getString(KEY_APP_PASSWORD_SALT, null) ?: return false
		val hash = prefs.getString(KEY_APP_PASSWORD, null) ?: return false
		return Hash.sha256(salt + pin) == hash
	}

	/**
	 * Historical ids of successfully observed novel (text) extension sources.
	 * Loading extensions needs a classloader pass, so right after launch a novel already in the
	 * library would otherwise look like a manga source and open in the image reader.
	 */
	var novelSourceIds: Set<Long>
		get() = readNovelSourceIds(prefs)
		set(value) = writeNovelSourceIds(prefs, value)

	var isGlobalSearchNovelScope: Boolean
		get() = prefs.getBoolean(KEY_GLOBAL_SEARCH_NOVEL_SCOPE, false)
		set(value) = prefs.edit { putBoolean(KEY_GLOBAL_SEARCH_NOVEL_SCOPE, value) }

	var isSearchPinnedOnly: Boolean
		get() = prefs.getBoolean(KEY_SEARCH_PINNED_ONLY, false)
		set(value) = prefs.edit { putBoolean(KEY_SEARCH_PINNED_ONLY, value) }

	var isSearchLocalOnly: Boolean
		get() = prefs.getBoolean(KEY_SEARCH_LOCAL_ONLY, false)
		set(value) = prefs.edit { putBoolean(KEY_SEARCH_LOCAL_ONLY, value) }

	var isShizukuInstallerEnabled: Boolean
		get() = prefs.getBoolean(KEY_SHIZUKU_INSTALLER, false)
		set(value) = prefs.edit {
			putBoolean(KEY_SHIZUKU_INSTALLER, value)
			if (!value) putBoolean(KEY_AUTO_UPDATE_EXTENSIONS, false)
			if (value) putBoolean(KEY_PRIVATE_INSTALLER, false)
		}

	var isPrivateInstallEnabled: Boolean
		get() = prefs.getBoolean(KEY_PRIVATE_INSTALLER, false)
		set(value) = prefs.edit {
			putBoolean(KEY_PRIVATE_INSTALLER, value)
			if (value) putBoolean(KEY_SHIZUKU_INSTALLER, false)
		}

	var isAutoUpdateExtensionsEnabled: Boolean
		get() = prefs.getBoolean(KEY_AUTO_UPDATE_EXTENSIONS, false)
		set(value) = prefs.edit { putBoolean(KEY_AUTO_UPDATE_EXTENSIONS, value) }

	var isExtensionUpdateNotificationsEnabled: Boolean
		get() = prefs.getBoolean(KEY_EXTENSION_UPDATE_NOTIFICATIONS, true)
		set(value) = prefs.edit { putBoolean(KEY_EXTENSION_UPDATE_NOTIFICATIONS, value) }

	var lastExtensionUpdateNotificationTime: Long
		get() = prefs.getLong(KEY_LAST_EXTENSION_UPDATE_NOTIFICATION_TIME, 0L)
		set(value) = prefs.edit { putLong(KEY_LAST_EXTENSION_UPDATE_NOTIFICATION_TIME, value) }

	val searchSuggestionTypes: Set<SearchSuggestionType>
		get() = prefs.getStringSet(KEY_SEARCH_SUGGESTION_TYPES, null)?.let { stringSet ->
			stringSet.mapNotNullTo(EnumSet.noneOf(SearchSuggestionType::class.java)) { x ->
				enumValueOf<SearchSuggestionType>(x)
			}
		} ?: EnumSet.allOf(SearchSuggestionType::class.java)

	val isExitConfirmationEnabled: Boolean
		get() = prefs.getBoolean(KEY_EXIT_CONFIRM, false)

	val isDynamicShortcutsEnabled: Boolean
		get() = prefs.getBoolean(KEY_SHORTCUTS, true)

	val isPagesTabEnabled: Boolean
		get() = prefs.getBoolean(KEY_PAGES_TAB, true)

	val defaultDetailsTab: Int
		get() = if (isPagesTabEnabled) {
			val raw = prefs.getString(KEY_DETAILS_TAB, null)?.toIntOrNull() ?: -1
			if (raw == -1) {
				lastDetailsTab
			} else {
				raw
			}.coerceIn(0, 2)
		} else {
			0
		}

	var lastDetailsTab: Int
		get() = prefs.getInt(KEY_DETAILS_LAST_TAB, 0)
		set(value) = prefs.edit { putInt(KEY_DETAILS_LAST_TAB, value) }

	val isContentPrefetchEnabled: Boolean
		get() {
			if (isBackgroundNetworkRestricted()) {
				return false
			}
			val policy = NetworkPolicy.from(prefs.getString(KEY_PREFETCH_CONTENT, null), NetworkPolicy.ALWAYS)
			return policy.isNetworkAllowed(connectivityManager)
		}

	var sourcesSortOrder: SourcesSortOrder
		get() = prefs.getEnumValue(KEY_SOURCES_ORDER, SourcesSortOrder.ALPHABETIC)
		set(value) = prefs.edit { putEnumValue(KEY_SOURCES_ORDER, value) }

	var isExploreSourcesExpanded: Boolean
		get() = prefs.getBoolean(KEY_EXPLORE_SOURCES_EXPANDED, true)
		set(value) = prefs.edit { putBoolean(KEY_EXPLORE_SOURCES_EXPANDED, value) }

	// Old list rows included a summary. Use that choice until a four-mode preference exists.
	var exploreSourceMode: ListMode
		get() = prefs.getEnumValue(KEY_EXPLORE_SOURCE_MODE, ListMode::class.java)
			?: if (prefs.getBoolean(KEY_SOURCES_GRID, true)) ListMode.GRID else ListMode.DETAILED_LIST
		set(value) = prefs.edit { putEnumValue(KEY_EXPLORE_SOURCE_MODE, value) }

	/**
	 * Legacy active-language choices from the pre-multi-source Explore model. Kept so old logical
	 * source pins can migrate to the exact source id the user previously selected.
	 */
	var mihonPerExtActiveLangs: Set<String>
		get() = prefs.getStringSet(KEY_MIHON_PER_EXT_ACTIVE_LANG, emptySet()).orEmpty()
		set(value) = prefs.edit { putStringSet(KEY_MIHON_PER_EXT_ACTIVE_LANG, value) }

	fun getMihonActiveLang(pkgName: String, sourceName: String): String? {
		val suffix = "\n" + mihonSourceKey(pkgName, sourceName)
		return mihonPerExtActiveLangs.firstOrNull { it.endsWith(suffix) }
			?.substringBefore('\n')
			?.takeIf { it.isNotEmpty() }
	}

	fun setMihonActiveLang(pkgName: String, sourceName: String, lang: String) {
		val suffix = "\n" + mihonSourceKey(pkgName, sourceName)
		mihonPerExtActiveLangs = mihonPerExtActiveLangs.filterNot { it.endsWith(suffix) }.toSet() + (lang + suffix)
	}

	private fun mihonSourceKey(pkgName: String, sourceName: String): String = "$pkgName\n$sourceName"

	/** Package names of extensions hidden from Explore. They remain in the extension manager. */
	var mihonHiddenPackages: Set<String>
		get() = prefs.getStringSet(KEY_MIHON_HIDDEN_PACKAGES, emptySet()).orEmpty()
		set(value) = org.koitharu.kotatsu.mihon.MihonExtensionManager.mutateSearchEligibility {
			prefs.edit { putStringSet(KEY_MIHON_HIDDEN_PACKAGES, value) }
		}

	/** Mihon source ids disabled from Explore and source-wide searches, independently per source. */
	var mihonDisabledSourceIds: Set<String>
		get() = prefs.getStringSet(KEY_MIHON_DISABLED_SOURCE_IDS, emptySet()).orEmpty()
		set(value) = org.koitharu.kotatsu.mihon.MihonExtensionManager.mutateSearchEligibility {
			prefs.edit { putStringSet(KEY_MIHON_DISABLED_SOURCE_IDS, value) }
		}

	/** LNReader plugin ids hidden from Explore. Mirrors [mihonHiddenPackages] for novel plugins. */
	var lnHiddenPlugins: Set<String>
		get() = prefs.getStringSet(KEY_LN_HIDDEN_PLUGINS, emptySet()).orEmpty()
		set(value) = prefs.edit { putStringSet(KEY_LN_HIDDEN_PLUGINS, value) }

	fun isMihonPackageHidden(pkgName: String): Boolean = pkgName in mihonHiddenPackages

	fun setMihonPackageHidden(pkgName: String, hidden: Boolean) {
		val updated = mihonHiddenPackages.toMutableSet()
		if (hidden) updated.add(pkgName) else updated.remove(pkgName)
		mihonHiddenPackages = updated
	}

	var externalExtensionsRepoUrl: String?
		get() = prefs.getString(KEY_EXTERNAL_EXTENSIONS_REPO_URL, null)?.takeIf { it.isNotBlank() }
		set(value) = prefs.edit {
			if (value.isNullOrBlank()) {
				remove(KEY_EXTERNAL_EXTENSIONS_REPO_URL)
			} else {
				putString(KEY_EXTERNAL_EXTENSIONS_REPO_URL, value.trim())
			}
		}

	// Legacy single-store ownership, read once by ExtensionStoreRegistry migration.
	private val extensionRepoMap: Map<String, String>
		get() = prefs.getStringSet(KEY_MIHON_EXTENSION_REPOS, emptySet()).orEmpty()
			.mapNotNull { entry ->
				val sep = entry.indexOf('\t')
				if (sep <= 0) null else entry.substring(0, sep) to entry.substring(sep + 1)
			}.toMap()

	fun getExtensionRepoUrls(): Map<String, String> = extensionRepoMap

	// Legacy repo metadata, read once by ExtensionStoreRegistry migration.
	val externalRepoInfos: List<ExternalRepoInfo>
		get() = prefs.getString(KEY_MIHON_REPO_INFOS, null)
			?.let { runCatching { json.decodeFromString<List<ExternalRepoInfo>>(it) }.getOrNull() }
			?: emptyList()

	var extensionStoreRegistryState: ExtensionStoreRegistryState
		get() = prefs.getString(KEY_EXTENSION_STORE_REGISTRY, null)
			?.let { runCatching { json.decodeFromString<ExtensionStoreRegistryState>(it) }.getOrNull() }
			?: ExtensionStoreRegistryState()
		set(value) = prefs.edit {
			putString(KEY_EXTENSION_STORE_REGISTRY, json.encodeToString(value))
		}

	var isExtensionStoreMigrationComplete: Boolean
		get() = prefs.getBoolean(KEY_EXTENSION_STORE_MIGRATED, false)
		set(value) = prefs.edit { putBoolean(KEY_EXTENSION_STORE_MIGRATED, value) }

	fun getExtensionStoreLabel(packageName: String, signatures: Collection<String>): String? {
		val state = extensionStoreRegistryState
		val mode = if (isPrivateInstallEnabled) ExtensionInstallMode.SANDBOX else ExtensionInstallMode.SYSTEM
		state.ownerships.firstOrNull { it.mode == mode && it.packageName == packageName }
			?.storeId
			?.let { id -> state.stores.firstOrNull { it.id == id } }
			?.let { return it.displayName }
		return state.stores.filter { store ->
			store.fingerprint?.let { fingerprint ->
				signatures.any { it.equals(fingerprint, ignoreCase = true) }
			} == true
		}.singleOrNull()?.displayName
	}


	val isPagesNumbersEnabled: Boolean
		get() = prefs.getBoolean(KEY_PAGES_NUMBERS, false)

	val screenshotsPolicy: ScreenshotsPolicy
		get() = prefs.getEnumValue(KEY_SCREENSHOTS_POLICY, ScreenshotsPolicy.ALLOW)

	val isAdBlockEnabled: Boolean
		get() = prefs.getBoolean(KEY_ADBLOCK, false)

	internal val configuredMangaDirectories: Set<File>
		get() = prefs.getStringSet(KEY_LOCAL_MANGA_DIRS, emptySet()).orEmpty().mapTo(LinkedHashSet(), ::File)

	var userSpecifiedMangaDirectories: Set<File>
		get() {
			val set = prefs.getStringSet(KEY_LOCAL_MANGA_DIRS, emptySet()).orEmpty()
			return set.mapNotNullToSet { File(it).takeIfReadable() }
		}
		set(value) {
			val set = value.mapToSet { it.absolutePath }
			prefs.edit { putStringSet(KEY_LOCAL_MANGA_DIRS, set) }
		}

	var mangaStorageDir: File?
		get() = prefs.getString(KEY_LOCAL_STORAGE, null)?.let {
			File(it)
		}?.takeIf { it.exists() && it in userSpecifiedMangaDirectories }
		set(value) = synchronized(downloadDestinationMutationLock) {
			prefs.edit {
				if (value == null) {
					remove(KEY_LOCAL_STORAGE)
				} else {
					val userDirs = userSpecifiedMangaDirectories
					if (value !in userDirs) {
						userSpecifiedMangaDirectories = userDirs + value
					}
					putString(KEY_LOCAL_STORAGE, value.path)
				}
			}
		}

	var allowDownloadOnMeteredNetwork: TriStateOption
		get() = prefs.getEnumValue(KEY_DOWNLOADS_METERED_NETWORK, TriStateOption.ASK)
		set(value) = prefs.edit { putEnumValue(KEY_DOWNLOADS_METERED_NETWORK, value) }

	val preferredDownloadFormat: DownloadFormat
		get() = prefs.getEnumValue(KEY_DOWNLOADS_FORMAT, DownloadFormat.AUTOMATIC)

	val isExploreContinueEnabled: Boolean
		get() = prefs.getBoolean(KEY_EXPLORE_CONTINUE, true)

	var isExploreContinueVisible: Boolean
		get() = prefs.getBoolean("explore_continue_visible", true)
		set(value) = prefs.edit { putBoolean("explore_continue_visible", value) }

	var isSuggestionsEnabled: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS, false)
		set(value) = prefs.edit { putBoolean(KEY_SUGGESTIONS, value) }

	var isSuggestionsHideLibrary: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS_HIDE_LIBRARY, true)
		set(value) = prefs.edit { putBoolean(KEY_SUGGESTIONS_HIDE_LIBRARY, value) }

	val isSuggestionsWiFiOnly: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS_WIFI_ONLY, false)

	val isSuggestionsExcludeNsfw: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS_EXCLUDE_NSFW, false)

	val isSuggestionsExcludeNovels: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS_EXCLUDE_NOVELS, true)

	val isSuggestionsNotificationAvailable: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS_NOTIFICATIONS, false)

	val suggestionsTagsBlacklist: Set<String>
		get() {
			val string = prefs.getString(KEY_SUGGESTIONS_EXCLUDE_TAGS, null)?.trimEnd(' ', ',')
			if (string.isNullOrEmpty()) {
				return emptySet()
			}
			return string.split(',').mapToSet { it.trim() }
		}

	val isReaderBarEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_BAR, true)

	val isReaderKeepScreenOn: Boolean
		get() = prefs.getBoolean(KEY_READER_SCREEN_ON, true)

	var readerColorFilter: ReaderColorFilter?
		get() = runCatching {
			ReaderColorFilter(
				brightness = prefs.getFloat(KEY_CF_BRIGHTNESS, ReaderColorFilter.EMPTY.brightness),
				contrast = prefs.getFloat(KEY_CF_CONTRAST, ReaderColorFilter.EMPTY.contrast),
				isInverted = prefs.getBoolean(KEY_CF_INVERTED, ReaderColorFilter.EMPTY.isInverted),
				isGrayscale = prefs.getBoolean(KEY_CF_GRAYSCALE, ReaderColorFilter.EMPTY.isGrayscale),
				isBookBackground = prefs.getBoolean(KEY_CF_BOOK, ReaderColorFilter.EMPTY.isBookBackground),
                custom = ReaderCustomTint(
                    enabled = prefs.getBoolean(KEY_CF_CUSTOM_ENABLED, false),
                    red = prefs.getInt(KEY_CF_CUSTOM_RED, ReaderCustomTint.DEFAULT.red),
                    green = prefs.getInt(KEY_CF_CUSTOM_GREEN, ReaderCustomTint.DEFAULT.green),
                    blue = prefs.getInt(KEY_CF_CUSTOM_BLUE, ReaderCustomTint.DEFAULT.blue),
                    alpha = prefs.getInt(KEY_CF_CUSTOM_ALPHA, ReaderCustomTint.DEFAULT.alpha),
                    mode = ReaderTintBlendMode.fromStored(prefs.getString(KEY_CF_CUSTOM_MODE, null)),
                ),
			).takeUnless { it.isEmpty }
		}.getOrNull()
		set(value) {
			prefs.edit {
				if (value != null) {
					putFloat(KEY_CF_BRIGHTNESS, value.brightness)
					putFloat(KEY_CF_CONTRAST, value.contrast)
					putBoolean(KEY_CF_INVERTED, value.isInverted)
					putBoolean(KEY_CF_GRAYSCALE, value.isGrayscale)
					putBoolean(KEY_CF_BOOK, value.isBookBackground)
                    putBoolean(KEY_CF_CUSTOM_ENABLED, value.custom.enabled)
                    putInt(KEY_CF_CUSTOM_RED, value.custom.red)
                    putInt(KEY_CF_CUSTOM_GREEN, value.custom.green)
                    putInt(KEY_CF_CUSTOM_BLUE, value.custom.blue)
                    putInt(KEY_CF_CUSTOM_ALPHA, value.custom.alpha)
                    putString(KEY_CF_CUSTOM_MODE, value.custom.mode.name)
				} else {
					remove(KEY_CF_BRIGHTNESS)
					remove(KEY_CF_CONTRAST)
					remove(KEY_CF_INVERTED)
					remove(KEY_CF_GRAYSCALE)
					remove(KEY_CF_BOOK)
                    remove(KEY_CF_CUSTOM_ENABLED)
                    remove(KEY_CF_CUSTOM_RED)
                    remove(KEY_CF_CUSTOM_GREEN)
                    remove(KEY_CF_CUSTOM_BLUE)
                    remove(KEY_CF_CUSTOM_ALPHA)
                    remove(KEY_CF_CUSTOM_MODE)
				}
			}
		}

	val imagesProxy: Int
		get() {
			val raw = prefs.getString(KEY_IMAGES_PROXY, null)?.toIntOrNull()
			return raw ?: if (prefs.getBoolean(KEY_IMAGES_PROXY_OLD, false)) 0 else -1
		}

	val dnsOverHttps: DoHProvider
		get() = prefs.getEnumValue(KEY_DOH, DoHProvider.NONE)

	var isSSLBypassEnabled: Boolean
		get() = prefs.getBoolean(KEY_SSL_BYPASS, false)
		set(value) = prefs.edit { putBoolean(KEY_SSL_BYPASS, value) }

	val proxyType: Proxy.Type
		get() {
			val raw = prefs.getString(KEY_PROXY_TYPE, null) ?: return Proxy.Type.DIRECT
			return enumValues<Proxy.Type>().find { it.name == raw } ?: Proxy.Type.DIRECT
		}

	val proxyAddress: String?
		get() = prefs.getString(KEY_PROXY_ADDRESS, null)

	val proxyPort: Int
		get() = prefs.getString(KEY_PROXY_PORT, null)?.toIntOrNull() ?: 0

	val proxyLogin: String?
		get() = prefs.getString(KEY_PROXY_LOGIN, null)?.nullIfEmpty()

	val proxyPassword: String?
		get() = prefs.getString(KEY_PROXY_PASSWORD, null)?.nullIfEmpty()

	var localListOrder: SortOrder
		get() = prefs.getEnumValue(KEY_LOCAL_LIST_ORDER, SortOrder.NEWEST)
		set(value) = prefs.edit { putEnumValue(KEY_LOCAL_LIST_ORDER, value) }

	var historySortOrder: ListSortOrder
		get() = prefs.getEnumValue(KEY_HISTORY_ORDER, ListSortOrder.LAST_READ)
		set(value) = prefs.edit { putEnumValue(KEY_HISTORY_ORDER, value) }

	var allFavoritesSortOrder: ListSortOrder
		get() = prefs.getEnumValue(KEY_FAVORITES_ORDER, ListSortOrder.NEWEST)
		set(value) = prefs.edit { putEnumValue(KEY_FAVORITES_ORDER, value) }

	val favouritesListLoadingMode: FavouriteListLoadingMode
		get() = prefs.getEnumValue(KEY_FAVOURITES_LIST_LOADING_MODE, FavouriteListLoadingMode.PAGED)

	// comma-joined in pin order, oldest pin first
	fun getPinnedFavourites(categoryId: Long): List<Long> =
		prefs.getString(KEY_FAVORITES_PINNED + categoryId, null)
			?.split(',')
			?.mapNotNull { it.toLongOrNull() }
			.orEmpty()

	fun setPinnedFavourites(categoryId: Long, ids: List<Long>) {
		prefs.edit { putString(KEY_FAVORITES_PINNED + categoryId, ids.joinToString(",")) }
	}

	val isRelatedMangaEnabled: Boolean
		get() = prefs.getBoolean(KEY_RELATED_MANGA, true)

	val isScrobblingProgressSyncEnabled: Boolean
		get() = prefs.getBoolean(KEY_SCROBBLING_PROGRESS_SYNC, true)

	val isWebtoonZoomEnabled: Boolean
		get() = prefs.getBoolean(KEY_WEBTOON_ZOOM, true)

	var isWebtoonGapsEnabled: Boolean
		get() = prefs.getBoolean(KEY_WEBTOON_GAPS, false)
		set(value) = prefs.edit { putBoolean(KEY_WEBTOON_GAPS, value) }

	var isWebtoonPullGestureEnabled: Boolean
		get() = prefs.getBoolean(KEY_WEBTOON_PULL_GESTURE, false)
		set(value) = prefs.edit { putBoolean(KEY_WEBTOON_PULL_GESTURE, value) }

	@get:FloatRange(from = 0.0, to = 0.5)
	val defaultWebtoonZoomOut: Float
		get() = prefs.getInt(KEY_WEBTOON_ZOOM_OUT, 0).coerceIn(0, 50) / 100f

	@get:FloatRange(from = 0.0, to = 1.0)
	var readerAutoscrollSpeed: Float
		// 0 is unreachable from the slider and used to mean "never configured", which left the
		// timer permanently disabled — fold it into the default instead.
		get() = prefs.getFloat(KEY_READER_AUTOSCROLL_SPEED, 0f)
			.takeIf { it > 0f }?.coerceAtMost(1f) ?: DEFAULT_AUTOSCROLL_SPEED
		set(@FloatRange(from = 0.0, to = 1.0) value) = prefs.edit {
			putFloat(
				KEY_READER_AUTOSCROLL_SPEED,
				value,
			)
		}

	/** Seconds a page stays on screen while autoscroll runs in the paged reader modes. */
	@get:IntRange(from = 1, to = 10)
	var readerAutoscrollPageDelay: Int
		get() = prefs.getInt(KEY_READER_AUTOSCROLL_PAGE_DELAY, DEFAULT_AUTOSCROLL_PAGE_DELAY)
			.coerceIn(1, 10)
		set(value) = prefs.edit { putInt(KEY_READER_AUTOSCROLL_PAGE_DELAY, value.coerceIn(1, 10)) }

	var isReaderAutoscrollFabVisible: Boolean
		get() = prefs.getBoolean(KEY_READER_AUTOSCROLL_FAB, true)
		set(value) = prefs.edit { putBoolean(KEY_READER_AUTOSCROLL_FAB, value) }

	/**
	 * Sticky "the reader wants text-to-speech" flag. Set when TTS is started, cleared only when it is
	 * explicitly stopped, so the quick-start button survives leaving the book or the app.
	 */
	var isReaderTtsFabVisible: Boolean
		get() = prefs.getBoolean(KEY_READER_TTS_FAB, false)
		set(value) = prefs.edit { putBoolean(KEY_READER_TTS_FAB, value) }

	// Page preloading is always on (no user setting): the only thing that turns it off is the system
	// restricting our background data.
	val isPagesPreloadEnabled: Boolean
		get() = !isBackgroundNetworkRestricted()

	val is32BitColorsEnabled: Boolean
		get() = prefs.getBoolean(KEY_32BIT_COLOR, false)

	val isDiscordRpcEnabled: Boolean
		get() = try {
			!discordRestorePending && prefs.getBoolean(KEY_DISCORD_RPC, false)
		} catch (_: ClassCastException) {
			false
		}

	var discordProviderPackage: String?
		get() = try {
			if (discordRestorePending) null else prefs.getString(KEY_DISCORD_PROVIDER, null)
		} catch (_: ClassCastException) {
			"" // A malformed restore must not switch the recipient.
		}
		set(value) {
			discordChoice.edit { putString("package", value) }
			prefs.edit { putString(KEY_DISCORD_PROVIDER, value) }
		}

	// Importing a settings file alone cannot authorize a different recipient.
	val confirmedDiscordProvider: String?
		get() = discordProviderPackage?.let {
			if (it == "com.discord" || it == discordChoice.all["package"]) it else ""
		}

	val isDiscordRpcSkipNsfw: Boolean
		get() = prefs.getBoolean(KEY_DISCORD_RPC_SKIP_NSFW, false)

	val discordPresenceProfile: DiscordPresenceProfile
		get() = if (prefs.contains(KEY_DISCORD_PROFILE)) {
			prefs.getEnumValue(KEY_DISCORD_PROFILE, DiscordPresenceProfile.HIDDEN)
		} else DiscordPresenceProfile.FULL

	var discordPrivateBehaviour: DiscordPrivateBehaviour
		get() = try {
			if (prefs.contains(KEY_DISCORD_PRIVATE_BEHAVIOUR)) {
				prefs.getEnumValue(KEY_DISCORD_PRIVATE_BEHAVIOUR, DiscordPrivateBehaviour.EMPTY)
			} else DiscordPrivateBehaviour.GENERIC
		} catch (_: ClassCastException) {
			DiscordPrivateBehaviour.EMPTY
		}
		set(value) = prefs.edit { putEnumValue(KEY_DISCORD_PRIVATE_BEHAVIOUR, value) }

	/** Current presence content choices, shared by the reader and the preview. */
	fun discordPresenceOptions(): DiscordPresenceOptions = DiscordPresenceOptions(
		activity = prefs.getEnumValue(KEY_DISCORD_ACTIVITY, DiscordActivity.WATCHING),
		memberDisplay = prefs.getEnumValue(KEY_DISCORD_MEMBER_DISPLAY, DiscordMemberDisplay.TITLE),
		profile = discordPresenceProfile,
		showTitle = prefs.getBoolean(KEY_DISCORD_SHOW_TITLE, true),
		showChapter = prefs.getBoolean(KEY_DISCORD_SHOW_CHAPTER, true),
		showPage = prefs.getBoolean(KEY_DISCORD_SHOW_PAGE, true),
		showCover = prefs.getBoolean(KEY_DISCORD_SHOW_COVER, true),
		showSource = prefs.getBoolean(KEY_DISCORD_SHOW_SOURCE, true),
		showButton = prefs.getBoolean(KEY_DISCORD_SHOW_BUTTON, false),
		privateBehaviour = discordPrivateBehaviour,
	)

	val isDiscordScheduleEnabled: Boolean
		get() = prefs.getBoolean(KEY_DISCORD_SCHEDULE_ENABLED, false)

	/** Active-window bounds in minutes of day (0..1439). */
	val discordScheduleStartMinute: Int
		get() = prefs.getInt(KEY_DISCORD_SCHEDULE_START, 9 * 60).coerceIn(0, 24 * 60 - 1)

	val discordScheduleEndMinute: Int
		get() = prefs.getInt(KEY_DISCORD_SCHEDULE_END, 22 * 60).coerceIn(0, 24 * 60 - 1)

	/** Raw user lists (one name per line); parsed by the presence gate. */
	val discordHiddenSources: String
		get() = prefs.getString(KEY_DISCORD_HIDDEN_SOURCES, null).orEmpty()

	val discordHiddenCategories: String
		get() = prefs.getString(KEY_DISCORD_HIDDEN_CATEGORIES, null).orEmpty()

	/** Quick-pause deadline (epoch millis); 0 or past means not paused. Local-only state. */
	var discordPausedUntilMillis: Long
		get() = prefs.getLong(KEY_DISCORD_PAUSED_UNTIL, 0L)
		set(value) = prefs.edit { putLong(KEY_DISCORD_PAUSED_UNTIL, value.coerceAtLeast(0L)) }

	fun isDiscordPaused(nowMillis: Long = System.currentTimeMillis()): Boolean =
		discordPausedUntilMillis > nowMillis

	/** Records a coarse transport failure code; never stores reading data. */
	fun recordDiscordFailure(code: DiscordFailureCode) {
		val entries = DiscordFailureLog.append(
			DiscordFailureLog.decode(prefs.getString(KEY_DISCORD_FAILURE_HISTORY, null)),
			DiscordFailureEntry(System.currentTimeMillis(), code),
		)
		prefs.edit { putString(KEY_DISCORD_FAILURE_HISTORY, DiscordFailureLog.encode(entries)) }
	}

	fun discordFailureHistory(): List<DiscordFailureEntry> =
		DiscordFailureLog.decode(prefs.getString(KEY_DISCORD_FAILURE_HISTORY, null))

	fun clearDiscordFailureHistory() = prefs.edit { remove(KEY_DISCORD_FAILURE_HISTORY) }

	/**
	 * Discord presence no longer uses any account credential. Delete whatever
	 * an older build stored, in both the dedicated credential file and the
	 * legacy default preferences, without ever reading it back for use.
	 */
	private fun purgeLegacyDiscordCredentials() = synchronized(discordCredentials) {
		if (prefs.contains(KEY_DISCORD_TOKEN) || prefs.contains(KEY_DISCORD_ACTIVITY_NAME)) {
			prefs.edit {
				remove(KEY_DISCORD_TOKEN)
				remove(KEY_DISCORD_ACTIVITY_NAME)
			}
		}
		if (discordCredentials.all.isNotEmpty()) {
			discordCredentials.edit().clear().commit()
		}
		Unit
	}

	val isReadingTimeEstimationEnabled: Boolean
		get() = prefs.getBoolean(KEY_READING_TIME, true)

	val isPrivateDownloadNotificationDetailsEnabled: Boolean
		get() = prefs.getBoolean(KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS, false)

	val isPagesSavingAskEnabled: Boolean
		get() = prefs.getBoolean(KEY_PAGES_SAVE_ASK, true)

	val isStatsEnabled: Boolean
		get() = prefs.getBoolean(KEY_STATS_ENABLED, true)

	val isReaderJourneyEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_JOURNEY_ENABLED, true)

	val readerJourneyCelebrationMode: ReaderJourneyCelebrationMode
		get() = prefs.getEnumValue(KEY_READER_JOURNEY_CELEBRATION, ReaderJourneyCelebrationMode.SUBTLE)

	var statsMatureMode: String
		get() = prefs.getString(KEY_STATS_MATURE_MODE, "PRIVATE") ?: "PRIVATE"
		set(value) = prefs.edit { putString(KEY_STATS_MATURE_MODE, value) }

	/** Visual model key for the Settings Journey panel; see JourneyPanelModel. */
	var journeyPanelModel: String
		get() = prefs.getString(KEY_JOURNEY_PANEL_MODEL, "night") ?: "night"
		set(value) = prefs.edit { putString(KEY_JOURNEY_PANEL_MODEL, value) }

	/** Presentation of the main Reader Journey screen: "utama" or "kartu". */
	var journeyDisplayMode: String
		get() = prefs.getString(KEY_JOURNEY_DISPLAY_MODE, "utama") ?: "utama"
		set(value) = prefs.edit { putString(KEY_JOURNEY_DISPLAY_MODE, value) }

	/**
	 * Presentation of the Reader Journey page inside Settings: "kartu" (default)
	 * or "utama". Independent from [journeyDisplayMode] on purpose: the Settings
	 * page keeps its own last choice and starts on Kartu.
	 */
	var journeyPanelDisplayMode: String
		get() = prefs.getString(KEY_JOURNEY_PANEL_DISPLAY_MODE, "kartu") ?: "kartu"
		set(value) = prefs.edit { putString(KEY_JOURNEY_PANEL_DISPLAY_MODE, value) }

	/** Weekly reading goal in chapters (Monday–Sunday weeks); 0 means no goal. */
	var journeyWeeklyGoal: Int
		get() = prefs.getInt(KEY_JOURNEY_WEEKLY_GOAL, 0)
		set(value) = prefs.edit { putInt(KEY_JOURNEY_WEEKLY_GOAL, value) }

	/** Epoch day of the Monday the weekly-goal anchor belongs to; 0 means never anchored. */
	var journeyGoalWeekStart: Long
		get() = prefs.getLong(KEY_JOURNEY_GOAL_WEEK_START, 0L)
		set(value) = prefs.edit { putLong(KEY_JOURNEY_GOAL_WEEK_START, value) }

	/** Lifetime verified chapters at the start of the anchored week. */
	var journeyGoalBaseline: Long
		get() = prefs.getLong(KEY_JOURNEY_GOAL_BASELINE, 0L)
		set(value) = prefs.edit { putLong(KEY_JOURNEY_GOAL_BASELINE, value) }

	/** Chapters finished in the last completed week; -1 means unknown (no trend shown). */
	var journeyGoalLastWeek: Long
		get() = prefs.getLong(KEY_JOURNEY_GOAL_LAST_WEEK, -1L)
		set(value) = prefs.edit { putLong(KEY_JOURNEY_GOAL_LAST_WEEK, value) }

	val isAutoLocalChaptersCleanupEnabled: Boolean
		get() = prefs.getBoolean(KEY_CHAPTERS_CLEAR_AUTO, false)

	/**
	 * How many chapters behind the current reading position are kept when read chapters are
	 * deleted. 0 deletes the previous chapter as soon as the next one is opened.
	 */
	val localChaptersCleanupKeep: Int
		get() = prefs.getInt(KEY_CHAPTERS_CLEAR_KEEP, 2).coerceIn(0, 3)

	fun isPagesCropEnabled(mode: ReaderMode): Boolean {
		val rawValue = prefs.getStringSet(KEY_READER_CROP, emptySet())
		if (rawValue.isNullOrEmpty()) {
			return false
		}
		val needle = if (mode == ReaderMode.WEBTOON) READER_CROP_WEBTOON else READER_CROP_PAGED
		return needle.toString() in rawValue
	}

	fun isTipEnabled(tip: String): Boolean {
		return prefs.getStringSet(KEY_TIPS_CLOSED, emptySet())?.contains(tip) != true
	}

	fun closeTip(tip: String) {
		val closedTips = prefs.getStringSet(KEY_TIPS_CLOSED, emptySet()).orEmpty()
		if (tip in closedTips) {
			return
		}
		prefs.edit { putStringSet(KEY_TIPS_CLOSED, closedTips + tip) }
	}

	fun isIncognitoModeEnabled(isNsfw: Boolean): Boolean {
		return isIncognitoModeEnabled || (isNsfw && incognitoModeForNsfw == TriStateOption.ENABLED)
	}

	fun getPagesSaveDir(context: Context): DocumentFile? =
		prefs.getString(KEY_PAGES_SAVE_DIR, null)?.toUriOrNull()?.let {
			DocumentFile.fromTreeUri(context, it)?.takeIf { it.canWrite() }
		}

	val isPeriodicalBackupEnabled: Boolean
		get() = prefs.getBoolean(KEY_BACKUP_PERIODICAL_ENABLED, false)

	fun enablePeriodicalBackup(directory: Uri) = prefs.edit {
		putString(KEY_BACKUP_PERIODICAL_OUTPUT, directory.toString())
		putBoolean(KEY_BACKUP_PERIODICAL_ENABLED, true)
	}

	var periodicalBackupDirectory: Uri?
		get() = prefs.getString(KEY_BACKUP_PERIODICAL_OUTPUT, null)?.toUriOrNull()
		set(value) = prefs.edit {
			if (value != null) putString(KEY_BACKUP_PERIODICAL_OUTPUT, value.toString())
			else remove(KEY_BACKUP_PERIODICAL_OUTPUT)
		}

	val periodicalBackupFrequencyMillis: Long
		get() {
			if (!isPeriodicalBackupEnabled) return 0L
			return when (prefs.getString(KEY_BACKUP_PERIODICAL_FREQ, "3")?.toIntOrNull() ?: 3) {
				0 -> 6 * 60 * 60 * 1000L
				1 -> 24 * 60 * 60 * 1000L
				2 -> 2 * 24 * 60 * 60 * 1000L
				3 -> 7 * 24 * 60 * 60 * 1000L
				4 -> 14 * 24 * 60 * 60 * 1000L
				5 -> 30 * 24 * 60 * 60 * 1000L
				else -> 7 * 24 * 60 * 60 * 1000L
			}
		}

	val periodicalBackupMaxCount: Int
		get() {
			if (!prefs.getBoolean(KEY_BACKUP_PERIODICAL_TRIM, true)) return Int.MAX_VALUE
			return prefs.getInt(KEY_BACKUP_PERIODICAL_COUNT, 10).coerceAtLeast(1)
		}

	fun setPagesSaveDir(uri: Uri?) {
		prefs.edit { putString(KEY_PAGES_SAVE_DIR, uri?.toString()) }
	}

	fun getMangaListBadges(): Int {
		val raw = prefs.getStringSet(KEY_MANGA_LIST_BADGES, mangaListBadgesDefault).orEmpty()
		var result = 0
		for (item in raw) {
			result = result or item.toInt()
		}
		return result
	}

	val showFloatingDownload: Boolean get() = prefs.getBoolean(KEY_SHOW_FLOATING_DOWNLOAD, true)

	fun subscribe(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
		prefs.registerOnSharedPreferenceChangeListener(listener)
	}

	fun unsubscribe(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
		prefs.unregisterOnSharedPreferenceChangeListener(listener)
	}

	fun observeChanges() = prefs.observeChanges()

	internal fun <T> observeValue(key: String, read: () -> T) = prefs.observe(key) { read() }

	fun observe(vararg keys: String): Flow<String?> = prefs.observeChanges()
		.filter { key -> key == null || key in keys }
		.onStart { emit(null) }
		.flowOn(Dispatchers.IO)

	fun getAllValues(): Map<String, *> = mangaDetailsStyleLock.withLock { prefs.all }

	// NOTE: intentionally does NOT clear() existing prefs. A restore should merge the backed-up
	// values over the current ones, not wipe everything first — clearing dropped local-only prefs
	// (e.g. the per-install onboarding state) and sent the app back to the welcome screen.
	fun upsertAll(m: Map<String, *>) {
		val restored = DiscordPreferencePolicy.forRestore(RestoredPreferencePolicy.filterNative(m)) { prefs.all }
		val write = {
			if (KEY_MANGA_DETAILS_VISUAL_STYLE in restored) {
				mangaDetailsStyleLock.withLock { prefs.edit { putAll(restored) } }
			} else {
				prefs.edit { putAll(restored) }
			}
		}
		if (KEY_DISABLE_NSFW in restored) SearchResultCache.mutatePolicy(write) else write()
	}

	private fun isBackgroundNetworkRestricted(): Boolean {
		return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
			connectivityManager.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
		} else {
			false
		}
	}

	/**
	 * The UI scale slider used to be the only way to cure the oversized layout on a narrow screen, and
	 * it now multiplies with the automatic baseline that cures it for everyone — so an old value would
	 * stack on top of the baseline and render about a third too small. Hand the slider back to its
	 * default exactly once, on every screen, so what everyone sees after updating is the scaling the
	 * layouts are actually designed around.
	 */
	private fun migrateUiScale() {
		if (prefs.contains(KEY_UI_SCALE_RESET)) {
			return
		}
		prefs.edit {
			putBoolean(KEY_UI_SCALE_RESET, true)
			remove(KEY_UI_SCALE)
		}
	}

	private fun migrateBackdropBlur() {
		val oldKey = "details_backdrop_blur"
		if (!prefs.contains(oldKey)) return
		prefs.edit {
			if (!prefs.contains(KEY_DETAILS_BACKDROP_BLUR_AMOUNT))
				putInt(KEY_DETAILS_BACKDROP_BLUR_AMOUNT, if (prefs.getBoolean(oldKey, true)) 60 else 0)
			remove(oldKey)
		}
	}

	init {
		migrateBackdropBlur()
		migrateUiScale()
	}

	companion object {

		/**
		 * Default User-Agent for Mihon extensions. Kept in sync with Mihon's own default so that
		 * sources gated behind UA-based anti-bot checks (e.g. Kagane) behave identically.
		 */
		const val DEFAULT_MIHON_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Mobile Safari/537.36"

		const val TRACK_HISTORY = "history"
		const val TRACK_FAVOURITES = "favourites"

		const val SMART_UPDATE_SKIP_COMPLETED = "completed"
		const val SMART_UPDATE_SKIP_UNSTARTED = "unstarted"
		const val SMART_UPDATE_SKIP_UNREAD = "unread"

		const val KEY_ADBLOCK = "adblock"
		const val KEY_LIST_MODE = "list_mode_2"
		const val KEY_TITLE_OVER_COVER = "title_over_cover"
		const val KEY_TITLE_TAP_TO_READ = "title_tap_to_read"
		const val KEY_CHECK_DUPLICATES = "check_duplicates"
		const val KEY_MIGRATE_DUPLICATE_PROGRESS = "migrate_duplicate_progress"
		const val KEY_GRID_SPACING_INCREASED = "grid_spacing_increased"
		const val KEY_LIST_MODE_HISTORY = "list_mode_history"
		const val KEY_LIST_MODE_FAVORITES = "list_mode_favorites"
		const val KEY_LIST_MODE_SUGGESTIONS = "list_mode_suggestions"
		const val KEY_THEME = "theme"
		const val KEY_COLOR_THEME = "color_theme"
		const val KEY_THEME_AMOLED = "amoled_theme"
		const val KEY_HAPTIC_FEEDBACK = "haptic_feedback"
		const val KEY_HIDE_STATUS_BAR = "hide_status_bar"
		const val KEY_OFFLINE_DISABLED = "no_offline"
		const val KEY_PAGES_CACHE_CLEAR = "pages_cache_clear"
		const val KEY_HTTP_CACHE_CLEAR = "http_cache_clear"
		const val KEY_COOKIES_CLEAR = "cookies_clear"
		const val KEY_CHAPTERS_CLEAR = "chapters_clear"
		const val KEY_CHAPTERS_CLEAR_AUTO = "chapters_clear_auto"
		const val KEY_CHAPTERS_CLEAR_KEEP = "chapters_clear_keep"
		const val KEY_THUMBS_CACHE_CLEAR = "thumbs_cache_clear"
		const val KEY_SEARCH_HISTORY_CLEAR = "search_history_clear"
		const val KEY_UPDATES_FEED_CLEAR = "updates_feed_clear"
		const val KEY_GRID_SIZE = "grid_size"
		const val KEY_UI_SCALE = "ui_scale"
		// Bumped from "ui_scale_migrated": that pass skipped wide screens, so the reset has to run once
		// more to reach the phones it left alone.
		const val KEY_UI_SCALE_RESET = "ui_scale_reset_v2"
		const val KEY_GRID_SIZE_PAGES = "grid_size_pages"
		const val KEY_LOCAL_STORAGE = "local_storage"
		const val KEY_READER_DOUBLE_PAGES = "reader_double_pages"
		const val KEY_READER_DOUBLE_PAGES_SENSITIVITY = "reader_double_pages_sensitivity_2"
		const val KEY_READER_DOUBLE_FOLDABLE = "reader_double_foldable"
		const val KEY_READER_ZOOM_BUTTONS = "reader_zoom_buttons"
		const val KEY_READER_CONTROL_LTR = "reader_taps_ltr"
		const val KEY_READER_NAVIGATION_INVERTED = "reader_navigation_inverted"
		const val KEY_READER_FULLSCREEN = "reader_fullscreen"
		const val KEY_READER_VOLUME_BUTTONS = "reader_volume_buttons"
		const val KEY_READER_ORIENTATION = "reader_orientation"
		const val KEY_TRACKER_ENABLED = "tracker_enabled"
		const val KEY_TRACKER_WIFI_ONLY = "tracker_wifi"
		const val KEY_TRACKER_FREQUENCY = "tracker_freq"
		const val KEY_TRACK_SOURCES = "track_sources"
		const val KEY_TRACKER_NO_NSFW = "tracker_no_nsfw"
		const val KEY_TRACKER_SMART_UPDATE = "tracker_smart_update"
		const val KEY_FEED_SWIPE_GESTURES = "feed_swipe_gestures"
		const val KEY_FEED_COUNTER_DOT = "feed_counter_dot"
		const val KEY_TRACKER_DOWNLOAD = "tracker_download"
		const val KEY_READER_ANIMATION = "reader_animation2"
		const val KEY_READER_CONTROLS = "reader_controls_order"
		private const val KEY_READER_CONTROLS_LEGACY = "reader_controls"
		const val KEY_READER_MODE = "reader_mode"
		const val KEY_EPUB_FONT_SIZE = "epub_font_size"
		const val KEY_EPUB_FONT_FAMILY = "epub_font_family"
		const val KEY_APP_FONT_PACK_ID = "app_font_pack_id"
		const val KEY_APP_ICON_PACK_ID = "app_icon_pack_id"
		const val KEY_JOURNEY_PANEL_MODEL = "journey_panel_model"
		const val KEY_JOURNEY_DISPLAY_MODE = "journey_display_mode"
		const val KEY_JOURNEY_PANEL_DISPLAY_MODE = "journey_panel_display_mode"
		const val KEY_JOURNEY_WEEKLY_GOAL = "journey_weekly_goal"
		const val KEY_JOURNEY_GOAL_WEEK_START = "journey_goal_week_start"
		const val KEY_JOURNEY_GOAL_BASELINE = "journey_goal_baseline"
		const val KEY_JOURNEY_GOAL_LAST_WEEK = "journey_goal_last_week"
		const val KEY_EPUB_FONT_WEIGHT = "epub_font_weight"
		const val KEY_EPUB_LINE_HEIGHT = "epub_line_height"
		const val KEY_EPUB_PARAGRAPH_SPACING = "epub_paragraph_spacing"
		const val KEY_EPUB_HORIZONTAL_PADDING = "epub_horizontal_padding"
		const val KEY_EPUB_VERTICAL_PADDING = "epub_vertical_padding"
		const val KEY_EPUB_TEXT_ALIGN = "epub_text_align"
		const val KEY_EPUB_READING_MODE = "epub_reading_mode"
		const val KEY_EPUB_PAGED_TAP_GESTURES = "epub_paged_tap_gestures"
		const val KEY_EPUB_TTS_SPEED = "epub_tts_speed"
		const val KEY_EPUB_TTS_VOICE = "epub_tts_voice_index"
		const val KEY_EPUB_TTS_PITCH = "epub_tts_pitch"
		const val KEY_EPUB_PUBLISHER_STYLE = "epub_publisher_style"
		const val KEY_EPUB_BIONIC_READING = "epub_bionic_reading"
		const val KEY_EPUB_THEME = "epub_theme"
		const val KEY_EPUB_CUSTOM_BACKGROUND_COLOR = "epub_custom_background_color"
		const val KEY_EPUB_CUSTOM_TEXT_COLOR = "epub_custom_text_color"
		const val KEY_EPUB_CUSTOM_HIGHLIGHT_COLOR = "epub_custom_highlight_color"
		const val KEY_EPUB_CUSTOM_FONT_NAME = "epub_custom_font_name"
		const val KEY_EPUB_CUSTOM_FONT_REVISION = "epub_custom_font_revision"
		const val EPUB_CUSTOM_FONT_FILE = "epub_custom_font"
		const val KEY_READER_MODE_DETECT = "reader_mode_detect"
		const val KEY_READER_CROP = "reader_crop"
		const val KEY_PROTECT_APP = "protect_app"
		const val KEY_PROTECT_APP_TIMEOUT = "protect_app_timeout"
		const val KEY_APP_PASSWORD = "app_password"
		const val KEY_APP_PASSWORD_SALT = "app_password_salt"
		private const val KEY_APP_PASSWORD_NUMERIC_OLD = "app_password_num"
		private const val KEY_PROTECT_APP_BIOMETRIC_OLD = "protect_app_bio"
		const val KEY_ZOOM_MODE = "zoom_mode"
		const val KEY_HISTORY_GROUPING = "history_grouping"
		const val KEY_UPDATED_GROUPING = "updated_grouping"
		const val KEY_PROGRESS_INDICATORS = "reading_indicator_enabled"
		private const val KEY_MANGA_DETAILS_VISUAL_STYLE = "manga_details_visual_style"
		const val KEY_DETAILS_UI = "details_ui"
		const val KEY_REVERSE_CHAPTERS = "reverse_chapters"
		const val KEY_GRID_VIEW_CHAPTERS = "grid_view_chapters"
		const val KEY_INCOGNITO_NSFW = "incognito_nsfw"
		const val KEY_PAGES_NUMBERS = "pages_numbers"
		const val KEY_SCREENSHOTS_POLICY = "screenshots_policy"
		const val KEY_EXPLORE_CONTINUE = "explore_continue_enabled"
		const val KEY_SUGGESTIONS = "suggestions"
		const val KEY_SUGGESTIONS_HIDE_LIBRARY = "suggestions_hide_library"
		const val KEY_SUGGESTIONS_WIFI_ONLY = "suggestions_wifi"
		const val KEY_SUGGESTIONS_EXCLUDE_NSFW = "suggestions_exclude_nsfw"
		const val KEY_SUGGESTIONS_EXCLUDE_NOVELS = "suggestions_exclude_novels"
		const val KEY_SUGGESTIONS_EXCLUDE_TAGS = "suggestions_exclude_tags"
		const val KEY_SUGGESTIONS_NOTIFICATIONS = "suggestions_notifications"
		const val KEY_DOWNLOADS_METERED_NETWORK = "downloads_metered_network"
		const val KEY_SHOW_FLOATING_DOWNLOAD = "show_floating_download"
		const val KEY_DOWNLOADS_FORMAT = "downloads_format"
		const val KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS = "private_download_notification_details"
		const val KEY_ALL_FAVOURITES_VISIBLE = "all_favourites_visible"
		const val KEY_DOH = "doh"
		const val KEY_MIHON_USER_AGENT = "mihon_user_agent"
		const val KEY_EXIT_CONFIRM = "exit_confirm"
		const val KEY_INCOGNITO_MODE = "incognito"
		const val KEY_READER_MULTITASK = "reader_multitask"
		const val KEY_READER_BAR = "reader_bar"
		const val KEY_CHAPTER_JUMP_DIALOG = "chapter_jump_dialog"
		const val KEY_READER_BACKGROUND = "reader_background"
		const val KEY_READER_SCREEN_ON = "reader_screen_on"
		const val KEY_SHORTCUTS = "dynamic_shortcuts"
		const val KEY_READER_OPTIMIZE = "reader_optimize"
		const val KEY_READER_UPSCALE = "reader_upscale"
		const val KEY_LOCAL_LIST_ORDER = "local_order"
		const val KEY_HISTORY_ORDER = "history_order"
		const val KEY_FAVORITES_ORDER = "fav_order"
		const val KEY_FAVOURITES_LIST_LOADING_MODE = "favourites_list_loading_mode"
		const val KEY_FAVORITES_PINNED = "fav_pinned_order_"
		const val KEY_WEBTOON_GAPS = "webtoon_gaps"
		const val KEY_WEBTOON_ZOOM = "webtoon_zoom"
		const val KEY_WEBTOON_ZOOM_OUT = "webtoon_zoom_out"
		const val KEY_WEBTOON_PULL_GESTURE = "webtoon_pull_gesture"
		const val KEY_PREFETCH_CONTENT = "prefetch_content"
		const val KEY_APP_LOCALE = "app_locale"
		const val KEY_EXPLORE_SOURCES_EXPANDED = "explore_sources_expanded"
		const val KEY_EXPLORE_SOURCE_MODE = "explore_source_mode"
		const val KEY_SOURCES_GRID = "sources_grid"
		const val KEY_TIPS_CLOSED = "tips_closed"
		const val KEY_SSL_BYPASS = "ssl_bypass"
		const val DEFAULT_AUTOSCROLL_SPEED = 0.5f
		const val DEFAULT_AUTOSCROLL_PAGE_DELAY = 5

		const val KEY_READER_AUTOSCROLL_SPEED = "as_speed"
		const val KEY_READER_AUTOSCROLL_PAGE_DELAY = "as_page_delay"
		const val KEY_READER_AUTOSCROLL_FAB = "as_fab"
		const val KEY_READER_TTS_FAB = "tts_fab"
		const val KEY_PROXY_TYPE = "proxy_type_2"
		const val KEY_PROXY_ADDRESS = "proxy_address"
		const val KEY_PROXY_PORT = "proxy_port"
		const val KEY_PROXY_LOGIN = "proxy_login"
		const val KEY_PROXY_PASSWORD = "proxy_password"
		const val KEY_IMAGES_PROXY = "images_proxy_2"
		const val KEY_LOCAL_MANGA_DIRS = "local_manga_dirs"
		const val KEY_DISABLE_NSFW = "no_nsfw"
		const val KEY_RELATED_MANGA = "related_manga"
		const val KEY_SCROBBLING_PROGRESS_SYNC = "scrobbling_progress_sync"
		const val KEY_NAV_MAIN = "nav_main"
		const val KEY_NAV_LABELS = "nav_labels"
		const val KEY_NAV_SOLID_BACKGROUND = "nav_solid_background"
		const val KEY_NAV_PINNED = "nav_pinned"
		const val KEY_NAV_CONTINUE_POSITION = "nav_continue_position"
		const val KEY_NAV_LEGACY = "nav_legacy"
		const val KEY_NORMAL_NAV_LAYOUT = "normal_nav_layout"
		const val KEY_MAIN_FAB = "main_fab"
		const val KEY_UPDATE_PROMPT_DISMISSED = "update_prompt_dismissed"
		const val KEY_32BIT_COLOR = "enhanced_colors"
		const val KEY_SOURCES_ORDER = "sources_sort_order"
		const val KEY_MIHON_PER_EXT_ACTIVE_LANG = "mihon_per_ext_active_lang"
		const val KEY_MIHON_HIDDEN_PACKAGES = "mihon_hidden_packages"
		const val KEY_MIHON_DISABLED_SOURCE_IDS = "mihon_disabled_source_ids"
		const val KEY_LN_HIDDEN_PLUGINS = "ln_hidden_plugins"
		const val KEY_EXTERNAL_EXTENSIONS_REPO_URL = "external_extensions_repo_url"
		const val KEY_MIHON_EXTENSION_REPOS = "mihon_extension_repos"
		const val KEY_MIHON_REPO_INFOS = "mihon_repo_infos"
		const val KEY_EXTENSION_STORE_REGISTRY = "extension_store_registry"
		const val KEY_EXTENSION_STORE_MIGRATED = "extension_store_migrated"
		const val KEY_CF_BRIGHTNESS = "cf_brightness"
		const val KEY_CF_CONTRAST = "cf_contrast"
		const val KEY_CF_INVERTED = "cf_inverted"
		const val KEY_CF_GRAYSCALE = "cf_grayscale"
		const val KEY_CF_BOOK = "cf_book"
        const val KEY_CF_CUSTOM_ENABLED = "cf_custom_enabled"
        const val KEY_CF_CUSTOM_RED = "cf_custom_red"
        const val KEY_CF_CUSTOM_GREEN = "cf_custom_green"
        const val KEY_CF_CUSTOM_BLUE = "cf_custom_blue"
        const val KEY_CF_CUSTOM_ALPHA = "cf_custom_alpha"
        const val KEY_CF_CUSTOM_MODE = "cf_custom_mode"
		const val KEY_PAGES_TAB = "pages_tab"
		const val KEY_DETAILS_TAB = "details_tab"
		const val KEY_DETAILS_LAST_TAB = "details_last_tab"
		const val KEY_DETAILS_BACKDROP = "details_backdrop"
		const val KEY_DETAILS_BACKDROP_BLUR_AMOUNT = "details_backdrop_blur_amount"
		const val KEY_VERBOSE_LOGGING = "verbose_logging"
		const val KEY_READING_TIME = "reading_time"
		const val KEY_PAGES_SAVE_DIR = "pages_dir"
		const val KEY_PAGES_SAVE_ASK = "pages_dir_ask"
		const val KEY_STATS_ENABLED = "stats_on"
		const val KEY_READER_JOURNEY_ENABLED = "reader_journey_enabled"
		const val KEY_READER_JOURNEY_CELEBRATION = "reader_journey_celebration"
		const val KEY_STATS_MATURE_MODE = "stats_mature_mode"
		const val KEY_SEARCH_SUGGESTION_TYPES = "search_suggest_types"
		const val KEY_QUICK_FILTER = "quick_filter"
		const val KEY_COLLAPSE_DESCRIPTION = "description_collapse"
		const val KEY_EXHENTAI_FULL_TITLE = "exhentai_full_title"
		const val KEY_MANGA_LIST_BADGES = "manga_list_badges"
		const val KEY_NOVEL_SOURCE_IDS = "novel_source_ids"

		internal fun readNovelSourceIds(prefs: SharedPreferences): Set<Long> =
			prefs.getStringSet(KEY_NOVEL_SOURCE_IDS, emptySet()).orEmpty().mapNotNullToSet { it.toLongOrNull() }

		internal fun writeNovelSourceIds(prefs: SharedPreferences, value: Set<Long>) = prefs.edit {
			putStringSet(KEY_NOVEL_SOURCE_IDS, value.mapToSet { it.toString() })
		}
		const val KEY_GLOBAL_SEARCH_NOVEL_SCOPE = "global_search_novel_scope"
		const val KEY_SEARCH_PINNED_ONLY = "search_pinned_only"
		const val KEY_SEARCH_LOCAL_ONLY = "search_local_only"
		const val KEY_SHIZUKU_INSTALLER = "shizuku_installer"
		const val KEY_PRIVATE_INSTALLER = "private_installer"
		const val KEY_AUTO_UPDATE_EXTENSIONS = "auto_update_extensions"
		const val KEY_EXTENSION_UPDATE_NOTIFICATIONS = "extension_update_notifications"
		const val KEY_LAST_EXTENSION_UPDATE_NOTIFICATION_TIME = "last_extension_update_notification_time"
		const val KEY_DISCORD_RPC = "discord_rpc"
		const val KEY_DISCORD_RPC_SKIP_NSFW = "discord_rpc_skip_nsfw"
		const val KEY_DISCORD_PROFILE = "discord_presence_profile"
		const val KEY_DISCORD_ACTIVITY = "discord_activity"
		const val KEY_DISCORD_ACTIVITY_NAME = "discord_activity_name"
		const val KEY_DISCORD_PROVIDER = "discord_provider_package"
		const val KEY_DISCORD_MEMBER_DISPLAY = "discord_member_display"
		const val KEY_DISCORD_PRIVATE_BEHAVIOUR = "discord_private_behaviour"
		const val KEY_DISCORD_SHOW_TITLE = "discord_show_title"
		const val KEY_DISCORD_SHOW_CHAPTER = "discord_show_chapter"
		const val KEY_DISCORD_SHOW_PAGE = "discord_show_page"
		const val KEY_DISCORD_SHOW_COVER = "discord_show_cover"
		const val KEY_DISCORD_SHOW_SOURCE = "discord_show_source"
		const val KEY_DISCORD_SHOW_BUTTON = "discord_show_button"
		const val KEY_DISCORD_SCHEDULE_ENABLED = "discord_schedule_enabled"
		const val KEY_DISCORD_SCHEDULE_START = "discord_schedule_start_minute"
		const val KEY_DISCORD_SCHEDULE_END = "discord_schedule_end_minute"
		const val KEY_DISCORD_HIDDEN_SOURCES = "discord_hidden_sources"
		const val KEY_DISCORD_HIDDEN_CATEGORIES = "discord_hidden_categories"
		const val KEY_DISCORD_PAUSED_UNTIL = "discord_paused_until"
		const val KEY_DISCORD_FAILURE_HISTORY = "discord_failure_history"
		const val KEY_DISCORD_TOKEN = "discord_token"
		const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
		const val KEY_ONBOARDING_INSTALL_ID = "onboarding_install_id"

		/**
		 * Keys that must never leave the device: credentials, app-lock state and per-install ids.
		 * Stripped from local backups and cloud sync, both when writing and when applying.
		 */
		val SENSITIVE_BACKUP_KEYS = setOf(
			KEY_APP_PASSWORD,
			KEY_APP_PASSWORD_SALT,
			KEY_APP_PASSWORD_NUMERIC_OLD,
			KEY_PROTECT_APP,
			KEY_PROTECT_APP_TIMEOUT,
			KEY_PROTECT_APP_BIOMETRIC_OLD,
			KEY_PROXY_PASSWORD,
			KEY_PROXY_LOGIN,
			KEY_DISCORD_TOKEN,
			KEY_DISCORD_ACTIVITY_NAME,
			KEY_DISCORD_RPC,
			KEY_DISCORD_PROVIDER,
			KEY_DISCORD_PRIVATE_BEHAVIOUR,
			KEY_DISCORD_PAUSED_UNTIL,
			KEY_DISCORD_FAILURE_HISTORY,
			KEY_INCOGNITO_MODE,
			KEY_ONBOARDING_COMPLETED,
			KEY_ONBOARDING_INSTALL_ID,
		)

		// keys for non-persistent preferences
		const val KEY_APP_VERSION = "app_version"
		const val KEY_CLEAR_MANGA_DATA = "manga_data_clear"
		const val KEY_WEBVIEW_CLEAR = "webview_clear"
		const val KEY_BACKUP_PERIODICAL_ENABLED = "backup_periodic"
		const val KEY_BACKUP_PERIODICAL_OUTPUT = "backup_periodic_output"
		const val KEY_BACKUP_PERIODICAL_FREQ = "backup_periodic_freq"
		const val KEY_BACKUP_PERIODICAL_TRIM = "backup_periodic_trim"
		const val KEY_BACKUP_PERIODICAL_COUNT = "backup_periodic_count"

		// old keys are for migration only
		private const val KEY_IMAGES_PROXY_OLD = "images_proxy"
		private const val KEY_PRELOAD_POLICIES_RESET = "preload_policies_reset_v1"

		// values
		private const val READER_CROP_PAGED = 1
		private const val READER_CROP_WEBTOON = 2
	}
}
