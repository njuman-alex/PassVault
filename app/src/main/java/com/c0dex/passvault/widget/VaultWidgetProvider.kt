package com.c0dex.passvault.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.c0dex.passvault.MainActivity
import com.c0dex.passvault.R

/**
 * D-042: виджет = две кнопки-ярлыка. Секретов не показывает и не хранит:
 * состояние сессии виджету недоступно (он живёт в процессе лаунчера),
 * решение «лок-скрин или список» принимает MainActivity по гейту D-004.
 */
class VaultWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { id ->
            val views = RemoteViews(context.packageName, R.layout.widget_vault)
            views.setOnClickPendingIntent(R.id.widget_btn_open, launch(context, quickAdd = false, requestCode = 1001))
            views.setOnClickPendingIntent(R.id.widget_btn_add, launch(context, quickAdd = true, requestCode = 1002))
            manager.updateAppWidget(id, views)
        }
    }

    /**
     * Явный intent без ACTION_MAIN/CATEGORY_LAUNCHER: иначе система трактует запуск
     * как «поднять таск» и onNewIntent не долетит. SINGLE_TOP + launchMode=singleTop
     * гарантируют доставку extras и при живом приложении.
     * Разные requestCode + разные extras — иначе PendingIntent склеится в один.
     */
    private fun launch(context: Context, quickAdd: Boolean, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_QUICK_ADD, quickAdd)
        }
        return PendingIntent.getActivity(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}