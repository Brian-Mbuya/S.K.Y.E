package com.jarvis.app.launcher

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jarvis.app.places.SharePlaceActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the phone's own package manager says about Jarvis: that he can be chosen as the home
 * app, and that a place shared from Google Maps reaches him. A manifest typo passes every JVM
 * test and fails only here.
 */
@RunWith(AndroidJUnit4::class)
class DeviceWiringTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun resolves(intent: Intent, activity: Class<*>): Boolean =
        context.packageManager.queryIntentActivities(intent.setPackage(context.packageName), 0).any { it.activityInfo.name == activity.name }

    @Test
    fun jarvisCanBeTheHomeApp() {
        assertTrue(resolves(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), LauncherActivity::class.java))
    }

    @Test
    fun aPlaceSharedFromMapsReachesJarvis() {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://maps.app.goo.gl/abc")
        assertTrue(resolves(share, SharePlaceActivity::class.java))
    }
}
