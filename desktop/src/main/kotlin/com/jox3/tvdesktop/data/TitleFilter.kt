package com.jox3.tvdesktop.data

import java.text.Normalizer
import java.util.Locale

/** Filtro de títulos dentro de una categoría (igual que Android): sin tildes ni mayúsculas, y cada palabra en cualquier orden. */
object TitleFilter {
    private val MARKS = Regex("\\p{Mn}+")
    private val NON = Regex("[^a-z0-9ñ ]+")

    fun fold(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT).replace("ñ", "\u0001"), Normalizer.Form.NFD).replace(MARKS, "")
            .replace("\u0001", "ñ").replace(NON, " ").replace(Regex(" +"), " ").trim()

    /** "naruto ship" encuentra "Naruto Shippuden"; "simpson" encuentra "Los Simpson". */
    fun matches(title: String, query: String): Boolean {
        val words = fold(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val t = fold(title)
        return words.all { it in t }
    }
}
