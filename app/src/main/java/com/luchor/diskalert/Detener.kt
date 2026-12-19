package com.luchor.diskalert

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

// ---------------------------------------------------------------------------------------------
// Detención automática: cada N minutos/horas revisa si alguna de las apps elegidas está en ejecución
// (sin FLAG_STOPPED) y fuerza su detención con el asistente (abre su ficha de Ajustes y toca el botón:
// Android no deja hacerlo en silencio). Con el teléfono bloqueado o la pantalla apagada no se puede:
// queda pendiente y, al desbloquear, aparece una pantalla para elegir (como la alarma de la copia de WA).
// ---------------------------------------------------------------------------------------------
object DetenerAuto {
    private const val PREFS = "detener_auto"
    private const val C_DETENER = "detener_auto"
    private const val ID_NOTIF = 7402
    val INTERVALOS = listOf(15, 30, 60, 120, 180, 360, 720, 1440)
    val POSPONER = listOf(5, 10, 15, 30, 60, 120)

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun activa(ctx: Context) = p(ctx).getBoolean("activa", false)
    fun apps(ctx: Context): List<String> =
        (p(ctx).getString("apps", "") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
    fun intervaloMin(ctx: Context) = p(ctx).getInt("intervalo", 60)
    fun posponerMin(ctx: Context) = p(ctx).getInt("posponer", 30)
    fun proxima(ctx: Context) = p(ctx).getLong("proxima", 0L)
    fun ultima(ctx: Context) = p(ctx).getLong("ultima", 0L)
    fun resultado(ctx: Context) = p(ctx).getString("resultado", "") ?: ""
    fun pendiente(ctx: Context) = p(ctx).getBoolean("pendiente", false)

    fun guardarActiva(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("activa", v).apply(); reprogramar(ctx) }
    fun guardarApps(ctx: Context, l: List<String>) {
        p(ctx).edit().putString("apps", l.distinct().joinToString(",")).apply(); reprogramar(ctx)
    }
    fun guardarIntervalo(ctx: Context, m: Int) { p(ctx).edit().putInt("intervalo", m).apply(); reprogramar(ctx) }
    fun guardarPosponer(ctx: Context, m: Int) { p(ctx).edit().putInt("posponer", m).apply() }
    private fun anotar(ctx: Context, texto: String) {
        p(ctx).edit().putLong("ultima", System.currentTimeMillis()).putString("resultado", texto).apply()
    }
    private fun marcarPendiente(ctx: Context, v: Boolean) { p(ctx).edit().putBoolean("pendiente", v).apply() }

    fun fmtIntervalo(m: Int): String = if (m < 60) "$m min" else if (m % 60 == 0) "${m / 60} h" else "${m / 60} h ${m % 60} min"

    /** Apps elegidas que siguen en ejecución (sin detener desde su última detención forzada). */
    fun enEjecucion(ctx: Context): List<String> =
        apps(ctx).filter { it != ctx.packageName && Medidor.enEjecucion(ctx, it) == true }

    // ------------------------------------------------------------------ Programación (AlarmManager)

    private fun piRevisar(ctx: Context): PendingIntent {
        val i = Intent(ctx, DetenerReceiver::class.java).setAction(DetenerReceiver.REVISAR)
        val f = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                else PendingIntent.FLAG_UPDATE_CURRENT
        return PendingIntent.getBroadcast(ctx, 7401, i, f)
    }

    fun programar(ctx: Context, cuando: Long) {
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cuando, piRevisar(ctx))
            else am.set(AlarmManager.RTC_WAKEUP, cuando, piRevisar(ctx))
            p(ctx).edit().putLong("proxima", cuando).apply()
        } catch (e: Exception) { }
    }

    private fun cancelar(ctx: Context) {
        try { (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(piRevisar(ctx)) } catch (e: Exception) { }
        p(ctx).edit().putLong("proxima", 0L).putBoolean("pendiente", false).apply()
        quitarAviso(ctx)
    }

    /** Al cambiar la configuración: próxima revisión dentro de un intervalo (o nada si está apagada). */
    fun reprogramar(ctx: Context) {
        if (activa(ctx) && apps(ctx).isNotEmpty()) programar(ctx, System.currentTimeMillis() + intervaloMin(ctx) * 60_000L)
        else cancelar(ctx)
    }

    /** Después de reiniciar el equipo Android borra las alarmas: si la próxima ya pasó hace rato, se vuelve a programar. */
    fun asegurar(ctx: Context) {
        if (!activa(ctx) || apps(ctx).isEmpty()) return
        val prox = proxima(ctx)
        val ahora = System.currentTimeMillis()
        if (prox == 0L || prox < ahora - 5 * 60_000L) programar(ctx, ahora + 60_000L)
    }

    // ------------------------------------------------------------------ Revisión

    /** Revisión periódica (o «Revisar ahora»). Puede correr en cualquier hilo. */
    fun revisar(ctx: Context, origen: String) {
        val app = ctx.applicationContext
        if (!activa(app) || apps(app).isEmpty()) { cancelar(app); return }
        programar(app, System.currentTimeMillis() + intervaloMin(app) * 60_000L)
        val lista = enEjecucion(app)
        if (lista.isEmpty()) {
            anotar(app, "Ninguna en ejecución"); marcarPendiente(app, false); quitarAviso(app); return
        }
        if (Asistente.instancia == null) {
            anotar(app, "${lista.size} en ejecución, pero el asistente está apagado")
            aviso(app, lista, "Activá el asistente de DiskAlert en Accesibilidad para que se detengan solas.")
            Registro.agregar(app, "Detención automática ($origen): el asistente está apagado")
            return
        }
        if (!CopiaWa.enUso(app)) {
            // Bloqueado o pantalla apagada: el asistente no puede tocar Ajustes. Al desbloquear aparece la pantalla.
            marcarPendiente(app, true)
            anotar(app, "${lista.size} en ejecución: pendiente hasta desbloquear")
            aviso(app, lista, "Al desbloquear el teléfono te pregunto qué hacer.")
            Registro.agregar(app, "Detención automática ($origen): pendiente hasta desbloquear (" + nombres(app, lista) + ")")
            return
        }
        Handler(Looper.getMainLooper()).post { arrancar(app, lista, origen, saltearVisible = origen != "a mano") }
    }

    private fun arrancar(app: Context, lista: List<String>, origen: String, saltearVisible: Boolean) {
        val visible = Asistente.enPantalla
        val salteadas = if (saltearVisible) lista.filter { it == visible } else emptyList()
        val aDetener = lista - salteadas
        if (salteadas.isNotEmpty()) Registro.agregar(app, "Detención automática ($origen): salteó " +
            nombres(app, salteadas) + " porque la estabas usando")
        marcarPendiente(app, false); quitarAviso(app)
        if (aDetener.isEmpty()) { anotar(app, "Salteada: la estabas usando"); return }
        if (!Asistente.detenerLote(app, aDetener, origen)) {
            // El asistente está ocupado (otra rutina): se reintenta en 2 minutos.
            anotar(app, "Asistente ocupado: reintenta en 2 min")
            programar(app, System.currentTimeMillis() + 2 * 60_000L)
        }
    }

    /** Lo llama el asistente al terminar el lote. */
    fun terminado(ctx: Context, texto: String) = anotar(ctx, texto)

    /** Lo llama el asistente al desbloquear el teléfono: si quedó pendiente, aparece la pantalla. */
    fun alDesbloquear(ctx: Context) {
        val app = ctx.applicationContext
        if (!pendiente(app) || !activa(app)) return
        if (enEjecucion(app).isEmpty()) { marcarPendiente(app, false); quitarAviso(app); anotar(app, "Ya se habían detenido"); return }
        val s = Asistente.instancia ?: return
        try {
            s.startActivity(Intent(app, AlarmaDetenerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        } catch (e: Exception) { }
    }

    /** «Forzar detención ahora» desde la pantalla o la notificación (teléfono desbloqueado). Hilo principal. */
    fun detenerAhora(ctx: Context) {
        val app = ctx.applicationContext
        val lista = enEjecucion(app)
        if (lista.isEmpty()) { marcarPendiente(app, false); quitarAviso(app); anotar(app, "Ya se habían detenido"); return }
        arrancar(app, lista, "al desbloquear", saltearVisible = false)
    }

    fun posponer(ctx: Context) {
        val app = ctx.applicationContext
        marcarPendiente(app, false); quitarAviso(app)
        val m = posponerMin(app)
        programar(app, System.currentTimeMillis() + m * 60_000L)
        anotar(app, "Pospuesta $m min")
        Registro.agregar(app, "Detención automática: pospuesta $m min")
    }

    fun omitir(ctx: Context) {
        val app = ctx.applicationContext
        marcarPendiente(app, false); quitarAviso(app)
        anotar(app, "Omitida esta vez")
        Registro.agregar(app, "Detención automática: omitida hasta la próxima revisión")
    }

    /** Ya no queda ninguna en ejecución: se borra lo pendiente sin anotar nada. */
    fun nadaPendiente(ctx: Context) { marcarPendiente(ctx, false); quitarAviso(ctx) }

    fun nombres(ctx: Context, l: List<String>) = l.joinToString(", ") { Medidor.nombreApp(ctx, it) }

    // ------------------------------------------------------------------ Notificación (mientras está bloqueado)

    private fun nm(ctx: Context) = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun flags(): Int =
        if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT

    private fun accion(ctx: Context, a: String, req: Int): PendingIntent =
        PendingIntent.getBroadcast(ctx, req, Intent(ctx, DetenerReceiver::class.java).setAction(a), flags())

    @Suppress("DEPRECATION")
    private fun aviso(ctx: Context, lista: List<String>, detalle: String) {
        if (Build.VERSION.SDK_INT >= 26)
            nm(ctx).createNotificationChannel(NotificationChannel(C_DETENER, "Detención automática", NotificationManager.IMPORTANCE_LOW))
        val texto = "En ejecución: ${nombres(ctx, lista)}. $detalle"
        val pantalla = PendingIntent.getActivity(ctx, ID_NOTIF,
            Intent(ctx, AlarmaDetenerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags())
        val b = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, C_DETENER)
                 else Notification.Builder(ctx).setPriority(Notification.PRIORITY_LOW))
            .setSmallIcon(R.drawable.ic_notif).setColor(Color.parseColor("#BF360C"))
            .setContentTitle("Detención automática: ${lista.size} app(s)").setContentText(texto)
            .setStyle(Notification.BigTextStyle().bigText(texto))
            .setContentIntent(pantalla).setAutoCancel(true)
            .addAction(0, "Posponer ${posponerMin(ctx)} min", accion(ctx, DetenerReceiver.POSPONER, ID_NOTIF + 1))
            .addAction(0, "Omitir", accion(ctx, DetenerReceiver.OMITIR, ID_NOTIF + 2))
        try { nm(ctx).notify(ID_NOTIF, b.build()) } catch (e: Exception) { }
    }

    fun quitarAviso(ctx: Context) = try { nm(ctx).cancel(ID_NOTIF) } catch (e: Exception) { }
}

/** Revisión programada y botones de la notificación. */
class DetenerReceiver : BroadcastReceiver() {
    companion object {
        const val REVISAR = "com.luchor.diskalert.DETENER_REVISAR"
        const val POSPONER = "com.luchor.diskalert.DETENER_POSPONER"
        const val OMITIR = "com.luchor.diskalert.DETENER_OMITIR"
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        val r = goAsync()
        Thread {
            try {
                when (intent.action) {
                    REVISAR -> DetenerAuto.revisar(app, "automática")
                    POSPONER -> DetenerAuto.posponer(app)
                    OMITIR -> DetenerAuto.omitir(app)
                }
            } catch (e: Throwable) { } finally { r.finish() }
        }.start()
    }
}

/** Pantalla que aparece al desbloquear si quedaron apps pendientes de detener (estilo alarma de la copia de WA). */
class AlarmaDetenerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); dibujar() }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); dibujar() }

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    private fun dibujar() {
        val lista = DetenerAuto.enEjecucion(this)
        if (lista.isEmpty()) { DetenerAuto.nadaPendiente(this); finish(); return }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        fun texto(t: String, tam: Float, negrita: Boolean = false) = TextView(this).apply {
            text = t; textSize = tam; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            if (negrita) setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(6))
        }.also { col.addView(it) }
        fun boton(t: String, accion: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; textSize = 18f; setOnClickListener { accion() }
        }.also {
            col.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) })
        }
        texto("Detención automática", 24f, true)
        texto("Siguen en ejecución:", 16f)
        texto(lista.joinToString("\n") { "• " + Medidor.nombreApp(this, it) }, 17f, true)
        if (Asistente.instancia == null) texto("⚠ El asistente de DiskAlert está apagado: activalo en Accesibilidad para que se detengan solas.", 13f)
        boton("Forzar detención ahora") {
            if (Asistente.instancia == null) {
                Toast.makeText(this, "Activá el asistente de DiskAlert en Accesibilidad.", Toast.LENGTH_LONG).show()
                Asistente.abrirAjustes(this); finish()
            } else { finish(); DetenerAuto.detenerAhora(this) }
        }
        boton("Posponer ${DetenerAuto.posponerMin(this)} min") { Thread { try { DetenerAuto.posponer(applicationContext) } catch (e: Throwable) { } }.start(); finish() }
        boton("Omitir esta vez") { Thread { try { DetenerAuto.omitir(applicationContext) } catch (e: Throwable) { } }.start(); finish() }
        boton("Ir a DiskAlert") {
            startActivity(Intent(this, DetenerAutoActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
        }
        val sv = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#BF360C")); isFillViewport = true }
        sv.addView(col)
        setContentView(sv)
    }
}

/** Configuración: apps a detener, cada cuánto revisar y cuánto posponer. */
class DetenerAutoActivity : Pantalla() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Detención automática"
    }

    override fun onResume() { super.onResume(); dibujar() }

    private fun dibujar() {
        nuevaColumna()
        texto("Cada cierto tiempo DiskAlert revisa si alguna de estas apps está en ejecución y fuerza su detención con el asistente: " +
            "vas a ver que se abre Ajustes un momento. La app que estés usando se saltea hasta la próxima revisión. " +
            "Con el teléfono bloqueado o la pantalla apagada no se puede: al desbloquear aparece una pantalla para elegir " +
            "(forzar ahora, posponer u omitir). El intervalo es aproximado: Android puede atrasarlo unos minutos para ahorrar batería.", col, 13f)
        if (!Asistente.activado(this)) {
            texto("⚠ El asistente de DiskAlert está apagado: sin él no se puede forzar la detención.", col, 14f)
            boton("Activar el asistente") { Asistente.abrirAjustes(this) }
        }
        val sw = interruptor("Activada", DetenerAuto.activa(this))
        sw.setOnCheckedChangeListener { _, v -> DetenerAuto.guardarActiva(this, v); dibujar() }
        selector("Revisar cada", DetenerAuto.INTERVALOS, DetenerAuto.intervaloMin(this), { DetenerAuto.fmtIntervalo(it) }) {
            if (it != DetenerAuto.intervaloMin(this)) { DetenerAuto.guardarIntervalo(this, it); dibujar() }
        }
        selector("«Posponer» en la pantalla al desbloquear", DetenerAuto.POSPONER, DetenerAuto.posponerMin(this), { DetenerAuto.fmtIntervalo(it) }) {
            if (it != DetenerAuto.posponerMin(this)) DetenerAuto.guardarPosponer(this, it)
        }

        val apps = DetenerAuto.apps(this)
        titulo("Apps (${apps.size})")
        if (apps.isEmpty()) texto("(ninguna) Tocá «Elegir apps».", col, 13f)
        for (pkg in apps.sortedBy { Medidor.nombreApp(this, it).lowercase() }) {
            val fila = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            fila.addView(iconoApp(pkg))
            val est = when (Medidor.enEjecucion(this, pkg)) { true -> "En ejecución"; false -> "Detenida"; null -> "No instalada" }
            val t = TextView(this).apply { text = "${Medidor.nombreApp(this@DetenerAutoActivity, pkg)}\n$est"; textSize = 15f }
            fila.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            fila.setOnClickListener {
                confirmar("Quitar de la lista", Medidor.nombreApp(this, pkg), "Quitar") {
                    DetenerAuto.guardarApps(this, DetenerAuto.apps(this) - pkg); dibujar()
                }
            }
            col.addView(fila)
        }
        texto("Tocá una app para quitarla.", col, 12f)
        boton("Elegir apps") { elegirApps(DetenerAuto.apps(this)) { DetenerAuto.guardarApps(this, it); dibujar() } }
        boton("Revisar ahora") {
            if (!DetenerAuto.activa(this) || DetenerAuto.apps(this).isEmpty()) { aviso("Activala y elegí al menos una app."); return@boton }
            enSegundoPlano({ DetenerAuto.revisar(this, "a mano") }) { dibujar() }
        }

        titulo("Estado")
        val ult = DetenerAuto.ultima(this)
        texto("Última revisión: " + (if (ult == 0L) "—" else fmtFecha(ult) + " · " + DetenerAuto.resultado(this)), col, 13f)
        val prox = DetenerAuto.proxima(this)
        texto("Próxima: " + (if (!DetenerAuto.activa(this) || prox == 0L) "—" else fmtFecha(prox)), col, 13f)
        if (DetenerAuto.pendiente(this)) texto("Pendiente: aparece la pantalla al desbloquear.", col, 13f)
    }
}
