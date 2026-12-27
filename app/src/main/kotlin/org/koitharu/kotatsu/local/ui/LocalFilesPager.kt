package org.koitharu.kotatsu.local.ui

import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.local.files.DeviceFiles
import org.koitharu.kotatsu.local.files.FileManager
import org.koitharu.kotatsu.settings.compose.MiyorareTheme

@Composable
internal fun LocalFilesPager(
	files: DeviceFiles,
	editor: org.koitharu.kotatsu.local.files.FileEditorState,
	overview: View,
	collection: View,
	resumed: Boolean,
	onOpenActions: (() -> Unit, () -> Unit) -> Unit,
	onPickFolder: () -> Unit,
	onPageSettled: (Boolean) -> Unit,
) {
	val pager = rememberPagerState(pageCount = { 2 })
	val scope = rememberCoroutineScope()
	fun navigate(page: Int) {
		scope.launch { pager.animateScrollToPage(page) }
	}
	val browsing = rememberSaveable { mutableStateOf(false) }
	SideEffect { onOpenActions({ navigate(1) }, { browsing.value = true }) }
	BackHandler(enabled = resumed && pager.settledPage == 1) { navigate(0) }
	LaunchedEffect(pager.settledPage) {
		onPageSettled(pager.settledPage == 1)
	}

	MiyorareTheme {
		if (browsing.value) FileManager(files, resumed, onPickFolder, editor) { browsing.value = false }
		// Match Settings → Reader Journey. Keep both lists attached across a cancelled drag.
		HorizontalPager(
			state = pager,
			beyondViewportPageCount = 1,
			modifier = Modifier.fillMaxSize()
				.testTag("local_files_pager")
				.background(colorResource(R.color.smart_local_ink))
				.nestedScroll(rememberNestedScrollInteropConnection()),
		) { page ->
			AndroidView(
				factory = { if (page == 0) overview else collection },
				modifier = Modifier.fillMaxSize(),
				update = { view ->
					view.importantForAccessibility = if (pager.settledPage == page) {
						View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
					} else {
						View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
					}
				},
			)
		}
	}
}
