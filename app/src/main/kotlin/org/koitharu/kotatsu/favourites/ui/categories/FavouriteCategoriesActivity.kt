package org.koitharu.kotatsu.favourites.ui.categories

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.WindowManager
import androidx.activity.viewModels
import androidx.appcompat.view.ActionMode
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.MiyorareHeaderShapeDrawable
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.util.ext.consumeAllSystemBarsInsets
import org.koitharu.kotatsu.core.util.ext.end
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.systemBarsInsets
import org.koitharu.kotatsu.databinding.ActivityCategoriesBinding
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.favourites.ui.categories.adapter.AllCategoriesListModel
import org.koitharu.kotatsu.favourites.ui.categories.adapter.CategoriesAdapter
import org.koitharu.kotatsu.favourites.ui.categories.edit.FavouritesCategoryEditActivity
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.adapter.ListStateHolderListener
import org.koitharu.kotatsu.list.ui.adapter.TypedListSpacingDecoration
import org.koitharu.kotatsu.list.ui.model.ListModel
import javax.inject.Inject

@AndroidEntryPoint
class FavouriteCategoriesActivity :
	BaseActivity<ActivityCategoriesBinding>(),
	FavouriteCategoriesListListener,
	View.OnClickListener,
	ListStateHolderListener {

	@Inject
	lateinit var coil: ImageLoader

	private val viewModel by viewModels<FavouritesCategoriesViewModel>()

	private lateinit var adapter: CategoriesAdapter
	private lateinit var selectionController: ListSelectionController
	private lateinit var reorderHelper: ItemTouchHelper

	override fun onCreate(savedInstanceState: Bundle?) {
		if (isPrivateMode()) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
		super.onCreate(savedInstanceState)
		setContentView(ActivityCategoriesBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		if (isPrivateMode()) title = getString(R.string.private_favourites)
		configureModernCategoriesChrome()
		adapter = CategoriesAdapter(this, this)
		selectionController = ListSelectionController(
			appCompatDelegate = delegate,
			decoration = CategoriesSelectionDecoration(this),
			registryOwner = this,
			callback = CategoriesSelectionCallback(viewBinding.recyclerView, viewModel),
		)
		selectionController.attachToRecyclerView(viewBinding.recyclerView)
		viewBinding.recyclerView.setHasFixedSize(true)
		viewBinding.recyclerView.adapter = adapter
		viewBinding.recyclerView.addItemDecoration(TypedListSpacingDecoration(this, false))
		viewBinding.fabAdd.setOnClickListener(this)
		viewBinding.buttonCategorySet.setOnClickListener { anchor ->
			org.koitharu.kotatsu.favourites.ui.sets.showCategorySetMenu(anchor, supportFragmentManager, viewModel.sets.value, viewModel.activeSet.value?.setId, viewModel.favouriteSpace, viewModel::selectSet)
		}
		viewModel.activeSet.observe(this) { set ->
			selectionController.clear()
			viewBinding.buttonCategorySet.text = getString(R.string.category_set_selector, set?.title.orEmpty())
		}

		reorderHelper = ItemTouchHelper(ReorderHelperCallback()).apply {
			attachToRecyclerView(viewBinding.recyclerView)
		}

		viewModel.content.observe(this, ::onCategoriesChanged)
		viewModel.onError.observeEvent(this, SnackbarErrorObserver(viewBinding.recyclerView, null))
		viewModel.onFeedback.observeEvent(this) { feedback ->
			val text = if (feedback.isQuantity) {
				resources.getQuantityString(feedback.textRes, feedback.count, feedback.count)
			} else {
				getString(feedback.textRes)
			}
			com.google.android.material.snackbar.Snackbar.make(
				viewBinding.recyclerView, text, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT,
			).show()
		}
	}

	override fun onApplyWindowInsets(
		v: View,
		insets: WindowInsetsCompat
	): WindowInsetsCompat {
		val barsInsets = insets.systemBarsInsets
		viewBinding.recyclerView.updatePadding(
			left = barsInsets.left,
			right = barsInsets.right,
			bottom = barsInsets.bottom,
		)
		viewBinding.appbar.updatePadding(
			left = barsInsets.left,
			right = barsInsets.right,
			top = barsInsets.top,
		)
		viewBinding.fabAdd.updateLayoutParams<MarginLayoutParams> {
			marginEnd = topMargin + barsInsets.end(v)
			bottomMargin = topMargin + barsInsets.bottom
		}
		return insets.consumeAllSystemBarsInsets()
	}

	override fun onClick(v: View) {
		when (v.id) {
			R.id.fab_add -> router.openFavoriteCategoryCreate(viewModel.favouriteSpace, viewModel.activeSet.value?.setId, viewModel.selectedContentType)

		}
	}

	override fun onItemClick(item: FavouriteCategory?, view: View) {
		if (item == null) {
			if (selectionController.count == 0) {
				if (viewModel.favouriteSpace == FavouriteSpace.NORMAL) {
					router.openFavorites()
				} else {
					openPrivateFavourites()
				}
			}
			return
		}
		if (selectionController.onItemClick(item.id)) {
			return
		}
		if (viewModel.favouriteSpace == FavouriteSpace.NORMAL) {
			router.openFavorites(item)
		} else {
			openPrivateFavourites(item)
		}
	}

	override fun onEditClick(item: FavouriteCategory, view: View) {
		if (selectionController.onItemClick(item.id)) {
			return
		}
		if (viewModel.favouriteSpace == FavouriteSpace.NORMAL) {
			router.openFavoriteCategoryEdit(item.id)
		} else {
			startActivity(privateCategoryEditIntent(item.id))
		}
	}

	override fun onCategoryVisibilityClick(item: FavouriteCategory, isVisible: Boolean) {
		viewModel.setIsVisible(setOf(item.id), isVisible)
	}

	override fun onItemLongClick(item: FavouriteCategory?, view: View): Boolean {
		return item != null && selectionController.onItemLongClick(view, item.id)
	}

	override fun onItemContextClick(item: FavouriteCategory?, view: View): Boolean {
		return item != null && selectionController.onItemContextClick(view, item.id)
	}

	override fun onSupportActionModeStarted(mode: ActionMode) {
		super.onSupportActionModeStarted(mode)
		viewBinding.fabAdd.hide()
		viewModel.setActionsEnabled(false)
	}

	override fun onSupportActionModeFinished(mode: ActionMode) {
		super.onSupportActionModeFinished(mode)
		viewBinding.fabAdd.show()
		viewModel.setActionsEnabled(true)
	}

	override fun onShowAllClick(isChecked: Boolean) {
		viewModel.setAllCategoriesVisible(isChecked)
	}

	override fun onSystemCategoryVisibilityClick(categoryId: Long, isVisible: Boolean) {
		viewModel.setVirtualCategoryVisible(categoryId, isVisible)
	}

	override fun onDragHandleTouch(holder: RecyclerView.ViewHolder): Boolean {
		if (holder.itemViewType != ListItemType.CATEGORY_LARGE.ordinal) return false
		reorderHelper.startDrag(holder)
		return true
	}

	override fun onRetryClick(error: Throwable) = Unit

	override fun onEmptyActionClick() = Unit

	private suspend fun onCategoriesChanged(categories: List<ListModel>) {
		val organized = if (categories.firstOrNull() is AllCategoriesListModel && categories.size > 1) {
			categories.toMutableList().apply {
				add(1, removeAt(0))
			}
		} else {
			categories
		}
		adapter.emit(organized)
		invalidateOptionsMenu()
	}

	private fun configureModernCategoriesChrome() {
		if (isPrivateMode()) return
		val palette = miyorareViewPaletteFromPreferences() ?: return
		window.decorView.background = MiyorareHeaderShapeDrawable(
			palette = palette,
			variant = MiyorareHeaderShapeDrawable.Variant.APP_BACKGROUND,
			density = resources.displayMetrics.density,
		)
		viewBinding.appbar.setBackgroundColor(Color.TRANSPARENT)
		viewBinding.appbar.elevation = 0f
		viewBinding.collapsingToolbarLayout.apply {
			setBackgroundColor(Color.TRANSPARENT)
			setContentScrimColor(Color.TRANSPARENT)
			setStatusBarScrimColor(Color.TRANSPARENT)
			setCollapsedTitleTextColor(palette.onSurface)
			setExpandedTitleColor(palette.onSurface)
		}
		viewBinding.toolbar.apply {
			setBackgroundColor(Color.TRANSPARENT)
			setTitleTextColor(palette.onSurface)
			navigationIcon?.setTint(palette.onSurface)
		}
		viewBinding.recyclerView.setBackgroundColor(Color.TRANSPARENT)
		viewBinding.fabAdd.backgroundTintList = android.content.res.ColorStateList.valueOf(palette.selectedSurface)
		viewBinding.fabAdd.imageTintList = android.content.res.ColorStateList.valueOf(palette.onSurface)
	}

	private fun isPrivateMode(): Boolean = FavouriteSpace.fromArgument(
		intent.getIntExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.NORMAL.dbValue),
	) == FavouriteSpace.PRIVATE

	private fun openPrivateFavourites(category: FavouriteCategory? = null) {
		startActivity(
			Intent(this, FavouritesActivity::class.java)
				.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)
				.putExtra(
					FavouritesActivity.EXTRA_CONTEXT_SEARCH_NOVEL,
					viewModel.selectedContentType == FavouriteContentType.NOVEL,
				)
				.apply {
					if (category != null) {
						putExtra(AppRouter.KEY_ID, category.id)
						putExtra(AppRouter.KEY_TITLE, category.title)
					}
				},
		)
	}

	private fun privateCategoryEditIntent(categoryId: Long) =
		Intent(this, FavouritesCategoryEditActivity::class.java)
			.putExtra(AppRouter.KEY_ID, categoryId)
			.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue)

	private inner class ReorderHelperCallback : ItemTouchHelper.SimpleCallback(
		ItemTouchHelper.DOWN or ItemTouchHelper.UP,
		0,
	) {

		override fun getDragDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
			return if (
				actionModeDelegate.isActionModeStarted ||
				viewHolder.itemViewType != ListItemType.CATEGORY_LARGE.ordinal
			) {
				0
			} else {
				super.getDragDirs(recyclerView, viewHolder)
			}
		}

		override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

		override fun onMove(
			recyclerView: RecyclerView,
			viewHolder: RecyclerView.ViewHolder,
			target: RecyclerView.ViewHolder,
		): Boolean {
			if (
				viewHolder.itemViewType != ListItemType.CATEGORY_LARGE.ordinal ||
				target.itemViewType != ListItemType.CATEGORY_LARGE.ordinal
			) {
				return false
			}
			val fromPos = viewHolder.bindingAdapterPosition
			val toPos = target.bindingAdapterPosition
			if (fromPos == toPos || fromPos == RecyclerView.NO_POSITION || toPos == RecyclerView.NO_POSITION) {
				return false
			}
			adapter.reorderItems(fromPos, toPos)
			return true
		}

		override fun canDropOver(
			recyclerView: RecyclerView,
			current: RecyclerView.ViewHolder,
			target: RecyclerView.ViewHolder,
		): Boolean = current.itemViewType == ListItemType.CATEGORY_LARGE.ordinal &&
			target.itemViewType == ListItemType.CATEGORY_LARGE.ordinal

		override fun isLongPressDragEnabled(): Boolean = false

		override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
			super.onSelectedChanged(viewHolder, actionState)
			viewBinding.recyclerView.isNestedScrollingEnabled = actionState == ItemTouchHelper.ACTION_STATE_IDLE
		}

		override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
			super.clearView(recyclerView, viewHolder)
			viewModel.saveOrder(adapter.items ?: return)
		}
	}
}
