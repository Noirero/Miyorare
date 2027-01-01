package org.koitharu.kotatsu.core.ui.dialog

import android.content.res.Configuration
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.MaterialShapeDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.meteredDownloadPrompt
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.TriStateOption
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.databinding.DialogTwoButtonsBinding

/** Verifies actual inflated Android Material Views, not just pure ColorScheme role mappings. */
@RunWith(AndroidJUnit4::class)
class ModernConfirmationDialogColorsTest {

    @Test fun downloadRetryAsksAgainAfterAllowOnceInCustomRedAndEmerald() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val settings = AppSettings(target)
        val prefs = PreferenceManager.getDefaultSharedPreferences(target)
        val saved = listOf(
            MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareAppearance.KEY_THEME_PRESET,
            MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareAppearance.KEY_CUSTOM_ACCENT,
            AppSettings.KEY_DOWNLOADS_METERED_NETWORK,
        ).associateWith { prefs.getString(it, null) }
        try {
            instrumentation.runOnMainSync {
                val isolated = target.createConfigurationContext(Configuration(target.resources.configuration))
                val themed = ContextThemeWrapper(isolated, R.style.Theme_Kotatsu).apply {
                    theme.applyStyle(R.style.ThemeOverlay_MiyorareModern, true)
                }
                for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
                    prefs.edit()
                        .putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
                        .putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
                        .putString(MiyorareAppearance.KEY_CUSTOM_ACCENT, "#D02020")
                        .putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
                        .commit()
                    val palette = requireNotNull(themed.miyorareViewPaletteFromPreferences())
                    val decisions = mutableListOf<Boolean>()
                    fun prompt(metered: Boolean = true, retry: Boolean = true) =
                        meteredDownloadPrompt(themed, settings, retry, { metered }) { decisions += it }
                    fun buttons(): DialogTwoButtonsBinding {
                        val builder = checkNotNull(prompt())
                        builder.create()
                        return builder.javaClass.getDeclaredField("binding").apply { isAccessible = true }
                            .get(builder) as DialogTwoButtonsBinding
                    }
                    settings.allowDownloadOnMeteredNetwork = TriStateOption.ASK
                    checkNotNull(prompt()).create().dismiss()
                    val first = buttons()
                    assertEquals(emptyList<Boolean>(), decisions)
                    assertEquals(palette.primary, first.button1.backgroundTintList?.defaultColor)
                    assertEquals(palette.primaryContainer, first.button2.backgroundTintList?.defaultColor)
                    assertEquals(palette.onPrimaryContainer, first.button2.currentTextColor)
                    assertEquals(palette.primary, first.button3.currentTextColor)
                    assertEquals(palette.outline, first.button3.strokeColor?.defaultColor)
                    first.button2.performClick()
                    assertEquals(listOf(true), decisions)
                    assertEquals(TriStateOption.ASK, settings.allowDownloadOnMeteredNetwork)
                    buttons().button3.performClick()
                    assertEquals(TriStateOption.DISABLED, settings.allowDownloadOnMeteredNetwork)
                    assertNull(prompt())
                    assertEquals(listOf(true, false, false), decisions)
                    settings.allowDownloadOnMeteredNetwork = TriStateOption.ASK
                    assertNull(prompt(metered = false))
                    assertNull(prompt(metered = false, retry = false))
                    buttons().button1.performClick()
                    assertEquals(TriStateOption.ENABLED, settings.allowDownloadOnMeteredNetwork)
                    assertNull(prompt())
                    assertEquals(listOf(true, false, false, false, true, true, true), decisions)
                }
            }
        } finally {
            val editor = prefs.edit()
            for ((key, value) in saved) editor.putString(key, value)
            editor.commit()
        }
    }

    @Test fun instructionsAndSelectableListShareTheDialog() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val target = instrumentation.targetContext
            val initialMode = target.resources.configuration.uiMode
            // AppCompat can update the dialog's resources during construction.
            val isolated = target.createConfigurationContext(Configuration(target.resources.configuration))
            val context = ContextThemeWrapper(isolated, R.style.Theme_Kotatsu)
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
            assertEquals("Dialog changed target uiMode", initialMode, target.resources.configuration.uiMode)
        }
    }

    @Test fun positiveActionIconAndSurfaceFollowAllModernPresetsWithoutChangingNegativeButton() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val prefs = PreferenceManager.getDefaultSharedPreferences(target)
        val keys = listOf(
            MiyorareAppearance.KEY_DESIGN_STYLE,
            MiyorareAppearance.KEY_THEME_PRESET,
            MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
        )
        val saved = keys.associateWith { prefs.getString(it, null) }
        try {
            instrumentation.runOnMainSync {
                for (dark in listOf(false, true)) {
                    val config = Configuration(target.resources.configuration).apply {
                        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                            (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    }
                    val themed = ContextThemeWrapper(
                        target.createConfigurationContext(config), R.style.Theme_Kotatsu,
                    ).apply { theme.applyStyle(R.style.ThemeOverlay_MiyorareModern, true) }
                    for (preset in listOf(
                        MiyorareThemePreset.MIYORARE,
                        MiyorareThemePreset.CYAN,
                        MiyorareThemePreset.SAKURA,
                        MiyorareThemePreset.VIOLET,
                        MiyorareThemePreset.CUSTOM,
                    )) {
                        prefs.edit()
                            .putString(MiyorareAppearance.KEY_DESIGN_STYLE, MiyorareDesignStyle.MODERN.name)
                            .putString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, MiyorareModernPaletteSource.MATCH_THEME.name)
                            .putString(MiyorareAppearance.KEY_THEME_PRESET, preset.name)
                            .commit()
                        val expected = requireNotNull(themed.miyorareViewPaletteFromPreferences())
                        val negativeBefore = DialogTwoButtonsBinding.inflate(LayoutInflater.from(themed))
                            .button3.strokeColor?.defaultColor
                        val builder = BigButtonsAlertDialog.Builder(themed)
                            .setPositiveButton(android.R.string.ok) { _, _ -> }
                            .setNegativeButton(android.R.string.cancel)
                        val bindingField = builder.javaClass.getDeclaredField("binding").apply { isAccessible = true }
                        val binding = bindingField.get(builder) as DialogTwoButtonsBinding
                        assertEquals("primary $preset dark=$dark", expected.primary, binding.button1.backgroundTintList?.defaultColor)
                        assertEquals("onPrimary $preset dark=$dark", expected.onPrimary, binding.button1.textColors.defaultColor)
                        assertEquals("icon $preset dark=$dark", expected.primary, binding.icon.imageTintList?.defaultColor)
                        assertEquals("icon container $preset dark=$dark", expected.primaryContainer, binding.icon.backgroundTintList?.defaultColor)
                        assertEquals("negative untouched $preset dark=$dark", negativeBefore, binding.button3.strokeColor?.defaultColor)
                        val dialogField = builder.javaClass.getDeclaredField("delegate").apply { isAccessible = true }
                        val dialogBuilder = dialogField.get(builder) as com.google.android.material.dialog.MaterialAlertDialogBuilder
                        val surface = dialogBuilder.background as? MaterialShapeDrawable
                        assertNotNull("MaterialShapeDrawable $preset", surface)
                        assertEquals("surface $preset dark=$dark", expected.surface, surface?.fillColor?.defaultColor)
                    }
                }
            }
        } finally {
            val editor = prefs.edit()
            for ((key, value) in saved) {
                if (value == null) editor.remove(key) else editor.putString(key, value)
            }
            editor.commit()
        }
    }
}
