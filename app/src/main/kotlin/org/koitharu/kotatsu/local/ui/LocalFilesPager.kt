package org.koitharu.kotatsu.local.ui

import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.rememberNestedScrollInteropConnection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.local.files.DeviceFiles
import org.koitharu.kotatsu.local.files.FileManager
import org.koitharu.kotatsu.settings.compose.MiyorareTheme

@Composable
internal fun LocalFilesPager(
	files: DeviceFiles,
	overview: View,
	collection: View,
	resumed: Boolean,
	onOpenAction: (() -> Unit) -> Unit,
	onPageSettled: (Boolean) -> Unit,
) {
	val pager = rememberPagerState(pageCount = { 2 })
	val scope = rememberCoroutineScope()
	fun navigate(page: Int) {
		scope.launch { pager.animateScrollToPage(page) }
	}
	SideEffect { onOpenAction { navigate(1) } }
	BackHandler(enabled = resumed && pager.settledPage == 1) { navigate(0) }
	LaunchedEffect(pager.settledPage) {
		onPageSettled(pager.settledPage == 1)
	}

	MiyorareTheme {
		val browsing = rememberSaveable { mutableStateOf(false) }
		if (browsing.value) FileManager(files, resumed) { browsing.value = false }
		// Match Settings → Reader Journey. Keep both lists attached across a cancelled drag.
		HorizontalPager(
			state = pager,
			beyondViewportPageCount = 1,
			modifier = Modifier.fillMaxSize()
				.testTag("local_files_pager")
				.background(colorResource(R.color.smart_local_ink))
				.nestedScroll(rememberNestedScrollInteropConnection()),
		) { page ->
			val isOverview = page == 0
			Column(Modifier.fillMaxSize()) {
				Row(Modifier.align(if (isOverview) Alignment.End else Alignment.Start)) {
					if (isOverview) Button(onClick = { browsing.value = true }) {
						Text(stringResource(R.string.fm_title))
					}
					TextButton(
						onClick = { navigate(1 - page) },
						modifier = Modifier.padding(horizontal = 12.dp),
						colors = ButtonDefaults.textButtonColors(contentColor = colorResource(R.color.smart_local_accent_text)),
					) {
						if (!isOverview) Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = null)
						Text(
							text = stringResource(if (isOverview) R.string.smart_local_open_collection else R.string.back),
							modifier = Modifier.padding(horizontal = 6.dp),
						)
						if (isOverview) Icon(painterResource(R.drawable.ic_arrow_forward), contentDescription = null)
					}
				}
				AndroidView(
					factory = { if (isOverview) overview else collection },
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
}
