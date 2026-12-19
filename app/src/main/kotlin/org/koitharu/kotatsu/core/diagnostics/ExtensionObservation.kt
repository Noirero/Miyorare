package org.koitharu.kotatsu.core.diagnostics

import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.CancellationException
import org.jsoup.HttpStatusException
import org.koitharu.kotatsu.lnreader.model.LnMangaSource
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.tsuki.model.TsukiMangaSource
import java.io.IOException

/** Observe known public catalogue operations, never attribute shared HTTP traffic to a foreground window. */
internal class ExtensionObservation private constructor(
	private val recording: String,
	private val screen: PublicScreen,
	private val description: String,
) {
	fun report(step: ExtensionStep, error: Throwable? = null) {
		if (error is CancellationException || PerformanceDiagnostics.recordingId() != recording) return
		val status = when (error) {
			is HttpException -> error.code
			is HttpStatusException -> error.statusCode
			is IOException -> if (screen == PublicScreen.Extensions) {
				error.message?.takeIf { it.length == 8 && it.startsWith("HTTP ") }?.takeLast(3)?.toIntOrNull()
			} else null
			else -> null
		}
		PerformanceDiagnostics.journal?.extension(screen, step, description, error, status)
	}

	fun installed(success: Boolean, error: Throwable? = null) =
		report(if (success) ExtensionStep.installed else ExtensionStep.install_failed, error)

	companion object {
		fun update(name: String?, version: String?, language: String?): ExtensionObservation? {
			val recording = PerformanceDiagnostics.recordingId() ?: return null
			return ExtensionObservation(recording, PublicScreen.Extensions, DiagnosticPrivacy.extension(name, version, language))
				.also { it.report(ExtensionStep.update) }
		}

		fun catalogue(source: MangaSource, normal: Boolean): ExtensionObservation? {
			if (!normal) return null
			val recording = PerformanceDiagnostics.recordingId() ?: return null
			val metadata = runCatching {
				when (source) {
					is MihonMangaSource -> DiagnosticPrivacy.extension(
						source.displayName, MihonExtensionManager.installedVersion(source.pkgName), source.language,
					)
					is LnMangaSource -> DiagnosticPrivacy.extension(source.displayName, source.plugin.version, source.plugin.lang)
					is TsukiMangaSource -> DiagnosticPrivacy.extension(source.displayName, source.plugin.version, source.language)
					else -> return null
				}
			}.getOrNull() ?: return null
			return ExtensionObservation(recording, PublicScreen.Catalogue, metadata)
		}
	}
}
