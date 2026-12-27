// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.CarButtonApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], qualifiers = "en", manifest = Config.NONE)
class CarButtonAppTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val radio = ComponentName("com.example.radio", "com.example.radio.Main")

    @After fun reset() {
        CarButtonApp.save(context, null)
        CarButtonApp.saveAsksFirst(context, false)
        CarButtonApp.saveReplaces(context, true)
        CarButtonApp.saveOpensSpotify(context, false)
        AirPlayPersistence.clearCustomAirPlayIcon(context)
        AirPlayPersistence.saveOemLabel(context, AirPlayPersistence.DEFAULT_OEM_LABEL)
    }

    private fun install(component: ComponentName, label: String, category: String? = Intent.CATEGORY_LAUNCHER) {
        val activity = ActivityInfo().apply {
            packageName = component.packageName
            name = component.className
            nonLocalizedLabel = label
            exported = true
            applicationInfo = ApplicationInfo().apply { packageName = component.packageName }
        }
        shadowOf(context.packageManager).apply {
            addOrUpdateActivity(activity)
            if (category != null) addIntentFilterForActivity(component,
                IntentFilter(Intent.ACTION_MAIN).apply { addCategory(category); addCategory(Intent.CATEGORY_DEFAULT) })
        }
    }

    private fun picker(activity: DiPlayActivity, index: Int) {
        DiPlayActivity::class.java.getDeclaredMethod("showCarButtonAppPicker", List::class.java)
            .apply { isAccessible = true }.invoke(activity, CarButtonApps.installed(context))
        val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        // The dialog lays its rows out on a real screen; a row that fails there closes DiPlay.
        val labels = (0 until dialog.listView.adapter.count).map {
            (dialog.listView.adapter.getView(it, null, dialog.listView) as android.widget.TextView).text.toString()
        }
        assertEquals(listOf(context.getString(R.string.settings_car_button_app_home)) +
            CarButtonApps.installed(context).map { it.label }, labels)
        dialog.listView.performItemClick(null, index, index.toLong())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun home() = Robolectric.buildActivity(DiPlayActivity::class.java).get()
        .apply { setTheme(android.R.style.Theme_Material_NoActionBar) }

    @Test fun listsAppsHomeScreensAndTheVehicleSettingsByName() {
        install(radio, "radio")
        install(ComponentName("com.example.home", "com.example.home.Main"), "Alpha home", Intent.CATEGORY_HOME)
        install(ComponentName("com.xyauto.Settings", "com.xyauto.Settings.MainActivity"), "Settings", null)
        assertEquals(listOf("Alpha home", "radio", "Settings"), CarButtonApps.installed(context).map { it.label })
    }

    @Test fun choosingAnAppGivesTheButtonItsNameAndIconAndHomeRestoresTheBadge() {
        install(radio, "Radio")
        val activity = home()
        picker(activity, 1)
        assertEquals(radio, CarButtonApp.load(context))
        assertEquals("Radio", AirPlayPersistence.loadOemLabel(context))
        assertNotNull(AirPlayPersistence.loadCustomAirPlayIconFile(context))
        picker(activity, 0)
        assertNull(CarButtonApp.load(context))
        assertEquals(AirPlayPersistence.DEFAULT_OEM_LABEL, AirPlayPersistence.loadOemLabel(context))
        assertNull(AirPlayPersistence.loadCustomAirPlayIconFile(context))
    }

    @Test fun aTapOpensTheAppAndWithoutOneTheHomeScreen() {
        install(radio, "Radio")
        shadowOf(context).checkActivities(true)
        install(ComponentName("com.example.home", "com.example.home.Main"), "Home", Intent.CATEGORY_HOME)
        CarButtonApp.open(context) {}
        assertTrue(shadowOf(context).nextStartedActivity.hasCategory(Intent.CATEGORY_HOME))
        CarButtonApp.save(context, radio)
        CarButtonApp.open(context) {}
        assertEquals(radio, shadowOf(context).nextStartedActivity.component)
        // Uninstalled since: the button must still leave CarPlay.
        CarButtonApp.save(context, ComponentName("com.example.gone", "com.example.gone.Main"))
        CarButtonApp.open(context) {}
        assertTrue(shadowOf(context).nextStartedActivity.hasCategory(Intent.CATEGORY_HOME))
    }

    @Test fun eachUseOfTheIconSwitchesOffByItself() {
        CarButtonApp.save(context, radio)
        assertEquals(radio, CarButtonApp.load(context))
        CarButtonApp.saveReplaces(context, false)
        assertNull(CarButtonApp.load(context))
        assertEquals("the choice is kept", radio, CarButtonApp.chosen(context))
        CarButtonApp.saveReplaces(context, true)
        CarButtonApp.saveOpensSpotify(context, true)
        assertNull("the icon has one use", CarButtonApp.load(context))
        CarButtonApp.saveOpensSpotify(context, false)
        assertEquals(radio, CarButtonApp.load(context))
    }

    @Test fun theChoiceOffersTheAppAndTheHomeScreen() {
        install(radio, "Radio")
        CarButtonApp.save(context, radio)
        val activity = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
            .apply { setTheme(android.R.style.Theme_Material_NoActionBar) }
        CarPlayHostActivity::class.java.getDeclaredMethod("showCarButtonChoice")
            .apply { isAccessible = true }.invoke(activity)
        val dialog: AlertDialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
        assertEquals("Radio", dialog.listView.adapter.getItem(0))
        assertEquals(activity.getString(R.string.settings_car_button_app_home), dialog.listView.adapter.getItem(1))
        dialog.listView.performItemClick(null, 1, 1)
        assertTrue(shadowOf(activity).nextStartedActivity.hasCategory(Intent.CATEGORY_HOME))
    }

    @Test @Config(sdk = [33]) @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theIconIsAnOpaqueSquare() {
        val round = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.RED) }
        val bytes = CarButtonApps.carPlayIcon(round)
        val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(AirPlayIconSizing.MAX_PIXELS, image.width)
        assertEquals(image.width, image.height)
        assertEquals(Color.WHITE, image.getPixel(0, 0))
        assertEquals(Color.RED, image.getPixel(image.width / 2, image.height / 2))
        // A white drawing would vanish on white.
        round.setColor(Color.WHITE)
        val white = CarButtonApps.carPlayIcon(round)
        assertTrue(Color.red(BitmapFactory.decodeByteArray(white, 0, white.size).getPixel(0, 0)) < 64)
        val square = CarButtonApps.carPlayIcon(ColorDrawable(Color.BLUE))
        assertEquals(Color.BLUE, BitmapFactory.decodeByteArray(square, 0, square.size).getPixel(0, 0))
    }
}
