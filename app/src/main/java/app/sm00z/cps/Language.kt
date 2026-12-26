// SPDX-License-Identifier: MIT
// Copyright (c) 2026 The sm00Z Authors
// The app's language: the phone's, or one chosen on the More page. It has the languages whose pages are in the APK
// (site/<language>/phone/), and English. Android's own dialogs, messages and the notification follow it too (say()).
package app.sm00z.cps

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import java.io.IOException
import java.util.Locale

// chosen: "" for the phone's. phone: its languages, the first one first. The answer is one of have, or English
fun pickLanguage(chosen: String, phone: List<String>, have: Set<String>): String {
    if (chosen == "en" || chosen in have) return chosen
    return phone.map { if (it == "tl") "fil" else it }.firstOrNull { it == "en" || it in have } ?: "en"	// (tl: an older name of Filipino)
}

object Language {
    private const val CHOSEN = "chosen"
    private var have: Set<String>? = null

    private fun kept(context: Context) = context.getSharedPreferences("language", Context.MODE_PRIVATE)

    @Synchronized private fun have(context: Context): Set<String> = have ?: context.assets.let { a ->
        a.list("site").orEmpty().filter { try { a.open("site/$it/phone/index.html").close(); true } catch (_: IOException) { false } }.toSet()
    }.also { have = it }

    // The phone's own languages, whatever the app shows
    private fun phone() = Resources.getSystem().configuration.locales.let { l -> (0 until l.size()).map { l[it].language } }

    fun chosen(context: Context) = kept(context).getString(CHOSEN, "") ?: ""
    fun ofPhone(context: Context) = pickLanguage("", phone(), have(context))
    fun now(context: Context) = pickLanguage(chosen(context), phone(), have(context))

    fun choose(context: Context, code: String) {
        if (code.isEmpty() || code == "en" || code in have(context)) kept(context).edit().putString(CHOSEN, code).apply()
    }
}

// One of the app's own texts (values-*/strings.xml) in its language. Serbian is in Latin script
fun Context.say(id: Int): String {
    val code = Language.now(this)
    val of = Configuration(resources.configuration).apply { setLocale(Locale.forLanguageTag(if (code == "sr") "sr-Latn" else code)) }
    return createConfigurationContext(of).getString(id)
}
