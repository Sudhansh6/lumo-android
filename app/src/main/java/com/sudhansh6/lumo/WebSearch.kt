package com.sudhansh6.lumo

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/** Search's web row: the query opens as a web search in the user's default browser. Lumo itself sends nothing. */
internal object WebSearch {
    fun url(query: String): Uri = Uri.parse("https://www.google.com/search").buildUpon().appendQueryParameter("q", query.trim()).build()

    /** The default browser's name, or null when none is set (Android then shows its chooser). */
    fun browserName(context: Context): String? = runCatching {
        val info = context.packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), PackageManager.MATCH_DEFAULT_ONLY)
        info?.activityInfo?.takeIf { it.packageName != "android" }?.loadLabel(context.packageManager)?.toString()
    }.getOrNull()

    fun open(context: Context, query: String): Boolean = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, url(query)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}
