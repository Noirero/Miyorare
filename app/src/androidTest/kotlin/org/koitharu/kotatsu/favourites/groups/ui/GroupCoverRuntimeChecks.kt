package org.koitharu.kotatsu.favourites.groups.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.descendants
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import com.hannesdorfmann.adapterdelegates4.ListDelegationAdapter
import org.junit.Assert.*
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupMember
import org.koitharu.kotatsu.history.ui.util.ReadingProgressView
import org.koitharu.kotatsu.list.ui.FavouriteCoverOverlayView
import org.koitharu.kotatsu.list.ui.adapter.CoverBorderMotionView
import org.koitharu.kotatsu.list.ui.adapter.MangaDetailsClickListener
import org.koitharu.kotatsu.list.ui.adapter.StaticCoverEdge
import org.koitharu.kotatsu.list.ui.adapter.mangaGridItemAD
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.model.ModernCoverContext
import org.koitharu.kotatsu.list.ui.size.ItemSizeResolver
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

// Deliberately not sorted by ID. This is the order supplied by Members / Manage order.
private val members = listOf(91L, 7L, 32L, 16L, 49L, 75L).mapIndexed { position, id ->
	LibraryGroupMember(id, position, "Sample $id", "test://$id", false, null, "TEST")
}

internal class GroupCoverFixture(context: Context) {
	val requests = CopyOnWriteArrayList<String>()
	val opened = mutableListOf<Long>()
	var groups = 0
	private val loader = ImageLoader.Builder(context)
		.components {
			add(object : Interceptor {
				override suspend fun intercept(chain: Interceptor.Chain): ErrorResult {
					requests.add(chain.request.data.toString())
					return ErrorResult(null, chain.request, IOException("Test cover unavailable"))
				}
			})
		}.build()
	lateinit var pager: GroupCoverPager

	fun create(context: Context, compact: Boolean): View {
		pager = GroupCoverPager(context, loader, compact, { opened.add(it) }, { groups++ })
		pager.layoutDirection = View.LAYOUT_DIRECTION_LTR
		pager.submit(if (compact) members.take(1) else members)
		return pager
	}

	fun gesture(from: Float, to: Float, cancel: Boolean = false, vertical: Boolean = false) {
		val start = pager.activePage
		val down = SystemClock.uptimeMillis()
		fun send(action: Int, elapsed: Long, fraction: Float) {
			val x = pager.width * if (vertical) .5f else fraction
			val y = pager.height * if (vertical) fraction else .5f
			val event = MotionEvent.obtain(down, down + elapsed, action, x, y, 0)
			try {
				assertTrue(pager.dispatchTouchEvent(event))
			} finally {
				event.recycle()
			}
		}
		send(MotionEvent.ACTION_DOWN, 0, from)
		if (from != to) {
			send(MotionEvent.ACTION_MOVE, 120, to)
			if (vertical) assertTrue(pager.isSettled)
			else {
				assertFalse("Follow the finger before release", pager.isSettled)
				assertEquals(if (from > to) 1 else pager.pageCount - 1,
					(pager.activePage - start + pager.pageCount) % pager.pageCount)
			}
		}
		send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, 160, to)
	}

	fun tap() = gesture(.5f, .5f)

	fun assertPage(index: Int, compact: Boolean = false) {
		val pages = if (compact) 2 else 5
		assertEquals(pages, pager.pageCount)
		assertEquals(index, pager.activePage)
		assertTrue(pager.contentDescription.toString().endsWith("${index + 1} / $pages"))
		val bitmap = Bitmap.createBitmap(pager.width, pager.height, Bitmap.Config.ARGB_8888)
		val isAll = index == pages - 1
		val labels = mutableListOf<String>()
		var ring: Int? = null
		var arrow: Int? = null
		val canvas = object : Canvas(bitmap) {
			override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {
				if (paint.style == Paint.Style.STROKE) ring = paint.color
				super.drawCircle(cx, cy, radius, paint)
			}

			override fun drawPath(path: Path, paint: Paint) {
				if (paint.style == Paint.Style.STROKE) arrow = paint.color
				super.drawPath(path, paint)
			}

			override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
				labels.add(text)
				super.drawText(text, x, y, paint)
			}
		}
		pager.draw(canvas)
		if (isAll) {
			val resources = pager.resources
			val all = resources.getString(R.string.all_short)
			val total = if (compact) 1 else members.size
			val count = resources.getQuantityString(R.plurals.library_group_members, total, total)
			val number = String.format(resources.configuration.locales[0], "%d", total)
			assertEquals(if (compact) listOf(number) else listOf(all, count), labels)
			assertEquals("$all, $count, $pages / $pages", pager.contentDescription.toString())
			val background = bitmap.getPixel(bitmap.width / 6, bitmap.height / 2)
			assertTrue(ColorUtils.calculateLuminance(background) <= .10)
			assertNotNull(ring)
			assertEquals(ring, arrow)
			assertTrue(ColorUtils.calculateContrast(requireNotNull(ring), background) >= 4.5)
		}
		// Check the rendered row, not just the selected index. The active run must be elongated.
		val y = (if (compact) bitmap.height * .87f else minOf(bitmap.height * .14f, bitmap.width * .115f)).toInt()
		val dots = mutableListOf<MutableList<Int>>()
		var gap = true
		for (x in 0 until bitmap.width) {
			val color = bitmap.getPixel(x, y)
			val lit = if (isAll || !compact) ColorUtils.calculateLuminance(color) > .14 else Color.red(color) > 175
			val edge = if (compact) bitmap.width / 4 else (bitmap.width * .35f).roundToInt()
			val dot = lit && x in edge until bitmap.width - edge
			if (dot) {
				if (gap) dots.add(mutableListOf())
				dots.last().add(color)
			}
			gap = !dot
		}
		assertEquals(pages, dots.size)
		val activeTint = when {
			isAll -> requireNotNull(ring)
			compact -> GroupCoverArtwork.ACCENT
			else -> pager.panelColors.memberAccent
		}
		assertTrue(activeTint in dots[index])
		assertEquals(index, dots.indices.maxBy { dots[it].size })
		assertTrue(dots[index].size > dots.filterIndexed { i, _ -> i != index }.maxOf { it.size })
		if (index < pages - 1) {
			val start = if (compact) bitmap.height / 6 else bitmap.height * 6 / 10
			assertTrue("Failed cover must render its title", (start until (bitmap.height * (if (compact) .76f else .865f)).toInt()).any { row ->
				(bitmap.width / 15 until bitmap.width * 9 / 10).any { x ->
					Color.green(bitmap.getPixel(x, row)) > 210
				}
			})
		}
		bitmap.recycle()
	}

	fun assertPanelContrast() {
		val light = GroupPanelColors(Color.WHITE, 0xFF302E33.toInt(), 0xFF51366C.toInt(), 0xFFDBB9F9.toInt())
		val dark = GroupPanelColors(0xFF0F1717.toInt(), Color.WHITE, 0xFF83E1D9.toInt(), 0xFF00554F.toInt())
		val dimAccent = GroupPanelColors(Color.BLACK, Color.WHITE, 0xFF101322.toInt(), Color.WHITE)
		assertNotEquals(light.background, dark.background)
		assertEquals(0xFFDBB9F9.toInt(), light.accent)
		assertEquals(0xFF83E1D9.toInt(), dark.accent)
		for (palette in listOf(light, dark, dimAccent)) {
			assertTrue(ColorUtils.calculateLuminance(palette.background) <= .10)
			for (text in listOf(Color.WHITE, palette.accent, palette.secondary)) {
				assertTrue(ColorUtils.calculateContrast(text, palette.background) >= 4.5)
			}
		}
	}

	fun previous() {
		assertTrue(pager.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
	}

	fun dispose() = loader.shutdown()
}

/** Run in the existing Hilt activity fixture so both real cover layouts can be inflated. */
internal fun checkGroupCoverAdapters(context: Context) {
	val density = context.resources.displayMetrics.density
	val resolver = object : ItemSizeResolver {
		override val cellWidth = (194 * density).roundToInt()
		override fun attachToView(view: View, textView: TextView?, progressView: ReadingProgressView?) = Unit
	}
	for (grid in listOf(true, false)) for (style in MiyorareDesignStyle.entries) for (space in FavouriteSpace.entries) {
		var managed = 0
		var longPresses = 0
		var selecting = false
		var groupClicks = 0
		val opened = mutableListOf<Long>()
		val actions = LibraryGroupCoverActions(style, space, { selecting }, { opened.add(it) })
		val manage: (LibraryGroup, View) -> Unit = { _, _ -> managed++ }
		val hold: (LibraryGroup, View) -> Boolean = { _, _ -> longPresses++; true }
		val delegate = if (grid) libraryGroupGridAD(resolver, manage, hold, actions) else libraryGroupAD(manage, hold, actions)
		val adapter = ListDelegationAdapter(delegate)
		val group = LibraryGroup(83L, "Oneshot", null, members.map { it.copy(displayCoverUrl = null) }, 0L, space = space)
		fun model(value: LibraryGroup) = if (grid) LibraryGroupGridModel(value) else LibraryGroupListModel(value)
		adapter.items = listOf(model(group))
		val holder = adapter.createViewHolder(FrameLayout(context), adapter.getItemViewType(0))
		val card = holder.itemView as ViewGroup
		fun bind(value: LibraryGroup): GroupCoverPager? {
			adapter.items = listOf(model(value))
			adapter.bindViewHolder(holder, 0)
			card.measure(
				View.MeasureSpec.makeMeasureSpec(resolver.cellWidth, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
			)
			card.layout(0, 0, card.measuredWidth, card.measuredHeight)
			return card.descendants.filterIsInstance<GroupCoverPager>().singleOrNull { it.isVisible }
		}
		val pager = bind(group)
		val enabled = style == MiyorareDesignStyle.MODERN && space == FavouriteSpace.NORMAL
		val titleId = if (grid && enabled) R.id.cover_title else R.id.textView_title
		assertEquals("Oneshot", card.findViewById<TextView>(titleId).text.toString())
		if (grid) {
			assertEquals(!enabled, card.findViewById<View>(R.id.textView_title).isVisible)
			assertEquals(!enabled, card.findViewById<View>(R.id.textView_subtitle).isVisible)
			if (!enabled) {
				val cover = card.findViewById<View>(R.id.card_cover)
				assertEquals(cover.width * 18f / 13f, cover.height.toFloat(), 1f)
				assertTrue(card.height > cover.height)
				assertNull(card.findViewById<View>(R.id.cover_title))
			}
		}
		assertEquals(enabled, pager != null)
		if (grid) assertEquals(!enabled, card.findViewById<View>(R.id.layout_collage).isVisible)
		else assertEquals(!enabled, card.findViewById<View>(R.id.imageView_cover).isVisible)
		if (pager != null) {
			val expectedWidth = if (grid) card.width else (48 * density).roundToInt()
			assertEquals(expectedWidth, pager.width)
			if (!grid) assertEquals(expectedWidth, pager.height)
			assertTrue(pager.performClick())
			assertEquals(listOf(91L), opened)
			card.setOnClickListener { groupClicks++ }
			if (grid) {
				val overlay = card.descendants.filterIsInstance<FavouriteCoverOverlayView>().single()
				assertTrue(overlay.isVisible)
				val badge = overlay.findViewById<View>(R.id.cover_metadata)
				tap(card, overlay.titleView.x + overlay.titleView.width / 2, overlay.titleView.y + overlay.titleView.height / 2)
				tap(card, badge.x + badge.width / 2, badge.y + badge.height / 2)
				assertEquals(2, groupClicks)
				assertEquals(listOf(91L), opened)
				tap(card, card.width * .34f, pager.artworkBottom * .6f)
				assertEquals(listOf(91L, 91L), opened)
				val node = pager.createAccessibilityNodeInfo()
				assertTrue(node.contentDescription.toString().contains(group.title))
				assertTrue(node.contentDescription.toString().contains("Sample 91"))
				assertTrue(node.actionList.any { it.id == R.id.card_cover && it.label.toString().contains(group.title) })
				assertTrue(node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK &&
					it.label == context.getString(R.string.library_group_open_member) })
				assertTrue(pager.performAccessibilityAction(R.id.card_cover, null))
				assertEquals(3, groupClicks)
				val groupNode = card.createAccessibilityNodeInfo()
				assertTrue(groupNode.contentDescription.toString().contains(context.getString(R.string.library_group_not_pinned)))
				assertTrue(groupNode.actionList.any { it.id == R.id.imageView_more &&
					it.label == context.getString(R.string.library_group_manage) })
			}
			val beforeSelection = groupClicks
			val beforeMembers = opened.toList()
			selecting = true
			assertFalse(pager.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
			assertTrue(pager.performClick())
			assertEquals(beforeSelection + 1, groupClicks)
			assertEquals(beforeMembers, opened)
			assertTrue(pager.performLongClick())
			assertEquals(1, longPresses)
			assertTrue(card.findViewById<View>(if (grid) R.id.imageView_more else R.id.imageView_continue).performClick())
			assertEquals(1, managed)
		}
		assertNull(bind(group.copy(coverUrl = "file:///missing-custom-cover.png")))
		assertTrue(card.findViewById<View>(if (grid) R.id.imageView_custom else R.id.imageView_cover).isVisible)
		if (grid && enabled) assertEquals(card.height, card.findViewById<View>(R.id.imageView_custom).height)
		assertNull(bind(group.copy(members = emptyList())))
		assertNull(bind(group.copy(members = members.take(1))))
		assertEquals(enabled, bind(group)?.pageCount == 5)
		adapter.onViewRecycled(holder)
		assertFalse(card.descendants.filterIsInstance<GroupCoverPager>().any { it.isVisible })
	}
	checkGroupGridSizes(context, resolver)
}

private fun tap(card: View, x: Float, y: Float) {
	val down = SystemClock.uptimeMillis()
	for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
		val event = MotionEvent.obtain(down, down + action * 30L, action, x, y, 0)
		try { assertTrue(card.dispatchTouchEvent(event)) } finally { event.recycle() }
	}
}

private fun checkGroupGridSizes(context: Context, resolver: ItemSizeResolver) {
	val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
	val keys = listOf(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
		MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareAppearance.KEY_CUSTOM_ACCENT,
		MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE)
	val saved = keys.associateWith { prefs.getString(it, null) }
	val sync = MiyorareAppearance.KEY_CUSTOM_BACKGROUND_COLOR_SYNC
	val oldSync = if (prefs.contains(sync)) prefs.getBoolean(sync, true) else null
	val originalConfig = Configuration(context.resources.configuration)
	val listener = object : MangaDetailsClickListener {
		override fun onReadClick(manga: Manga, view: View) = Unit
		override fun onTagClick(manga: Manga, tag: MangaTag, view: View) = Unit
		override fun onItemClick(item: MangaListModel, view: View) = Unit
	}
	val group = LibraryGroup(85L, "A very long group name ".repeat(12), null,
		members.map { it.copy(displayCoverUrl = null) }, 0L)
	val book = MangaGridModel(SampleData.manga.copy(coverUrl = null, source = UnknownMangaSource),
		null, 0, null, false, false)
	val accents = mutableSetOf<Int>()
	try {
		for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
			prefs.edit().putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
				.putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
				.putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
				.putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#FF0000")
				.putBoolean(sync, false).apply()
			val palette = checkNotNull(context.miyorareViewPaletteFromPreferences())
			assertEquals(preset, palette.preset)
			if (preset == MiyorareThemePreset.CUSTOM) assertEquals(Color.RED, palette.customAccentIdentity)
			val accent = palette.customAccentIdentity ?: palette.primary
			val expected = GroupPanelColors(palette.background, palette.onSurface, accent, accent)
			for (font in listOf(1f, 1.5f, 2f)) {
				val host = ContextThemeWrapper(context, R.style.Theme_Kotatsu)
				host.applyOverrideConfiguration(Configuration().apply { fontScale = font })
				assertEquals(font, host.resources.configuration.fontScale, 0f)
				val parent = FrameLayout(host)
				val opened = mutableListOf<Long>()
				val actions = LibraryGroupCoverActions(MiyorareDesignStyle.MODERN, FavouriteSpace.NORMAL, { false }, { opened.add(it) })
				val groups = ListDelegationAdapter(libraryGroupGridAD(resolver, { _, _ -> }, { _, _ -> false }, actions))
				var scale = 1f
				val books = ListDelegationAdapter(mangaGridItemAD(resolver, listener, gridVisualScaleProvider = { scale },
					coverContext = ModernCoverContext.COLLECTION, normalFavouritesCardBorder = true))
				groups.items = listOf(LibraryGroupGridModel(group))
				books.items = listOf(book)
				val holder = groups.createViewHolder(parent, groups.getItemViewType(0))
				val reference = books.createViewHolder(parent, books.getItemViewType(0))
				val card = holder.itemView as ViewGroup
				var clicks = 0
				card.setOnClickListener { clicks++ }
				card.layoutDirection = View.LAYOUT_DIRECTION_LTR
				val density = host.resources.displayMetrics.density
				for ((columns, size) in listOf(3 to 100, 2 to 150, 4 to 75, 5 to 110, 6 to 50, 3 to 100)) {
					val wide = columns % 2 == 0
					scale = size / 100f
					groups.items = listOf(LibraryGroupGridModel(group, true, size, wide))
					books.items = listOf(book.copy(isGridSpacingIncreased = wide))
					groups.bindViewHolder(holder, 0)
					books.bindViewHolder(reference, 0)
					for (view in listOf(card, reference.itemView)) {
						val lp = view.layoutParams as ViewGroup.MarginLayoutParams
						val margin = ((if (wide) 6 else 4) * density).roundToInt()
						assertEquals(listOf(margin, margin, margin, margin),
							listOf(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin))
						val width = (404 * density / columns).roundToInt() - 2 * margin
						view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
							View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
						view.layout(0, 0, width, view.measuredHeight)
					}
					val pager = card.descendants.filterIsInstance<GroupCoverPager>().single()
					val cover = reference.itemView.findViewById<View>(R.id.imageView_cover)
					assertEquals(cover.width, pager.width)
					assertEquals(cover.height, pager.height)
					assertEquals(reference.itemView.height, card.height)
					assertEquals(expected.memberAccent, pager.panelColors.memberAccent)
					assertEquals(expected.background, pager.panelColors.background)
					accents += pager.panelColors.memberAccent
					val overlay = card.descendants.filterIsInstance<FavouriteCoverOverlayView>().single()
					val title = overlay.titleView
					val count = overlay.findViewById<TextView>(R.id.cover_language)
					assertEquals(host.resources.getQuantityString(R.plurals.library_group_members, 6, 6), count.text.toString())
					assertEquals(group.title, title.text.toString())
					assertTrue(pager.artworkBottom > pager.height * .2f)
					assertTrue(card.contentDescription.toString().contains(group.title))
					assertTrue(card.contentDescription.toString().contains(context.getString(R.string.library_group_pinned)))
					if (overlay.isVisible) {
						assertTrue(title.isVisible && title.lineCount in 1..2)
						assertTrue(title.layout.getEllipsisCount(title.lineCount - 1) > 0)
						assertTrue(overlay.findViewById<View>(R.id.cover_metadata).bottom < title.top)
						assertTrue(title.bottom <= overlay.height && title.right <= overlay.width)
						assertEquals(1f, overlay.scaleX, 0f)
					} else {
						val compact = card.descendants.filterIsInstance<TextView>().single {
							it !== title && it.isVisible && it.text.toString() == group.title
						}
						assertEquals(1, compact.lineCount)
						assertEquals(expected.secondary, compact.currentTextColor)
						assertTrue(compact.textSize >= density * 10f)
						assertTrue(compact.width > 0)
						val number = (compact.parent as ViewGroup).getChildAt(1) as TextView
						assertEquals(expected.memberAccent, number.currentTextColor)
						assertTrue(number.textSize >= density * 10f)
						assertEquals(0, number.layout.getEllipsisCount(0))
						val before = clicks
						tap(card, card.width * .28f, (pager.artworkBottom + pager.height) / 2)
						assertEquals(before + 1, clicks)
						assertTrue(opened.isEmpty())
					}
					if (columns == 6) {
						var menuDown = false
						val menu = card.findViewById<View>(R.id.imageView_more)
						menu.setOnTouchListener { _, event ->
							if (event.action == MotionEvent.ACTION_DOWN) menuDown = true
							true
						}
						for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
							val event = MotionEvent.obtain(0, 0, action, card.width * .65f, card.height * .36f, 0)
							try { card.dispatchTouchEvent(event) } finally { event.recycle() }
						}
						menu.setOnTouchListener(null)
						assertTrue(menuDown)
					}
				}
				for (style in listOf(MiyorareFavouritesCardBorderStyle.THIN, MiyorareFavouritesCardBorderStyle.PULSE,
					MiyorareFavouritesCardBorderStyle.NONE)) {
					prefs.edit().putString(MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE, style.name).apply()
					val coverOnly = style != MiyorareFavouritesCardBorderStyle.THIN
					groups.items = listOf(LibraryGroupGridModel(group, titleOverCover = false, coverOnly = coverOnly))
					groups.bindViewHolder(holder, 0)
					card.measure(View.MeasureSpec.makeMeasureSpec(card.width, View.MeasureSpec.EXACTLY), 0)
					card.layout(0, 0, card.measuredWidth, card.measuredHeight)
					val external = card.findViewById<TextView>(R.id.textView_title)
					assertEquals(!coverOnly, external.isVisible)
					val cover = card.findViewById<View>(R.id.card_cover)
					if (!coverOnly) {
						assertEquals(cover.bottom, external.top)
					} else {
						assertEquals(cover.height, card.height)
						val stripTitle = card.descendants.filterIsInstance<TextView>().single {
							it.id == View.NO_ID && it.text.toString() == group.title
						}
						assertTrue(stripTitle.isVisible && (stripTitle.parent as View).isVisible)
						assertEquals(1, stripTitle.lineCount)
					}
					val edges = card.descendants.filter { it is StaticCoverEdge || it is CoverBorderMotionView }.toList()
					assertEquals(if (style.hasStroke) 1 else 0, edges.size)
					if (style.animated) assertEquals(style, (edges.single() as CoverBorderMotionView).style)
					else if (style.hasStroke) assertTrue((edges.single() as StaticCoverEdge).strokeWidth > 0)
					assertTrue(edges.all { it.height == cover.height && it.width == cover.width })
				}
				groups.onViewRecycled(holder)
				books.onViewRecycled(reference)
			}
		}
		assertEquals(2, accents.size)
	} finally {
		val edit = prefs.edit()
		for ((key, value) in saved) edit.putString(key, value)
		if (oldSync == null) edit.remove(sync) else edit.putBoolean(sync, oldSync)
		assertTrue(edit.commit())
		assertEquals(saved, keys.associateWith { prefs.getString(it, null) })
		assertEquals(oldSync, prefs.all[sync])
		val restored = context.resources.configuration
		assertEquals(originalConfig.fontScale, restored.fontScale, 0f)
		assertEquals(originalConfig.uiMode, restored.uiMode)
		assertEquals(originalConfig.locales, restored.locales)
	}
}
