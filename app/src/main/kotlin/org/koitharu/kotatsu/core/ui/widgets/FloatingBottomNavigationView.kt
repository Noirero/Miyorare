package org.koitharu.kotatsu.core.ui.widgets

import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.BottomNavLayout
import org.koitharu.kotatsu.core.ui.BaseActivity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.graphics.Canvas
import android.view.ViewGroup
import androidx.annotation.IdRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.NavItem
import org.koitharu.kotatsu.core.prefs.NavigationMotion
import org.koitharu.kotatsu.core.ui.MiyorareFavouritesVisualSpec
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.findActivity
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.main.ui.nav.FloatingNavBar
import org.koitharu.kotatsu.main.ui.nav.FloatingNavBarColors
import org.koitharu.kotatsu.main.ui.nav.FloatingNavBarItem
import org.koitharu.kotatsu.main.ui.nav.LegacyGlowNavBar
import org.koitharu.kotatsu.main.ui.protect.ProtectActivity
import com.google.android.material.R as materialR

/**
 * A SlidingBottomNavigationView whose visible face is rendered with Jetpack Compose as a
 * floating, pill-shaped toolbar (inspired by the Tomato app's HorizontalFloatingToolbar).
 *
 * It still owns the underlying NavigationBarView menu, so MainNavigationDelegate keeps
 * driving it through the standard menu / selectedItemId / listener APIs. The inherited
 * NavigationBarMenuView is hidden, and a ComposeView sibling renders the visible bar on top.
 * Legacy mode keeps the same navigation behaviour but uses its own lightweight glowing style.
 */
class FloatingBottomNavigationView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
) : SlidingBottomNavigationView(context, attrs) {

	private val composeItemsState = MutableStateFlow<List<FloatingNavBarItem>>(emptyList())
	private val selectedIdState = MutableStateFlow(0)
	private val previewIdState = MutableStateFlow<Int?>(null)
	private val tabBounds = mutableMapOf<Int, Rect>()
	private val movingIndicator = MutableStateFlow(false)
	private val motionFrame = mutableIntStateOf(0)
	private val labeledState = MutableStateFlow(true)
	private val navColorsState = MutableStateFlow(readNavColors())
	private val continueVisibleState = MutableStateFlow(false)
	private val continueOnLeftState = MutableStateFlow(false)
	private val layoutState = MutableStateFlow(BottomNavLayout.SIDE)
	private val solidBackgroundState = MutableStateFlow(false)
	private var continueClickListener: (() -> Unit)? = null
	private var continueLongClickListener: (() -> Unit)? = null
	private var itemLongClickListener: ((Int) -> Unit)? = null
	private val sourceItems = mutableListOf<NavItem>()
	private val hiddenIds = mutableSetOf<Int>()
	private val badgeCounts = mutableMapOf<Int, Int>()
	private val privateFavouritesHost = context.findActivity()?.intent?.getIntExtra(
		EXTRA_FAVOURITE_SPACE,
		FavouriteSpace.NORMAL.dbValue,
	) == FavouriteSpace.PRIVATE.dbValue
	private val normalHost = (context.findActivity() as? BaseActivity<*>)?.takeIf {
		!privateFavouritesHost && it.supportsSurfaceStyles()
	}
	internal val reduceMotion = normalHost?.surfaceStyles?.minimalNavigationMotion == true

	internal fun layoutFor(settings: AppSettings) = settings.bottomNavLayout(normalHost != null)

	internal fun reservePreviewHeight() {
		if (normalHost == null) return
		// In a scrolling Settings column the native minimum can cap an unspecified height.
		val height = MiyorareFavouritesVisualSpec.BOTTOM_NAV_SELECTED_HEIGHT_DP + 2 * 6f +
			2 * MiyorareFavouritesVisualSpec.BOTTOM_NAV_VERTICAL_MARGIN_DP
		minimumHeight = kotlin.math.ceil(height * resources.displayMetrics.density).toInt()
	}

	internal fun applyLayout(settings: AppSettings) {
		setNavLayout(layoutFor(settings))
		// Respect a pre-existing icon-only setting until the user chooses a labelled layout.
		setComposeLabeled((normalHost != null && settings.hasNormalNavLayout) || settings.isNavLabelsVisible)
	}

	private val tabDrag = NavigationTabDrag(
		host = this,
		vertical = false,
		visibleSlots = {
			val items = composeItemsState.value
			items.mapNotNull { item -> tabBounds[item.id]?.takeUnless { it.isEmpty }?.let { item.id to it } }
				.takeIf { it.size == items.size }.orEmpty()
		},
		selectedId = { selectedItemId },
		accent = {
			if (navColorsState.value.selectedContainer == Color.BLACK) Color.WHITE
			else context.getThemeColor(androidx.appcompat.R.attr.colorPrimary)
		},
		onIndicatorChanged = { movingIndicator.value = it },
		onVisualFrameChanged = { motionFrame.intValue++ },
		surfaceColor = { navColorsState.value.container },
		reduceMotion = reduceMotion,
	)

	private val composeView: ComposeView = ComposeView(context).apply {
		setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		setContent {
			// MiyorareTheme bakes in both the gflex variable font typography and the
			// activity's color scheme — gives both nav styles the same active theme colours.
			org.koitharu.kotatsu.settings.compose.MiyorareTheme {
				val items by composeItemsState.collectAsState()
				val selectedId by selectedIdState.collectAsState()
				val previewId by previewIdState.collectAsState()
				val indicatorMoving by movingIndicator.collectAsState()
				val labeled by labeledState.collectAsState()
				val navColors by navColorsState.collectAsState()
				val showContinue by continueVisibleState.collectAsState()
				val continueOnLeft by continueOnLeftState.collectAsState()
				val layout by layoutState.collectAsState()
				val solidBackground by solidBackgroundState.collectAsState()
				// Normal navigation keeps the approved Favourites glass/geometry on every destination.
				// selectedId still moves the active indicator; only the container style remains stable.
				val emphasizeFavourites = !privateFavouritesHost
				// Draw the enhanced material behind icons in the existing Surface, not as an opaque overlay.
				val motionDecoration = Modifier.onGloballyPositioned { coordinates ->
					val position = coordinates.positionInWindow()
					tabDrag.setMotionViewport(Rect(position.x, position.y,
						position.x + coordinates.size.width, position.y + coordinates.size.height))
				}.drawBehind {
					motionFrame.intValue // invalidate just drawing, not layout/composition
					drawIntoCanvas { tabDrag.drawInMotionViewport(it.nativeCanvas) }
				}
				Box(
					modifier = Modifier
						.fillMaxWidth()
						.padding(
							horizontal = if (normalHost != null && layout != BottomNavLayout.LEGACY) {
								0.dp // Modern bars reserve the book button before assigning margins.
							} else if (emphasizeFavourites) {
								MiyorareFavouritesVisualSpec.BOTTOM_NAV_HORIZONTAL_MARGIN_DP.dp
							} else {
								12.dp
							},
							vertical = if (emphasizeFavourites) {
								MiyorareFavouritesVisualSpec.BOTTOM_NAV_VERTICAL_MARGIN_DP.dp
							} else {
								8.dp
							},
						),
					contentAlignment = Alignment.Center,
				) {
					if (layout == BottomNavLayout.LEGACY) {
						LegacyGlowNavBar(
							items = items,
							normalModern = normalHost != null,
							reduceMotion = reduceMotion,
							selectedId = selectedId,
							showLabels = labeled,
							colors = navColors,
							onItemSelected = ::selectFromUser,
							onItemReselected = { id ->
								menu.findItem(id)?.let { reselectedListener?.invoke(it) }
							},
							onItemLongClick = ::dispatchItemLongClick,
							modifier = Modifier.fillMaxWidth(),
							emphasizeFavourites = emphasizeFavourites,
							solidBackground = solidBackground,
							previewId = previewId,
							indicatorMoving = indicatorMoving,
							motionDecoration = motionDecoration,
							onTabBounds = { id, bounds -> if (layoutState.value == layout) tabBounds[id] = bounds },
						)
					} else {
						FloatingNavBar(
							items = items,
							normalModern = normalHost != null,
							labelsBelow = layout == BottomNavLayout.BELOW,
							reduceMotion = reduceMotion,
							selectedId = selectedId,
							showLabels = labeled,
							colors = navColors,
							onItemSelected = ::selectFromUser,
							onItemReselected = { id ->
								menu.findItem(id)?.let { reselectedListener?.invoke(it) }
							},
							onItemLongClick = ::dispatchItemLongClick,
							modifier = Modifier.wrapContentWidth(),
							showContinue = showContinue,
							continueOnLeft = continueOnLeft,
							emphasizeFavourites = emphasizeFavourites,
							solidBackground = solidBackground,
							onContinueClick = { continueClickListener?.invoke() },
							onContinueLongClick = { continueLongClickListener?.invoke() },
							previewId = previewId,
							indicatorMoving = indicatorMoving,
							motionDecoration = motionDecoration,
							onTabBounds = { id, bounds -> if (layoutState.value == layout) tabBounds[id] = bounds },
						)
					}
				}
			}
		}
	}

	private var reselectedListener: ((android.view.MenuItem) -> Unit)? = null

	init {
		// The parent NavigationBarView paints a solid surface — clear it so Compose can render the
		// floating face in both modes without a second opaque layer underneath it.
		background = null
		elevation = 0f
		// Hide everything the parent NavigationBarView added (the native menu view) BEFORE
		// our composeView gets added — we identify it by exclusion because the concrete class is
		// restricted to the Material library group.
		hideNativeChildren()
		addView(
			composeView,
			ViewGroup.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT,
			),
		)
	}

	override val maxItemCountOverride: Int
		get() = MAX_RENDERED_ITEMS

	internal var isUserSelection = false
		private set

	internal fun selectFromUser(@IdRes itemId: Int) {
		val before = selectedItemId
		isUserSelection = true
		try {
			selectedItemId = itemId
		} finally {
			isUserSelection = false
		}
		if (before != selectedItemId) tabDrag.animateSelection(before, selectedItemId)
	}

	internal fun setNavigationMotion(motion: NavigationMotion) {
		tabDrag.setMotion(if (reduceMotion) NavigationMotion.CLASSIC_GLIDE else motion)
	}
	internal val isRefractionActive: Boolean get() = tabDrag.isRefractionActive

	override fun setSelectedItemId(@IdRes itemId: Int) {
		cancelTabDrag()
		super.setSelectedItemId(itemId)
		selectedIdState.value = selectedItemId
	}

	override fun setOnItemReselectedListener(listener: OnItemReselectedListener?) {
		super.setOnItemReselectedListener(listener)
		reselectedListener = listener?.let { l -> { item -> l.onNavigationItemReselected(item) } }
	}

	/**
	 * Maximum number of items the floating bar will render. Four slots remain configurable and the
	 * fifth slot is reserved for Reader Journey.
	 */
	val maxRenderedItems: Int = MAX_RENDERED_ITEMS

	/**
	 * Set the list of nav items currently configured in settings. The bar renders up to
	 * [maxRenderedItems] of them, skipping any temporarily hidden via [setComposeItemVisibility].
	 */
	fun setComposeItems(items: List<NavItem>) {
		sourceItems.clear()
		sourceItems.addAll(items)
		rebuildComposeItems()
	}

	fun setComposeLabeled(value: Boolean) {
		if (labeledState.value != value) cancelTabDrag()
		labeledState.value = value
	}

	/** Toggle the standalone circular "continue reading" button rendered next to the Classic bar. */
	fun setContinueVisible(value: Boolean) {
		if (continueVisibleState.value != value) cancelTabDrag()
		continueVisibleState.value = value
	}

	/** Relocates only the standalone Continue Reading control, without changing menu item order. */
	fun setContinueButtonOnLeft(value: Boolean) {
		if (continueOnLeftState.value != value) cancelTabDrag()
		continueOnLeftState.value = value
	}

	fun setOnContinueClickListener(listener: (() -> Unit)?) {
		continueClickListener = listener
	}

	fun setOnContinueLongClickListener(listener: (() -> Unit)?) {
		continueLongClickListener = listener
	}

	/** Long-press hook for individual nav items. Normal taps still flow through NavigationBarView. */
	fun setOnItemLongClickListener(listener: ((Int) -> Unit)?) {
		itemLongClickListener = listener
	}

	/** Presentation only; Private hosts retain their existing visual contract. */
	internal var solidBackground: Boolean
		get() = solidBackgroundState.value
		set(value) { solidBackgroundState.value = value && !privateFavouritesHost }

	internal fun setNavLayout(value: BottomNavLayout) {
		if (layoutState.value == value) return
		cancelTabDrag()
		tabBounds.clear()
		tabDrag.setMotionViewport(null)
		layoutState.value = value
		updateNavigationMode()
	}

	fun setComposeBadge(@IdRes itemId: Int, count: Int) {
		if (count == 0) badgeCounts.remove(itemId) else badgeCounts[itemId] = count
		rebuildComposeItems()
	}

	fun setComposeItemVisibility(@IdRes itemId: Int, isVisible: Boolean) {
		if (isVisible) hiddenIds.remove(itemId) else hiddenIds.add(itemId)
		rebuildComposeItems()
	}

	internal fun setTabDragListeners(
		preview: (Int?) -> Boolean,
		commit: (Int) -> Unit,
		slideFrame: ((TabSlideFrame) -> Unit)? = null,
	) {
		tabDrag.preview = { id ->
			val accepted = preview(id)
			previewIdState.value = id.takeIf { accepted }
			accepted
		}
		tabDrag.commit = commit
		tabDrag.slideFrame = slideFrame
	}

	internal fun cancelTabDrag() = tabDrag.cancel()

	override fun onDetachedFromWindow() {
		tabDrag.reset()
		super.onDetachedFromWindow()
	}

	override fun dispatchTouchEvent(event: MotionEvent): Boolean =
		tabDrag.dispatch(event) { super.dispatchTouchEvent(it) }

	override fun dispatchDraw(canvas: Canvas) {
		super.dispatchDraw(canvas)
		tabDrag.draw(canvas)
	}

	private fun dispatchItemLongClick(@IdRes itemId: Int) {
		itemLongClickListener?.let {
			it(itemId)
			return
		}
		if (itemId == R.id.nav_favorites) {
			context.startActivity(
				Intent(context, ProtectActivity::class.java)
					.putExtra(ProtectActivity.EXTRA_PRIVATE_FAVOURITES, true),
			)
		}
	}

	private fun rebuildComposeItems() {
		val out = ArrayList<FloatingNavBarItem>(sourceItems.size.coerceAtMost(maxRenderedItems))
		for (item in sourceItems) {
			if (item.id in hiddenIds) continue
			out += FloatingNavBarItem(
				id = item.id,
				titleRes = item.navTitle,
				icon = item.icon,
				badgeCount = badgeCounts[item.id] ?: 0,
			)
			if (out.size >= maxRenderedItems) break
		}
		if (composeItemsState.value.map { it.id } != out.map { it.id }) cancelTabDrag()
		composeItemsState.value = out
		selectedIdState.value = selectedItemId
	}

	private fun hideNativeChildren() {
		for (i in 0 until childCount) {
			val child = getChildAt(i)
			if (child !== composeView) {
				child.visibility = View.GONE
				child.translationY = 0f
			}
		}
	}

	private fun updateNavigationMode() {
		navColorsState.value = readNavColors()
		composeView.visibility = View.VISIBLE
		hideNativeChildren()
		background = null
		elevation = 0f
	}

	private fun readNavColors(): FloatingNavBarColors {
		val customAccentIdentity = context.miyorareViewPaletteFromPreferences()?.customAccentIdentity
		if (customAccentIdentity == Color.BLACK) {
			return FloatingNavBarColors(
				container = Color.BLACK,
				selectedContainer = Color.BLACK,
				selectedContent = Color.WHITE,
				unselectedContent = Color.WHITE,
			)
		}

		val unselectedState = intArrayOf(android.R.attr.state_enabled, -android.R.attr.state_checked)
		val fallbackContainer = context.getThemeColor(materialR.attr.colorSurfaceContainer)
		val fallbackUnselectedContent = context.getThemeColor(materialR.attr.colorOnSurfaceVariant)
		// The theme's own active indicator (colorSecondaryContainer) is nearly the same tone as the
		// bar itself, so the selected item barely reads as selected. The primary container pair is
		// the strongest on-theme option and carries its own guaranteed-contrast content colour.
		return FloatingNavBarColors(
			container = backgroundTintList?.defaultColor ?: fallbackContainer,
			selectedContainer = context.getThemeColor(materialR.attr.colorPrimaryContainer),
			selectedContent = context.getThemeColor(materialR.attr.colorOnPrimaryContainer),
			unselectedContent = itemIconTintList?.getColorForState(unselectedState, fallbackUnselectedContent)
				?: itemTextColor?.getColorForState(unselectedState, fallbackUnselectedContent)
				?: fallbackUnselectedContent,
		)
	}

	companion object {
		const val MAX_RENDERED_ITEMS = 5
	}
}
