package org.koitharu.kotatsu.list.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import com.hannesdorfmann.adapterdelegates4.ListDelegationAdapter
import org.junit.Assert.*
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.core.prefs.SurfacePreset
import org.koitharu.kotatsu.core.prefs.SurfaceStyles
import org.koitharu.kotatsu.core.ui.MiyorareFavouritesVisualSpec
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import org.koitharu.kotatsu.core.ui.list.FitHeightGridLayoutManager
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.history.ui.util.ReadingProgressView
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.groups.ui.checkGroupCoverAdapters
import org.koitharu.kotatsu.favourites.ui.list.GridMetadataObserver
import org.koitharu.kotatsu.image.ui.CoverBorderRequestToken
import org.koitharu.kotatsu.image.ui.CoverImageView
import org.koitharu.kotatsu.image.ui.coverBorderRequestTokenKey
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.list.ui.adapter.StaticCoverEdge
import org.koitharu.kotatsu.list.ui.adapter.ShadowboxAura
import org.koitharu.kotatsu.list.ui.adapter.titleClearanceDp
import org.koitharu.kotatsu.list.ui.adapter.AnimatedCoverRim
import org.koitharu.kotatsu.list.ui.adapter.BorderColors
import org.koitharu.kotatsu.list.ui.adapter.CoverBorderMotionView
import org.koitharu.kotatsu.list.ui.adapter.CoverRimDrawable
import org.koitharu.kotatsu.list.ui.adapter.MangaDetailsClickListener
import org.koitharu.kotatsu.list.ui.adapter.mangaGridItemAD
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.model.ModernCoverContext
import org.koitharu.kotatsu.list.ui.model.ModernCoverReadingState
import org.koitharu.kotatsu.list.ui.model.ModernCoverState
import org.koitharu.kotatsu.list.ui.size.ItemSizeResolver
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle as Border

internal object ModernCoverRuntimeChecks {
	fun projectionAndRecycling(context: Context) {
		val themed = ContextThemeWrapper(context, R.style.Theme_Kotatsu)
		checkOverlayReuse(themed)
		val cover = FavouriteCoverOverlayView(themed)
		val model = model().copy(manga = model().manga.copy(source = LocalMangaSource), counter = 78,
			isPinned = true, isLocalSource = true, languageLabel = "JA", showContinueReading = true, unreadCount = 115)
		var clicks = 0
		cover.bind(ModernCoverState.from(model, ModernCoverContext.COLLECTION)) { clicks++ }
		layout(cover)
		assertTrue(cover.findViewById<View>(R.id.cover_pinned).isVisible)
		assertTrue(cover.findViewById<View>(R.id.cover_continue).performClick())
		assertEquals(1, clicks)
		for (mask in listOf(1, 2, 3, 0, 3, 0)) {
			val value = model.copy(isFavorite = mask and 1 != 0, isSaved = mask and 2 != 0, unreadCount = null)
			val state = ModernCoverState.from(value, ModernCoverContext.BROWSING)
			assertFalse(state.isPinned)
			assertFalse(state.showContinueReading)
			assertNull(state.unreadCount)
			assertEquals(78, state.legacyCounter)
			assertTrue(state.isLocalSource)
			assertNull("Local has no declared source language", state.languageLabel)
			cover.bind(state) { clicks++ }
			layout(cover)
			val statuses = cover.findViewById<ViewGroup>(R.id.cover_permanent_status)
			val active = statuses.children.filter { it.isVisible }.toList()
			assertEquals(Integer.bitCount(mask), active.size)
			assertEquals(mask != 0, statuses.isVisible)
			if (active.isNotEmpty()) {
				assertEquals(statuses.paddingLeft, active.first().left)
				assertEquals(statuses.width - statuses.paddingRight, active.last().right)
			}
			assertFalse(cover.findViewById<View>(R.id.cover_unread).isVisible)
			assertTrue(cover.findViewById<View>(R.id.cover_chapter_counter).isVisible)
			assertEquals("78", cover.findViewById<TextView>(R.id.cover_legacy_counter).text.toString())
			val counter = cover.findViewById<View>(R.id.cover_chapter_counter)
			assertTrue(counter.background is GradientDrawable)
			assertEquals("${themed.getString(R.string.chapters)}: 78", counter.contentDescription)
			assertTrue(cover.findViewById<View>(R.id.cover_counter_icon).isVisible)
			assertFalse(cover.findViewById<View>(R.id.cover_continue).performClick())
			assertEquals(1, clicks)
			val metadata = cover.findViewById<ViewGroup>(R.id.cover_metadata)
			assertEquals(listOf(R.id.cover_local), metadata.children.filter { it.isVisible }.map { it.id }.toList())
		}
		// An explicit cached unread projection is independent of the legacy tracker/chapter counter.
		cover.bind(ModernCoverState.from(model.copy(unreadCount = 999), ModernCoverContext.BROWSING)) {}
		layout(cover)
		assertTrue(cover.findViewById<View>(R.id.cover_unread).isVisible)
		assertEquals("999", cover.findViewById<TextView>(R.id.cover_unread_number).text.toString())
		assertEquals("78", cover.findViewById<TextView>(R.id.cover_legacy_counter).text.toString())
		cover.bind(ModernCoverState.from(model().copy(counter = 0, isTitleHidden = true, unreadCount = 10), ModernCoverContext.BROWSING)) {}
		layout(cover)
		cover.bind(ModernCoverState.from(model().copy(counter = 0), ModernCoverContext.BROWSING)) {}
		layout(cover)
		assertFalse(cover.findViewById<View>(R.id.cover_metadata).isVisible)
		assertFalse(cover.findViewById<View>(R.id.cover_chapter_counter).isVisible)
		assertNull(cover.contentDescription)
		assertFalse(cover.titleView.contentDescription.toString().contains("78"))
	}

	private fun checkOverlayReuse(context: Context) {
		val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
		val border = MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE
		val preset = MiyorareAppearance.KEY_THEME_PRESET
		val keys = listOf(border, preset, SurfaceStyles.KEY, MiyorareAppearance.KEY_DESIGN_STYLE,
			MiyorareAppearance.KEY_CUSTOM_ACCENT, MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE)
		val before = keys.associateWith { prefs.getString(it, null) }
		val sync = MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC
		val previousSync = if (prefs.contains(sync)) prefs.getBoolean(sync, true) else null
		try {
			prefs.edit().putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
				.putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
				.putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#FF0000").putBoolean(sync, false)
				.putString(preset, MiyorareThemePreset.CUSTOM.name).putString(border, Border.DEFAULT.name)
				.putString(SurfaceStyles.KEY, SurfaceStyles().encode()).apply()
			val cover = FavouriteCoverOverlayView(context)
			val views = listOf(R.id.cover_unread, R.id.cover_unread_number, R.id.cover_caught_up,
				R.id.cover_chapter_counter, R.id.cover_permanent_status, R.id.cover_library, R.id.cover_downloaded,
				R.id.cover_pinned, R.id.cover_metadata, R.id.cover_local, R.id.cover_language, R.id.cover_continue)
				.map { cover.findViewById<View>(it) }
			val initial = ModernCoverState.from(model().copy(unreadCount = 1, showContinueReading = true), ModernCoverContext.COLLECTION)
			val changed = initial.copy(title = "Other title", unreadCount = 999, readingState = ModernCoverReadingState.IN_PROGRESS,
				isFavorite = true, isSaved = true, isPinned = true, isLocalSource = true, languageLabel = "EN")
			var clicks = 0
			fun render(state: ModernCoverState, height: Int = 344): List<Drawable> {
				cover.bind(state) { clicks++ }
				layout(cover, 194, height)
				return views.map { checkNotNull(it.background) }
			}
			val red = checkNotNull(context.miyorareViewPaletteFromPreferences())
			assertEquals(MiyorareThemePreset.CUSTOM, red.preset)
			assertEquals(Color.RED, red.customAccentIdentity)
			var last = render(initial)
			fun checkBackgrounds(reuse: Boolean, state: ModernCoverState = changed, height: Int = 344) {
				val next = render(state, height)
				for (i in views.indices) assertEquals("Background ${views[i].id}", reuse, last[i] === next[i])
				last = next
			}
			checkBackgrounds(true, initial.copy(title = "New title"))
			checkBackgrounds(true)
			val number = cover.findViewById<TextView>(R.id.cover_unread_number)
			assertEquals(context.getColor(R.color.cover_reading_in_progress), (number.background as GradientDrawable).color?.defaultColor)
			assertTrue(number.width >= number.paint.measureText("999"))
			cover.bind(changed) { clicks += 10 }
			assertTrue(cover.findViewById<View>(R.id.cover_continue).performClick())
			assertEquals(10, clicks)
			prefs.edit().putString(preset, MiyorareThemePreset.EMERALD.name).apply()
			assertEquals(MiyorareThemePreset.EMERALD, context.miyorareViewPaletteFromPreferences()?.preset)
			checkBackgrounds(false)
			assertEquals(context.getColor(R.color.cover_reading_in_progress), (number.background as GradientDrawable).color?.defaultColor)
			checkBackgrounds(true)
			prefs.edit().putString(border, Border.SHADOWBOX.name).apply()
			checkBackgrounds(false)
			prefs.edit().putString(SurfaceStyles.KEY, SurfaceStyles(economy = true, reduceMotion = true).preset(SurfacePreset.FULL).encode()).apply()
			checkBackgrounds(false)
			checkBackgrounds(false, height = 345)
			checkBackgrounds(true, height = 345)
		} finally {
			val restore = prefs.edit()
			for ((key, value) in before) restore.putString(key, value)
			if (previousSync == null) restore.remove(sync) else restore.putBoolean(sync, previousSync)
			restore.apply()
		}
	}

	fun counterCompactionAndThemes(context: Context) {
		for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
			for (fontScale in listOf(1f, 1.5f)) {
				val config = Configuration(context.resources.configuration).apply {
					uiMode = night
					this.fontScale = fontScale
				}
				val themed = ContextThemeWrapper(context.createConfigurationContext(config), R.style.Theme_Kotatsu)
				checkTitleGradient(themed)
				val cover = FavouriteCoverOverlayView(themed)
				for (count in listOf(999, 1000, 0, 78)) {
					cover.bind(ModernCoverState.from(model().copy(counter = count, unreadCount = 115,
						isFavorite = true, isSaved = true), ModernCoverContext.BROWSING)) {}
					for ((w, h) in listOf(194 to 344, 55 to 33, 59 to 105, 128 to 170, 194 to 344)) {
						for (selected in listOf(false, true, false)) {
							cover.isSelected = selected
							layout(cover, w, h)
							val children = cover.children.filter { it.isVisible }.toList()
							val reserved = (18 * themed.resources.displayMetrics.density).roundToInt()
							for (child in children) assertTrue("Modern counter compaction stays above Progress", child.left >= 0 &&
								child.top >= 0 && child.right <= cover.width && child.bottom <= cover.height - reserved)
							for (a in children.indices) for (b in a + 1 until children.size) {
								assertFalse("Modern counter collision", Rect.intersects(bounds(cover, children[a]), bounds(cover, children[b])))
							}
						}
					}
					val counter = cover.findViewById<View>(R.id.cover_chapter_counter)
					assertEquals(count > 0, counter.isVisible)
					val label = cover.findViewById<TextView>(R.id.cover_legacy_counter)
					assertEquals(if (count > 999) "99+" else if (count > 0) count.toString() else "", label.text.toString())
					if (count == 0) assertNull(counter.contentDescription)
					else assertEquals("${themed.getString(R.string.chapters)}: $count", counter.contentDescription)
				}
			}
		}
	}

	// Exercise the real overlay on narrow and normal covers in both themes and font scales.
	private fun checkTitleGradient(context: Context) {
		val cover = FavouriteCoverOverlayView(context)
		val title = cover.titleView
		val language = cover.findViewById<View>(R.id.cover_metadata)
		val bookmark = cover.findViewById<View>(R.id.cover_permanent_status)
		val state = ModernCoverState.from(model().copy(languageLabel = "ID", isFavorite = true), ModernCoverContext.COLLECTION)
		val density = context.resources.displayMetrics.density
		for ((w, h) in listOf(96 to 114, 144 to 172)) {
			var previousTop = Float.MAX_VALUE
			for ((lines, text) in listOf(1 to "A", 2 to "A\nB")) {
				cover.configureTitlePanel(0, Border.PULSE.titleClearanceDp, hasProgress = false)
				cover.bind(state.copy(title = text)) {}
				layout(cover, w, h)
				assertTrue(title.isVisible && language.isVisible && bookmark.isVisible)
				assertEquals(lines, title.lineCount)
				assertEquals(0, title.layout.getEllipsisCount(lines - 1))
				assertTrue(language.bottom < title.top && title.bottom < cover.height)
				assertTrue(cover.titlePanel.top < previousTop)
				previousTop = cover.titlePanel.top
				val placement = listOf(title, language, bookmark).map { bounds(cover, it) }
				val description = title.contentDescription.toString()
				assertTrue(description.startsWith(text))
				assertEquals(Color.WHITE, title.currentTextColor)
				assertFalse(bookmark.contentDescription.isNullOrBlank())
				val bitmap = Bitmap.createBitmap(cover.width, cover.height, Bitmap.Config.ARGB_8888)
				val canvas = Canvas(bitmap)
				val foreground = cover.children.filter { it.isVisible }.toList()
				// Bright and dark edges with a high-contrast checkerboard behind the title.
				val artwork = IntArray(bitmap.width * bitmap.height) { i ->
					val x = i % bitmap.width
					val y = i / bitmap.width
					when {
						x < bitmap.width / 3 -> Color.WHITE
						x >= bitmap.width * 2 / 3 -> Color.DKGRAY
						(x / 4 + y / 4) % 2 == 0 -> Color.YELLOW
						else -> Color.BLUE
					}
				}
				try {
					// Isolate the gradient from text, shadows and icons without changing the layout.
					foreground.forEach { it.visibility = View.INVISIBLE }
					for ((percent, peak) in listOf(0 to 0, 50 to 128, 100 to 255)) {
						cover.configureTitlePanel(percent, Border.PULSE.titleClearanceDp, hasProgress = false)
						bitmap.eraseColor(Color.TRANSPARENT)
						cover.draw(canvas)
						assertFadePixels(bitmap, cover.titlePanel.top, title.top, peak, density)
						val width = bitmap.width
						bitmap.setPixels(artwork, 0, width, 0, 0, width, bitmap.height)
						cover.draw(canvas)
						for (x in 0 until width) {
							val y = title.top
							val original = artwork[y * width + x]
							val expected = ColorUtils.compositeColors(Color.argb(peak, 0, 0, 0), original)
							val actual = bitmap.getPixel(x, y)
							assertTrue(kotlin.math.abs(Color.red(expected) - Color.red(actual)) <= 1)
							assertTrue(kotlin.math.abs(Color.blue(expected) - Color.blue(actual)) <= 1)
							assertEquals(artwork[width + x], bitmap.getPixel(x, 1))
						}
					}
				} finally {
					foreground.forEach { it.visibility = View.VISIBLE }
					bitmap.recycle()
				}
				layout(cover, w, h)
				assertEquals(placement, listOf(title, language, bookmark).map { bounds(cover, it) })
				assertEquals(description, title.contentDescription.toString())
			}
		}
		cover.bind(state.copy(isTitleHidden = true)) {}
		layout(cover, 96, 114)
		assertTrue(cover.titlePanel.isEmpty)
	}

	private fun assertFadePixels(bitmap: Bitmap, start: Float, top: Int, peak: Int, density: Float) {
		val w = bitmap.width
		val h = bitmap.height
		val mid = w / 2
		fun alpha(x: Int, y: Int) = Color.alpha(bitmap.getPixel(x, y))
		val span = top - start
		assertTrue(span in h * 0.08f..h * 0.19f)
		assertEquals(0, alpha(mid, start.toInt() - 1))
		var previous = 0
		for (y in start.toInt()..top) {
			val current = alpha(mid, y)
			assertTrue("Sharp step at $y: $previous to $current", current - previous in 0..(peak * 1.6f / span + 2).roundToInt())
			previous = current
		}
		val halfway = alpha(mid, ((start + top) / 2f).toInt())
		if (peak > 0) assertTrue(halfway in (peak * 0.4f).toInt()..(peak * 0.6f).roundToInt())
		assertEquals(peak, alpha(mid, top))
		assertEquals(peak, alpha(mid, h - 1))

		val radius = MiyorareVisualTokens.RADIUS_COVER_DP * density
		val crossing = (radius * (1f - 1f / kotlin.math.sqrt(2f))).roundToInt()
		for (x in listOf(0, w - 1)) {
			val sign = if (x == 0) 1 else -1
			assertEquals(peak, alpha(x, h - radius.roundToInt() - 1))
			for (d in listOf(crossing - 2, crossing + 2)) {
				assertEquals(if (d < crossing) 0 else peak, alpha(x + sign * d, h - 1 - d))
			}
		}
	}

	fun actualAdapterGatingAndProgress(activity: Activity) {
		val themed = ContextThemeWrapper(activity, R.style.Theme_Kotatsu)
		checkGroupCoverAdapters(themed)
		val preferences = PreferenceManager.getDefaultSharedPreferences(themed)
		val oldStyle = preferences.getString(MiyorareAppearance.KEY_DESIGN_STYLE, null)
		val oldIntent = Intent(activity.intent)
		val key = MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE
		val oldBorder = preferences.getString(key, null)
		try {
			preferences.edit().putString(key, Border.COMET.name).apply()
			checkGroupCoverAdapters(themed)
			for (style in MiyorareDesignStyle.entries) {
				preferences.edit().putString(MiyorareAppearance.KEY_DESIGN_STYLE, style.name).commit()
				for (space in FavouriteSpace.entries) for (overCover in listOf(false, true)) {
					activity.intent.putExtra(EXTRA_FAVOURITE_SPACE, space.dbValue)
					val value = model().copy(isFavorite = true, isSaved = true, isTitleOverCover = overCover,
						progress = ReadingProgress(0.5f, 20, ProgressIndicatorMode.PERCENT_READ))
					val legacy = boundCard(themed, ModernCoverContext.LEGACY, value)
					val browsing = boundCard(themed, ModernCoverContext.BROWSING, value)
					val modern = style == MiyorareDesignStyle.MODERN
					assertEquals(modern, browsing.findViewById<View>(R.id.favourite_cover_overlays).isVisible)
					assertFalse(legacy.findViewById<View>(R.id.favourite_cover_overlays).isVisible)
					val oldCover = legacy.findViewById<com.google.android.material.imageview.ShapeableImageView>(R.id.imageView_cover)
					val newCover = browsing.findViewById<com.google.android.material.imageview.ShapeableImageView>(R.id.imageView_cover)
					assertEquals("Browsing never acquires a collection border", oldCover.strokeWidth, newCover.strokeWidth)
					assertEquals(oldCover.width, newCover.width)
					assertEquals(oldCover.height, newCover.height)
					val oldProgress = legacy.findViewById<ReadingProgressView>(R.id.progressView)
					val progress = browsing.findViewById<ReadingProgressView>(R.id.progressView)
					if (modern) assertModernProgress(browsing, progress) else {
						assertSame(browsing.findViewById<View>(R.id.layout_indicators), progress.parent)
						assertEquals(bounds(legacy, oldProgress), bounds(browsing, progress))
					}
					assertEquals(oldProgress.progress, progress.progress)
					if (modern) {
						val overlays = browsing.findViewById<FavouriteCoverOverlayView>(R.id.favourite_cover_overlays)
						for (selected in listOf(false, true, false)) {
							overlays.isSelected = selected
							layout(browsing)
							val protectedBounds = bounds(browsing, progress)
							for (child in overlays.children.filter { it.isVisible }) {
								assertFalse("Overlay/progress collision", Rect.intersects(protectedBounds, bounds(browsing, child)))
							}
						}
					}
					val collection = boundCard(themed, ModernCoverContext.COLLECTION, value.copy(unreadCount = 115))
					if (!modern || space == FavouriteSpace.PRIVATE) {
						val excluded = gridAdapter(themed, ModernCoverContext.COLLECTION, normal = true)
						excluded.items = listOf(value)
						val holder = excluded.createViewHolder(FrameLayout(themed), excluded.getItemViewType(0))
						excluded.bindViewHolder(holder, 0)
						layout(holder.itemView)
						val actual = holder.itemView.findViewById<CoverImageView>(R.id.imageView_cover)
						val baseline = collection.findViewById<CoverImageView>(R.id.imageView_cover)
						assertEquals(baseline.strokeWidth, actual.strokeWidth, 0f)
						assertEquals(baseline.strokeColor?.defaultColor, actual.strokeColor?.defaultColor)
						assertNull(holder.itemView.getTag(R.id.tag_favourites_cover_pending))
						assertFalse((actual.parent as ViewGroup).children.any { it is CoverBorderMotionView || it is StaticCoverEdge })
						assertTrue(holder.itemView.findViewById<FavouriteCoverOverlayView>(R.id.favourite_cover_overlays).titlePanel.isEmpty)
					}
					assertEquals(modern, collection.findViewById<View>(R.id.favourite_cover_overlays).isVisible)
					if (modern) {
						assertTrue(collection.findViewById<com.google.android.material.imageview.ShapeableImageView>(R.id.imageView_cover).strokeWidth > newCover.strokeWidth)
						val p = collection.findViewById<ReadingProgressView>(R.id.progressView)
						assertModernProgress(collection, p)
						assertEquals(value.progress, p.progress)
						val collectionCover = collection.findViewById<com.google.android.material.imageview.ShapeableImageView>(R.id.imageView_cover)
						assertEquals(collectionCover.shapeAppearanceModel.topLeftCornerSize, newCover.shapeAppearanceModel.topLeftCornerSize)
						val collectionScrim = collection.findViewById<View>(R.id.view_scrim).background as GradientDrawable
						val browsingScrim = browsing.findViewById<View>(R.id.view_scrim).background as GradientDrawable
						assertArrayEquals(collectionScrim.colors, browsingScrim.colors)
						assertFalse((legacy.findViewById<View>(R.id.view_scrim).background as GradientDrawable).colors.contentEquals(browsingScrim.colors))
					} else {
						val p = collection.findViewById<ReadingProgressView>(R.id.progressView)
						assertSame(collection.findViewById<View>(R.id.layout_indicators), p.parent)
						assertEquals(bounds(legacy, oldProgress), bounds(collection, p))
					}
				}
			}
			activity.intent.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue)
			preferences.edit().putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name).apply()
			checkBookGridBorders(themed)
			checkMetadataLayout(themed)
			checkMotionVisibility(activity)
			checkRimPixels()
		} finally {
			activity.intent = oldIntent
			preferences.edit().apply {
				putString(key, oldBorder)
				if (oldStyle == null) remove(MiyorareAppearance.KEY_DESIGN_STYLE) else putString(MiyorareAppearance.KEY_DESIGN_STYLE, oldStyle)
			}.commit()
		}
	}

	private fun checkMetadataLayout(context: Context) {
		val grid = RecyclerView(context)
		val manager = FitHeightGridLayoutManager(context, 3).apply { preserveRowAtTopPadding = true }
		val cards = gridAdapter(context, ModernCoverContext.COLLECTION, normal = true)
		val pending = (1L..64L).map { id ->
			model().copy(manga = model().manga.copy(id = id), readingMetadataPending = true)
		}
		cards.items = pending
		grid.layoutManager = manager
		grid.adapter = cards
		cards.registerAdapterDataObserver(GridMetadataObserver(grid))
		layout(grid, 390, 620)
		val visible = grid.children.toList()
		assertTrue(visible.size in 3..30)
		assertTrue(manager.supportsPredictiveItemAnimations())
		var extra = 0
		grid.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
			override fun onChildViewAttachedToWindow(view: View) {
				if (view !in visible) extra++
			}
			override fun onChildViewDetachedFromWindow(view: View) = Unit
		})
		val updated = pending.map { it.copy(readingMetadataPending = false, unreadCount = 3, counter = 3, isSaved = true) }
		val payload = checkNotNull(updated.first().getChangePayload(pending.first()))
		cards.items = updated
		cards.notifyItemRangeChanged(0, updated.size, payload)
		assertFalse(manager.supportsPredictiveItemAnimations())
		layout(grid, 390, 620)
		assertEquals("No speculative rows for a badge refresh", 0, extra)
		assertEquals(visible, grid.children.toList())
		assertTrue(manager.supportsPredictiveItemAnimations())
		for (card in visible) {
			assertEquals("3", card.findViewById<TextView>(R.id.cover_unread_number).text.toString())
			assertTrue(card.findViewById<View>(R.id.cover_downloaded).isVisible)
		}
		cards.notifyItemChanged(0, payload)
		cards.notifyItemChanged(1)
		cards.notifyItemChanged(2, payload)
		assertTrue("A full change wins over coalesced metadata", manager.supportsPredictiveItemAnimations())
		grid.adapter = null
	}

	// Reuse one real holder across both content types, changes of style and late Coil callbacks.
	private fun checkBookGridBorders(context: Context) {
		val preferences = PreferenceManager.getDefaultSharedPreferences(context)
		val key = MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE
		val density = context.resources.displayMetrics.density
		val adapter = gridAdapter(context, ModernCoverContext.COLLECTION, normal = true)
		val base = model().manga.copy(source = LocalMangaSource)
		val manga = model().copy(manga = base.copy(url = "file:///sample.cbz"))
		val novel = model().copy(manga = base.copy(url = "file:///sample.epub"))
		assertFalse(manga.manga.isNovelContent)
		assertTrue(novel.manga.isNovelContent)
		adapter.items = listOf(manga)
		val holder = adapter.createViewHolder(FrameLayout(context), adapter.getItemViewType(0))
		val image = holder.itemView.findViewById<CoverImageView>(R.id.imageView_cover)
		fun bind(style: Border, value: MangaGridModel) {
			preferences.edit().putString(key, style.name).apply()
			adapter.items = listOf(value)
			adapter.bindViewHolder(holder, 0)
			layout(holder.itemView, 112, 200)
		}
		bind(Border.NONE, manga)
		val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(bitmap)
		val pixels = IntArray(image.width * image.height)
		fun fingerprint(): Int {
			assertEquals(bitmap.width, image.width)
			assertEquals(bitmap.height, image.height)
			// Hold the artwork constant so the pixels include exactly the view's border and overlay.
			image.setImageDrawable(ColorDrawable(Color.DKGRAY))
			bitmap.eraseColor(Color.TRANSPARENT)
			image.draw(canvas)
			val parent = image.parent as ViewGroup
			val edge = parent.children.filter { it is CoverBorderMotionView || it is StaticCoverEdge }.singleOrNull()
			if (edge != null && edge.isVisible) {
				assertSame(edge, parent.getChildAt(parent.childCount - 1))
				assertTrue(parent.indexOfChild(edge) > parent.indexOfChild(image))
				assertFalse(edge.isClickable)
				assertEquals(image.width, edge.width)
				assertEquals(image.height, edge.height)
				assertEquals(bounds(parent, image), bounds(parent, edge))
				edge.draw(canvas)
			}
			bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
			return pixels.contentHashCode()
		}
		val bare = fingerprint()
		val samples = mutableMapOf<Border, Int>()
		for (style in Border.entries) {
			val expectedWidth = when (style) {
				Border.DEFAULT, Border.THIN -> density
				Border.BOLD -> density * 2f
				else -> 0f
			}
			for (book in listOf(manga, novel)) {
				bind(style, book)
				val parent = image.parent as ViewGroup
				val stroke = parent.children.filterIsInstance<StaticCoverEdge>().singleOrNull()
				assertEquals(style.name, 0f, image.strokeWidth, 0f)
				assertEquals(style.name, expectedWidth, stroke?.strokeWidth ?: 0f, 0f)
				assertEquals(style.animated, parent.children.any { it is CoverBorderMotionView })
				assertEquals(style.hasStroke && !style.animated, stroke != null)
				if (stroke != null) {
					bitmap.eraseColor(Color.TRANSPARENT)
					stroke.draw(canvas)
					assertPerimeter(bitmap, style, image.width, image.height, density)
				}
				val sample = fingerprint()
				assertEquals(style.name, style == Border.NONE, sample == bare)
				if (book === manga) samples[style] = sample else assertEquals(style.name, samples[style], sample)
				adapter.onViewRecycled(holder)
				assertEquals("No recycled rim: $style", bare, fingerprint())
			}
		}
		// Default and Thin share the crisp 1dp edge. Only the outer decoration adds a halo.
		assertEquals(samples[Border.DEFAULT], samples[Border.THIN])
		assertEquals(7, Border.regularStyles.map { samples.getValue(it) }.distinct().size)
		val special = setOf(Border.ROTATING_GRADIENT, Border.COLOR_WAVE, Border.PULSE, Border.BREATHING_GRADIENT)
		val plain = Border.animatedStyles.filterNot { it in special }
		assertEquals(6, plain.size)
		assertEquals(1, plain.map { samples.getValue(it) }.distinct().size)
		assertEquals(5, (special + plain.first()).map { samples.getValue(it) }.distinct().size)

		val opacity = MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY
		val original = preferences.all[opacity] as? Int
		try {
			val overlay = holder.itemView.findViewById<FavouriteCoverOverlayView>(R.id.favourite_cover_overlays)
			val badge = overlay.findViewById<View>(R.id.cover_metadata)
			val title = overlay.titleView
			data class TitlePlacement(
				val panelTop: Float,
				val badgeBottom: Int,
				val titleTop: Int,
				val titleHeight: Int,
				val lines: Int,
				val coverHeight: Int,
			)
			for (style in Border.entries) for (book in listOf(manga, novel)) {
				lateinit var single: TitlePlacement
				for ((lines, text) in listOf(1 to "One", 2 to "One\nTwo")) {
					val value = book.copy(manga = book.manga.copy(title = text), languageLabel = "ID")
					preferences.edit().putInt(opacity, 100).apply()
					bind(style, value)
					val panel = overlay.titlePanel
					assertFalse(holder.itemView.findViewById<View>(R.id.view_scrim).isVisible)
					assertTrue(title.isVisible && badge.isVisible)
					assertEquals(lines, title.lineCount)
					val metrics = FavouriteCoverOverlayMetrics.resolve(image.width / density, image.height / density)
					val gap = (metrics.gap * density).roundToInt() + (4f * density).roundToInt()
					assertEquals(title.top - gap, badge.bottom)
					assertTrue(panel.top < title.top)
					assertTrue(title.left > panel.left && title.right < panel.right && title.bottom < panel.bottom)
					assertEquals(title.left, image.height - title.bottom)
					assertEquals((maxOf(9f, style.titleClearanceDp + 4f) * density).roundToInt(), title.left)
					assertEquals(0f, panel.left, 0f)
					assertEquals(panel.left, image.width - panel.right, 0.01f)
					assertEquals(panel.left, image.height - panel.bottom, 0.01f)
					val current = TitlePlacement(
						panel.top, badge.bottom, title.top, title.height, title.lineCount, image.height,
					)
					if (lines == 1) {
						single = current
					} else {
						val kind = if (book.manga.isNovelContent) "novel" else "manga"
						val detail = "style=$style kind=$kind holder=${System.identityHashCode(holder)} " +
							"one=$single two=$current"
						assertTrue("Panel must move up: $detail", current.panelTop < single.panelTop)
						assertTrue("Language badge must move up: $detail", current.badgeBottom < single.badgeBottom)
						assertTrue("Title must grow: $detail", current.titleHeight > single.titleHeight)
						assertEquals("Cover must not resize: $detail", single.coverHeight, current.coverHeight)
					}
					val language = overlay.findViewById<TextView>(R.id.cover_language)
					assertTrue(language.isVisible)
					assertEquals("ID", language.text.toString())
					if (lines == 2 || style == Border.SHADOWBOX) {
						val initial = android.graphics.RectF(panel)
						val badgeBefore = bounds(overlay, badge)
						val before = bounds(holder.itemView as ViewGroup, title)
						for ((percent, alpha) in listOf(0 to 0, 50 to 128, 100 to 255)) {
							preferences.edit().putInt(opacity, percent).apply()
							bind(style, value)
							assertEquals(alpha, overlay.titlePanelAlpha)
							assertEquals(initial, panel)
							assertEquals(before, bounds(holder.itemView as ViewGroup, title))
							assertEquals(badgeBefore, bounds(overlay, badge))
							assertTrue(badge.isVisible && language.isVisible && badge.bottom < title.top)
							if (style.hasStroke) {
								assertBottomEdge(image, overlay, bitmap, canvas, style, percent)
							}
						}
					}
				}
			}
		} finally {
			if (original == null) preferences.edit().remove(opacity).apply() else preferences.edit().putInt(opacity, original).apply()
		}
		assertEquals(ShadowboxAura.NEUTRAL, ShadowboxAura.soften(Color.GRAY))
		for (color in listOf(Color.BLUE, Color.RED, Color.MAGENTA)) {
			val hsl = FloatArray(3)
			ColorUtils.colorToHSL(ShadowboxAura.soften(color), hsl)
			assertTrue(hsl[1] in 0.41f..0.69f)
			assertTrue(hsl[2] in 0.53f..0.70f)
			val source = FloatArray(3)
			ColorUtils.colorToHSL(color, source)
			assertEquals(source[0], hsl[0], 1f)
		}

		fun start(style: Border, url: String): ImageRequest {
			bind(style, manga.copy(manga = manga.manga.copy(coverUrl = url)))
			val token = CoverBorderRequestToken(checkNotNull(image.coverBorderBindingIdentity))
			val request = ImageRequest.Builder(context).data(url).apply {
				extras[coverBorderRequestTokenKey] = token
			}.build()
			image.onStart(request)
			assertEquals(true, holder.itemView.getTag(R.id.tag_favourites_cover_pending))
			assertEquals(bare, fingerprint())
			return request
		}
		fun fail(request: ImageRequest) {
			image.onError(request, ErrorResult(null, request, IllegalStateException("test decode failure")))
		}
		val first = start(Border.SINGLE_FLOW, "file:///a.jpg")
		adapter.onViewRecycled(holder)
		val second = start(Border.BOLD, "file:///b.jpg")
		val current = start(Border.COMET, "file:///a.jpg")
		fail(first)
		image.onCancel(second)
		assertEquals(true, holder.itemView.getTag(R.id.tag_favourites_cover_pending))
		assertEquals(bare, fingerprint())
		fail(current)
		assertEquals(false, holder.itemView.getTag(R.id.tag_favourites_cover_pending))
		assertEquals(samples[Border.COMET], fingerprint())
		val retry = start(Border.GRADIENT, "file:///a.jpg")
		image.onCancel(retry)
		assertEquals(samples[Border.GRADIENT], fingerprint())
		val pending = start(Border.TINY_STARS, "file:///b.jpg")
		adapter.onViewRecycled(holder)
		fail(pending)
		assertEquals(bare, fingerprint())
		bind(Border.NONE, novel)
		assertEquals(bare, fingerprint())
		bitmap.recycle()
	}

	// Exercise clipping and lifecycle independently of the emulator's animator scale.
	private fun checkMotionVisibility(activity: Activity) {
		val owner = object : LifecycleOwner {
			override val lifecycle = LifecycleRegistry(this)
		}
		val host = activity.findViewById<ViewGroup>(android.R.id.content)
		val viewport = FrameLayout(activity)
		viewport.setViewTreeLifecycleOwner(owner)
		val cover = View(activity)
		viewport.addView(cover, 80, 100)
		val edge = CoverBorderMotionView(cover, Border.COMET, BorderColors(Color.WHITE, Color.CYAN, Color.BLACK))
		viewport.addView(edge)
		host.addView(viewport, 100, 120)
		try {
			layout(viewport, 100, 120)
			owner.lifecycle.currentState = Lifecycle.State.RESUMED
			edge.onWindowFocusChanged(true)
			edge.onPreDraw()
			assertTrue(edge.subscribed)
			viewport.scrollTo(0, 150)
			edge.onPreDraw()
			assertFalse("Clipped", edge.subscribed)
			viewport.scrollTo(0, 0)
			edge.onPreDraw()
			assertTrue(edge.subscribed)
			owner.lifecycle.currentState = Lifecycle.State.STARTED
			assertFalse("Tab or activity paused", edge.subscribed)
			edge.onPreDraw()
			assertFalse(edge.subscribed)
			owner.lifecycle.currentState = Lifecycle.State.RESUMED
			edge.onPreDraw()
			assertTrue(edge.subscribed)
			edge.onWindowFocusChanged(false)
			assertFalse("Lost window focus", edge.subscribed)
			edge.onWindowFocusChanged(true)
			edge.onPreDraw()
			assertTrue(edge.subscribed)
			viewport.removeView(edge)
			assertFalse("Detached", edge.subscribed)
		} finally {
			host.removeView(viewport)
			owner.lifecycle.currentState = Lifecycle.State.DESTROYED
		}
	}

	private fun checkRimPixels() {
		val density = 2f
		val bitmap = Bitmap.createBitmap(288, 344, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(bitmap)
		val pixels = IntArray(bitmap.width * bitmap.height)
		for (background in listOf(Color.WHITE, Color.DKGRAY, Color.BLACK)) {
			val neutral = BorderColors(background, background, background)
			assertEquals(background, neutral.originalStroke.defaultColor)
			assertTrue(ColorUtils.calculateContrast(neutral.edge, background) >= 3.0)
			val colors = BorderColors(Color.CYAN, Color.MAGENTA, background)
			val signatures = mutableSetOf<Int>()
			for (style in Border.regularStyles.filter { it.customRim }) {
				val rim = CoverRimDrawable(style, colors, 2f)
				for (width in listOf(100, 288)) {
					val height = width * 344 / 288
					rim.setBounds(0, 0, width, height)
					bitmap.eraseColor(Color.TRANSPARENT)
					rim.draw(canvas)
					assertPerimeter(bitmap, style, width, height, density)
					assertEquals(Color.TRANSPARENT, bitmap.getPixel(width / 2, height / 2))
					assertEquals(style.name, style == Border.CORNER, bitmap.getPixel(width / 2, 0) == Color.TRANSPARENT)
					bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
					assertTrue("Empty $style", pixels.any { it != Color.TRANSPARENT })
					assertTrue("Indistinct $style", signatures.add(pixels.contentHashCode()))
				}
			}
			for (width in listOf(100, 288)) {
				val height = width * 344 / 288
				val reduced = mutableSetOf<Int>()
				val accents = mutableSetOf<Int>()
				val moving = mutableSetOf<Int>()
				for (style in Border.animatedStyles) {
					val edge = AnimatedCoverRim(style, colors, density, width, height)
					val hasGlow = style == Border.PULSE || style == Border.BREATHING_GRADIENT
					fun sample(time: Long?): Int {
						bitmap.eraseColor(Color.TRANSPARENT)
						edge.draw(canvas, time)
						assertPerimeter(bitmap, style, width, height, density)
						bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
						assertTrue("Empty $style", pixels.any { it != Color.TRANSPARENT })
						if (hasGlow) {
							assertEdgeGlow(pixels, bitmap.width, width, height, density, style, time)
						} else {
							for (y in 16 until height - 16) for (x in 16 until width - 16) {
								if (pixels[y * bitmap.width + x] != Color.TRANSPARENT) fail("$style covers the artwork")
							}
						}
						return pixels.contentHashCode()
					}
					val still = sample(null)
					reduced.add(still)
					if (hasGlow) {
						sample(0L)
						sample(if (style == Border.PULSE) 2_000L else 3_000L)
					}
					if (style !in setOf(Border.ROTATING_GRADIENT, Border.COLOR_WAVE, Border.PULSE, Border.BREATHING_GRADIENT)) {
						assertTrue("Accent missing: $style", pixels.any { it == colors.motionAccent })
						accents.add(still)
					}
					val firstFrame = sample(410L)
					assertTrue("Indistinct $style", moving.add(firstFrame))
					assertNotEquals("Stationary $style", firstFrame, sample(2_321L))
					assertEquals("Reduce Motion: $style", still, sample(null))
				}
				assertEquals(1, accents.size)
				assertEquals(5, reduced.size)
				assertEquals(10, moving.size)
			}
		}
		bitmap.recycle()
	}

	// A translucent border now blends with the gradient. Compare the actual card with the
	// same frame rendered without the border, then composite that border last as a reference.
	private fun assertBottomEdge(
		image: CoverImageView, overlay: FavouriteCoverOverlayView, bitmap: Bitmap, canvas: Canvas,
		style: Border, percent: Int,
	) {
		val frame = image.parent as ViewGroup
		val edge = frame.getChildAt(frame.childCount - 1)
		assertTrue(edge is StaticCoverEdge || edge is CoverBorderMotionView)
		assertTrue(edge.isVisible && overlay.isVisible)
		image.setImageDrawable(ColorDrawable(Color.rgb(13, 77, 31)))
		fun bottomRow() = IntArray(bitmap.width).also {
			bitmap.getPixels(it, 0, bitmap.width, 0, bitmap.height - 1, bitmap.width, 1)
		}

		bitmap.eraseColor(Color.TRANSPARENT)
		edge.visibility = View.INVISIBLE
		try {
			frame.draw(canvas)
		} finally {
			edge.visibility = View.VISIBLE
		}
		val artwork = bottomRow()
		edge.draw(canvas)
		val bordered = bottomRow()
		val middle = bitmap.width / 2
		assertEquals(255, Color.alpha(artwork[middle]))
		if (style == Border.CORNER) {
			// The middle is deliberately open. Both bottom corner marks must still be present.
			assertEquals(artwork[middle], bordered[middle])
			assertTrue((0 until middle).any { artwork[it] != bordered[it] })
			assertTrue((middle + 1 until bitmap.width).any { artwork[it] != bordered[it] })
		} else {
			assertNotEquals("$style bottom edge missing", artwork[middle], bordered[middle])
		}
		bitmap.eraseColor(Color.TRANSPARENT)
		frame.draw(canvas)
		assertArrayEquals("$style bottom at $percent%", bordered, bottomRow())
	}

	// Check the outermost pixels, including both moving and reduced-motion poses.
	private fun assertPerimeter(bitmap: Bitmap, style: Border, width: Int, height: Int, density: Float) {
		val label = "$style ${width}x$height"
		val right = width - 1
		val bottom = height - 1
		fun painted(x: Int, y: Int) = Color.alpha(bitmap.getPixel(x, y)) > 0
		val continuous = style != Border.CORNER
		assertEquals("$label left", continuous, painted(0, height / 2))
		assertEquals("$label right", continuous, painted(right, height / 2))
		assertEquals("$label top", continuous, painted(width / 2, 0))
		assertEquals("$label bottom", continuous, painted(width / 2, bottom))

		// A circular corner of radius r crosses the diagonal at r * (1 - 1 / sqrt(2)).
		val radius = minOf(MiyorareVisualTokens.RADIUS_COVER_DP * density, minOf(width, height) / 2f)
		val d = (radius * (1f - 1f / kotlin.math.sqrt(2f))).toInt()
		for (x in listOf(0, right)) for (y in listOf(0, bottom)) {
			assertFalse("$label square corner at ($x,$y)", painted(x, y))
			val arcX = if (x == 0) d else right - d
			val arcY = if (y == 0) d else bottom - d
			// A fractional density can put the crossing between two pixel centres.
			val adjacent = arcX + if (x == 0) 1 else -1
			assertTrue("$label missing arc at ($arcX,$arcY)", painted(arcX, arcY) || painted(adjacent, arcY))
		}
	}

	private fun assertEdgeGlow(
		pixels: IntArray, stride: Int, width: Int, height: Int, density: Float, style: Border, time: Long?,
	) {
		val label = "$style ${width}x$height time=$time"
		val radius = MiyorareVisualTokens.RADIUS_COVER_DP * density
		val unit = minOf(density, minOf(width, height) / 72f)
		assertEquals(label, 6.5f, style.titleClearanceDp, 0f)

		// The rim must stay brighter than the light fading into the artwork.
		fun alphaAt(depth: Float) = Color.alpha(pixels[(depth * unit).toInt() * stride + width / 2])
		val rim = alphaAt(1f)
		val near = alphaAt(2.5f)
		val faint = alphaAt(4.5f)
		assertTrue("$label rim=$rim near=$near faint=$faint", rim > near && near > faint && faint > 0)

		// Measure from the rounded edge, using the outer corner of each pixel for partial AA coverage.
		for (y in 0 until height) for (x in 0 until width) {
			val alpha = Color.alpha(pixels[y * stride + x])
			if (alpha == 0) continue
			val dx = (radius - minOf(x, width - 1 - x)).coerceAtLeast(0f)
			val dy = (radius - minOf(y, height - 1 - y)).coerceAtLeast(0f)
			val depth = radius - hypot(dx, dy)
			if (depth >= 5.5f * unit) {
				fail("$label covers the artwork at ($x,$y) depth=$depth alpha=$alpha")
			}
			// Only the faintest stroke (at most one sixth opacity) may reach the inner fringe.
			if (depth >= 4.5f * unit && alpha > 43) {
				fail("$label glow too strong at ($x,$y) depth=$depth alpha=$alpha")
			}
		}
	}

	private fun assertModernProgress(card: ViewGroup, progress: ReadingProgressView) {
		val cover = card.findViewById<View>(R.id.imageView_cover).parent as ViewGroup
		val density = card.resources.displayMetrics.density
		assertSame("Every opted-in Modern host uses the bottom-edge owner", cover, progress.parent)
		assertFalse(card.findViewById<View>(R.id.layout_indicators).isVisible)
		assertEquals(minOf(cover.height,
			(MiyorareFavouritesVisualSpec.MANGA_CARD_SCRIM_HEIGHT_DP * density).roundToInt()),
			card.findViewById<View>(R.id.view_scrim).layoutParams.height)
		if (progress.progress == null || progress.progress?.mode == ProgressIndicatorMode.NONE) {
			assertEquals(0, progress.height)
		} else {
			assertEquals((14 * density).toInt(), progress.height)
			assertEquals((8 * density).toInt(), progress.left)
			assertEquals(cover.width - (8 * density).toInt(), progress.right)
			assertEquals(cover.height - (4 * density).toInt(), progress.bottom)
		}
	}

	private fun gridAdapter(context: Context, host: ModernCoverContext, normal: Boolean = false) =
		ListDelegationAdapter(mangaGridItemAD(
			resolver(context), listener, coverContext = host, normalFavouritesCardBorder = normal,
		))

	private fun resolver(context: Context) = object : ItemSizeResolver {
		override val cellWidth = (194 * context.resources.displayMetrics.density).roundToInt()
		override fun attachToView(view: View, textView: TextView?, progressView: ReadingProgressView?) = Unit
	}

	private val listener = object : MangaDetailsClickListener {
		override fun onReadClick(manga: Manga, view: View) = Unit
		override fun onTagClick(manga: Manga, tag: MangaTag, view: View) = Unit
		override fun onItemClick(item: MangaListModel, view: View) = Unit
	}

	private fun boundCard(context: Context, host: ModernCoverContext, value: MangaGridModel): ViewGroup {
		val adapter = gridAdapter(context, host)
		adapter.items = listOf(value)
		val holder = adapter.createViewHolder(FrameLayout(context), adapter.getItemViewType(0))
		adapter.bindViewHolder(holder, 0)
		val root = holder.itemView as ViewGroup
		for (progress in listOf(ReadingProgress(0.16f, 20, ProgressIndicatorMode.PERCENT_READ),
			ReadingProgress(0f, 20, ProgressIndicatorMode.PERCENT_READ),
			ReadingProgress(0.86f, 20, ProgressIndicatorMode.PERCENT_READ),
			ReadingProgress(0.56f, 20, ProgressIndicatorMode.PERCENT_READ),
			ReadingProgress(1f, 20, ProgressIndicatorMode.CHAPTERS_READ),
			ReadingProgress(0.5f, 20, ProgressIndicatorMode.NONE), null, value.progress)) {
			adapter.items = listOf(value.copy(progress = progress))
			adapter.bindViewHolder(holder, 0)
			layout(root)
			val view = root.findViewById<ReadingProgressView>(R.id.progressView)
			assertEquals(progress, view.progress)
			if (root.findViewById<View>(R.id.favourite_cover_overlays).isVisible) assertModernProgress(root, view)
		}
		return root
	}

	private fun bounds(root: ViewGroup, child: View): Rect = Rect().also {
		child.getDrawingRect(it)
		root.offsetDescendantRectToMyCoords(child, it)
	}

	private fun model() = MangaGridModel(SampleData.manga.copy(coverUrl = null, source = UnknownMangaSource), null, 0, null, false, false)

	private fun layout(view: View, widthDp: Int = 194, heightDp: Int = 344) {
		val density = view.resources.displayMetrics.density
		view.measure(View.MeasureSpec.makeMeasureSpec((widthDp * density).roundToInt(), View.MeasureSpec.EXACTLY),
			View.MeasureSpec.makeMeasureSpec((heightDp * density).roundToInt(), View.MeasureSpec.EXACTLY))
		view.layout(0, 0, view.measuredWidth, view.measuredHeight)
	}
}
