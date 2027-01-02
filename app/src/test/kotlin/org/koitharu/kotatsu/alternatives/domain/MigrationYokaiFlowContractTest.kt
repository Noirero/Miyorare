package org.koitharu.kotatsu.alternatives.domain

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.alternatives.work.MigrationBatchWork

class MigrationYokaiFlowContractTest {

	@Test
	fun `migration manual and automatic search reuse global SIMPLE semantics`() {
		val bridge = source("org/koitharu/kotatsu/alternatives/domain/MigrationGlobalSearchBridge.kt")
		val automatic = source("org/koitharu/kotatsu/alternatives/domain/YokaiStyleMigrationSearchUseCase.kt")
		val manual = source("org/koitharu/kotatsu/settings/sources/migration/MigrationManualSearchViewModel.kt")

		assertTrue(bridge.contains("SearchKind.SIMPLE"))
		assertFalse(bridge.contains("SearchKind.TITLE"))
		assertTrue(automatic.contains("globalSearch.search(source,query)"))
		assertTrue(automatic.contains("replace(\"’\",\"'\")"))
		assertTrue(manual.contains("globalSearch.search(source,query)"))
	}

	@Test
	fun `baseline automatic candidate follows source order without additional scoring gate`() {
		val automatic = source("org/koitharu/kotatsu/alternatives/domain/YokaiStyleMigrationSearchUseCase.kt")
		assertTrue(automatic.contains("MigrationMatchAssessment(MigrationMatchState.READY,selected,ranked)"))
		assertFalse(automatic.contains("candidateMatcher.assess("))
		assertFalse(automatic.contains("assessment.copy(state=MigrationMatchState.NEEDS_REVIEW)"))
	}

	@Test
	fun `download state is not an input to candidate discovery or ordering`() {
		val search = source("org/koitharu/kotatsu/alternatives/domain/YokaiStyleMigrationSearchUseCase.kt")
		for (forbidden in listOf("LocalMangaIndex", "DownloadPathAlias", "getFavouriteDownloadIndexDao",
			"downloadOwnership", "downloadIdentity", "downloadedChapters")) {
			assertFalse("Discovery must not consult $forbidden", search.contains(forbidden))
		}
		assertTrue(search.contains("chooseCandidate(seed.title,eligible)"))
		assertTrue(search.contains("MigrationMatchAssessment(MigrationMatchState.READY,selected,ranked)"))
	}

	@Test
	fun `automatic matching follows Yokai source order and threshold rules`() {
		val source = source("org/koitharu/kotatsu/alternatives/domain/YokaiStyleMigrationSearchUseCase.kt")

		assertTrue(source.contains("for((index,source)insources.withIndex())"))
		assertTrue(source.contains("if(selected.size==1)selectedelseselected.filter{it.name!=seed.source.name}"))
		assertTrue(source.contains("if(results.size==1)returnresults.single()"))
		assertTrue(source.contains("MIN_ELIGIBLE_SIMILARITY=0.4"))
		assertTrue(source.contains("Semaphore(MAX_PARALLEL_SOURCES)"))
		assertTrue(source.contains("MAX_PARALLEL_SOURCES=3"))
		assertTrue(source.contains("it.chapters.orEmpty().size"))
		assertTrue(source.contains("result.id==seed.id"))
		assertTrue(source.contains("normalizeForSimilarity(value:String):String=value.replace(\"’\",\"'\")"))
		assertFalse(source.contains("lowercase()"))
		assertFalse(source.contains("Regex(\"\\\\s+\")"))
		assertFalse(source.contains("checkCurrentSource("))
	}

	@Test
	fun `Yokai setup can list current source while legacy pool still defaults to excluding it`() {
		val automatic = source("org/koitharu/kotatsu/alternatives/domain/YokaiStyleMigrationSearchUseCase.kt")
		val alternatives = source("org/koitharu/kotatsu/alternatives/domain/AlternativesUseCase.kt")

		assertTrue(automatic.contains("getMigrationSourcePool(seed,excludeCurrent=false)"))
		assertTrue(alternatives.contains("excludeCurrent:Boolean=true"))
	}

	@Test
	fun `candidate persistence cannot overwrite source manga on numeric id collision`() {
		val automatic = source("org/koitharu/kotatsu/alternatives/domain/YokaiStyleMigrationSearchUseCase.kt")
		val manual = source("org/koitharu/kotatsu/settings/sources/migration/MigrationManualSearchViewModel.kt")

		assertTrue(automatic.contains("filterNot{result->result.id==seed.id}"))
		assertTrue(automatic.contains("details.id!=candidate.id||details.source.name!=candidate.source.name"))
		assertTrue(manual.contains("if(candidate.id==seed.id)continue"))
		assertTrue(manual.contains("candidate.id==mangaId"))
	}

	@Test
	fun `manual search uses the same Yokai current source rule and invalidates stale selection`() {
		val manual = source("org/koitharu/kotatsu/settings/sources/migration/MigrationManualSearchViewModel.kt")

		assertTrue(manual.contains("if(selected.size==1)selectedelseselected.filterNot{it==seed.source}"))
		assertTrue(manual.contains("validSourceNames"))
		assertTrue(manual.contains("takeIf{it.source.nameinvalidSourceNames}"))
		assertTrue(manual.contains("copy(query=value,selected=null,groups=emptyMap(),error=null)"))
	}

	@Test
	fun `manual preselection is accepted only from the exact active Yokai config`() {
		val list = source("org/koitharu/kotatsu/settings/sources/migration/SourceMangaListFragment.kt")

		assertTrue(list.contains("snapshot.discoveryMode==MigrationBatchDiscoveryMode.YOKAI"))
		assertTrue(list.contains("snapshot.configKey==state.configKey"))
		assertTrue(list.contains("initialTargetSource=selection?.source"))
		assertTrue(list.contains("initialTargetId=selection?.id"))
	}

	@Test
	fun `manual migrate copy and skip share the durable migration session authority`() {
		val manual = source("org/koitharu/kotatsu/settings/sources/migration/MigrationManualSearchViewModel.kt")

		assertTrue(manual.contains("batchScheduler.enqueueAndAwait("))
		assertTrue(manual.contains("MigrationBatchAction.COPY"))
		assertTrue(manual.contains("MigrationBatchAction.MIGRATE"))
		assertTrue(manual.contains("batchScheduler.markSkipped("))
		assertTrue(manual.contains("configKey=sessionConfigKey"))
		assertFalse(manual.contains("yokaiExecute("))
	}

	@Test
	fun `mixed manga and novel sessions build setup pools per content domain`() {
		val source = source("org/koitharu/kotatsu/settings/sources/migration/SourceMangaListViewModel.kt")

		assertTrue(source.contains("manga.distinctBy{it.isNovelContent}.map{yokaiSearch.sourcePool(it.id)}"))
		assertTrue(source.contains("distinctBy(MangaSource::name)"))
	}

	@Test
	fun `remembered unavailable sources never silently expand to arbitrary sources`() {
		val source = source("org/koitharu/kotatsu/settings/sources/migration/SourceMangaListViewModel.kt")

		assertTrue(source.contains("currentConfigured.isNotEmpty()->currentSelection"))
		assertTrue(source.contains("rememberedConfigured.isNotEmpty()->remembered"))
		assertTrue(source.contains("migrationPreferences.skipSetup&&selected.isNotEmpty()"))
	}

	@Test
	fun `execution refreshes exact persisted identity before migrate or copy`() {
		val source = source("org/koitharu/kotatsu/alternatives/domain/YokaiStyleMigrationExecutionUseCase.kt")

		assertTrue(source.contains("findMangaById(selection.id,withChapters=false)"))
		assertTrue(source.contains("storedCandidate.source.name==selection.source"))
		assertTrue(source.contains("repository.getDetails(storedCandidate)"))
		assertFalse(source.contains("repository.getPages(chapter)"))
		assertTrue(source.contains("MigrationExecutionMode.MIGRATE->migrateUseCase("))
		assertTrue(source.contains("lossless=true"))
		assertTrue(source.contains("requireLibraryEntry=true"))
		assertTrue(source.contains("MigrationExecutionMode.COPY->copyUseCase(old,details)"))
		assertFalse(source.contains("search("))
	}

	@Test
	fun `copy path preserves source while reusing lossless chapter mapping`() {
		val copy = source("org/koitharu/kotatsu/alternatives/domain/LosslessMigrationCopyUseCase.kt")

		assertTrue(copy.contains("losslessMigrationTransfer.prepare(oldManga,newManga)"))
		assertTrue(copy.contains("mangaReaderProfileStore.prepareMove(oldManga.id,newManga.id)"))
		assertTrue(copy.contains("mangaNotesRepository.prepareMove(oldManga.id,newManga.id)"))
		assertTrue(copy.contains("losslessMigrationTransfer.prepareReadOverrides(plan)"))
		assertTrue(copy.contains("copyRoom(plan)"))
		assertFalse(copy.contains("favouritesDao.delete(oldId)"))
		assertFalse(copy.contains("database.getHistoryDao().delete(oldId)"))
		assertFalse(copy.contains("commitMove(oldId,newId)"))
	}

	@Test
	fun `single migration routes into the same source manga session as batch`() {
		val settings = source("org/koitharu/kotatsu/settings/SettingsActivity.kt")
		val action = settings.substringAfter("AppRouter.ACTION_MIGRATION_REVIEW->")
			.substringBefore("AppRouter.ACTION_MIGRATION->")

		assertTrue(action.contains("SourceMangaListFragment"))
		assertTrue(action.contains("argsForMangaIds("))
		assertFalse(action.contains("MigrationReviewFragment"))
	}

	@Test
	fun `explicit single migration session refreshes after ownership moves`() {
		val source = source("org/koitharu/kotatsu/settings/sources/migration/SourceMangaListViewModel.kt")

		assertTrue(source.contains("if(explicitMangaIds.isEmpty())return"))
		assertTrue(source.contains("loadJob?.cancel()"))
		assertTrue(source.contains("dao.isNormalMigrationFavourite(it.manga.id)"))
	}

	@Test
	fun `session key changes when ordered sources strategy or extra search changes`() {
		val base = migrationConfigKey(listOf("A", "B"), MigrationSourceStrategy.FIRST_MATCH, null)
		assertNotEquals(base, migrationConfigKey(listOf("B", "A"), MigrationSourceStrategy.FIRST_MATCH, null))
		assertNotEquals(base, migrationConfigKey(listOf("A", "B"), MigrationSourceStrategy.MOST_CHAPTERS, null))
		assertNotEquals(base, migrationConfigKey(listOf("A", "B"), MigrationSourceStrategy.FIRST_MATCH, "uncensored"))
		assertEquals(base, migrationConfigKey(listOf("A", "B"), MigrationSourceStrategy.FIRST_MATCH, "  "))
	}

	@Test
	fun `work request round trip preserves Yokai migration config and copy action`() {
		val request = MigrationBatchRequest(
			mangaId = 42L,
			source = "OLD",
			action = MigrationBatchAction.COPY,
			discoveryMode = MigrationBatchDiscoveryMode.YOKAI,
			selectedSourceNames = listOf("B", "A"),
			sourceStrategy = MigrationSourceStrategy.MOST_CHAPTERS,
			extraSearchParams = "uncensored",
		)
		val restored = MigrationBatchWork.request(MigrationBatchWork.input(
			request, org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess.normal,
		))

		assertEquals(request.mangaId, restored.mangaId)
		assertEquals(request.action, restored.action)
		assertEquals(request.discoveryMode, restored.discoveryMode)
		assertEquals(request.selectedSourceNames, restored.selectedSourceNames)
		assertEquals(request.sourceStrategy, restored.sourceStrategy)
		assertEquals(request.extraSearchParams, restored.extraSearchParams)
		assertEquals(request.configKey, restored.configKey)
	}

	private fun source(relativePath: String): String {
		var dir = File(System.getProperty("user.dir"))
		repeat(8) {
			val candidate = File(dir, "src/main/kotlin/$relativePath")
			if (candidate.isFile) return candidate.readText().filterNot(Char::isWhitespace)
			dir = dir.parentFile ?: return@repeat
		}
		error("Cannot locate source file: $relativePath")
	}
}
