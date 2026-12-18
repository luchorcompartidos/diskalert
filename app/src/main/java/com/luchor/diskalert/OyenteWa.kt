package com.luchor.diskalert

import android.app.Activity
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.text.Normalizer

/**
 * Escucha las notificaciones de WhatsApp para saber cuándo terminó de subir la copia de seguridad a Google Drive.
 * Google no deja que otra app lea la fecha de la copia guardada en Drive: esto es lo más cercano.
 * Mientras sube, WhatsApp muestra una notificación fija (o con barra de progreso); cuando se va, se toma como fin de la subida.
 * Si el último texto que mostró habla de un error, se anota como fallida (no cuenta como copia).
 */
class OyenteWa : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        // Si ya había una subida en curso cuando se conectó, se empieza a seguir.
        try { activeNotifications?.forEach { visto(it) } } catch (e: Exception) { }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) try { visto(sbn) } catch (e: Exception) { }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != WA) return
        try {
            val p = prefs(this)
            if (p.getString(K_CLAVE, null) != clave(sbn)) return
            val ahora = System.currentTimeMillis()
            val ultimo = p.getString(K_TEXTO, "") ?: ""
            val fallo = esError(ultimo)
            p.edit().remove(K_CLAVE).apply {
                if (fallo) putLong(K_FALLO, ahora) else putLong(K_FIN, ahora)
            }.apply()
            val dur = (ahora - p.getLong(K_INICIO, ahora)) / 1000
            Registro.agregar(this, if (fallo) "Copia de WhatsApp en Google: terminó con error («$ultimo»)"
                                   else "Copia de WhatsApp en Google: terminó la subida (duró ${dur / 60} min ${dur % 60} s)")
            Thread { try { Motor.revisarBackupWa(applicationContext) } catch (e: Throwable) { } }.start()
        } catch (e: Exception) { }
    }

    private fun visto(sbn: StatusBarNotification) {
        if (sbn.packageName != WA) return
        val n = sbn.notification ?: return
        val ex = n.extras
        val titulo = ex?.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val texto = ex?.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val sub = ex?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: ""
        val todo = listOf(titulo, texto, sub).filter { it.isNotBlank() }.joinToString(" · ")
        val canal = if (Build.VERSION.SDK_INT >= 26) n.channelId ?: "" else ""
        val fija = (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val progreso = (ex?.getInt(Notification.EXTRA_PROGRESS_MAX, 0) ?: 0) > 0 || (ex?.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false) ?: false)
        val deCopia = esCopia(todo) || normal(canal).contains("backup")
        val p = prefs(this)
        val k = clave(sbn)
        if (deCopia && (fija || progreso)) {
            // Subida en curso.
            val e = p.edit().putString(K_TEXTO, todo)
            if (p.getString(K_CLAVE, null) != k) {
                e.putString(K_CLAVE, k).putLong(K_INICIO, System.currentTimeMillis())
                Registro.agregar(this, "Copia de WhatsApp en Google: empezó la subida («$todo»)")
            }
            e.apply()
        } else if (deCopia && esCompleta(todo)) {
            // Algunas versiones avisan aparte que terminó.
            p.edit().putLong(K_FIN, System.currentTimeMillis()).putString(K_TEXTO, todo).apply()
            Registro.agregar(this, "Copia de WhatsApp en Google: aviso de copia completa («$todo»)")
            Thread { try { Motor.revisarBackupWa(applicationContext) } catch (e: Throwable) { } }.start()
        } else if (deCopia && esError(todo)) {
            p.edit().putLong(K_FALLO, System.currentTimeMillis()).putString(K_TEXTO, todo).apply()
            Registro.agregar(this, "Copia de WhatsApp en Google: aviso de error («$todo»)")
        }
    }

    companion object {
        const val WA = "com.whatsapp"
        private const val K_CLAVE = "clave"
        private const val K_INICIO = "inicio"
        private const val K_FIN = "fin"
        private const val K_FALLO = "fallo"
        private const val K_TEXTO = "texto"

        private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("copia_wa", Context.MODE_PRIVATE)
        private fun clave(s: StatusBarNotification) = "${s.id}|${s.tag}"

        fun normal(s: String): String =
            Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

        private fun esCopia(s: String): Boolean {
            val t = normal(s)
            return listOf("copia de seguridad", "backup", "backing up", "back up", "respaldo", "copia en google").any { t.contains(it) }
        }
        private fun esError(s: String): Boolean {
            val t = normal(s)
            return listOf("error", "no se pudo", "no se puede", "fallo", "failed", "couldn't", "could not", "unable", "interrump", "paused", "pausad", "en espera", "waiting").any { t.contains(it) }
        }
        private fun esCompleta(s: String): Boolean {
            val t = normal(s)
            return listOf("complet", "finaliz", "termin", "realizo", "lista", "done").any { t.contains(it) }
        }

        /** Fin de la última subida a Google que vio (0 = nunca). */
        fun fin(ctx: Context): Long = prefs(ctx).getLong(K_FIN, 0L)
        /** Último error que vio (0 = nunca). */
        fun fallo(ctx: Context): Long = prefs(ctx).getLong(K_FALLO, 0L)
        /** Si hay una subida en curso ahora. */
        fun enCurso(ctx: Context): Boolean = prefs(ctx).getString(K_CLAVE, null) != null

        fun activado(ctx: Context): Boolean {
            val s = try { Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") } catch (e: Exception) { null } ?: return false
            val c = ComponentName(ctx, OyenteWa::class.java)
            return s.split(':').any { ComponentName.unflattenFromString(it) == c }
        }

        fun abrirAjustes(a: Activity) {
            // La constante existe desde Android 5.1, pero la pantalla también abre en 5.0 con el texto.
            try { a.startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) } catch (e: Exception) { }
        }
    }
}
