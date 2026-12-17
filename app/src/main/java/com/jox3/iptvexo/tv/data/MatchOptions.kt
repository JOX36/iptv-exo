package com.jox3.iptvexo.tv.data

import android.content.Context
import com.jox3.iptvexo.tv.player.Failover
import com.jox3.iptvexo.tv.player.Stability

// Expresiones compiladas una sola vez (antes se compilaban en cada llamada: gastaban memoria en el TV box)
private val RX_MATCHOPTIONS_1 = Regex("\\s*\\(.*\\)")

/**
 * Opciones de canal de un partido, las mismas en el celular y en el TV box:
 * primero las de tu servidor (la guía lo confirma → programación de Colombia → otros países,
 * y entre iguales la más estable), y luego el mismo canal en tus otros servidores.
 * La primera de tu servidor es la "Recomendada".
 */
object MatchOptions {

    class Option(
        val channel: Channel,
        val server: String,
        val letter: String,
        val quality: String,
        val why: String,
        val confirmed: Boolean,
        val mine: Boolean,
    )

    private fun whyRank(w: String) = when {
        w.startsWith("La guía") -> 0
        w.endsWith("Colombia") -> 1
        w.startsWith("Programación") -> 2
        else -> 3
    }

    /** Tus servidores, con el actual siempre incluido. */
    fun accounts(ctx: Context, me: Account): List<Account> {
        val shown = runCatching { AccountStore(ctx).shown() }.getOrDefault(emptyList())
        return if (shown.none { it.key == me.key }) listOf(me) + shown else shown
    }

    /** Opciones de tu servidor, ordenadas (la primera es la Recomendada). */
    fun mine(ctx: Context, f: Matches.Found?, all: List<Account>, me: Account): List<Option> =
        f?.channels.orEmpty().map { c ->
            Option(c, ServerHub.name(all, me), ServerHub.letter(all, me), ServerHub.tagOf(c.name),
                f!!.why[c.id] ?: if (f.sure) "Programación de TV" else "Suele pasar esta liga", c.id in f.confirmed, true)
        }.sortedWith(compareBy<Option>({ if (it.confirmed) 0 else 1 }, { whyRank(it.why) })
            .thenByDescending { runCatching { Stability.score(ctx, me, it.channel.id, it.channel.name) }.getOrDefault(60) })

    /** El mismo canal en tus otros servidores (por si el tuyo falla). [onProgress] recibe lo que va encontrando. */
    suspend fun others(
        ctx: Context, repo: TvRepo, mine: List<Option>, all: List<Account>, me: Account,
        onProgress: (List<Option>) -> Unit = {},
    ): List<Option> {
        if (mine.isEmpty() || all.size < 2) return emptyList()
        val skip = mine.map { me.key + "|" + it.channel.id }.toMutableSet()
        val out = ArrayList<Option>()
        for (o in mine.take(3)) {
            val alts = runCatching { Failover.candidates(ctx, repo, o.channel, skip) }.getOrDefault(emptyList())
                .filter { it.account.key != me.key }.take(3)
            for (a in alts) {
                skip += a.key
                out += Option(Failover.externalChannel(a, o.channel.logo, o.channel.categoryId), ServerHub.name(all, a.account),
                    ServerHub.letter(all, a.account), a.tag, "Mismo canal (${o.channel.name})", o.confirmed, false)
            }
            onProgress(out.toList())
            if (out.size >= 8) break
        }
        return out.toList()
    }

    /** Nombre del canal para buscarlo: sin lo que va entre paréntesis. */
    fun searchName(n: String) = n.replace(RX_MATCHOPTIONS_1, "").trim()
}
