package org.koitharu.kotatsu.core.ui

import org.koitharu.kotatsu.download.ui.floating.FloatingDownloads
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.fonts.FontPackRepository
import org.koitharu.kotatsu.core.icons.IconPackRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.main.ui.protect.ScreenshotPolicyHelper

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BaseActivityEntryPoint {

	val floatingDownloads: FloatingDownloads

	val settings: AppSettings

	val fontPackRepository: FontPackRepository

	val iconPackRepository: IconPackRepository

	val screenshotPolicyHelper: ScreenshotPolicyHelper

	val exceptionResolverFactory: ExceptionResolver.Factory
}
