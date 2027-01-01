package com.reyisagod.rauxio.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.reyisagod.rauxio.R

/** The selectable app logos. Each has a launcher alias in the manifest. */
enum class AppLogo(private val alias: String, val title: Int, val icon: Int) {
    DEFAULT("LogoDefault", R.string.lbl_logo_default, R.mipmap.ic_launcher),
    LIGHT("LogoLight", R.string.lbl_logo_light, R.mipmap.ic_launcher_light),
    GOLD("LogoGold", R.string.lbl_logo_gold, R.mipmap.ic_launcher_gold);

    private fun component(context: Context) =
        ComponentName(context, "com.reyisagod.rauxio.$alias")

    fun apply(context: Context) {
        // Enable the new one first, so there is always a launcher entry.
        set(context, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        entries
            .filter { it != this }
            .forEach { it.set(context, PackageManager.COMPONENT_ENABLED_STATE_DISABLED) }
    }

    private fun set(context: Context, state: Int) =
        context.packageManager.setComponentEnabledSetting(
            component(context), state, PackageManager.DONT_KILL_APP)

    companion object {
        fun current(context: Context) =
            entries.firstOrNull {
                context.packageManager.getComponentEnabledSetting(it.component(context)) ==
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } ?: DEFAULT
    }
}
