package org.koitharu.kotatsu.core.util.ext

import android.content.Context
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

@RunWith(AndroidJUnit4::class)
class PreferencesFlowTest {

	private val context: Context = ApplicationProvider.getApplicationContext()
	private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

	@Before
	fun setUp() {
		prefs.edit().clear().commit()
	}

	@After
	fun tearDown() {
		prefs.edit().clear().commit()
	}

	@Test
	fun burstCoalescesRepeatedKeysWithoutDroppingDistinctKeys() = runBlocking<Unit> {
		val received = Collections.synchronizedList(mutableListOf<String?>())
		val registered = CompletableDeferred<OnSharedPreferenceChangeListener>()
		val removed = CompletableDeferred<OnSharedPreferenceChangeListener>()
		val observed = object : SharedPreferences by prefs {
			override fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {
				prefs.registerOnSharedPreferenceChangeListener(listener)
				registered.complete(listener)
			}

			override fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {
				prefs.unregisterOnSharedPreferenceChangeListener(listener)
				removed.complete(listener)
			}
		}
		val firstReceived = CompletableDeferred<Unit>()
		val releaseCollector = CompletableDeferred<Unit>()
		val afterBurst = CompletableDeferred<Unit>()
		val collector = launch(Dispatchers.Default) {
			observed.observeChanges().collect { key ->
				received += key
				if (key == "after_burst") afterBurst.complete(Unit)
				if (!firstReceived.isCompleted) {
					firstReceived.complete(Unit)
					releaseCollector.await()
				}
			}
		}

		val listener = withTimeout(5_000) { registered.await() }
		prefs.edit().putInt("hot", 1).commit()
		withTimeout(5_000) { firstReceived.await() }

		// Keep the downstream collector suspended while producing a restore-like burst. The
		// observer must retain every distinct key but must not enqueue every repeated hot-key write.
		repeat(1_000) { value ->
			prefs.edit().putInt("hot", value + 2).commit()
		}
		val distinctKeys = (0 until 32).map { "restored_$it" }
		// Main-thread listener callbacks must return before we let the collector resume.
		val mainReturned = CompletableDeferred<Unit>()
		Handler(Looper.getMainLooper()).post {
			val editor = prefs.edit()
			distinctKeys.forEachIndexed { index, key -> editor.putInt(key, index) }
			editor.apply()
			mainReturned.complete(Unit)
		}
		withTimeout(5_000) { mainReturned.await() }

		releaseCollector.complete(Unit)
		withTimeout(5_000) {
			while (!received.containsAll(distinctKeys)) delay(10)
		}

		// The initial hot event plus at most a small race around drain snapshots is expected;
		// hundreds of queued duplicates would reproduce the old unbounded burst behavior.
		val hotCount = synchronized(received) { received.count { it == "hot" } }
		assertTrue("hot key was queued $hotCount times", hotCount < 10)
		assertTrue("distinct restored keys were dropped: $received", received.containsAll(distinctKeys))

		prefs.edit().putBoolean("after_burst", true).commit()
		withTimeout(5_000) { afterBurst.await() }
		withTimeout(5_000) { collector.cancelAndJoin() }
		assertTrue(collector.isCancelled)
		assertSame(listener, withTimeout(5_000) { removed.await() })
		Log.i(
			"PreferencesFlowTest",
			"hot=$hotCount distinct=${distinctKeys.size} mainReturned=true afterBurst=true listenerRemoved=true",
		)
	}

	private companion object {
		const val PREFS_NAME = "preferences_flow_test"
	}
}
