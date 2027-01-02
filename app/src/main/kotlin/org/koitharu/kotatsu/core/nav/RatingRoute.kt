package org.koitharu.kotatsu.core.nav

import android.content.Intent
import android.os.Binder
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

/** Navigation defaults and extras sent by external callers cannot authorize personal rating access. */
internal object RatingRoute {
	private const val KEY = "personal_rating_route"
	private val proofs = FavouriteSpace.entries.associateWith { Binder() }

	fun attach(intent: Intent, space: FavouriteSpace?): Intent {
		if (space == null) return intent
		return intent.putExtras(Bundle().apply { setProof(this, space) })
	}

	fun setProof(arguments: Bundle, space: FavouriteSpace) {
		arguments.putBinder(KEY, proofs.getValue(space))
	}

	fun read(state: SavedStateHandle): FavouriteSpace? {
		val proof = state.get<Any>(KEY) ?: return null
		return resolve(proof)
	}

	internal fun write(state: SavedStateHandle, space: FavouriteSpace) {
		state[KEY] = proofs.getValue(space)
	}

	fun read(intent: Intent): FavouriteSpace? = resolve(intent.extras?.getBinder(KEY))

	fun read(arguments: Bundle?): FavouriteSpace? = resolve(arguments?.getBinder(KEY))

	private fun resolve(proof: Any?): FavouriteSpace? {
		return proofs.entries.firstOrNull { it.value === proof }?.key
	}
}
