package com.luchor.diskalert

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo

// ---------------------------------------------------------------------------------------------
// Tiempo en ejecución (v0.0.19). Android no deja ver cuándo arrancó el proceso de otra app, así
// que se mide «sin detener desde…»: la hora en que la app pasó de detenida (FLAG_STOPPED, que solo
// pone «Forzar detención» o la instalación) a no detenida. Incluye el primer y el segundo plano.
// Se detecta: al instante con el asistente (al abrirla), con el historial de uso de Android (primer
// evento de la app desde la revisión anterior) y, de respaldo, al revisar (pantalla o cada 1 h).
// Si no se sabe cuándo arrancó (ya corría cuando empezó a medirse, o pasó mucho entre revisiones),
// queda como «al menos desde».
// ---------------------------------------------------------------------------------------------
object Arranques {
    private const val PREF = "arranques"
    private const val ULT = "_ult"
    private const val MARGEN = 15 * 60_000L

    class Dato(val inicio: Long, val aprox: Boolean)

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** Revisa todas las apps y devuelve el inicio de cada una que no está detenida. */
    @Synchronized
    fun actualizar(ctx: Context): Map<String, Dato> {
        val p = sp(ctx)
        val ahora = System.currentTimeMillis()
        val ultima = p.getLong(ULT, 0L)
        val eventos = if (ultima > 0) primerosEventos(ctx, ultima, ahora) else emptyMap()
        val apps = try { ctx.packageManager.getInstalledApplications(0) } catch (e: Exception) { return emptyMap() }
        val ed = p.edit()
        val res = HashMap<String, Dato>()
        val instaladas = HashSet<String>()
        for (a in apps) {
            val pkg = a.packageName
            instaladas.add(pkg)
            val detenida = (a.flags and ApplicationInfo.FLAG_STOPPED) != 0
            if (detenida) {
                ed.remove("i_$pkg").remove("a_$pkg").putBoolean("d_$pkg", true)
                continue
            }
            var inicio = p.getLong("i_$pkg", 0L)
            var aprox = p.getBoolean("a_$pkg", false)
            if (inicio <= 0L) {
                if (ultima > 0 && p.getBoolean("d_$pkg", false)) {
                    // Estaba detenida en la revisión anterior: arrancó entre esa revisión y ahora.
                    val ev = eventos[pkg]
                    inicio = ev ?: ahora
                    aprox = ev == null && ahora - ultima > MARGEN
                } else {
                    inicio = ahora; aprox = true      // ya corría cuando empezó a medirse
                }
                ed.putLong("i_$pkg", inicio).putBoolean("a_$pkg", aprox).remove("d_$pkg")
            }
            res[pkg] = Dato(inicio, aprox)
        }
        // Limpia apps desinstaladas.
        for (k in p.all.keys) {
            if (k.length > 2 && k[1] == '_' && k.substring(2) !in instaladas) ed.remove(k)
        }
        ed.putLong(ULT, ahora).apply()
        return res
    }

    /** El asistente vio la app en pantalla: si estaba detenida (o no se conocía), arrancó ahora. */
    @Synchronized
    fun abierta(ctx: Context, pkg: String) {
        val p = sp(ctx)
        if (p.getLong("i_$pkg", 0L) > 0L) return
        val conocida = p.getBoolean("d_$pkg", false)
        p.edit().putLong("i_$pkg", System.currentTimeMillis()).putBoolean("a_$pkg", !conocida)
            .remove("d_$pkg").apply()
    }

    /** Se forzó su detención: el contador vuelve a cero. */
    @Synchronized
    fun detenida(ctx: Context, pkg: String) {
        sp(ctx).edit().remove("i_$pkg").remove("a_$pkg").putBoolean("d_$pkg", true).apply()
    }

    /** Primer evento de cada app en el historial de uso (abrirla, servicio en segundo plano, etc.). */
    private fun primerosEventos(ctx: Context, desde: Long, hasta: Long): Map<String, Long> {
        val res = HashMap<String, Long>()
        try {
            val usm = ctx.getSystemService("usagestats") as? UsageStatsManager ?: return res
            val evs = usm.queryEvents(desde, hasta) ?: return res
            val e = UsageEvents.Event()
            while (evs.hasNextEvent()) {
                evs.getNextEvent(e)
                val pkg = e.packageName ?: continue
                val t = e.timeStamp
                if (t <= 0) continue
                val prev = res[pkg]
                if (prev == null || t < prev) res[pkg] = t
            }
        } catch (e: Throwable) { }
        return res
    }
}
