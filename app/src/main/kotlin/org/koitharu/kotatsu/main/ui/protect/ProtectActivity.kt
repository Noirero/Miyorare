package org.koitharu.kotatsu.main.ui.protect

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationRequest.Biometric
import androidx.biometric.AuthenticationResult
import androidx.biometric.AuthenticationResultCallback
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
import androidx.biometric.registerForAuthenticationResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityProtectBinding
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.settings.compose.MiyorareTheme
import org.koitharu.kotatsu.settings.protect.showPinSetupDialog

@AndroidEntryPoint
class ProtectActivity :
	BaseActivity<ActivityProtectBinding>(),
	AuthenticationResultCallback {

	@Inject lateinit var protectHelper: AppProtectHelper
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var privateSecurity: PrivateFavouritesSecurityStore
	@Inject lateinit var privateSession: PrivateFavouritesSession

	private val biometricPrompt = registerForAuthenticationResult(resultCallback = this)
	private var isAutoPromptPending = true
	private var isPromptShowing = false
	private var isPrivateSetupShowing = false
	private var privatePrompt: PrivateFavouritesSession.Challenge? = null
	private var forcePrivatePin by mutableStateOf(false)

	private val isPrivateMode: Boolean
		get() = intent.getBooleanExtra(EXTRA_PRIVATE_FAVOURITES, false)

	private val openPrivateOnSuccess: Boolean
		get() = intent.getBooleanExtra(EXTRA_OPEN_PRIVATE_ON_SUCCESS, true)

	private val privateProtection: PrivateFavouritesProtection
		get() = privateSecurity.protection

	private val isPinMode: Boolean
		get() = if (isPrivateMode) {
			privateProtection == PrivateFavouritesProtection.PIN ||
				(privateProtection == PrivateFavouritesProtection.BIOMETRIC_PIN && forcePrivatePin)
		} else {
			settings.isAppPasswordSet
		}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
		if (isPrivateMode && privateSecurity.isConfigured &&
			(privateSession.Access().isValid() || privateProtection == PrivateFavouritesProtection.NONE)
		) {
			privateSession.unlock()
			finishPrivateUnlock()
			return
		}
		setContentView(ActivityProtectBinding.inflate(layoutInflater))
		viewBinding.composeView.setContent {
			MiyorareTheme {
				ProtectScreen(
					isPinMode = isPinMode,
					onVerifyPin = { pin, onResult ->
						val challenge = if (isPrivateMode) privateSession.Challenge() else null
						lifecycleScope.launch {
							val valid = withContext(Dispatchers.Default) {
								if (isPrivateMode) privateSecurity.verifyPin(pin) else settings.verifyAppPassword(pin)
							}
							if (challenge != null) {
								lifecycle.withResumed {
									if (!isFinishing && challenge.isCurrent() && isPinMode && privateSecurity.isConfigured) {
										onResult(valid)
										if (valid) unlockAndFinish()
									} else finish()
								}
								return@launch
							}
							onResult(valid)
							if (valid) unlockAndFinish()
						}
					},
					onBiometric = { startUnlockFlow() },
					onCancel = { if (isPrivateMode) finish() else finishAffinity() },
				)
			}
		}
		if (isPrivateMode) {
			preparePrivateSecurityIfNeeded()
		}
	}

	override fun onStart() {
		super.onStart()
		if (isFinishing) return
		if (!isPinMode && !isPrivateSetupShowing && isAutoPromptPending) {
			isAutoPromptPending = false
			viewBinding.root.post { startUnlockFlow() }
		}
	}

	override fun onStop() {
		super.onStop()
		if (!isPromptShowing && !isPrivateSetupShowing) isAutoPromptPending = true
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat = insets

	override fun onAuthResult(result: AuthenticationResult) {
		isPromptShowing = false
		if (isPrivateMode) {
			val challenge = privatePrompt ?: return
			privatePrompt = null
			lifecycleScope.launch {
				lifecycle.withResumed {
					if (!isFinishing && challenge.isCurrent() && privateSecurity.isConfigured) {
						handleAuthResult(result)
					} else finish()
				}
			}
			return
		}
		handleAuthResult(result)
	}

	private fun handleAuthResult(result: AuthenticationResult) {
		if (result.isSuccess()) {
			unlockAndFinish()
		} else if (
			isPrivateMode &&
			privateProtection == PrivateFavouritesProtection.BIOMETRIC_PIN &&
			privateSecurity.hasPin
		) {
			forcePrivatePin = true
		}
	}

	private fun preparePrivateSecurityIfNeeded() {
		if (privateSecurity.isConfigured) return
		when (privateProtection) {
			PrivateFavouritesProtection.PIN -> showPrivatePinSetup(PrivateFavouritesProtection.PIN)
			PrivateFavouritesProtection.BIOMETRIC_PIN -> showPrivatePinSetup(PrivateFavouritesProtection.BIOMETRIC_PIN)
			PrivateFavouritesProtection.NONE -> {
				if (isAuthenticationSupported()) {
					privateSecurity.protection = PrivateFavouritesProtection.BIOMETRIC
				} else {
					showPrivatePinSetup(PrivateFavouritesProtection.PIN)
				}
			}
			PrivateFavouritesProtection.BIOMETRIC -> {
				if (isAuthenticationSupported()) {
					privateSecurity.protection = PrivateFavouritesProtection.BIOMETRIC
				} else {
					showPrivatePinSetup(PrivateFavouritesProtection.PIN)
				}
			}
		}
	}

	private fun showPrivatePinSetup(target: PrivateFavouritesProtection) {
		if (isPrivateSetupShowing || isFinishing) return
		val challenge = privateSession.Challenge()
		isPrivateSetupShowing = true
		isAutoPromptPending = false
		viewBinding.root.post {
			if (isFinishing || isDestroyed) return@post
			if (privateSecurity.isConfigured || !challenge.isCurrent()) {
				finish()
				return@post
			}
			showPinSetupDialog(
				activity = this,
				onPinConfirmed = { pin ->
					isPrivateSetupShowing = false
					val saved = privateSecurity.setupPin(target, pin) {
						!isFinishing && lifecycle.currentState == Lifecycle.State.RESUMED && challenge.isCurrent()
					}
					if (saved) unlockAndFinish() else finish()
				},
				onCancel = {
					isPrivateSetupShowing = false
					finish()
				},
			)
		}
	}

	private fun unlockAndFinish() {
		if (isPrivateMode) {
			privateSession.unlock()
			finishPrivateUnlock()
			return
		}
		protectHelper.unlock()
		@Suppress("DEPRECATION")
		overridePendingTransition(0, 0)
		finish()
	}

	private fun finishPrivateUnlock() {
		if (openPrivateOnSuccess) {
			startActivity(
				Intent(this, FavouritesActivity::class.java)
					.putExtra(EXTRA_FAVOURITE_SPACE, FavouriteSpace.PRIVATE.dbValue),
			)
		} else {
			setResult(Activity.RESULT_OK)
		}
		@Suppress("DEPRECATION")
		overridePendingTransition(0, 0)
		finish()
	}

	private fun isAuthenticationSupported(): Boolean =
		BiometricManager.from(this).canAuthenticate(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) == BIOMETRIC_SUCCESS

	private fun startUnlockFlow(): Boolean {
		if (isPrivateMode && (isFinishing || isDestroyed || isPrivateSetupShowing || isPromptShowing || isPinMode)) return false
		if (!isAuthenticationSupported()) {
			if (isPrivateMode) {
				if (privateProtection == PrivateFavouritesProtection.BIOMETRIC_PIN && privateSecurity.hasPin) {
					forcePrivatePin = true
					return false
				}
				// Losing device authentication must not turn an existing lock into first-time setup.
				if (privateSecurity.isConfigured) {
					Toast.makeText(this, R.string.private_favourites_security_unavailable, Toast.LENGTH_LONG).show()
					finish()
				} else showPrivatePinSetup(PrivateFavouritesProtection.PIN)
				return false
			}
			finishAffinity()
			return false
		}
		val request = AuthenticationRequest.biometricRequest(
			getString(R.string.app_name),
			Biometric.Fallback.DeviceCredential,
		) {
			setMinStrength(Biometric.Strength.Class2)
			setIsConfirmationRequired(false)
		}
		if (isPrivateMode) {
			if (privateProtection != PrivateFavouritesProtection.BIOMETRIC &&
				privateProtection != PrivateFavouritesProtection.BIOMETRIC_PIN
			) return false
			privatePrompt = privateSession.Challenge()
		}
		isPromptShowing = true
		biometricPrompt.launch(request)
		return true
	}

	companion object {
		const val EXTRA_PRIVATE_FAVOURITES = "private_favourites_unlock"
		const val EXTRA_OPEN_PRIVATE_ON_SUCCESS = "open_private_on_success"
	}
}
