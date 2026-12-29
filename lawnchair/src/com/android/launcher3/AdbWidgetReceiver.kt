package com.android.launcher3

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Process
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.widget.PendingAddWidgetInfo
import com.android.launcher3.widget.WidgetManagerHelper

/**
 * Lists, adds and removes home screen widgets from adb. The manifest only lets holders of
 * android.permission.DUMP (adb shell and the system) send to it.
 *
 * am broadcast -n PACKAGE/com.android.launcher3.AdbWidgetReceiver --es cmd list
 *   --es cmd add --es provider PKG/CLASS [--ei page N --ei x N --ei y N --ei w N --ei h N]
 *   --es cmd remove --ei id N
 */
class AdbWidgetReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        resultData = try {
            val launcher = Launcher.ACTIVITY_TRACKER.getCreatedContext<Launcher>()
                ?: error("launcher isn't running, press home first")
            check(!launcher.isWorkspaceLocked) { "launcher is busy, try again" }
            when (val cmd = intent.getStringExtra("cmd")) {
                "list" -> list(launcher)
                "add" -> add(launcher, intent)
                "remove" -> remove(launcher, intent.getIntExtra("id", -1))
                else -> error("unknown cmd: $cmd")
            }
        } catch (e: Exception) {
            "ERROR: ${e.message ?: e}"
        }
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
        launcher.completeAddAppWidget(id, item, null, info, false, true, null)
        val setup = if (info.configure != null) " (has a setup screen, long press it if it looks empty)" else ""
        return "added id=$id page=$page x=${cell[0]} y=${cell[1]} w=${item.spanX} h=${item.spanY}$setup"
    }

    private fun remove(launcher: Launcher, id: Int): String {
        val view = launcher.workspace.getWidgetForAppWidgetId(id) ?: error("no widget with id $id")
        launcher.removeItem(view, view.tag as ItemInfo, true, "removed from adb")
        return "removed $id"
    }
}
