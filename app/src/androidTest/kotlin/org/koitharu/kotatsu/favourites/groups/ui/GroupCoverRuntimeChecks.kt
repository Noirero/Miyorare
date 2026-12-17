package org.koitharu.kotatsu.favourites.groups.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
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
private val members = listOf(91L, 7L, 32L, 16L, 49L).mapIndexed { position, id ->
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
		pager.draw(Canvas(bitmap))
		// Check the rendered row, not just the selected index. The active run must be elongated.
		val y = (bitmap.height * if (compact) .87f else .925f).toInt()
		val dots = mutableListOf<MutableList<Int>>()
		var gap = true
		for (x in 0 until bitmap.width) {
			val color = bitmap.getPixel(x, y)
			val dot = Color.red(color) > 175 && x in bitmap.width / 4..3 * bitmap.width / 4
			if (dot) {
				if (gap) dots.add(mutableListOf())
				dots.last().add(color)
			}
			gap = !dot
		}
		assertEquals(pages, dots.size)
		assertEquals(index, dots.indexOfFirst { GroupCoverArtwork.ACCENT in it })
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
