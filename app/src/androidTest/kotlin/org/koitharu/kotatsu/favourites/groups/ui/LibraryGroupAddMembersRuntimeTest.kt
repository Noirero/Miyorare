package org.koitharu.kotatsu.favourites.groups.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.model.getTitle

/** Exercises group member selection and ordered cover previews on Android 15. */
@RunWith(AndroidJUnit4::class)
class LibraryGroupAddMembersRuntimeTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun pickerSearchDoesNotSelectHiddenTitles() {
        var added = emptyList<Long>()
        val candidates = listOf(
            LibraryGroupMemberCandidate(SampleData.manga.copy(id = 81301L, title = "Ocean Alpha"), null),
            LibraryGroupMemberCandidate(SampleData.manga.copy(id = 81302L, title = "Forest Beta"), "Other Group"),
        )
        compose.setContent {
            MaterialTheme {
                LibraryGroupAddMembersSheet(candidates, onCancel = {}, onAdd = { added = it })
            }
        }
        compose.onNodeWithText(context.getString(R.string.library_group_select_from_favourites)).assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("Forest")
        compose.onNodeWithText("Forest Beta").assertExists()
        compose.onNodeWithText("Ocean Alpha").assertDoesNotExist()
        compose.onNodeWithText("Forest Beta").performClick()
        compose.onNodeWithText(context.getString(R.string.library_group_selected_count, 1)).assertExists()
        compose.onNodeWithText(context.getString(R.string.library_group_add_to)).performClick()
        compose.runOnIdle { assertEquals(listOf(81302L), added) }
    }

    @Test fun searchOnlyMatchesFavoriteTitlesNotSources() {
        val sourceName = SampleData.manga.source.getTitle(context)
        val candidate = LibraryGroupMemberCandidate(
            SampleData.manga.copy(id = 81303L, title = "A Unique Favourite Title"), null,
        )
        compose.setContent {
            MaterialTheme {
                LibraryGroupAddMembersSheet(listOf(candidate), onCancel = {}, onAdd = {})
            }
        }
        compose.onNodeWithText("A Unique Favourite Title").assertExists()
        compose.onNode(hasSetTextAction()).performTextInput(sourceName)
        compose.onNodeWithText("A Unique Favourite Title").assertDoesNotExist()
    }

    @Test fun emptyPickerCannotSubmit() {
        compose.setContent {
            MaterialTheme {
                LibraryGroupAddMembersSheet(emptyList(), onCancel = {}, onAdd = {})
            }
        }
        compose.onNodeWithText(context.getString(R.string.library_group_no_eligible)).assertExists()
        compose.onNodeWithText(context.getString(R.string.library_group_add_to)).assertIsNotEnabled()
    }

    @Test fun orderedCoversWrapBothWaysAndRouteTapsWithoutLoadingHiddenMembers() {
        val fixture = GroupCoverFixture(context)
        try {
            compose.setContent {
                AndroidView({ fixture.create(it, compact = false) }, Modifier.size(156.dp, 216.dp))
            }
            fun page(index: Int, expected: Long?) {
                compose.waitUntil(5_000) {
                    compose.runOnUiThread {
                        fixture.pager.isSettled &&
                            (expected == null || fixture.pager.failedCoverTitle == "Sample $expected")
                    }
                }
                compose.runOnIdle { fixture.assertPage(index) }
            }
            fun swipe(forward: Boolean) = compose.runOnIdle {
                if (forward) fixture.gesture(.9f, .1f) else fixture.gesture(.1f, .9f)
            }
            fixture.assertPanelContrast()
            page(0, 91L)
            assertEquals(listOf("test://91"), fixture.requests.toList())
            compose.runOnIdle {
                fixture.gesture(.9f, .1f, vertical = true)
                fixture.tap()
            }
            assertEquals(listOf(91L), fixture.opened)
            swipe(false)
            page(4, null)
            compose.runOnIdle {
                val count = context.resources.getQuantityString(R.plurals.library_group_members, 6, 6)
                assertTrue(fixture.pager.contentDescription.toString().contains(count))
                fixture.tap()
            }
            assertEquals(1, fixture.groups)
            assertEquals(1, fixture.requests.size)
            swipe(true)
            page(0, 91L)
            compose.runOnIdle { fixture.gesture(.9f, .18f, cancel = true) }
            page(0, 91L)
            for ((i, id) in listOf(7L, 32L, 16L).withIndex()) {
                swipe(true)
                page(i + 1, id)
                compose.runOnIdle { fixture.tap() }
            }
            swipe(true)
            page(4, null)
            compose.runOnIdle { fixture.previous() }
            page(3, 16L)
            assertEquals(listOf(91L, 7L, 32L, 16L), fixture.opened)
            assertEquals(1, fixture.groups)
            assertTrue("Members beyond four are never requested",
                fixture.requests.none { it == "test://49" || it == "test://75" })
        } finally {
            fixture.dispose()
        }
    }

    @Test fun compactSingleMemberComponentKeepsAllReachableAndShowsFailedCoverTitle() {
        val fixture = GroupCoverFixture(context)
        try {
            compose.setContent {
                AndroidView({ fixture.create(it, compact = true) }, Modifier.size(48.dp))
            }
            compose.waitUntil(5_000) {
                compose.runOnUiThread { fixture.pager.failedCoverTitle == "Sample 91" }
            }
            compose.runOnIdle {
                fixture.assertPage(0, compact = true)
                fixture.tap()
                fixture.gesture(.1f, .9f)
            }
            compose.waitUntil(5_000) { compose.runOnUiThread { fixture.pager.isSettled } }
            compose.runOnIdle {
                fixture.assertPage(1, compact = true)
                fixture.tap()
            }
            assertEquals(listOf(91L), fixture.opened)
            assertEquals(1, fixture.groups)
            assertEquals(listOf("test://91"), fixture.requests.toList())
        } finally {
            fixture.dispose()
        }
    }
}
