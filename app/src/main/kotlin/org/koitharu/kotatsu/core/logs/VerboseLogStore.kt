package org.koitharu.kotatsu.core.logs

import org.koitharu.kotatsu.core.diagnostics.DiagnosticPrivacy
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Holds a bounded checkpoint and a separately exportable completed recording. */
internal class VerboseLogStore(private val directory: File) {
	private val active = File(directory, "active.txt")
	private val previous = File(directory, "previous.txt")
	private val saved = File(directory, "last.txt")
	private val resumePermission = File(directory, "resume.allowed")

	val hasSaved: Boolean get() = saved.isFile
	private val hasCheckpoint: Boolean get() = active.isFile || previous.isFile
	val canResume: Boolean get() = resumePermission.isFile && hasCheckpoint
	val hasStoppedCheckpoint: Boolean get() = !resumePermission.isFile && hasCheckpoint

	fun window(): RecordingWindow? = if (canResume) RecordingWindow.parse(resumePermission.readText()) else null

	fun prepare(resume: Boolean, window: RecordingWindow? = null) {
		if (resume && active.isFile) {
			if (previous.isFile) {
				// Repeated process deaths retain bounded, clearly separated partial segments.
				val combined = previous.readText() + "\n--- Restart ---\n" + active.readText()
				write(previous, combined.takeLast(512 * 1024))
				delete(active)
			} else {
				replace(active, previous)
			}
		} else if (!resume) {
			// Preserve a previously interrupted session until this recording is finalized.
			if (hasStoppedCheckpoint) report(null)?.let { write(saved, it) }
			revokeResumePermission()
			delete(active)
			delete(previous)
			write(resumePermission, window?.encode() ?: "allowed\n")
		}
	}

	fun revokeResumePermission() = delete(resumePermission)

	fun checkpoint(report: String) = write(active, report)

	fun sealExpiredCheckpoint() {
		if (!hasStoppedCheckpoint) return
		val snapshot = report(null) ?: return
		write(saved, snapshot.trimEnd() + "\nstop_reason=limit\n")
		delete(active)
		delete(previous)
	}

	fun finish(report: String, partial: Boolean): Boolean {
		val incomplete = partial || previous.isFile
		write(saved, RecordingReport.assemble(buildString {
			if (previous.isFile) {
				appendLine("--- Previous process checkpoint (partial) ---")
				appendLine(previous.readText())
				appendLine("--- Final process segment ---")
			}
			append(report)
		}, incomplete))
		delete(active)
		delete(previous)
		return incomplete
	}

	private fun report(recovered: String?): String? = when {
		recovered != null -> RecordingReport.assemble(
			(if (previous.isFile) previous.readText() + "\n" else "") + recovered, partial = true,
		)
		hasStoppedCheckpoint -> RecordingReport.assemble(buildString {
			if (previous.isFile) {
				if (active.isFile && previous.useLines { it.firstOrNull() } == "Miyorare diagnostic recording") {
					appendLine("--- Previous process checkpoint (partial) ---")
				}
				append(previous.readText())
			}
			if (active.isFile) append(active.readText())
		}, partial = true)
		hasSaved -> saved.readText()
		else -> null
	}

	fun info(recovered: String? = null): LogInfo? {
		val text = report(recovered) ?: return null
		val modified = if (hasStoppedCheckpoint) maxOf(active.lastModified(), previous.lastModified()) else saved.lastModified()
		return RecordingReport.info(text, modified)
	}

	fun stoppedAtLimit() = hasSaved && saved.useLines { lines -> lines.any { it == "stop_reason=limit" } }

	fun export(recovered: String? = null, note: String = "", open: () -> OutputStream?): Boolean {
		return try {
			val text = DiagnosticPrivacy.export(report(recovered) ?: return false)
			val safe = DiagnosticPrivacy.note(note)
			val result = if (safe.isEmpty()) text else {
				val start = text.indexOf('\n') + 1
				text.replaceRange(start, start, "user_note=$safe\n")
			}
			val destination = open() ?: return false
			destination.use { it.write(result.toByteArray()) }
			true
		} catch (_: IOException) {
			false
		} catch (_: SecurityException) {
			false
		}
	}

	fun deleteSaved() {
		revokeResumePermission()
		delete(active)
		delete(previous)
		delete(saved)
	}

	fun savedIsPartial(): Boolean = saved.bufferedReader().use { it.readLine() == "capture_status=partial" }

	private fun write(target: File, content: String) {
		directory.mkdirs()
		val temp = File(directory, "${target.name}.tmp")
		try {
			temp.writeText(content)
			replace(temp, target)
		} finally {
			temp.delete()
		}
	}

	private fun replace(source: File, target: File) {
		Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
	}

	private fun delete(file: File) {
		Files.deleteIfExists(file.toPath())
	}
}
