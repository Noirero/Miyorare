package org.koitharu.kotatsu.favourites.ui.list

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.retryWhen
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingFooter

/** Preserve the last visible rows while the same query is resubscribed after an explicit retry. */
internal class PageAppend {
	private sealed interface Phase {
		data object Idle : Phase
		data object Loading : Phase
		class Failed(val context: Any, val rows: List<ListModel>) : Phase {
			val button = ButtonFooter(R.string.try_again, Any())
		}
	}
	private val phase = MutableStateFlow<Phase>(Phase.Idle)

	val pending get() = phase.value != Phase.Idle

	fun start() { phase.value = Phase.Loading }
	fun finish() { phase.value = Phase.Idle }
	fun retry(button: ButtonFooter): Boolean {
		val failed = phase.value as? Phase.Failed ?: return false
		return button.retryToken === failed.button.retryToken && phase.compareAndSet(failed, Phase.Loading)
	}

	// Keep context changes outside retryWhen: the failed source is no longer being collected.
	@OptIn(ExperimentalCoroutinesApi::class)
	fun observe(source: Flow<List<ListModel>>, context: Flow<Any> = flowOf(Unit)): Flow<List<ListModel>> =
		context.distinctUntilChanged().flatMapLatest { key ->
			val retained = (phase.value as? Phase.Failed)?.takeIf { it.context == key }
			if (retained == null) finish()
			observePage(source, key, retained)
		}.buffer(0)

	private fun observePage(source: Flow<List<ListModel>>, key: Any, retained: Phase.Failed?) = flow {
		var last = retained?.rows.orEmpty()
		if (retained != null) awaitRetry(retained)
		emitAll(source.combine(phase) { rows, state ->
			last = rows
			if (state == Phase.Loading) rows + LoadingFooter() else rows
		}.retryWhen { cause, _ ->
			val failed = Phase.Failed(key, last)
			if (cause !is Exception || cause is CancellationException ||
				!phase.compareAndSet(Phase.Loading, failed)
			) return@retryWhen false
			awaitRetry(failed)
			true
		})
	}

	private suspend fun FlowCollector<List<ListModel>>.awaitRetry(failed: Phase.Failed) {
		emit(failed.rows + failed.button)
		phase.first { it !== failed }
		emit(failed.rows + LoadingFooter())
	}
}
