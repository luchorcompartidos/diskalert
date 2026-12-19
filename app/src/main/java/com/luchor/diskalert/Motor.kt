package com.luchor.diskalert

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.MediaScannerConnection
import android.os.Build
import android.util.Log
import java.io.File
import java.util.concurrent.locks.ReentrantLock

/** Revisa vigilancias y corre reglas. Lo llama el trabajo periódico y el botón «Revisar ahora». */
object Motor {
    const val DIA = 86_400_000L
    private const val HORA = 3_600_000L
    private const val MARGEN = 5 * 60_000L
    private val lock = ReentrantLock()

    /** Devuelve false si ya había una revisión en curso. */
    fun revisar(ctx: Context, forzar: Boolean): Boolean {
        if (!lock.tryLock()) return false
        try {
            val app = ctx.applicationContext
            Datos.cargar(app); Historial.cargar(app); Papelera.cargar(app)
            val ahora = System.currentTimeMillis()
            Historial.agregar("_total", ahora, Medidor.total().ocupado)
            val cache = HashMap<String, List<Archivo>>()
            for (v in Datos.copiaVigilancias()) {
                if (!v.activa) continue
                if (!forzar && !leToca(v, ahora)) continue
                try { evaluar(app, v, ahora, cache) } catch (e: Throwable) { v.error = "Error: ${e.message}" }
            }
            for (r in Datos.copiaReglas()) {
                if (!r.activa) continue
                if (ahora - r.ultimaCorrida < r.horas * HORA - MARGEN) continue
                try { if (correrRegla(app, r, cache)) cache.clear() } catch (e: Throwable) { Registro.agregar(app, "Regla «${r.nombre}»: error ${e.message}") }
            }
            Papelera.purgar(app, Datos.diasPapelera)
            Datos.guardar(app)
            Historial.guardar(app)
            return true
        } finally {
            lock.unlock()
        }
    }

    /** Si a la vigilancia le toca revisarse en esta pasada del trabajo periódico. */
    fun leToca(v: Vigilancia, ahora: Long): Boolean {
        if (v.objetivo != Objetivo.WA_BACKUP_DIA) return ahora - v.ultimaRevision >= v.horas * HORA - MARGEN
        // Copia de WhatsApp: cada día recién desde la hora de inicio y, desde ahí, cada N horas.
        val c = java.util.Calendar.getInstance().apply {
            timeInMillis = ahora
            set(java.util.Calendar.HOUR_OF_DAY, v.horaInicio.coerceIn(0, 23))
            set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        val inicioHoy = c.timeInMillis
        if (ahora < inicioHoy - MARGEN) return false
        if (v.ultimaRevision < inicioHoy - MARGEN) return true
        return ahora - v.ultimaRevision >= v.horas * HORA - MARGEN
    }

    fun evaluar(ctx: Context, v: Vigilancia, ahora: Long, cache: MutableMap<String, List<Archivo>>) {
        if (v.objetivo == Objetivo.WA_BACKUP_DIA) { evaluarBackup(ctx, v, ahora); return }
        val m = Medidor.medir(ctx, v, cache, ahora)
        v.ultimaRevision = ahora
        if (m.error != null) { v.error = m.error; v.valor = null; return }
        v.error = null
        Historial.agregar(v.id, ahora, m.bytes)
        val valor = Medidor.valor(v, m, ahora)
        v.valor = valor
        val nivel = nivelDe(v, valor)
        val sube = nivel > v.nivel
        val recordar = nivel > 0 && ahora - v.ultimoAviso > DIA
        v.nivel = nivel
        if (nivel == 0) Avisos.quitar(ctx, v.id)
        else if ((sube || recordar) && v.canal != Canal.PANEL) {
            Avisos.vigilancia(ctx, v)
            v.ultimoAviso = ahora
        }
    }

    /** Copia de seguridad de WhatsApp: pendiente si no está, tiene más de 24 h o el archivo más nuevo de la carpeta
     *  no es el configurado. Según la vigilancia: solo avisa, hace la copia sola o pregunta con pantalla de alarma. */
    private fun evaluarBackup(ctx: Context, v: Vigilancia, ahora: Long) {
        val m = Medidor.medir(ctx, v, null, ahora)
        v.ultimaRevision = ahora
        if (m.error != null) { v.error = m.error; v.valor = null; return }
        v.error = null
        val valor = Medidor.valor(v, m, ahora)
        v.valor = valor
        v.motivo = when {
            valor == null || valor < 0 -> "No se encontró «${v.archivoBackup}» ni una subida a Google."
            valor > 24 -> "La última copia es de hace ${fmtHoras(valor)}: tiene más de 24 h."
            else -> otroMasNuevo(ctx, v)?.let { "El archivo más nuevo de la carpeta de copias es «$it», no «${v.archivoBackup}»." }
        }
        val pendiente = v.motivo != null
        v.nivel = if (pendiente) 2 else 0
        if (!pendiente) {
            v.pospuestaHasta = 0; v.anuladaHasta = 0
            Avisos.quitar(ctx, v.id); Avisos.quitarAlarma(ctx, v)
            return
        }
        if (ahora < v.anuladaHasta) { Avisos.quitar(ctx, v.id); Avisos.quitarAlarma(ctx, v); return }
        if (ahora < v.pospuestaHasta) return          // al vencer, la alarma de «Posponer» vuelve a revisar
        when (v.alFallar) {
            AlFallar.PREGUNTAR -> { Avisos.alarmaCopia(ctx, v); v.ultimoAviso = ahora; return }
            AlFallar.COPIA_SOLA ->
                // Solo con el teléfono desbloqueado (el asistente no puede tocar con la pantalla bloqueada) y
                // como mucho cada 20 min; si no se puede, queda la notificación con «Hacer copia ahora».
                if (ahora - v.ultimoIntentoCopia > 20 * 60_000L && CopiaWa.puedeAhora(ctx)) {
                    v.ultimoIntentoCopia = ahora
                    CopiaWa.hacer(ctx, v, "automática")
                }
            AlFallar.AVISAR -> {}
        }
        if (v.canal != Canal.PANEL) { Avisos.vigilancia(ctx, v); v.ultimoAviso = ahora }
    }

    /** Nombre del archivo más nuevo de la carpeta de copias si no es el configurado (null = está bien o no se puede ver). */
    private fun otroMasNuevo(ctx: Context, v: Vigilancia): String? {
        if (!Medidor.permisoArchivos(ctx)) return null
        val f = Medidor.masNuevoBackupWa() ?: return null
        return if (f.name == v.archivoBackup) null else f.name
    }

    /** «Posponer» / «Anular» desde la pantalla de alarma o su notificación. */
    fun decisionCopia(ctx: Context, id: String, posponer: Boolean) {
        if (!lock.tryLock(20, java.util.concurrent.TimeUnit.SECONDS)) return
        try {
            val app = ctx.applicationContext
            Datos.cargar(app)
            val v = Datos.copiaVigilancias().firstOrNull { it.id == id } ?: return
            val ahora = System.currentTimeMillis()
            if (posponer) {
                v.pospuestaHasta = ahora + v.posponerMin * 60_000L
                CopiaWa.programarRevision(app, v.pospuestaHasta)
                Registro.agregar(app, "Copia de WhatsApp: pospuesta ${v.posponerMin} min")
            } else {
                v.anuladaHasta = CopiaWa.proximoInicio(v, ahora)
                Registro.agregar(app, "Copia de WhatsApp: anulada hasta ${fmtFecha(v.anuladaHasta)}")
                Avisos.quitar(app, v.id)
            }
            Avisos.quitarAlarma(app, v)
            Datos.guardar(app)
        } finally {
            lock.unlock()
        }
    }

    /** Al terminar la subida de la copia de WhatsApp a Google (lo detecta OyenteWa): revisa ya, a cualquier hora. */
    fun revisarBackupWa(ctx: Context) {
        if (!lock.tryLock(20, java.util.concurrent.TimeUnit.SECONDS)) return
        try {
            val app = ctx.applicationContext
            Datos.cargar(app)
            val ahora = System.currentTimeMillis()
            var hubo = false
            for (v in Datos.copiaVigilancias()) {
                if (!v.activa || v.objetivo != Objetivo.WA_BACKUP_DIA) continue
                try { evaluarBackup(app, v, ahora) } catch (e: Throwable) { v.error = "Error: ${e.message}" }
                hubo = true
            }
            if (hubo) Datos.guardar(app)
        } finally {
            lock.unlock()
        }
    }

    /** Al salir de una app vigilada (lo detecta el Asistente): avisa ya si quedó en ejecución. */
    fun revisarEjecucion(ctx: Context, pkg: String) {
        if (!lock.tryLock(20, java.util.concurrent.TimeUnit.SECONDS)) return
        try {
            val app = ctx.applicationContext
            Datos.cargar(app); Historial.cargar(app)
            val ahora = System.currentTimeMillis()
            var hubo = false
            for (v in Datos.copiaVigilancias()) {
                if (!v.activa || v.objetivo != Objetivo.EN_EJECUCION || v.param != pkg) continue
                v.nivel = 0      // así vuelve a avisar cada vez que se sale de la app y quedó en ejecución
                try { evaluar(app, v, ahora, HashMap()) } catch (e: Throwable) { v.error = "Error: ${e.message}" }
                hubo = true
            }
            if (hubo) Datos.guardar(app)
        } finally {
            lock.unlock()
        }
    }

    /** Después de forzar la detención: la vigilancia queda en OK y se saca la notificación. */
    fun marcarDetenida(ctx: Context, pkg: String) {
        val app = ctx.applicationContext
        try { Arranques.detenida(app, pkg) } catch (e: Throwable) { }
        Datos.cargar(app)
        for (v in Datos.copiaVigilancias()) {
            if (v.objetivo != Objetivo.EN_EJECUCION || v.param != pkg) continue
            v.nivel = 0; v.valor = 0.0; v.error = null; v.ultimaRevision = System.currentTimeMillis()
            Avisos.quitar(app, v.id)
        }
        Datos.guardar(app)
    }

    fun nivelDe(v: Vigilancia, valor: Double?): Int {
        if (valor == null) return 0
        val inv = v.metrica.inversa
        fun pasa(u: Double?) = u != null && (if (inv) valor <= u else valor >= u)
        return when {
            pasa(v.alerta) -> 2
            pasa(v.aviso) -> 1
            else -> 0
        }
    }

    // ------------------------------------------------------------------ Reglas

    /** Archivos que la regla borraría ahora (del más viejo al más nuevo). */
    fun candidatos(r: Regla, cache: MutableMap<String, List<Archivo>>?): List<Archivo> {
        if (r.objetivo == Objetivo.CARPETA && r.param.isBlank()) return emptyList()
        val ordenados = Medidor.listarCache(r.objetivo, r.param, cache)
            .filter { Medidor.pasaFiltro(it.path, r.filtro) }
            .sortedBy { it.fecha }
        val sel: List<Archivo> = when (r.condicion) {
            Condicion.MAS_VIEJOS -> {
                val lim = System.currentTimeMillis() - (r.valor * DIA).toLong()
                ordenados.filter { it.fecha < lim }
            }
            Condicion.CONSERVAR -> {
                val n = r.valor.toInt().coerceAtLeast(1)
                if (ordenados.size > n) ordenados.subList(0, ordenados.size - n) else emptyList()
            }
            Condicion.TOTAL_MAX -> {
                val lim = (r.valor * GB).toLong()
                var suma = ordenados.sumOf { it.bytes }
                val out = ArrayList<Archivo>()
                for (a in ordenados) {
                    if (suma <= lim) break
                    out.add(a); suma -= a.bytes
                }
                out
            }
        }
        if (r.maxGb <= 0) return sel
        val tope = (r.maxGb * GB).toLong()
        val out = ArrayList<Archivo>()
        var suma = 0L
        for (a in sel) {
            if (suma + a.bytes > tope) break
            out.add(a); suma += a.bytes
        }
        return out
    }

    /** Devuelve true si borró algo. */
    private fun correrRegla(ctx: Context, r: Regla, cache: MutableMap<String, List<Archivo>>): Boolean {
        r.ultimaCorrida = System.currentTimeMillis()
        if (!Medidor.permisoArchivos(ctx)) {
            Registro.agregar(ctx, "Regla «${r.nombre}»: falta el permiso de archivos")
            return false
        }
        val c = candidatos(r, cache)
        if (c.isEmpty()) return false
        val bytes = c.sumOf { it.bytes }
        return when {
            r.modo == Modo.SIMULACION -> {
                Registro.agregar(ctx, "Simulación «${r.nombre}»: ${r.accion.verbo.replace("mandó", "mandaría").replace("borró", "borraría")} ${c.size} archivos (${fmtBytes(bytes)})")
                Avisos.regla(ctx, r, c.size, bytes, true)
                false
            }
            r.modo == Modo.CONFIRMAR || Datos.pausaAuto -> {
                Avisos.regla(ctx, r, c.size, bytes, false)
                false
            }
            else -> {
                val (n, b) = ejecutar(ctx, c, r.accion, "Regla «${r.nombre}» (automático)", "Regla «${r.nombre}»")
                if (n > 0) Avisos.reglaHecha(ctx, r, n, b)
                n > 0
            }
        }
    }

    /** Borra o manda a la papelera. Devuelve (cantidad, bytes). */
    fun ejecutar(ctx: Context, archivos: List<Archivo>, accion: Accion, origen: String, opcion: String = origen): Pair<Int, Long> {
        var n = 0
        var b = 0L
        var fallos = 0
        val rutas = ArrayList<String>()
        for (a in archivos) {
            val f = File(a.path)
            val ok = if (accion == Accion.PAPELERA) Papelera.mover(ctx, f, opcion) else f.delete()
            if (ok) { n++; b += a.bytes; rutas.add(a.path) } else fallos++
        }
        Papelera.guardar(ctx)
        if (rutas.isNotEmpty()) try { MediaScannerConnection.scanFile(ctx, rutas.toTypedArray(), null, null) } catch (e: Exception) { }
        val extra = if (fallos > 0) " ($fallos no se pudieron)" else ""
        Registro.agregar(ctx, "$origen: ${accion.verbo} $n archivos (${fmtBytes(b)})$extra")
        Liberado.agregar(ctx, opcion, if (accion == Accion.PAPELERA) TipoLiberado.PAPELERA else TipoLiberado.DEFINITIVO, n, b)
        return n to b
    }
}

// ---------------------------------------------------------------------------------------------
// Notificaciones
// ---------------------------------------------------------------------------------------------
object Avisos {
    private const val C_ALERTA = "alertas"
    private const val C_SILENCIO = "silenciosas"
    private const val C_REGLAS = "reglas"
    private const val C_COPIA = "copia_wa_alarma"

    private fun nm(ctx: Context) = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun canales(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = nm(ctx)
        nm.createNotificationChannel(NotificationChannel(C_ALERTA, "Alertas de espacio", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(C_SILENCIO, "Avisos silenciosos", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(C_REGLAS, "Reglas de borrado", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(C_COPIA, "Copia de WhatsApp (pantalla de alarma)", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun flags(): Int =
        if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT

    @Suppress("DEPRECATION")
    private fun builder(ctx: Context, canal: String, conSonido: Boolean): Notification.Builder {
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, canal)
        else Notification.Builder(ctx).apply {
            setPriority(if (conSonido) Notification.PRIORITY_DEFAULT else Notification.PRIORITY_LOW)
            if (conSonido) setDefaults(Notification.DEFAULT_ALL)
        }
        return b.setSmallIcon(R.drawable.ic_notif).setColor(Color.parseColor("#1565C0")).setAutoCancel(true)
    }

    private fun abrir(ctx: Context, cls: Class<*>, req: Int, extras: Intent.() -> Unit = {}): PendingIntent {
        val i = Intent(ctx, cls).apply(extras).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(ctx, req, i, flags())
    }

    private fun idDe(clave: String) = clave.hashCode() and 0x7fffffff

    @Suppress("DEPRECATION")
    fun vigilancia(ctx: Context, v: Vigilancia) {
        if (v.objetivo == Objetivo.EN_EJECUCION) { ejecucion(ctx, v); return }
        if (v.objetivo == Objetivo.WA_BACKUP_DIA) { backupWa(ctx, v); return }
        val titulo = (if (v.nivel >= 2) "Alerta: " else "Aviso: ") + v.nombre
        val umbrales = listOfNotNull(v.aviso?.let { "aviso ${fmtUmbral(v, it)}" }, v.alerta?.let { "alerta ${fmtUmbral(v, it)}" }).joinToString(" · ")
        val texto = "${fmtValor(v, v.valor)} ($umbrales)"
        val id = idDe(v.id)
        val b = builder(ctx, if (v.canal == Canal.SILENCIOSA) C_SILENCIO else C_ALERTA, v.canal == Canal.SONIDO)
            .setContentTitle(titulo).setContentText(texto)
            .setContentIntent(abrir(ctx, MainActivity::class.java, id))
        if (v.objetivo.deArchivos) {
            b.addAction(0, "Explorar", abrir(ctx, ExplorarActivity::class.java, id + 1) {
                putExtra("objetivo", v.objetivo.name); putExtra("param", v.param); putExtra("filtro", v.filtro.name)
            })
        } else if (v.objetivo == Objetivo.APP) {
            b.addAction(0, "Ir a la caché", accionApp(ctx, v.param, AccionApp.CACHE, v.id, id + 2))
            b.addAction(0, "Ver apps", abrir(ctx, AppsActivity::class.java, id + 1))
        } else if (v.objetivo == Objetivo.CACHE_APPS) {
            b.addAction(0, "Ver apps", abrir(ctx, AppsActivity::class.java, id + 1))
        }
        try { nm(ctx).notify(id, b.build()) } catch (e: Exception) { }
    }

    /** «Archivo local: … · Google: …» para la tarjeta y la notificación. */
    fun detalleCopiaWa(ctx: Context, nombre: String = Medidor.BACKUP_WA): String {
        val ahora = System.currentTimeMillis()
        fun hace(t: Long) = "hace " + fmtHoras(maxOf(0L, ahora - t) / 3_600_000.0)
        val local = Medidor.fechaBackupLocal(ctx, nombre)
        val g = OyenteWa.fin(ctx)
        val f = OyenteWa.fallo(ctx)
        val sLocal = "Archivo local: " + if (local > 0) hace(local) else "no está"
        val sGoogle = "Google: " + when {
            OyenteWa.enCurso(ctx) -> "subiendo ahora"
            !OyenteWa.activado(ctx) && g == 0L -> "sin datos (falta el acceso a notificaciones)"
            g == 0L -> "todavía no vio ninguna subida"
            else -> hace(g)
        } + if (f > g) " (último intento con error ${hace(f)})" else ""
        return "$sLocal · $sGoogle"
    }

    /** Copia de seguridad de WhatsApp pendiente. */
    fun backupWa(ctx: Context, v: Vigilancia) {
        val id = idDe(v.id)
        val texto = (v.motivo ?: "Falta la copia de las últimas 24 h.") + " " + detalleCopiaWa(ctx, v.archivoBackup)
        val extra = when {
            v.alFallar == AlFallar.COPIA_SOLA && !Asistente.activado(ctx) -> " Para que se haga sola, activá el asistente de DiskAlert."
            v.alFallar == AlFallar.COPIA_SOLA -> " Se hace sola con el teléfono desbloqueado; si no, tocá «Hacer copia ahora»."
            else -> " Tocá «Hacer copia ahora» o en WhatsApp: Ajustes → Chats → Copia de seguridad."
        }
        val b = builder(ctx, if (v.canal == Canal.SILENCIOSA) C_SILENCIO else C_ALERTA, v.canal == Canal.SONIDO)
            .setContentTitle("Copia de Seguridad WA Pendiente").setContentText(texto)
            .setStyle(Notification.BigTextStyle().bigText(texto + extra))
            .setContentIntent(abrir(ctx, MainActivity::class.java, id))
            .addAction(0, "Hacer copia ahora", abrir(ctx, CopiaAhoraActivity::class.java, id + 2) { putExtra("vig", v.id) })
        ctx.packageManager.getLaunchIntentForPackage("com.whatsapp")?.let { wa ->
            wa.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            b.addAction(0, "Abrir WhatsApp", PendingIntent.getActivity(ctx, id + 1, wa, flags()))
        }
        try { nm(ctx).notify(id, b.build()) } catch (e: Exception) { }
    }

    private fun idAlarma(v: Vigilancia) = idDe("alarma_" + v.id)

    fun quitarAlarma(ctx: Context, v: Vigilancia) = try { nm(ctx).cancel(idAlarma(v)) } catch (e: Exception) { }

    private fun decision(ctx: Context, v: Vigilancia, accion: String, req: Int): PendingIntent {
        val i = Intent(ctx, CopiaReceiver::class.java).setAction(accion).putExtra("vig", v.id)
        return PendingIntent.getBroadcast(ctx, req, i, flags())
    }

    /** Copia pendiente con pantalla de alarma: con el teléfono en uso la pantalla aparece encima de todo (con el
     *  asistente activado); bloqueado o con la pantalla apagada, la muestra Android como una alarma. */
    @Suppress("DEPRECATION")
    fun alarmaCopia(ctx: Context, v: Vigilancia) {
        val id = idAlarma(v)
        val pantalla = Intent(ctx, AlarmaCopiaActivity::class.java).putExtra("vig", v.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        val pi = PendingIntent.getActivity(ctx, id, pantalla, flags())
        val texto = v.motivo ?: "Falta la copia de las últimas 24 h."
        val b = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, C_COPIA)
                 else Notification.Builder(ctx).setPriority(Notification.PRIORITY_MAX).setDefaults(Notification.DEFAULT_ALL))
            .setSmallIcon(R.drawable.ic_notif).setColor(Color.parseColor("#1565C0"))
            .setContentTitle("Copia de Seguridad WA Pendiente").setContentText(texto)
            .setStyle(Notification.BigTextStyle().bigText(texto))
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(pi).setFullScreenIntent(pi, true).setAutoCancel(true)
            .addAction(0, "Hacer copia", abrir(ctx, CopiaAhoraActivity::class.java, id + 1) { putExtra("vig", v.id) })
            .addAction(0, "Posponer ${v.posponerMin} min", decision(ctx, v, CopiaReceiver.POSPONER, id + 2))
            .addAction(0, "Anular", decision(ctx, v, CopiaReceiver.ANULAR, id + 3))
        try { nm(ctx).notify(id, b.build()) } catch (e: Exception) { }
        // Teléfono en uso: Android solo mostraría un aviso arriba; se abre la pantalla encima (como una alarma).
        if (CopiaWa.enUso(ctx)) Asistente.instancia?.let { s ->
            try { s.startActivity(pantalla) } catch (e: Exception) { }
        }
    }

    /** Android 14+: la pantalla de alarma necesita el permiso «Notificaciones de pantalla completa». */
    fun puedePantallaCompleta(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 34) nm(ctx).canUseFullScreenIntent() else true

    private fun accionApp(ctx: Context, pkg: String, accion: AccionApp, vig: String?, req: Int): PendingIntent {
        val i = Intent(ctx, AccionAppActivity::class.java)
            .putExtra("pkg", pkg).putExtra("accion", accion.name).putExtra("vig", vig)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(ctx, req, i, flags())
    }

    /** App vigilada en ejecución: un toque en «Forzar detención» y el Asistente hace el resto. */
    fun ejecucion(ctx: Context, v: Vigilancia) {
        val id = idDe(v.id)
        val nombre = Medidor.nombreApp(ctx, v.param)
        val texto = if (Asistente.activado(ctx)) "Tocá «Forzar detención» para cerrarla en 1 toque."
                    else "Tocá «Forzar detención» para abrir su ficha (con el asistente activado se hace sola)."
        val forzar = accionApp(ctx, v.param, AccionApp.FORZAR, v.id, id + 1)
        val b = builder(ctx, if (v.canal == Canal.SILENCIOSA) C_SILENCIO else C_ALERTA, v.canal == Canal.SONIDO)
            .setContentTitle("En ejecución: $nombre").setContentText(texto)
            .setContentIntent(forzar)
            .addAction(0, "Forzar detención", forzar)
            .addAction(0, "Abrir DiskAlert", abrir(ctx, MainActivity::class.java, id))
        try { nm(ctx).notify(id, b.build()) } catch (e: Exception) { }
    }

    fun quitar(ctx: Context, clave: String) = try { nm(ctx).cancel(idDe(clave)) } catch (e: Exception) { }

    fun idRegla(r: Regla) = idDe("regla_" + r.id)

    fun regla(ctx: Context, r: Regla, n: Int, bytes: Long, simulacion: Boolean) {
        val id = idRegla(r)
        val titulo = if (simulacion) "Simulación: ${r.nombre}" else "Regla para confirmar: ${r.nombre}"
        val verbo = if (r.accion == Accion.PAPELERA) "mandaría a la papelera" else "borraría"
        val texto = "$verbo $n archivos (${fmtBytes(bytes)}). Tocá para revisar."
        val b = builder(ctx, C_REGLAS, true).setContentTitle(titulo).setContentText(texto)
            .setContentIntent(abrir(ctx, VistaPreviaActivity::class.java, id) { putExtra("regla", r.id) })
        try { nm(ctx).notify(id, b.build()) } catch (e: Exception) { }
    }

    fun reglaHecha(ctx: Context, r: Regla, n: Int, bytes: Long) {
        val id = idRegla(r)
        val texto = "${r.accion.verbo.replaceFirstChar { it.uppercase() }} $n archivos (${fmtBytes(bytes)})."
        val b = builder(ctx, C_SILENCIO, false).setContentTitle("Regla aplicada: ${r.nombre}").setContentText(texto)
            .setContentIntent(abrir(ctx, RegistroActivity::class.java, id))
        try { nm(ctx).notify(id, b.build()) } catch (e: Exception) { }
    }
}

// ---------------------------------------------------------------------------------------------
// Revisión periódica (JobScheduler existe desde Android 5.0: sin librerías)
// ---------------------------------------------------------------------------------------------
object Programador {
    private const val ID = 1

    fun programar(ctx: Context) {
        try {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (js.allPendingJobs.any { it.id == ID }) return
            val info = JobInfo.Builder(ID, ComponentName(ctx, RevisionJob::class.java))
                .setPeriodic(60 * 60_000L)      // cada hora; cada vigilancia decide si le toca
                .setPersisted(true)
                .build()
            js.schedule(info)
        } catch (e: Exception) { }
    }
}

class RevisionJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            try { Arranques.actualizar(applicationContext) } catch (e: Throwable) { }
            try { DetenerAuto.asegurar(applicationContext) } catch (e: Throwable) { }
            try { Motor.revisar(applicationContext, false) } catch (e: Throwable) { }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}

class DiskAlertApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Atrapador de cierres: guarda el error para mostrarlo al volver a abrir la app.
        val previo = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                getSharedPreferences("errores", MODE_PRIVATE).edit()
                    .putString("ultimo", "${fmtFecha(System.currentTimeMillis())} · ${versionApp(this)} · Android ${Build.VERSION.RELEASE}\n" + Log.getStackTraceString(e))
                    .commit()
            } catch (x: Throwable) { }
            previo?.uncaughtException(t, e)
        }
        Avisos.canales(this)
    }
}
