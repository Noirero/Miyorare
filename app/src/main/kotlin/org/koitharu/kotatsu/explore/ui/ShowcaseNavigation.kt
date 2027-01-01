package org.koitharu.kotatsu.explore.ui

import android.os.Bundle
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import org.koitharu.kotatsu.explore.domain.Showcase
import org.koitharu.kotatsu.explore.domain.ShowcaseGenre

/** Fragment-owned navigation. Only the committed page and small scroll anchors survive recreation. */
internal class ShowcaseNavigation(saved: Bundle? = null) {
	var opened = saved?.getBoolean("opened") == true
		private set
	var returnHintShown = saved?.getBoolean("hint") == true
	var genre by mutableStateOf(ShowcaseGenre.entries.find { it.name == saved?.getString("genre") })
		private set
	var expanded by mutableStateOf(saved?.getString("expanded"))
		private set
	private val positions = saved?.getBundle("positions") ?: Bundle()
	private val readers = mutableMapOf<String, () -> Bundle>()

	fun save(): Bundle = Bundle().apply {
		putBoolean("opened", opened)
		putBoolean("hint", returnHintShown)
		putString("genre", genre?.name)
		putString("expanded", expanded)
		putBundle("positions", Bundle(positions).also { copy ->
			if (opened) readers.forEach { (slot, read) -> copy.putBundle(slot, read()) }
		})
	}

	fun commit(show: Boolean) {
		if (opened && !show) {
			// Capture before the off-screen composition is disposed. A cancelled preview owns no anchors.
			readers.forEach { (slot, read) -> positions.putBundle(slot, read()) }
		}
		opened = show
	}

	fun select(value: ShowcaseGenre?) {
		genre = value
		expanded = null
	}

	fun expand(row: String) {
		expanded = row
	}

	fun back(): Boolean {
		when {
			expanded != null -> expanded = null
			genre != null -> select(null)
			else -> return false
		}
		return true
	}

	/** Ignore temporary privacy/loading gaps. Only fresh, eligible rows can invalidate a selection. */
	fun reconcile(data: Showcase) {
		val selected = genre
		if (data.top.isEmpty() || (selected != null && data.groups[selected].isNullOrEmpty())) {
			select(null)
			return
		}
		val row = expanded ?: return
		val present = if (row == TASTE) {
			if (selected == null) data.taste.isNotEmpty() else {
				val ids = data.tasteGroups[selected].orEmpty().mapTo(hashSetOf()) { it.id }
				data.taste.any { it.id in ids }
			}
		} else {
			data.groups.any { (key, books) -> key.name == row && books.isNotEmpty() }
		}
		if (!present) expanded = null
	}

	// Read the outgoing state before Compose disposes it when an updated list arrives.
	fun position(slot: String, keys: List<String>): Pair<Int, Int> {
		val saved = readers[slot]?.invoke() ?: positions.getBundle(slot) ?: return 0 to 0
		val index = sequenceOf("anchor", "next", "previous")
			.mapNotNull { saved.getString(it) }
			.map { keys.indexOf(it) }
			.firstOrNull { it >= 0 }
			?: saved.getInt("index").coerceIn(0, keys.lastIndex.coerceAtLeast(0))
		return index to saved.getInt("offset")
	}

	@Composable
	fun track(slot: String, keys: List<String>, state: Any, read: () -> Pair<Int, Int>) {
		val currentKeys by rememberUpdatedState(keys)
		DisposableEffect(slot, state) {
			val reader = {
				val (index, offset) = read()
				val keys = currentKeys
				Bundle().apply {
					putInt("index", index)
					putInt("offset", offset)
					putString("anchor", keys.getOrNull(index))
					putString("next", keys.getOrNull(index + 1))
					putString("previous", keys.getOrNull(index - 1))
				}
			}
			readers[slot] = reader
			onDispose {
				if (readers[slot] === reader) {
					if (opened) positions.putBundle(slot, reader())
					readers.remove(slot)
				}
			}
		}
	}

	@Composable
	fun listState(slot: String, keys: List<String>): LazyListState {
		val state = remember(slot, keys) {
			val (index, offset) = position(slot, keys)
			LazyListState(index, offset)
		}
		track(slot, keys, state) { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
		return state
	}

	companion object {
		const val TASTE = "taste"
	}
}
