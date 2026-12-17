package org.koitharu.kotatsu.favourites.groups.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.descendants
import androidx.core.view.isVisible
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import com.hannesdorfmann.adapterdelegates4.ListDelegationAdapter
import org.junit.Assert.*
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupMember
import org.koitharu.kotatsu.history.ui.util.ReadingProgressView
import org.koitharu.kotatsu.list.ui.size.ItemSizeResolver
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
		val y = (bitmap.height * if (compact) .87f else .925f).toInt()
		val dots = mutableListOf<MutableList<Int>>()
		var gap = true
		for (x in 0 until bitmap.width) {
			val color = bitmap.getPixel(x, y)
			val lit = if (isAll) ColorUtils.calculateLuminance(color) > .14 else Color.red(color) > 175
			val dot = lit && x in bitmap.width / 4..3 * bitmap.width / 4
			if (dot) {
				if (gap) dots.add(mutableListOf())
				dots.last().add(color)
			}
			gap = !dot
		}
		assertEquals(pages, dots.size)
		val activeTint = if (isAll) requireNotNull(ring) else GroupCoverArtwork.ACCENT
		assertTrue(activeTint in dots[index])
		assertEquals(index, dots.indices.maxBy { dots[it].size })
		assertTrue(dots[index].size > dots.filterIndexed { i, _ -> i != index }.maxOf { it.size })
		if (index < pages - 1) {
			val start = if (compact) bitmap.height / 6 else bitmap.height * 7 / 10
			assertTrue("Failed cover must render its title above the dots", (start until (bitmap.height * (if (compact) .76f else .865f)).toInt()).any { row ->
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
		assertEquals("Oneshot", card.findViewById<TextView>(R.id.textView_title).text.toString())
		val enabled = style == MiyorareDesignStyle.MODERN && space == FavouriteSpace.NORMAL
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
			selecting = true
			assertFalse(pager.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
			assertTrue(pager.performClick())
			assertEquals(1, groupClicks)
			assertEquals(listOf(91L), opened)
			assertTrue(pager.performLongClick())
			assertEquals(1, longPresses)
			assertTrue(card.findViewById<View>(if (grid) R.id.imageView_more else R.id.imageView_continue).performClick())
			assertEquals(1, managed)
		}
		assertNull(bind(group.copy(coverUrl = "file:///missing-custom-cover.png")))
		assertTrue(card.findViewById<View>(if (grid) R.id.imageView_custom else R.id.imageView_cover).isVisible)
		assertNull(bind(group.copy(members = emptyList())))
		assertNull(bind(group.copy(members = members.take(1))))
		assertEquals(enabled, bind(group)?.pageCount == 5)
		adapter.onViewRecycled(holder)
		assertFalse(card.descendants.filterIsInstance<GroupCoverPager>().any { it.isVisible })
	}
}
