package com.luchor.diskalert

import android.app.Activity
import android.app.AlarmManager
import android.app.KeyguardManager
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
import android.os.PowerManager
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

// ---------------------------------------------------------------------------------------------
// Copia de seguridad de WhatsApp a demanda: el asistente abre WhatsApp, entra a Ajustes → Chats →
// Copia de seguridad y toca el botón (texto configurable en la vigilancia). WhatsApp no ofrece otra
// forma de pedirle una copia desde otra app. Solo funciona con el teléfono desbloqueado.
// ---------------------------------------------------------------------------------------------
object CopiaWa {

    /** Pantalla encendida y desbloqueada. */
    fun enUso(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        return pm.isInteractive && !km.isKeyguardLocked
    }

    /** El asistente puede hacer la copia ya (activado y teléfono en uso). */
    fun puedeAhora(ctx: Context): Boolean = Asistente.instancia != null && enUso(ctx)

    fun botones(v: Vigilancia?): List<String> =
        (v?.botonCopia ?: BOTONES_COPIA_WA).split(',', ';', '|').map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { BOTONES_COPIA_WA.split(',').map { it.trim() } }

    /** Arranca la rutina en el hilo principal. */
    fun hacer(ctx: Context, v: Vigilancia?, origen: String) {
        val app = ctx.applicationContext
        val b = botones(v)
        Handler(Looper.getMainLooper()).post {
            if (!Asistente.copiaWhatsApp(app, b, origen))
                Registro.agregar(app, "Copia de WhatsApp ($origen): no arrancó (asistente apagado u ocupado)")
        }
    }

    /** Próximo día a la hora de inicio de la vigilancia (hasta cuándo dura «Anular»). */
    fun proximoInicio(v: Vigilancia, ahora: Long): Long = java.util.Calendar.getInstance().apply {
        timeInMillis = ahora
        add(java.util.Calendar.DAY_OF_YEAR, 1)
        set(java.util.Calendar.HOUR_OF_DAY, v.horaInicio.coerceIn(0, 23))
        set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Vuelve a revisar la copia a esa hora (al vencer «Posponer» o después de tocar el botón en WhatsApp). */
    fun programarRevision(ctx: Context, cuando: Long) {
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val i = Intent(ctx, CopiaReceiver::class.java).setAction(CopiaReceiver.REVISAR)
            val f = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    else PendingIntent.FLAG_UPDATE_CURRENT
            val pi = PendingIntent.getBroadcast(ctx, 7301, i, f)
            if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cuando, pi)
            else am.set(AlarmManager.RTC_WAKEUP, cuando, pi)
        } catch (e: Exception) { }
    }

    fun vigilancia(ctx: Context, id: String?): Vigilancia? {
        Datos.cargar(ctx)
        return Datos.copiaVigilancias().firstOrNull { it.id == id }
            ?: Datos.copiaVigilancias().firstOrNull { it.objetivo == Objetivo.WA_BACKUP_DIA && it.activa }
    }
}

/** «Posponer», «Anular» (notificación de alarma) y la revisión programada. */
class CopiaReceiver : BroadcastReceiver() {
    companion object {
        const val POSPONER = "com.luchor.diskalert.COPIA_POSPONER"
        const val ANULAR = "com.luchor.diskalert.COPIA_ANULAR"
        const val REVISAR = "com.luchor.diskalert.COPIA_REVISAR"
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        val id = intent.getStringExtra("vig")
        val r = goAsync()
        Thread {
            try {
                when (intent.action) {
                    POSPONER -> if (id != null) Motor.decisionCopia(app, id, true)
                    ANULAR -> if (id != null) Motor.decisionCopia(app, id, false)
                    REVISAR -> Motor.revisarBackupWa(app)
                }
            } catch (e: Throwable) { } finally { r.finish() }
        }.start()
    }
}

/** Pantalla invisible de «Hacer copia ahora» (notificaciones): arranca la rutina y se cierra. */
class CopiaAhoraActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val v = CopiaWa.vigilancia(this, intent.getStringExtra("vig"))
        if (v != null) Avisos.quitarAlarma(this, v)
        if (Asistente.instancia == null) {
            Toast.makeText(this, "Activá el asistente de DiskAlert en Accesibilidad para que la copia se haga sola.", Toast.LENGTH_LONG).show()
            packageManager.getLaunchIntentForPackage("com.whatsapp")?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } else CopiaWa.hacer(this, v, "a mano")
        finish()
    }
}

/** Pantalla de alarma: aparece encima de todo (también con el teléfono bloqueado) y deja elegir qué hacer. */
class AlarmaCopiaActivity : Activity() {
    private var v: Vigilancia? = null

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        dibujar()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dibujar()
    }

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    private fun dibujar() {
        v = CopiaWa.vigilancia(this, intent.getStringExtra("vig"))
        val vv = v
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0D47A1"))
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
        texto("Copia de Seguridad WA Pendiente", 24f, true)
        texto(vv?.motivo ?: "Falta la copia de las últimas 24 h.", 16f)
        if (Asistente.instancia == null) texto("⚠ El asistente de DiskAlert está apagado: «Hacer copia ahora» abre WhatsApp y la copia se hace a mano.", 13f)
        boton("Hacer copia ahora") { hacerAhora() }
        boton("Posponer ${vv?.posponerMin ?: 30} min") { decidir(true) }
        boton("Anular (hasta mañana)") { decidir(false) }
        boton("Ir a DiskAlert") {
            vv?.let { Avisos.quitarAlarma(this, it) }
            desbloquear { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)) }
        }
        setContentView(col)
    }

    private fun decidir(posponer: Boolean) {
        val id = v?.id
        if (id != null) Thread { try { Motor.decisionCopia(applicationContext, id, posponer) } catch (e: Throwable) { } }.start()
        finish()
    }

    private fun hacerAhora() {
        v?.let { Avisos.quitarAlarma(this, it) }
        desbloquear {
            if (Asistente.instancia == null) {
                packageManager.getLaunchIntentForPackage("com.whatsapp")?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            } else CopiaWa.hacer(this, v, "pantalla de alarma")
        }
    }

    /** Pide desbloquear el teléfono (si hace falta) y después hace lo pedido. */
    @Suppress("DEPRECATION")
    private fun desbloquear(luego: () -> Unit) {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isKeyguardLocked) { luego(); finish(); return }
        if (Build.VERSION.SDK_INT >= 26) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { luego(); finish() }
            })
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
            luego(); finish()
        }
    }
}
