package org.koitharu.kotatsu.search.ui

import android.graphics.Color
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.appcompat.R as appcompatR
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePaddingRelative
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.model.getSummary
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.model.parcelable.ParcelableMangaListFilter
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.model.titleRes
import org.koitharu.kotatsu.core.util.ViewBadge
import org.koitharu.kotatsu.core.util.ext.bindExpandedSearchTitle
import org.koitharu.kotatsu.core.util.ext.buildBundle
import org.koitharu.kotatsu.core.util.ext.consumeSystemBarsInsets
import org.koitharu.kotatsu.core.util.ext.end
import org.koitharu.kotatsu.core.util.ext.getParcelableExtraCompat
import org.koitharu.kotatsu.core.util.ext.getSerializableExtraCompat
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.setTextAndVisible
import org.koitharu.kotatsu.core.util.ext.start
import org.koitharu.kotatsu.databinding.ActivityMangaListBinding
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.explore.ui.SourceOverviewActivity
import org.koitharu.kotatsu.filter.ui.FilterCoordinator
import org.koitharu.kotatsu.filter.ui.FilterHeaderFragment
import org.koitharu.kotatsu.mihon.MihonFilterMapper
import org.koitharu.kotatsu.list.ui.preview.PreviewFragment
import org.koitharu.kotatsu.local.ui.LocalListFragment
import org.koitharu.kotatsu.main.ui.owners.AppBarOwner
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.remotelist.ui.RemoteListFragment
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.tsuki.TsukiPluginManager
import org.koitharu.kotatsu.tsuki.model.TsukiMangaSource
import kotlin.math.roundToInt

private const val SORT_BUTTON_MAX_WIDTH_FRACTION = 0.45f
private const val STATE_SHELF_SORT = "shelf_session_sort"
private const val STATE_SHELF_FILTER = "shelf_session_filter"

@AndroidEntryPoint
class MangaListActivity :
	BaseActivity<ActivityMangaListBinding>(),
	AppBarOwner, View.OnClickListener,
	FilterCoordinator.Owner {

	override val appBar: AppBarLayout
		get() = viewBinding.appbar

	override val filterCoordinator: FilterCoordinator
		get() = checkNotNull(findFilterOwner()) {
			"Cannot find FilterCoordinator.Owner fragment in ${supportFragmentManager.fragments}"
		}.filterCoordinator

	@javax.inject.Inject
	lateinit var sourcesRepository: MangaSourcesRepository

	private lateinit var source: MangaSource

	// The exact source's language, shown as the top bar's subheading.
	private var activeLanguageName: String? = null

	// Original (attr-defined) expanded height of the collapsing toolbar, captured before growing
	// it to make room for the language subtitle line.
	private var expandedBaseHeight = -1
	private val isNormalDiscoveryCatalog: Boolean
		get() = intent.getIntExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue) == FavouriteSpace.NORMAL.dbValue &&
			!isDiagnosticTest

	private val initialHideLibrary: Boolean
		get() = isNormalDiscoveryCatalog && intent.getBooleanExtra(AppRouter.KEY_CATALOG_HIDE_LIBRARY, false)

	private val isShelfSession: Boolean
		get() = intent.getBooleanExtra(SourceOverviewActivity.EXTRA_TRANSIENT_SORT, false)

	/** One-off diagnostic open of a broken Tsuki source; see AppRouter.KEY_DIAGNOSTIC_TEST. */
	private val isDiagnosticTest: Boolean
		get() = intent.getBooleanExtra(AppRouter.KEY_DIAGNOSTIC_TEST, false)

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMangaListBinding.inflate(layoutInflater))
		val restoredShelf = if (isShelfSession) restoreShelfSession(savedInstanceState) else null
		val filter = restoredShelf?.listFilter
			?: intent.getParcelableExtraCompat<ParcelableMangaListFilter>(AppRouter.KEY_FILTER)?.filter
		val sortOrder = restoredShelf?.sortOrder
			?: intent.getSerializableExtraCompat<SortOrder>(AppRouter.KEY_SORT_ORDER)
		if (restoredShelf != null) {
			findFilterOwner()?.filterCoordinator?.let { restoreShelfSession(it, restoredShelf) }
		}
		// Refresh the wrapper by exact source ID without redirecting to a sibling language.
		// A diagnostic open resolves its Tsuki source with the broken gate lifted instead.
		val diagnosticSource = if (isDiagnosticTest) {
			intent.getStringExtra(AppRouter.KEY_SOURCE)?.let { TsukiPluginManager.getDiagnosticByName(it) }
		} else {
			null
		}
		val resolved = sourcesRepository.resolveActiveSource(
			diagnosticSource ?: MangaSource(intent.getStringExtra(AppRouter.KEY_SOURCE)),
		)
		source = resolved.source
		activeLanguageName = resolved.languageSubtitle
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		viewBinding.buttonOrder?.setOnClickListener(this)
		viewBinding.textLanguage?.apply {
			setTextColor(context.getThemeColor(appcompatR.attr.colorPrimary))
			setOnClickListener { router.openSourceSettings(source) }
		}
		if (source == LocalMangaSource) {
			title = getString(R.string.local_files)
			supportActionBar?.setDisplayShowTitleEnabled(false)
			// Local has no sort button. Give the heading its own measured row, even at large font sizes.
			viewBinding.collapsingToolbarLayout?.apply {
				isTitleEnabled = false
				(viewBinding.buttonOrder?.parent as? View)?.isVisible = false
				updateLayoutParams<AppBarLayout.LayoutParams> {
					height = viewBinding.toolbar.layoutParams.height
					scrollFlags = 0
				}
			}
			layoutInflater.inflate(R.layout.local_files_title, appBar, true)
			normalChoicePalette()?.let { palette ->
				appBar.findViewById<TextView>(R.id.local_files_title).setTextColor(palette.onSurface)
			}
		} else {
			configureSortButton()
			applyTitle()
		}
		initList(source, filter, sortOrder, savedInstanceState == null &&
			intent.getBooleanExtra(SourceOverviewActivity.EXTRA_SHOW_FILTERS, false))
	}

	override fun dispatchNavigateUp() {
		val local = supportFragmentManager.findFragmentById(R.id.container) as? LocalListFragment
		if (local?.collectionVisible == true) onBackPressedDispatcher.onBackPressed() else super.dispatchNavigateUp()
	}

	override fun onSaveInstanceState(outState: Bundle) {
		if (isShelfSession) {
			findFilterOwner()?.filterCoordinator?.snapshot()?.let { snapshot ->
				outState.putString(STATE_SHELF_SORT, snapshot.sortOrder.name)
				outState.putParcelable(STATE_SHELF_FILTER, ParcelableMangaListFilter(snapshot.listFilter))
			}
		}
		super.onSaveInstanceState(outState)
	}

	@Suppress("DEPRECATION")
	private fun restoreShelfSession(state: Bundle?): FilterCoordinator.Snapshot? {
		val name = state?.getString(STATE_SHELF_SORT) ?: return null
		val order = SortOrder.entries.firstOrNull { it.name == name } ?: return null
		val filter = state.getParcelable<ParcelableMangaListFilter>(STATE_SHELF_FILTER)?.filter
			?: MangaListFilter.EMPTY
		return FilterCoordinator.Snapshot(order, filter)
	}

	private fun restoreShelfSession(coordinator: FilterCoordinator, snapshot: FilterCoordinator.Snapshot) {
		coordinator.setSessionSortOrder(snapshot.sortOrder)
		coordinator.set(snapshot.listFilter)
	}

	override fun onResume() {
		super.onResume()
		if (!source.name.startsWith("MIHON_")) return
		val staleSource = source
		// Cold-start source restoration may begin before extension discovery finishes. Wait away from
		// the main thread, then replace only the exact source-id wrapper that this screen opened.
		lifecycleScope.launch {
			val resolved = withContext(Dispatchers.IO) {
				sourcesRepository.ensureExternalSourcesReady()
				sourcesRepository.resolveActiveSource(staleSource)
			}
			// A newer resume/refresh may already have installed a fresher wrapper while we were waiting.
			if (source !== staleSource) return@launch
			// The IO wait may outlive this resume. Do not mutate source state or commit fragments after
			// the Activity has left RESUMED / saved FragmentManager state; the next onResume retries it.
			if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || supportFragmentManager.isStateSaved) {
				return@launch
			}
			val sourceChanged = resolved.source !== staleSource
			val languageChanged = resolved.languageSubtitle != activeLanguageName
			if (!sourceChanged && !languageChanged) return@launch
			source = resolved.source
			activeLanguageName = resolved.languageSubtitle
			applyTitle()
			if (sourceChanged) {
				reloadList(source)
			}
		}
	}

	/**
	 * Shows the source name as the title with the active language as a smaller label: inline after
	 * the expanded title when it fits without reaching the sort button, otherwise as the collapsing
	 * toolbar's subtitle below the name. Spans inside a CollapsingToolbarLayout title render as
	 * overlapping ghost text during the collapse cross-fade, so the language must not be inlined
	 * into the title itself. In both cases only the name collapses into the top bar.
	 */
	private fun applyTitle() {
		val name = source.getTitle(this)
		val lang = activeLanguageName
		title = name
		val ctl = viewBinding.collapsingToolbarLayout ?: return
		ctl.title = name
		if (expandedBaseHeight < 0) {
			expandedBaseHeight = ctl.layoutParams.height
		}
		viewBinding.textLanguage?.let { ctl.setExpandedSubtitleTextSize(it.textSize) }
		ctl.setCollapsedSubtitleTextColor(Color.TRANSPARENT)
		ctl.setCollapsedSubtitleTextSize(1f)
		if (lang.isNullOrEmpty()) {
			ctl.subtitle = null
			ctl.setOnClickListener(null)
			viewBinding.textLanguage?.isVisible = false
			applyExpandedHeight(ctl, extra = 0)
		} else {
			ctl.setExpandedSubtitleTextColor(ColorStateList.valueOf(getThemeColor(appcompatR.attr.colorPrimary)))
			ctl.setOnClickListener { router.openSourceSettings(source) }
			viewBinding.root.doOnLayout { applyLanguage(ctl, name, lang) }
		}
	}

	private fun applyLanguage(ctl: CollapsingToolbarLayout, name: String, lang: String) {
		val langView = viewBinding.textLanguage
		val titlePaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
			typeface = ctl.expandedTitleTypeface
			textSize = ctl.expandedTitleTextSize
		}
		val titleEnd = ctl.expandedTitleMarginStart + titlePaint.measureText(name) +
			resources.displayMetrics.density * 12f
		if (langView != null && titleEnd + langView.paint.measureText(lang) <= ctl.width - ctl.expandedTitleMarginEnd) {
			ctl.subtitle = null
			langView.text = lang
			langView.isVisible = true
			val row = langView.parent as View
			langView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
				marginStart = (titleEnd - row.paddingStart).roundToInt()
			}
			// With no subtitle set, CollapsingTextHelper aligns the expanded title's BASELINE at
			// expandedTitleMarginBottom above the layout bottom (alignBaselineAtBottom). Put the
			// language's baseline on the same line: view bottom padding + font descent = margin.
			langView.updatePaddingRelative(
				bottom = (ctl.expandedTitleMarginBottom - langView.paint.fontMetrics.descent)
					.roundToInt().coerceAtLeast(0),
			)
			applyExpandedHeight(ctl, extra = 0)
		} else {
			langView?.isVisible = false
			// The medium collapsing height fits the toolbar + one title line; with a subtitle the
			// title gets pushed up into the nav icon. Grow the expanded area by one subtitle line
			// (and the parallax button row with it, so the sort button stays bottom-aligned).
			ctl.subtitle = lang
			applyExpandedHeight(ctl, extra = (resources.displayMetrics.density * 24f).roundToInt())
		}
	}

	private fun applyExpandedHeight(ctl: CollapsingToolbarLayout, extra: Int) {
		ctl.updateLayoutParams { height = expandedBaseHeight + extra }
		(viewBinding.buttonOrder?.parent as? View)?.updateLayoutParams { height = expandedBaseHeight + extra }
	}

	/**
	 * While a search action view is expanded, Toolbar hides the CollapsingToolbarLayout's internal
	 * title anchor, so the CTL cannot draw the title at all — even in the expanded position below
	 * the toolbar. Swap in a real TextView at the expanded title's exact position for the duration
	 * of the search; it lives in the parallax layer, so it collapses away like the title would.
	 */
	fun setSearchExpanded(expanded: Boolean) {
		val ctl = viewBinding.collapsingToolbarLayout ?: return
		viewBinding.textTitleSearch?.bindExpandedSearchTitle(ctl, ctl.title, expanded)
	}

	private fun configureSortButton() {
		val button = viewBinding.buttonOrder ?: return
		button.maxLines = 1
		button.ellipsize = TextUtils.TruncateAt.END
		button.doOnLayout {
			val maxWidth = (viewBinding.root.width * SORT_BUTTON_MAX_WIDTH_FRACTION).roundToInt()
			button.maxWidth = maxWidth
			viewBinding.collapsingToolbarLayout?.expandedTitleMarginEnd = maxWidth +
				resources.getDimensionPixelOffset(R.dimen.toolbar_button_margin) * 2
		}
	}

	/**
	 * Replaces the list (and filter header/side) with a fresh fragment for [newSource]. A plain
	 * recreate() can't be used here: the FragmentManager would restore the previous source's list
	 * fragment, so only the title would change while the content stayed on the old language.
	 */
	private fun reloadList(newSource: MangaSource) {
		val shelf = if (isShelfSession) findFilterOwner()?.filterCoordinator?.snapshot() else null
		val hideLibrary = (findFilterOwner() as? RemoteListFragment)?.hideLibraryEnabled ?: initialHideLibrary
		supportFragmentManager.commit {
			setReorderingAllowed(true)
			val fragment = RemoteListFragment.newInstance(
				newSource,
				(newSource as? TsukiMangaSource)?.diagnosticTest == true,
				initialHideLibrary = hideLibrary,
				discoveryCatalog = isNormalDiscoveryCatalog,
				space = intent.getIntExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue),
			)
			replace(R.id.container, fragment)
			if (shelf != null) runOnCommit { restoreShelfSession(fragment.filterCoordinator, shelf) }
			// The filter header/side capture their FilterCoordinator at creation, so recreate them
			// too — otherwise they keep driving the old source's list.
			if (viewBinding.containerFilterHeader != null) {
				replace(R.id.container_filter_header, FilterHeaderFragment::class.java, null)
			}
			runOnCommit { findFilterOwner()?.let { initFilter(it) } }
		}
	}

	override fun isNsfwContent(): Flow<Boolean> =
		flowOf(MangaSource(intent.getStringExtra(AppRouter.KEY_SOURCE)).isNsfw())

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val barsInsets = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.cardSide?.updateLayoutParams<ViewGroup.MarginLayoutParams> {
			marginEnd = barsInsets.end(v) + resources.getDimensionPixelOffset(R.dimen.side_card_offset)
			topMargin = barsInsets.top + resources.getDimensionPixelOffset(R.dimen.grid_spacing_outer_double)
			bottomMargin = barsInsets.bottom + resources.getDimensionPixelOffset(R.dimen.side_card_offset)
		}
		// The collapsing appbar is pinned (exitUntilCollapsed), so it owns the status bar area via
		// top padding, same as the Downloads screen. The landscape layout has no collapsing bar.
		// The side card only appears while previewing; whenever it's away the list spans the full width,
		// so the top bar has to carry the end inset itself.
		viewBinding.appbar.updatePaddingRelative(
			end = if (viewBinding.cardSide?.isVisible != true) barsInsets.end(v) else 0,
			start = barsInsets.start(v),
			top = if (viewBinding.collapsingToolbarLayout != null) barsInsets.top else viewBinding.appbar.paddingTop,
		)
		return insets.consumeSystemBarsInsets(v, end = true)
	}

	override fun onClick(v: View) {
		when (v.id) {
			R.id.button_order -> router.showSortSheet()
		}
	}

	fun showPreview(manga: Manga): Boolean = setSideFragment(
		PreviewFragment::class.java,
		buildBundle(2) {
			putParcelable(AppRouter.KEY_MANGA, ParcelableManga(manga))
			putInt(EXTRA_FAVOURITE_SPACE, intent.getIntExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue))
		},
	)

	/**
	 * Empties the side card and hides it, giving the list the full width back. The card is only for
	 * previews now — the filter opens as a sheet from the top bar, so nothing stays docked there.
	 */
	fun hidePreview() {
		val card = viewBinding.cardSide ?: return
		supportFragmentManager.findFragmentById(R.id.container_side)?.let { fragment ->
			supportFragmentManager.commit {
				setReorderingAllowed(true)
				remove(fragment)
			}
		}
		card.isVisible = false
		// The top bar's end inset depends on whether the card is showing.
		ViewCompat.requestApplyInsets(viewBinding.root)
	}

	private fun initList(source: MangaSource, filter: MangaListFilter?, sortOrder: SortOrder?, showFilters: Boolean) {
		val fm = supportFragmentManager
		val existingFragment = fm.findFragmentById(R.id.container)
		if (existingFragment is FilterCoordinator.Owner) {
			initFilter(existingFragment)
		} else {
			fm.commit {
				setReorderingAllowed(true)
				val fragment = if (source == LocalMangaSource) {
					LocalListFragment()
				} else {
					RemoteListFragment.newInstance(
						source,
						(source as? TsukiMangaSource)?.diagnosticTest == true,
						initialHideLibrary = initialHideLibrary,
						discoveryCatalog = isNormalDiscoveryCatalog,
						space = intent.getIntExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue),
					)
				}
				replace(R.id.container, fragment)
				runOnCommit { initFilter(fragment) }
				if (filter != null || sortOrder != null) {
					runOnCommit(ApplyFilterRunnable(fragment, filter, sortOrder,
						isShelfSession))
				}
				if (showFilters) runOnCommit { viewBinding.root.post {
					if (!isFinishing && !fm.isStateSaved) router.showFilterSheet()
				} }
			}
		}
	}

	private fun initFilter(filterOwner: FilterCoordinator.Owner) {
		if (filterOwner is LocalListFragment) {
			// Smart Local owns its index projection controls. Do not install the online catalog header.
			viewBinding.buttonOrder?.isVisible = false
			viewBinding.containerFilterHeader?.isVisible = false
			supportFragmentManager.findFragmentById(R.id.container_filter_header)?.let { oldHeader ->
				supportFragmentManager.commit { remove(oldHeader) }
			}
			return
		}
		if (viewBinding.containerFilterHeader != null) {
			if (supportFragmentManager.findFragmentById(R.id.container_filter_header) == null) {
				supportFragmentManager.commit {
					setReorderingAllowed(true)
					replace(R.id.container_filter_header, FilterHeaderFragment::class.java, null)
				}
			}
		}
		val filter = filterOwner.filterCoordinator
		val chipSort = viewBinding.buttonOrder
		if (chipSort != null) {
			val filterBadge = ViewBadge(chipSort, this)
			filterBadge.setMaxCharacterCount(0)
			val isDynamic = filter.isDynamicFilter
			filter.observe().observe(this) { snapshot ->
				if (isDynamic) {
					// A server-side sort lives inside the Mihon FilterList (encoded as a "srt@" tag) and
					// wins over the in-app Popular/Latest listing; only non-sort tags count towards the
					// "filter applied" badge. The icon says which of the two kinds is active.
					val sortTag = snapshot.listFilter.tags.firstOrNull { it.key.startsWith(MihonFilterMapper.SORT_KEY_PREFIX) }
					if (sortTag != null) {
						chipSort.text = sortTag.title.substringAfter(": ")
						chipSort.setIconResource(R.drawable.ic_sort)
					} else if (snapshot.sortOrder == SortOrder.UPDATED) {
						chipSort.setText(R.string.latest)
						chipSort.setIconResource(R.drawable.ic_sort_latest)
					} else {
						chipSort.setText(R.string.popular)
						chipSort.setIconResource(R.drawable.ic_sort_popular)
					}
					chipSort.isVisible = true
					filterBadge.counter = if (snapshot.listFilter.tags.any { !it.key.startsWith(MihonFilterMapper.SORT_KEY_PREFIX) }) 1 else 0
				} else {
					chipSort.setTextAndVisible(snapshot.sortOrder.titleRes)
					filterBadge.counter = if (snapshot.listFilter.hasNonSearchOptions()) 1 else 0
				}
			}
		} else {
			filter.observe().map {
				it.listFilter.getSummary()
			}.flowOn(Dispatchers.Default)
				.observe(this) {
					supportActionBar?.subtitle = it
				}
		}
	}

	private fun findFilterOwner(): FilterCoordinator.Owner? {
		return supportFragmentManager.findFragmentById(R.id.container) as? FilterCoordinator.Owner
	}

	private fun setSideFragment(cls: Class<out Fragment>, args: Bundle?) = if (viewBinding.containerSide != null) {
		supportFragmentManager.commit {
			setReorderingAllowed(true)
			replace(R.id.container_side, cls, args)
		}
		viewBinding.cardSide?.isVisible = true
		ViewCompat.requestApplyInsets(viewBinding.root)
		true
	} else {
		false
	}

	private class ApplyFilterRunnable(
		private val filterOwner: FilterCoordinator.Owner,
		private val filter: MangaListFilter?,
		private val sortOrder: SortOrder?,
		private val transientSort: Boolean,
	) : Runnable {

		override fun run() {
			if (sortOrder != null) {
				if (transientSort) filterOwner.filterCoordinator.setSessionSortOrder(sortOrder)
				else filterOwner.filterCoordinator.setSortOrder(sortOrder)
			}
			if (filter != null) {
				filterOwner.filterCoordinator.setAdjusted(filter)
			}
		}
	}
}
