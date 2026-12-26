package org.koitharu.kotatsu.sync.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserDriveAuthCallbackRoutingTest {
	@Test
	fun retiredDriveCallbackHasNoHandlerInThisApp() {
		val context = ApplicationProvider.getApplicationContext<Context>()
		val intent = Intent(Intent.ACTION_VIEW, Uri.parse("miyorare://google-drive-auth")).apply {
			setPackage(context.packageName)
			addCategory(Intent.CATEGORY_DEFAULT)
			addCategory(Intent.CATEGORY_BROWSABLE)
		}
		assertTrue(context.packageManager.queryIntentActivities(intent, 0).isEmpty())
	}
}
