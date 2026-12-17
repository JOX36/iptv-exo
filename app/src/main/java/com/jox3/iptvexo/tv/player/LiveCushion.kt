package com.jox3.iptvexo.tv.player

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * Colchón que se adapta a cada canal.
 *
 * Lo que mostraron las mediciones: los canales casi siempre ARRANCAN, el problema es que se
 * PEGAN mientras se ven (en el servidor principal, ~3 pegadas por vez que se abre un canal,
 * y en algunos canales más de 10). Un canal en vivo llega al ritmo real: si después de una
 * pegada se sigue con solo 3 s guardados, el siguiente bache vuelve a pegarlo, una y otra vez.
 *
 * Por eso: cada vez que se pega, se espera a juntar MÁS segundos antes de seguir (3 → 6 → 12 s).
 * Tarda un poco más esa vez, pero después aguanta los baches sin cortarse. Y los canales que
 * en otras ocasiones se pegaron mucho arrancan desde el principio con más colchón.
 */
@UnstableApi
class LiveCushion(private val d: DefaultLoadControl) : LoadControl {
    @Volatile private var startMs = 1_500L
    @Volatile private var rebufferMs = 3_000L

    /** Segundos que se guardan después de una pegada (para mostrarlo en pantalla). */
    val cushionSec get() = (rebufferMs / 1000).toInt()

    /**
     * Nuevo canal o nueva señal: el colchón según lo que pasó antes con ella.
     * [provenGood]: arrancó bien varias veces y casi nunca se pega → arranca con 1 s (cambio de canal más rápido).
     */
    fun reset(stallsPerStart: Float, provenGood: Boolean = false) {
        when {
            stallsPerStart >= 3f -> { startMs = 4_000; rebufferMs = 8_000 }
            stallsPerStart >= 1f -> { startMs = 2_500; rebufferMs = 5_000 }
            provenGood && stallsPerStart < 0.25f -> { startMs = 1_000; rebufferMs = 3_000 }
            else -> { startMs = 1_500; rebufferMs = 3_000 }
        }
    }

    /** Se pegó: la próxima vez se junta el doble antes de seguir (hasta 12 s). */
    fun stalled() { rebufferMs = (rebufferMs * 2).coerceAtMost(12_000) }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val need = (if (parameters.rebuffering) rebufferMs else startMs) * 1000
        // En listas HLS en vivo no se puede guardar más de lo que hay hasta el borde en vivo
        val cap = if (parameters.targetLiveOffsetUs != C.TIME_UNSET)
            (parameters.targetLiveOffsetUs - 1_000_000).coerceAtLeast(1_000_000) else Long.MAX_VALUE
        return parameters.bufferedDurationUs >= minOf(need, cap) ||
            // Por si el colchón ya está lleno (por tamaño) antes de juntar esos segundos
            (parameters.bufferedDurationUs > 1_000_000 && !d.shouldContinueLoading(parameters))
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters) = d.shouldContinueLoading(parameters)
    override fun onPrepared(playerId: PlayerId) = d.onPrepared(playerId)
    override fun onTracksSelected(parameters: LoadControl.Parameters, trackGroups: TrackGroupArray, trackSelections: Array<out ExoTrackSelection?>) =
        d.onTracksSelected(parameters, trackGroups, trackSelections)
    override fun onStopped(playerId: PlayerId) = d.onStopped(playerId)
    override fun onReleased(playerId: PlayerId) = d.onReleased(playerId)
    override fun getAllocator(): Allocator = d.allocator
    override fun getBackBufferDurationUs(playerId: PlayerId) = d.getBackBufferDurationUs(playerId)
    override fun retainBackBufferFromKeyframe(playerId: PlayerId) = d.retainBackBufferFromKeyframe(playerId)
}
