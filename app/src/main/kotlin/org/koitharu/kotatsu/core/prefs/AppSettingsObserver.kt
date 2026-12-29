package org.koitharu.kotatsu.core.prefs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

fun <T> AppSettings.observeAsFlow(key: String, valueProducer: AppSettings.() -> T) =
	observeValue(key) { valueProducer() }

fun <T> AppSettings.observeAsStateFlow(
	scope: CoroutineScope,
	key: String,
	valueProducer: AppSettings.() -> T,
): StateFlow<T> = observeAsFlow(key, valueProducer).stateIn(scope, SharingStarted.Eagerly, valueProducer())
