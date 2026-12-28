package org.koitharu.kotatsu.favourites.ui.list

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingFooter

/** Preserve the last visible rows while the same query is resubscribed after an explicit retry. */
internal class PageAppend {
	private enum class Phase { IDLE, LOADING, FAILED }
	private val phase = MutableStateFlow(Phase.IDLE)

	val pending get() = phase.value != Phase.IDLE

	fun start() { phase.value = Phase.LOADING }
	fun finish() { phase.value = Phase.IDLE }
	fun retry() { phase.compareAndSet(Phase.FAILED, Phase.LOADING) }

	fun observe(source: Flow<List<ListModel>>): Flow<List<ListModel>> = flow {
		var last = emptyList<ListModel>()
		emitAll(source.combine(phase) { rows, state ->
			last = rows
			if (state == Phase.LOADING) rows + LoadingFooter() else rows
		}.retryWhen { cause, _ ->
			if (cause !is Exception || !phase.compareAndSet(Phase.LOADING, Phase.FAILED)) return@retryWhen false
			emit(last + ButtonFooter(R.string.try_again))
			phase.first { it != Phase.FAILED }
			emit(last + LoadingFooter())
			true
		})
	}
}
