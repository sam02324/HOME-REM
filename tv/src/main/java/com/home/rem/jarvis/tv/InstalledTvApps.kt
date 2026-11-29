package com.home.rem.jarvis.tv

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import com.home.rem.jarvis.bridge.TvAppEntry

internal class InstalledTvApps(private val context: Context) {
    private data class App(val entry: TvAppEntry, val launch: Intent)

    fun list(): List<TvAppEntry> = available().values.map { it.entry }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    fun launch(packageName: String): String? {
        if (Build.VERSION.SDK_INT >= 29 && !TvSetupState.visible) {
            return "Open Jarvis TV Companion on the TV first. This Android version restricts background app launches."
        }
        val app = available()[packageName] ?: return "That app no longer has a launch icon on this TV. Refresh the app list."
        return runCatching { context.startActivity(app.launch) }
            .fold({ null }, { "The TV couldn’t open ${app.entry.name}." })
    }

    @Suppress("DEPRECATION")
    private fun available(): Map<String, App> = buildMap {
        val pm = context.packageManager
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val query = Intent(Intent.ACTION_MAIN).addCategory(category)
            for (match in pm.queryIntentActivities(query, 0)) {
                val info = match.activityInfo ?: continue
                val pkg = info.packageName
                if (pkg == context.packageName || pkg in this || !info.enabled || !info.exported) continue
                val label = match.loadLabel(pm).toString().trim().ifBlank { pkg }
                val launch = Intent(query).setComponent(ComponentName(pkg, info.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                put(pkg, App(TvAppEntry(label, pkg), launch))
            }
        }
    }
}
