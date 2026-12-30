package com.android.launcher3

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Process
import androidx.core.content.edit as editSharedPrefs
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit as editDataStore
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences.BasePreferenceManager
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.widget.PendingAddWidgetInfo
import com.android.launcher3.widget.WidgetManagerHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * Manages home screen widgets and Lawnchair's settings from adb. The manifest only lets holders of
 * android.permission.DUMP (adb shell and the system) send to it.
 *
 * am broadcast -n PACKAGE/com.android.launcher3.AdbWidgetReceiver --es cmd list
 *   --es cmd add --es provider PKG/CLASS [--ei page N --ei x N --ei y N --ei w N --ei h N]
 *   --es cmd remove --ei id N
 *   --es cmd prefs                          every setting that was ever changed
 *   --es cmd set --es key K --es value V [--es type bool|int|float|string|set]
 *   --es cmd unset --es key K               back to the default
 *
 * "set" works out the type by itself, except for a PreferenceManager2 setting that was never changed.
 */
class AdbWidgetReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        resultData = try {
            when (intent.getStringExtra("cmd")) {
                "prefs" -> prefs(context)
                "set" -> setPref(context, intent)
                "unset" -> unsetPref(context, intent)
                else -> onLauncher(intent)
            }
        } catch (e: Exception) {
            "ERROR: ${e.message ?: e}"
        }
    }

    private fun onLauncher(intent: Intent): String {
        val launcher = Launcher.ACTIVITY_TRACKER.getCreatedContext<Launcher>()
            ?: error("launcher isn't running, press home first")
        check(!launcher.isWorkspaceLocked) { "launcher is busy, try again" }
        return when (val cmd = intent.getStringExtra("cmd")) {
            "list" -> list(launcher)
            "add" -> add(launcher, intent)
            "remove" -> remove(launcher, intent.getIntExtra("id", -1))
            else -> error("unknown cmd: $cmd")
        }
    }

    private fun prefs(context: Context): String {
        val old = PreferenceManager.getInstance(context).sp.all
        val new = stored(context).asMap().mapKeys { it.key.name }
        return (old.toSortedMap().map { "1 ${it.key}=${it.value}" } + new.toSortedMap().map { "2 ${it.key}=${it.value}" })
            .joinToString("\n")
    }

    private fun stored(context: Context) = runBlocking {
        PreferenceManager2.getInstance(context).preferencesDataStore.data.first()
    }

    @Suppress("UNCHECKED_CAST")
    private fun setPref(context: Context, intent: Intent): String {
        val key = intent.getStringExtra("key") ?: error("need key")
        val value = intent.getStringExtra("value") ?: error("need value")
        val manager = PreferenceManager.getInstance(context)
        val oldType = oldStoreType(manager, key)
        val type = intent.getStringExtra("type")
        if (oldType != null) {
            require(type == null || type == oldType) { "$key is a $oldType" }
            val parsed = parse(oldType, value)
            // The manager listens to this file and reloads whatever the setting affects.
            manager.sp.editSharedPrefs {
                when (parsed) {
                    is Boolean -> putBoolean(key, parsed)
                    is Int -> putInt(key, parsed)
                    is Float -> putFloat(key, parsed)
                    is String -> putString(key, parsed)
                    is Set<*> -> putStringSet(key, parsed as Set<String>)
                    else -> error("bad value")
                }
            }
            return "set $key=$parsed"
        }

        val current = stored(context).asMap().entries.firstOrNull { it.key.name == key }?.value
        val newType = current?.let(::typeOf)
        require(type == null || newType == null || type == newType) { "$key is a $newType" }
        val parsed = parse(newType ?: type ?: error("$key was never changed, need type"), value)
        editNewStore(context) {
            when (parsed) {
                is Boolean -> it.set(booleanPreferencesKey(key), parsed)
                is Int -> it.set(intPreferencesKey(key), parsed)
                is Float -> it.set(floatPreferencesKey(key), parsed)
                is String -> it.set(stringPreferencesKey(key), parsed)
                is Set<*> -> it.set(stringSetPreferencesKey(key), parsed as Set<String>)
                else -> error("bad value")
            }
        }
        return "set $key=$parsed"
    }

    private fun unsetPref(context: Context, intent: Intent): String {
        val key = intent.getStringExtra("key") ?: error("need key")
        val manager = PreferenceManager.getInstance(context)
        if (manager.sp.contains(key)) {
            manager.sp.editSharedPrefs { remove(key) }
            return "unset $key"
        }
        val stored: Preferences.Key<*> = stored(context).asMap().keys.firstOrNull { it.name == key }
            ?: error("$key isn't set")
        editNewStore(context) { it.remove(stored) }
        return "unset $key"
    }

    private fun editNewStore(
        context: Context,
        block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit,
    ) {
        val manager = PreferenceManager2.getInstance(context)
        runBlocking { manager.preferencesDataStore.editDataStore { block(it) } }
        manager.withFreshCache {
            InvariantDeviceProfile.INSTANCE.get(context).onPreferencesChanged(context)
            LawnchairLauncher.instance?.recreateIfNotScheduled()
        }
    }

    private fun oldStoreType(manager: PreferenceManager, key: String): String? =
        manager.sp.all[key]?.let(::typeOf) ?: when (manager.prefsMap[key]) {
            null -> null
            is BasePreferenceManager.BoolPref -> "bool"
            is BasePreferenceManager.IntPref -> "int"
            is BasePreferenceManager.FloatPref -> "float"
            is BasePreferenceManager.StringSetPref -> "set"
            else -> "string"
        }

    private fun typeOf(value: Any) = when (value) {
        is Boolean -> "bool"
        is Int -> "int"
        is Float -> "float"
        is String -> "string"
        is Set<*> -> "set"
        else -> error("can't change a ${value.javaClass.simpleName}")
    }

    private fun parse(type: String, value: String): Any = when (type) {
        "bool" -> value.toBooleanStrict()
        "int" -> value.toInt()
        "float" -> value.toFloat().also { require(it.isFinite()) { "bad number" } }
        "string" -> value
        "set" -> value.split(",").filter { it.isNotEmpty() }.toSet()
        else -> error("unknown type: $type")
    }

    private fun list(launcher: Launcher): String {
        val lines = mutableListOf<String>()
        val idp = launcher.deviceProfile.inv
        lines += "grid ${idp.numColumns}x${idp.numRows}, pages ${launcher.workspace.screenOrder.toConcatString()}"
        launcher.workspace.mapOverItems { info: ItemInfo?, _ ->
            if (info != null) {
                val what = if (info is LauncherAppWidgetInfo) {
                    "widget id=${info.appWidgetId} ${info.providerName?.flattenToShortString()}"
                } else {
                    "item ${info.title}"
                }
                val where = if (info.container == CONTAINER_DESKTOP) "page=${info.screenId}" else "dock"
                lines += "$where x=${info.cellX} y=${info.cellY} w=${info.spanX} h=${info.spanY} $what"
            }
            false
        }
        return lines.joinToString("\n")
    }

    private fun add(launcher: Launcher, intent: Intent): String {
        val provider = ComponentName.unflattenFromString(intent.getStringExtra("provider").orEmpty())
            ?: error("need provider as PKG/CLASS")
        val widgets = WidgetManagerHelper(launcher)
        val info = widgets.findProvider(provider, Process.myUserHandle())
            ?: error("no such widget: ${provider.flattenToShortString()}")

        val workspace = launcher.workspace
        val page = intent.getIntExtra("page", workspace.getScreenIdForPageIndex(workspace.currentPage))
        val layout = workspace.getScreenWithId(page) ?: error("no page $page")
        val item = PendingAddWidgetInfo(info, CONTAINER_DESKTOP)
        item.spanX = intent.getIntExtra("w", info.spanX)
        item.spanY = intent.getIntExtra("h", info.spanY)
        item.minSpanX = minOf(item.minSpanX, item.spanX)
        item.minSpanY = minOf(item.minSpanY, item.spanY)
        require(item.spanX in 1..layout.countX && item.spanY in 1..layout.countY) { "bad size" }

        val cell = IntArray(2)
        if (intent.hasExtra("x") || intent.hasExtra("y")) {
            cell[0] = intent.getIntExtra("x", 0)
            cell[1] = intent.getIntExtra("y", 0)
            require(
                cell[0] >= 0 && cell[1] >= 0 &&
                    cell[0] + item.spanX <= layout.countX && cell[1] + item.spanY <= layout.countY,
            ) { "doesn't fit on the grid" }
            check(layout.isRegionVacant(cell[0], cell[1], item.spanX, item.spanY)) { "something's already there" }
        } else {
            check(layout.findCellForSpan(cell, item.spanX, item.spanY)) { "no room on page $page" }
        }
        item.screenId = page
        item.cellX = cell[0]
        item.cellY = cell[1]

        val holder = launcher.appWidgetHolder
        val id = holder.allocateAppWidgetId()
        val options = item.getDefaultSizeOptions(launcher)
        if (!widgets.bindAppWidgetIdIfAllowed(id, info, options)) {
            holder.deleteAppWidgetId(id)
            error("not allowed to bind, run: appwidget grantbind --package ${launcher.packageName} --user 0")
        }
        try {
            launcher.completeAddAppWidget(id, item, null, info, false, true, null)
        } catch (e: RuntimeException) {
            // Right after the launcher comes to the front it can't make widget views yet.
            holder.deleteAppWidgetId(id)
            throw IllegalStateException("launcher wasn't ready, try again in a second", e)
        }
        val setup = if (info.configure != null) " (has a setup screen, long press it if it looks empty)" else ""
        return "added id=$id page=$page x=${cell[0]} y=${cell[1]} w=${item.spanX} h=${item.spanY}$setup"
    }

    private fun remove(launcher: Launcher, id: Int): String {
        val view = launcher.workspace.getWidgetForAppWidgetId(id) ?: error("no widget with id $id")
        launcher.removeItem(view, view.tag as ItemInfo, true, "removed from adb")
        return "removed $id"
    }
}
