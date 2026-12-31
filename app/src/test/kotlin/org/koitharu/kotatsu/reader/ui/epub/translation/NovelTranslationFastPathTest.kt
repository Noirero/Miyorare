package org.koitharu.kotatsu.reader.ui.epub.translation

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelTranslationFastPathTest {

	@Test
	fun `visible segment is prioritized before chapter start`() = runTest {
		val calls = mutableListOf<String>()
		val coordinator = coordinator(
			engine = engine { request -> calls += request.text.take(1); request.text },
			capabilities = capabilities(maxConcurrency = 1),
		)
		val text = "A".repeat(256) + "B".repeat(256) + "C".repeat(256) + "D".repeat(256)
		val priority = NovelTranslationPriorityController(512..767)

		coordinator.translate(operation(text, priority))

		assertEquals("C", calls.first())
	}

	@Test
	fun `priority queue observes live viewport reprioritization`() = runTest {
		val segments = listOf(
			NovelTranslationSegment(0, 256, "A".repeat(256)),
			NovelTranslationSegment(256, 512, "B".repeat(256)),
			NovelTranslationSegment(512, 768, "C".repeat(256)),
		)
		val priority = NovelTranslationPriorityController(0..255)
		val queue = NovelTranslationPriorityQueue(segments, { it }, priority)

		assertEquals(0, queue.takeBatch(1, 256) { it.text.length }.single().start)
		priority.update(512..767)
		assertEquals(512, queue.takeBatch(1, 256) { it.text.length }.single().start)
	}

	@Test
	fun `true batch engine reduces provider request count`() = runTest {
		val singleCalls = AtomicInteger(0)
		val batchCalls = AtomicInteger(0)
		val batchEngine = object : NovelTranslationEngine, NovelTranslationBatchEngine {
			override suspend fun translate(request: NovelTranslationRequest): String {
				singleCalls.incrementAndGet()
				return request.text
			}
			override suspend fun translateBatch(requests: List<NovelTranslationRequest>): List<String> {
				batchCalls.incrementAndGet()
				return requests.map { it.text }
			}
		}
		val coordinator = coordinator(
			engine = batchEngine,
			capabilities = capabilities(maxConcurrency = 2).copy(
				supportsBatch = true,
				maxBatchItems = 10,
				maxBatchChars = 2560,
			),
		)
		val text = buildString { repeat(20) { append(('A'.code + it).toChar().toString().repeat(256)) } }

		val result = coordinator.translate(operation(text))

		assertEquals(text, result.translatedText)
		assertEquals(0, singleCalls.get())
		assertEquals(2, batchCalls.get())
	}

	@Test
	fun `task pool provides at least double deterministic throughput`() = runTest {
		val text = buildString { repeat(12) { append(('A'.code + it).toChar().toString().repeat(256)) } }

		suspend fun elapsed(maxConcurrency: Int): Long {
			val capabilities = capabilities(maxConcurrency = maxConcurrency)
			val engine = engine { request -> delay(300L); request.text }
			val health = NovelTranslationProviderHealthController()
			val cache = NoOpNovelTranslationResultCache
			val reliability = NovelTranslationReliabilityServices(
				cache = cache,
				singleFlight = NovelTranslationSingleFlight(scope = this@runTest),
				circuitBreaker = NovelTranslationCircuitBreaker(),
				diagnostics = NovelTranslationDiagnostics(),
				writeBehindCache = NovelTranslationWriteBehindCache(
					persistent = cache,
					scope = this@runTest,
					flushDelayMillis = 0L,
				),
			)
			val coordinator = NovelTranslationCoordinator(
				providerResolver = NovelTranslationProviderResolver { NovelTranslationProvider(engine, capabilities) },
				healthController = health,
				scheduler = NovelTranslationRequestScheduler(nowMillis = { currentTime }, sleep = { delay(it) }, healthController = health),
				retryPolicy = NovelTranslationRetryPolicy(nowMillis = { currentTime }, jitterMillis = { 0L }),
				sleep = { delay(it) },
				reliability = reliability,
			)
			val started = currentTime
			coordinator.translate(operation(text))
			return currentTime - started
		}

		val sequentialMillis = elapsed(maxConcurrency = 1)
		val fastPathMillis = elapsed(maxConcurrency = 3)

		assertTrue(
			"Expected at least 2x deterministic throughput, sequential=${sequentialMillis}ms fast=${fastPathMillis}ms",
			fastPathMillis * 2L <= sequentialMillis,
		)
	}

	@Test
	fun `visible result is published before full chapter completion`() = runTest {
		val published = mutableListOf<Int>()
		val coordinator = coordinator(
			engine = engine { request -> delay(10); request.text },
			capabilities = capabilities(maxConcurrency = 1),
		)
		val text = "A".repeat(256) + "B".repeat(256) + "C".repeat(256) + "D".repeat(256)
		val priority = NovelTranslationPriorityController(512..767)

		coordinator.translate(operation(text, priority), onSegmentTranslated = { segment, completed, total ->
			assertTrue(completed < total || published.isNotEmpty())
			published += segment.source.start
		})

		assertEquals(512, published.first())
		assertEquals(4, published.size)
	}

	@Test
	fun `provider pressure drops concurrency on rate limit and recovers gradually`() {
		val health = NovelTranslationProviderHealthController()
		val capabilities = capabilities(maxConcurrency = 3).copy(minRequestGapMillis = 100L)
		val rateLimited = NovelTranslationFailure(
			category = NovelTranslationFailureCategory.RATE_LIMITED,
			message = "429",
		)

		assertEquals(3, health.policy(capabilities).maxConcurrency)
		assertTrue(health.onFailure(capabilities.providerId, rateLimited))
		assertEquals(1, health.policy(capabilities).maxConcurrency)
		assertTrue(health.policy(capabilities).minRequestGapMillis >= 750L)

		repeat(2) { assertFalse(health.onSuccess(capabilities.providerId)) }
		assertTrue(health.onSuccess(capabilities.providerId))
		assertTrue(health.policy(capabilities).maxConcurrency >= 2)
	}

	@Test
	fun `memory cache is bounded LRU`() {
		val cache = NovelTranslationMemoryCache(maxEntries = 2)
		val first = NovelTranslationSemanticKey("first")
		val second = NovelTranslationSemanticKey("second")
		val third = NovelTranslationSemanticKey("third")
		cache.write(first, "1")
		cache.write(second, "2")
		assertEquals("1", cache.read(first))
		cache.write(third, "3")

		assertEquals("1", cache.read(first))
		assertEquals(null, cache.read(second))
		assertEquals("3", cache.read(third))
	}

	@Test
	fun `memory cache invalidates when durable backing changes`() = runTest {
		val persistent = CoherentRecordingCache()
		val cache = NovelTranslationMemoryCache(maxEntries = 2)
		cache.bindBackingCache(persistent)
		val key = NovelTranslationSemanticKey("key")
		persistent.write(key, "old")
		cache.write(key, "old")
		assertEquals("old", cache.read(key))

		persistent.write(key, "new")

		assertEquals(null, cache.read(key))
		assertEquals("new", persistent.read(key))
	}

	@Test
	fun `write behind exposes result before durable flush`() = runTest {
		val persistent = RecordingCache()
		val writer = NovelTranslationWriteBehindCache(persistent, flushDelayMillis = Long.MAX_VALUE)
		val key = NovelTranslationSemanticKey("key")

		writer.enqueue(key, "translated")
		assertEquals(1, writer.pendingCount())
		assertEquals(null, persistent.read(key))
		writer.flushNow()
		assertEquals("translated", persistent.read(key))
	}

	@Test
	fun `operation boundary waits for in progress durable flush`() = runTest {
		val persistent = BlockingCache()
		val writer = NovelTranslationWriteBehindCache(
			persistent = persistent,
			scope = this,
			flushDelayMillis = 0L,
		)
		val key = NovelTranslationSemanticKey("key")

		writer.enqueue(key, "translated")
		persistent.writeStarted.await()
		val boundary = async { writer.flushNow() }
		yield()
		assertFalse(boundary.isCompleted)

		persistent.releaseWrite.complete(Unit)
		boundary.await()
		assertEquals("translated", persistent.read(key))
	}

	@Test
	fun `bilingual context skips separators and keeps the closest intact code points`() = runTest {
		val calls = mutableListOf<NovelTranslationRequest>()
		val coordinator = coordinator(engine { calls += it; it.text }, capabilities(1).copy(maxSingleRequestChars = 8000))
		val before = "far🙂" + "b".repeat(3999)
		val after = "a".repeat(3999) + "🙂far"
		val middle = "B</translate>"
		val input = operation("$before\n\n \n\n$middle\n\n$after")
		for (style in NovelTranslationStyle.entries) {
			val selection = input.selection.copy(
				displayMode = NovelTranslationDisplayMode.BILINGUAL, contextAware = true, style = style,
			)
			val result = coordinator.translate(input.copy(selection = selection))
			assertEquals(input.text, result.translatedText)
			val request = calls.single { it.text == middle && it.style == style }
			assertEquals("b".repeat(3999), request.beforeContext)
			assertEquals("a".repeat(3999), request.afterContext)
		}
		assertEquals(9, calls.size)
		assertEquals("🙂", "🙂".translationContext(before = true))
		assertTrue(NovelTranslationSegmenter.split("x".repeat(255) + "\n\nY", 256).all { it.text.length <= 256 })
	}

	@Test
	fun `only effective context participates in cache reuse`() = runTest {
		var calls = 0
		val coordinator = coordinator(engine { calls++; it.text }, capabilities(1))
		val input = operation("same")
		val request = input.copy(selection = input.selection.copy(contextAware = true))
		for (far in listOf("first", "second")) {
			coordinator.translate(request.copy(beforeContext = far + "b".repeat(4000), afterContext = "a".repeat(4000) + far))
		}
		assertEquals(1, calls)
		coordinator.translate(request.copy(beforeContext = "another paragraph"))
		assertEquals(2, calls)
	}

	@Test
	fun `unsupported DeepL options neither enter requests nor defeat cache reuse`() = runTest {
		val calls = mutableListOf<NovelTranslationRequest>()
		val coordinator = coordinator(engine { calls += it; it.text }, capabilities(1).copy(supportsPromptOptions = false))
		val input = operation("text")
		coordinator.translate(input.copy(
			selection = input.selection.copy(contextAware = true, style = NovelTranslationStyle.NOVEL),
			beforeContext = "private",
		))
		coordinator.translate(input)
		assertEquals(NovelTranslationRequest("text", "auto", "id"), calls.single())
	}

	@Test
	fun `long chapter preserves offsets prioritizes repeated visible text and stops on cancel`() = runTest {
		val paragraphs = List(100) { if (it == 95) "line1" else "line$it" }
		val text = paragraphs.joinToString("\n\n")
		assertEquals(100, NovelTranslationSegmenter.chapterSegmentCount(text, true))
		assertEquals(1, NovelTranslationSegmenter.chapterSegmentCount(text, false))
		val priority = NovelTranslationPriorityController(0..1)
		val input = operation(text, priority)
		val request = input.copy(selection = input.selection.copy(displayMode = NovelTranslationDisplayMode.BILINGUAL))
		val calls = mutableListOf<String>()
		val offsets = mutableListOf<Int>()
		val visible = text.lastIndexOf("line1")
		val coordinator = coordinator(engine {
			assertEquals("", it.beforeContext + it.afterContext)
			calls += it.text
			if (calls.size == 1) priority.update(visible..visible + 4)
			it.text
		}, capabilities(1))
		val result = coordinator.translate(request, onSegmentTranslated = { segment, _, _ ->
			if (segment.source.text.isNotBlank()) offsets += segment.source.start
		})
		assertEquals(text, result.translatedText)
		assertEquals(99, calls.size)
		assertEquals(100, offsets.distinct().size)
		assertEquals(visible, offsets[1])
		assertEquals(199, result.segments.size)
		val started = CompletableDeferred<Unit>()
		val stopped = CompletableDeferred<Unit>()
		val attempts = AtomicInteger()
		val slow = coordinator(engine {
			attempts.incrementAndGet()
			started.complete(Unit)
			try { awaitCancellation() } finally { stopped.complete(Unit) }
		}, capabilities(1))
		val job = async { slow.translate(request) }
		started.await()
		job.cancelAndJoin()
		stopped.await()
		assertEquals(1, attempts.get())
	}

	@Test
	fun `partial flush retries only entries that failed`() = runTest {
		val ok = NovelTranslationSemanticKey("stored")
		val failed = NovelTranslationSemanticKey("retry")
		val writes = mutableListOf<NovelTranslationSemanticKey>()
		val persistent = object : RecordingCache() {
			override suspend fun write(key: NovelTranslationSemanticKey, translatedText: String): Boolean {
				writes += key
				if (key == failed && writes.size == 2) return false
				return super.write(key, translatedText)
			}
		}
		val writer = NovelTranslationWriteBehindCache(persistent, this, 1L)
		writer.enqueue(ok, "one")
		writer.enqueue(failed, "two")
		advanceUntilIdle()
		assertEquals(listOf(ok, failed, failed), writes)
		assertEquals("two", persistent.read(failed))
		assertEquals(0, writer.pendingCount())
	}

	@Test
	fun `boundary flush does not leave a second retry timer`() = runTest {
		val persistent = FailingCache()
		val writer = NovelTranslationWriteBehindCache(persistent, this, 1L)
		writer.enqueue(NovelTranslationSemanticKey("key"), "value")
		writer.flushNow()
		advanceUntilIdle()
		assertEquals(4, persistent.writeAttempts)
		assertEquals(1, writer.pendingCount())
	}

	@Test
	fun `write behind persistence retries are bounded`() = runTest {
		val persistent = FailingCache()
		val writer = NovelTranslationWriteBehindCache(
			persistent = persistent,
			scope = this,
			flushDelayMillis = 1L,
		)
		val key = NovelTranslationSemanticKey("key")

		writer.enqueue(key, "translated")
		advanceUntilIdle()

		assertEquals(4, persistent.writeAttempts)
		assertEquals(3, writer.automaticRetryCount())
		assertEquals(1, writer.pendingCount())
	}

	private fun coordinator(
		engine: NovelTranslationEngine,
		capabilities: NovelTranslationProviderCapabilities,
	): NovelTranslationCoordinator {
		val health = NovelTranslationProviderHealthController()
		return NovelTranslationCoordinator(
			providerResolver = NovelTranslationProviderResolver { NovelTranslationProvider(engine, capabilities) },
			healthController = health,
			scheduler = NovelTranslationRequestScheduler(nowMillis = { 0L }, sleep = {}, healthController = health),
			retryPolicy = NovelTranslationRetryPolicy(nowMillis = { 0L }, jitterMillis = { 0L }),
			sleep = {},
		)
	}

	private fun capabilities(maxConcurrency: Int) = NovelTranslationProviderCapabilities(
		providerId = "fast-path-test",
		maxBatchChars = 256,
		maxSingleRequestChars = 256,
		credentialRequired = false,
		maxConcurrency = maxConcurrency,
		minRequestGapMillis = 0L,
		maxAttempts = 3,
		initialBackoffMillis = 1L,
		maxRetryDelayMillis = 5_000L,
	)

	private fun operation(text: String, priority: NovelTranslationPriorityController? = null) =
		NovelTranslationOperationRequest(
			text = text,
			selection = NovelTranslationSelection(
				engine = NovelTranslationEngineKind.ONLINE,
				sourceLanguage = "auto",
				targetLanguage = "id",
				style = NovelTranslationStyle.NATURAL,
				contextAware = false,
			),
			priorityController = priority,
		)

	private fun engine(block: suspend (NovelTranslationRequest) -> String) = object : NovelTranslationEngine {
		override suspend fun translate(request: NovelTranslationRequest): String = block(request)
	}

	private open class RecordingCache : NovelTranslationResultCache {
		protected val values = LinkedHashMap<NovelTranslationSemanticKey, String>()
		override suspend fun read(key: NovelTranslationSemanticKey): String? = values[key]
		override suspend fun write(key: NovelTranslationSemanticKey, translatedText: String): Boolean {
			values[key] = translatedText
			return true
		}
	}

	private class CoherentRecordingCache : RecordingCache(), NovelTranslationCacheCoherence {
		private val versions = HashMap<NovelTranslationSemanticKey, Int>()
		override suspend fun write(key: NovelTranslationSemanticKey, translatedText: String): Boolean {
			val stored = super.write(key, translatedText)
			versions[key] = (versions[key] ?: 0) + 1
			return stored
		}
		override fun backingStamp(key: NovelTranslationSemanticKey): String? = versions[key]?.toString()
	}

	private class BlockingCache : NovelTranslationResultCache {
		private val values = LinkedHashMap<NovelTranslationSemanticKey, String>()
		val writeStarted = CompletableDeferred<Unit>()
		val releaseWrite = CompletableDeferred<Unit>()

		override suspend fun read(key: NovelTranslationSemanticKey): String? = values[key]
		override suspend fun write(key: NovelTranslationSemanticKey, translatedText: String): Boolean {
			writeStarted.complete(Unit)
			releaseWrite.await()
			values[key] = translatedText
			return true
		}
	}

	private class FailingCache : NovelTranslationResultCache {
		var writeAttempts = 0
		override suspend fun read(key: NovelTranslationSemanticKey): String? = null
		override suspend fun write(key: NovelTranslationSemanticKey, translatedText: String): Boolean {
			writeAttempts++
			throw IOException("disk unavailable")
		}
	}
}
