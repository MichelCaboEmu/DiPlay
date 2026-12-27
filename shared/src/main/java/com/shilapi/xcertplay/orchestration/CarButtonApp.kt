// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.orchestration

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * The installed app that the car icon in CarPlay opens. CarPlay accepts one car icon per head unit,
 * so the app takes the place of the home screen; [asksFirst] keeps both one tap away. Without a
 * saved app the icon opens the home screen, as before.
 */
object CarButtonApp {
    private const val PREFS = "car_button_app"
    private const val KEY_COMPONENT = "component"
    private const val KEY_ASK = "ask"

    fun load(context: Context): ComponentName? =
        prefs(context).getString(KEY_COMPONENT, null)?.let(ComponentName::unflattenFromString)

    fun save(context: Context, component: ComponentName?) {
        prefs(context).edit().putString(KEY_COMPONENT, component?.flattenToString()).apply()
    }

    fun asksFirst(context: Context): Boolean = prefs(context).getBoolean(KEY_ASK, false)

    fun saveAsksFirst(context: Context, asks: Boolean) {
        prefs(context).edit().putBoolean(KEY_ASK, asks).apply()
    }

    /** What a launcher sends when its icon is tapped, so a running app comes back where it was. */
    fun launchIntent(component: ComponentName): Intent =
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    fun homeIntent(): Intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Opens the saved app, or the home screen when there is none or it was uninstalled or refuses to open. */
    fun open(context: Context, log: (String) -> Unit) {
        val app = load(context)
        if (app != null) {
            val opened = runCatching { context.startActivity(launchIntent(app)) }
                .onFailure { log("Car button app could not open: ${it.javaClass.simpleName}") }
            if (opened.isSuccess) return
        }
        openHome(context, log)
    }

    fun openHome(context: Context, log: (String) -> Unit) {
        runCatching { context.startActivity(homeIntent()) }
            .onFailure { log("Car home screen could not open: ${it.javaClass.simpleName}") }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
