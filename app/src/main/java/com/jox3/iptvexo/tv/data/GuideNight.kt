package com.jox3.iptvexo.tv.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Guía nocturna: de madrugada (≈ 4 a. m.), con la app cerrada, se baja la guía del día y se
 * deja lista en la base del equipo. Al encender la TV, la guía ya está completa y al día.
 * También deja listos los partidos de hoy.
 */
class GuideNightWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val codes = ExternalEpg.savedCodes(ctx)
        if (codes.isEmpty()) return Result.success()   // aún no se ha usado la guía en este equipo
        EpgDb.init(ctx)
        // Que no tarde para siempre: máximo 25 minutos
        val done = withTimeoutOrNull(25 * 60_000L) {
            suspendCancellableCoroutine<Unit> { cont ->
                ExternalEpg.ensure(ctx, codes, { if (cont.isActive) cont.resume(Unit) }, force = true)
            }
        }
        runCatching { Matches.warm() }
        return if (done != null) Result.success() else Result.retry()
    }
}

object GuideNight {
    private const val NAME = "guia-nocturna"

    /** Programa la guía nocturna (una vez al día, con internet). Llamarlo de nuevo no la duplica. */
    fun schedule(ctx: Context) = runCatching {
        val now = Calendar.getInstance()
        val next = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 4); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (!after(now)) add(Calendar.DAY_OF_MONTH, 1)
        }
        val req = PeriodicWorkRequestBuilder<GuideNightWorker>(24, TimeUnit.HOURS, 2, TimeUnit.HOURS)
            .setInitialDelay(next.timeInMillis - now.timeInMillis, TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
    }
}
