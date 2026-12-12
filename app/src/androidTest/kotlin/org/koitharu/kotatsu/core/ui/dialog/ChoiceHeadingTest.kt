package org.koitharu.kotatsu.core.ui.dialog

import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R

@RunWith(AndroidJUnit4::class)
class ChoiceHeadingTest {

	@Test
	fun instructionsAndSelectableListShareTheDialog() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		instrumentation.runOnMainSync {
			val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_Kotatsu)
			val checked = booleanArrayOf(false, false)
			val dialog = MaterialAlertDialogBuilder(context)
				.setChoiceHeading("Placement", R.string.library_group_placement_summary)
				.setMultiChoiceItems(arrayOf("A", "B"), checked) { _, index, value -> checked[index] = value }
				.create()
			dialog.create()
			val hint = dialog.findViewById<TextView>(R.id.instructions)
			assertEquals(context.getString(R.string.library_group_placement_summary), hint?.text)
			val list = dialog.listView
			assertNotNull(list.parent)
			assertEquals(2, list.count)
			list.performItemClick(list.adapter.getView(1, null, list), 1, list.adapter.getItemId(1))
			assertEquals(listOf(false, true), checked.toList())
		}
	}
}
