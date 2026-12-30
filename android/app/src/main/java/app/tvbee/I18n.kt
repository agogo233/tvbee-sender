package app.tvbee

import androidx.annotation.StringRes

/** Concise string-resource lookup that also degrades safely under plain JVM unit tests. */
fun s(@StringRes id: Int): String =
    if (TVBeeApp.isReady) TVBeeApp.instance.getString(id) else ""

fun s(@StringRes id: Int, vararg args: Any): String =
    if (TVBeeApp.isReady) TVBeeApp.instance.getString(id, *args) else ""
