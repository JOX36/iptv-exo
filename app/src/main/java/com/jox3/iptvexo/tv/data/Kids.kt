package com.jox3.iptvexo.tv.data

/**
 * Perfil infantil: solo se ven las categorías pensadas para niños (infantil, dibujos,
 * Disney, Cartoon, Nick…) y nunca las de adultos. Tampoco busca en otros servidores.
 */
object Kids {
    private val KID = Regex(
        "infantil|\\bkids?\\b|niñ|\\bninos?\\b|children|\\bchild|\\bbaby|\\bbebe|animaci|animad|dibujo|cartoon|disney|pixar|" +
            "dreamworks|\\bnick|junior|\\bjr\\b|familia|family|\\btoons?\\b|boomerang|\\bclan\\b|kika|peques|chiquit"
    )

    /** El perfil en uso es infantil. */
    fun on(): Boolean = Profiles.current?.kids == true

    fun allowed(c: Category): Boolean {
        if (Adult.isAdultName(c.raw) || Adult.isAdultName(c.name)) return false
        return KID.containsMatchIn(TitleFilter.fold(c.raw)) || KID.containsMatchIn(TitleFilter.fold(c.name))
    }
}
