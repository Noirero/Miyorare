package org.koitharu.kotatsu.sources.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.util.ext.toBoundedContainerFileName
import java.io.File
import java.nio.file.Files

class EhentaiLegacyDownloadResolverTest {

	@Test
	fun `legacy e-hentai title tags match cleaned global title`() {
		assertTrue(
			EhentaiLegacyDownloadResolver.titlesMatch(
				remoteTitle = "(Raimy) The Herta 黑塔女士 (Unifans)",
				legacyTitle = "(Raimy) The Herta 黑塔女士 (Unifans) [AI Generated]",
			),
		)
	}

	@Test
	fun `every e-hentai language bucket is accepted as legacy`() {
		for (name in EhentaiSourceFamily.legacySourceDirectoryNames) {
			assertTrue(name, EhentaiLegacyDownloadResolver.isLegacySourceDirectoryName(name))
		}
		assertFalse(EhentaiLegacyDownloadResolver.isLegacySourceDirectoryName("ExHentai (OTHER)"))
	}

	@Test
	fun `unique legacy Japanese chapter is discovered without moving it`() {
		withTempRoot { root ->
			val mangaDir = legacyMangaDirectory(
				root,
				source = "E-Hentai (JA)",
				title = "(Raimy) The Herta 黑塔女士 (Unifans) [AI Generated]",
			)

			val resolved = EhentaiLegacyDownloadResolver.findUniqueDirectory(
				root = root,
				remoteSourceName = EhentaiLegacyDownloadResolver.OFFICIAL_SOURCE_NAME,
				remoteTitle = "(Raimy) The Herta 黑塔女士 (Unifans)",
				remotePublicUrl = "https://exhentai.org/g/123456/token/",
			)

			assertEquals(mangaDir.canonicalFile, resolved?.canonicalFile)
			assertTrue(File(mangaDir, "Chapter.cbz").isFile)
		}
	}

	@Test
	fun `hashed legacy Chapter cbz is discovered and accepted in place`() {
		withTempRoot { root ->
			val mangaDir = legacyMangaDirectory(
				root = root,
				source = "E-Hentai (EN)",
				title = "Manga A",
				chapterFileName = "Chapter_838c38.cbz",
			)
			val artifact = File(mangaDir, "Chapter_838c38.cbz")

			assertTrue(EhentaiLegacyDownloadResolver.isLegacyChapterArtifactName(artifact.name))
			assertFalse(EhentaiLegacyDownloadResolver.isLegacyChapterArtifactName("Chapter_notes.cbz"))

			val resolved = EhentaiLegacyDownloadResolver.findUniqueDirectory(
				root = root,
				remoteSourceName = EhentaiLegacyDownloadResolver.OFFICIAL_SOURCE_NAME,
				remoteTitle = "Manga A",
				remotePublicUrl = "https://exhentai.org/g/838838/token/",
			)
			assertEquals(mangaDir.canonicalFile, resolved?.canonicalFile)
			assertTrue(
				EhentaiLegacyDownloadResolver.matchesDownloadedCopy(
					remoteSourceName = EhentaiLegacyDownloadResolver.OFFICIAL_SOURCE_NAME,
					remoteTitle = "Manga A",
					downloadedTitle = "Manga A",
					downloadedUrl = artifact.toURI().toString(),
				),
			)
		}
	}

	@Test
	fun `same legacy gallery in EN and ALL stays ambiguous`() {
		withTempRoot { root ->
			legacyMangaDirectory(root, "E-Hentai (EN)", "Same Gallery")
			legacyMangaDirectory(root, "E-Hentai (ALL)", "Same Gallery")

			val resolved = EhentaiLegacyDownloadResolver.findUniqueDirectory(
				root = root,
				remoteSourceName = EhentaiLegacyDownloadResolver.OFFICIAL_SOURCE_NAME,
				remoteTitle = "Same Gallery",
			)

			assertNull(resolved)
		}
	}


	@Test
	fun `legacy candidate discovery retains EN and ALL duplicates for independent identity checks`() {
		withTempRoot { root ->
			val en = legacyMangaDirectory(root, "E-Hentai (EN)", "Same Gallery")
			val all = legacyMangaDirectory(root, "E-Hentai (ALL)", "Same Gallery")
			val candidates = EhentaiLegacyDownloadResolver.findCandidateDirectories(
				root, EhentaiLegacyDownloadResolver.OFFICIAL_SOURCE_NAME, "Same Gallery",
			)
			assertEquals(setOf(en.canonicalFile, all.canonicalFile), candidates.map { it.canonicalFile }.toSet())
			assertNull(EhentaiLegacyDownloadResolver.findUniqueDirectory(
				root, EhentaiLegacyDownloadResolver.OFFICIAL_SOURCE_NAME, "Same Gallery",
			))
		}
	}

	@Test
	fun `mihon language source can reuse a different legacy language bucket`() {
		withTempRoot { root ->
			val mangaDir = legacyMangaDirectory(root, "E-Hentai (ZH)", "Same Gallery")
			val resolved = EhentaiLegacyDownloadResolver.findUniqueDirectory(
				root = root,
				remoteSourceName = "MIHON_57122881048805941:E-Hentai",
				remoteTitle = "Same Gallery",
			)
			assertEquals(mangaDir.canonicalFile, resolved?.canonicalFile)
		}
	}

	@Test
	fun `new ExHentai OTHER directory is not treated as legacy`() {
		withTempRoot { root ->
			val mangaDir = legacyMangaDirectory(root, "ExHentai (OTHER)", "Same Gallery")
			assertFalse(
				EhentaiLegacyDownloadResolver.matchesDownloadedCopy(
					remoteSourceName = EhentaiLegacyDownloadResolver.OFFICIAL_SOURCE_NAME,
					remoteTitle = "Same Gallery",
					downloadedTitle = "Same Gallery",
					downloadedUrl = mangaDir.toURI().toString(),
				),
			)
		}
	}

	@Test
	fun `legacy path match requires ehentai family source and recognized chapter cbz`() {
		withTempRoot { root ->
			val mangaDir = legacyMangaDirectory(root, "E-Hentai (FR)", "Gallery [English]")

			assertTrue(
				EhentaiLegacyDownloadResolver.matchesDownloadedCopy(
					remoteSourceName = EhentaiLegacyDownloadResolver.OFFICIAL_SOURCE_NAME,
					remoteTitle = "Gallery",
					downloadedTitle = "Gallery [English]",
					downloadedUrl = mangaDir.toURI().toString(),
				),
			)
			assertFalse(
				EhentaiLegacyDownloadResolver.matchesDownloadedCopy(
					remoteSourceName = "TSUKI:MIYORARE:miyorare-global:SOMETHING_ELSE",
					remoteTitle = "Gallery",
					downloadedTitle = "Gallery [English]",
					downloadedUrl = mangaDir.toURI().toString(),
				),
			)
			File(mangaDir, "Chapter.cbz").delete()
			assertFalse(
				EhentaiLegacyDownloadResolver.matchesDownloadedCopy(
					remoteSourceName = EhentaiLegacyDownloadResolver.OFFICIAL_SOURCE_NAME,
					remoteTitle = "Gallery",
					downloadedTitle = "Gallery [English]",
					downloadedUrl = mangaDir.toURI().toString(),
				),
			)
		}
	}

	@Test
	fun `bounded container name of a very long title matches its full title`() {
		val title = "[STANKY (Kaedeko, yozo)] Kendoubu Shushou de Osananajimi no Bijin de Tsuyoi " +
			"Boku no Kanojo ga, Charao ni Assari Otosareru Wake ga Nai\uFF5CThere's No Way My " +
			"Childhood Friend, Who's Both My Girlfriend and a Gorgeous, Strong Kendo Captain, " +
			"Would Fall So Easily for Some Fuckboy [English] [Crystallized] [Digital]"
		val bounded = title.toBoundedContainerFileName()
		assertTrue(bounded.toByteArray(Charsets.UTF_8).size <= 240)
		assertTrue(EhentaiLegacyDownloadResolver.titlesMatch(title, bounded))
		assertTrue(EhentaiLegacyDownloadResolver.titlesMatch(title, bounded + "_1"))
		withTempRoot { root ->
			val mangaDir = legacyMangaDirectory(root, "ExHentai (OTHER)", bounded)
			val chapters = EhentaiLegacyDownloadResolver.findTitleMatchedChapters(root, title)
			assertEquals(
				listOf(File(mangaDir, "Chapter.cbz").canonicalFile),
				chapters.map { it.canonicalFile },
			)
			val choices = EhentaiLegacyDownloadResolver.findReadChoiceCandidates(root, title)
			assertEquals(
				listOf(File(mangaDir, "Chapter.cbz").canonicalFile),
				choices.map { it.canonicalFile },
			)
		}
	}

	private fun legacyMangaDirectory(
		root: File,
		source: String,
		title: String,
		chapterFileName: String = "Chapter.cbz",
	): File {
		val mangaDir = File(root, "downloads/$source/$title")
		check(mangaDir.mkdirs())
		check(File(mangaDir, chapterFileName).createNewFile())
		return mangaDir
	}

	private inline fun withTempRoot(block: (File) -> Unit) {
		val root = Files.createTempDirectory("miyorare-ehentai-test").toFile()
		try {
			block(root)
		} finally {
			root.deleteRecursively()
		}
	}
}
