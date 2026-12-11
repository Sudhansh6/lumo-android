package com.sudhansh6.lumo

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews

/** A static debug-only widget to test hosting, with no app action or permission. */
class NeutralWidgetFixture : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { id ->
            manager.updateAppWidget(id, RemoteViews(context.packageName, R.layout.neutral_widget_fixture))
        }
    }
}
