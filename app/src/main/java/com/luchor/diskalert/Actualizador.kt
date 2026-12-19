package com.luchor.diskalert

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL

/**
 * Actualizador dentro de la app (estándar caja de apps, «APK nativo», como Recordatorios `Version.kt`).
 * - Consulta GitHub al abrir, al volver a la app (mínimo 10 min entre consultas) y cada 30 min mientras está a la vista.
 * - Si hay una versión más alta: diálogo «Descargar e instalar» (una vez por versión en cada apertura de la app).
 * - Descarga con DownloadManager y al terminar abre el instalador de Android (siempre pide confirmar).
 *   Sin la app a la vista deja una notificación «Tocá para instalar». Si algo falla, baja con el navegador.
 * Las compilaciones de prueba ("prueba-N") no avisan. Lo llaman `Pantalla.onResume` / `onPause`.
 */
object Actualizador {
    private const val NOMBRE = "DiskAlert"
    private const val APK = "diskalert"
    private const val ICONO = R.drawable.ic_notif
    private const val PREFS = "actualizador"
    private const val MIME = "application/vnd.android.package-archive"
    private const val CANAL = "versiones_v1"
    private const val ID_NOTIF = 7_100_002
    private const val MIN_ENTRE_CONSULTAS = 10 * 60_000L
    private const val CADA = 30 * 60_000L
    const val LINK_ULTIMA = "https://github.com/$REPO/releases/latest/download/$APK.apk"

    @Volatile var visibles = 0
        private set
    private var actual: WeakReference<Activity>? = null
    private var ultimaConsulta = 0L
    private var ofrecida: String? = null          // versión ya ofrecida en esta apertura de la app
    private var consultando = false
    private val main = Handler(Looper.getMainLooper())
    private val periodica = object : Runnable {
        override fun run() {
            if (visibles <= 0) return
            consultar(forzar = true, manual = false)
            main.postDelayed(this, CADA)
        }
    }

    // ---------- Ciclo de las pantallas ----------

    fun mostrada(act: Activity) {
        actual = WeakReference(act)
        visibles++
        if (visibles == 1) { main.removeCallbacks(periodica); main.postDelayed(periodica, CADA) }
        if (visibles == 1) limpiarSiActualizada(act)
        consultar(forzar = false, manual = false)
    }

    fun oculta(act: Activity) {
        visibles = (visibles - 1).coerceAtLeast(0)
        if (actual?.get() === act) actual = null
        if (visibles == 0) main.removeCallbacks(periodica)
    }

    /** Botón «Buscar versión nueva»: consulta ya y siempre responde algo. */
    fun buscarAhora(act: Activity) {
        actual = WeakReference(act)
        Toast.makeText(act, "Consultando…", Toast.LENGTH_SHORT).show()
        ofrecida = null
        consultar(forzar = true, manual = true)
    }

    // ---------- Consulta ----------

    fun instalada(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

    private fun esPrueba(v: String) = v.firstOrNull()?.isDigit() != true

    private fun partes(v: String): List<Int> =
        (v.removePrefix("v").split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 } + listOf(0, 0, 0)).take(3)

    /** Positivo si a es más alta que b. */
    fun comparar(a: String, b: String): Int {
        val x = partes(a); val y = partes(b)
        for (i in 0..2) if (x[i] != y[i]) return x[i] - y[i]
        return 0
    }

    private fun consultar(forzar: Boolean, manual: Boolean) {
        val ahora = System.currentTimeMillis()
        if (consultando || (!forzar && ahora - ultimaConsulta < MIN_ENTRE_CONSULTAS)) return
        consultando = true
        Thread {
            val tag = ultimaVersion()
            main.post {
                consultando = false
                if (tag != null) ultimaConsulta = System.currentTimeMillis()
                val act = actual?.get()?.takeIf { !it.isFinishing } ?: return@post
                if (tag == null) {
                    if (manual) Toast.makeText(act, "No se pudo consultar GitHub", Toast.LENGTH_LONG).show()
                    return@post
                }
                val inst = instalada(act)
                when {
                    !esPrueba(inst) && comparar(tag, inst) > 0 ->
                        if (manual || ofrecida != tag) { ofrecida = tag; ofrecer(act, tag, inst) }
                    esPrueba(inst) && manual -> ofrecer(act, tag, inst)
                    manual -> Toast.makeText(act, "Ya tenés la última versión ($inst)", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Número de la última Release: primero la API; si no responde (límite por IP), la redirección de `releases/latest`. */
    private fun ultimaVersion(): String? {
        val api = runCatching {
            val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            try {
                if (c.responseCode != 200) null
                else JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optString("tag_name").takeIf { it.isNotBlank() }
            } finally { c.disconnect() }
        }.getOrNull()
        if (api != null) return api
        return runCatching {
            val c = URL("https://github.com/$REPO/releases/latest").openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 8000; c.readTimeout = 8000
            try {
                c.responseCode
                c.getHeaderField("Location")?.substringAfterLast("/tag/", "")?.takeIf { Regex("v\\d+\\.\\d+\\.\\d+").matches(it) }
            } finally { c.disconnect() }
        }.getOrNull()
    }

    // ---------- Diálogo y descarga ----------

    private fun ofrecer(act: Activity, tag: String, inst: String) {
        AlertDialog.Builder(act)
            .setTitle("Versión $tag disponible")
            .setMessage("Tenés la $inst. Se baja dentro de la app y al terminar se abre el instalador de Android " +
                "(pide confirmar). Tu configuración se conserva.")
            .setPositiveButton("Descargar e instalar") { _, _ -> descargar(act, tag) }
            .setNeutralButton("Ver cambios") { _, _ -> abrirWeb(act, "https://github.com/$REPO/releases") }
            .setNegativeButton("Después", null)
            .show()
    }

    private fun abrirWeb(ctx: Context, url: String) {
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Toast.makeText(ctx, "No hay navegador", Toast.LENGTH_LONG).show() }
    }

    @Suppress("DEPRECATION")
    fun descargar(act: Activity, tag: String) {
        val url = "https://github.com/$REPO/releases/download/$tag/$APK.apk"
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(act)
                .setTitle("Permitir instalar la actualización")
                .setMessage("Para instalar $tag desde la app, Android pide habilitar «Permitir de esta fuente» para $NOMBRE " +
                    "(una sola vez). Habilitalo y volvé con «Atrás»: la app vuelve a ofrecer la descarga.")
                .setPositiveButton("Habilitar") { _, _ ->
                    ofrecida = null; ultimaConsulta = 0L      // al volver de Ajustes, se ofrece de nuevo
                    runCatching {
                        act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
                    }.onFailure { abrirWeb(act, url) }
                }
                .setNeutralButton("Con el navegador") { _, _ -> abrirWeb(act, url) }
                .setNegativeButton("Cancelar", null)
                .show()
            return
        }
        val ok = runCatching {
            val nombre = "$APK-${tag.removePrefix("v")}.apk"
            val req = DownloadManager.Request(Uri.parse(url))
                .setTitle("$NOMBRE $tag")
                .setDescription("Descargando la versión nueva")
                .setMimeType(MIME)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            if (Build.VERSION.SDK_INT >= 24) {
                // Carpeta propia: el instalador la recibe con permiso por la dirección content:// de DownloadManager.
                act.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, nombre).delete() }
                req.setDestinationInExternalFilesDir(act, Environment.DIRECTORY_DOWNLOADS, nombre)
            } else {
                // Android 5/6: el instalador solo acepta file://, así que va a Descargas (carpeta pública).
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), nombre).delete()
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, nombre)
            }
            val dm = act.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val id = dm.enqueue(req)
            act.getSharedPreferences(PREFS, 0).edit().putLong("id", id).putString("tag", tag).putString("url", url).apply()
        }.isSuccess
        if (ok) Toast.makeText(act, "Descargando $tag… Al terminar se abre el instalador.", Toast.LENGTH_LONG).show()
        else abrirWeb(act, url)
    }

    /** Lo llama el receptor de DOWNLOAD_COMPLETE. */
    fun terminada(ctx: Context, id: Long) {
        val p = ctx.getSharedPreferences(PREFS, 0)
        if (id < 0 || id != p.getLong("id", -1)) return
        val tag = p.getString("tag", "") ?: ""
        val url = p.getString("url", null) ?: LINK_ULTIMA
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        var local: String? = null
        val exito = runCatching {
            dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
                val ok = c.moveToFirst() && c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
                if (ok) local = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
                ok
            }
        }.getOrDefault(false)
        val uri: Uri? = when {
            !exito -> null
            Build.VERSION.SDK_INT >= 24 -> runCatching { dm.getUriForDownloadedFile(id) }.getOrNull()
            else -> local?.let { Uri.parse(it) }
        }
        if (uri == null) {
            notificar(ctx, "No se pudo descargar $tag", "Tocá para bajarla con el navegador.", Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            return
        }
        val instalar = Intent(Intent.ACTION_VIEW).setDataAndType(uri, MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        // Con la app a la vista se abre el instalador; si no, Android no deja abrir pantallas: aviso.
        if (visibles > 0 && runCatching { ctx.startActivity(instalar) }.isSuccess) return
        notificar(ctx, "$NOMBRE $tag descargada", "Tocá para instalarla (tu configuración se conserva).", instalar)
    }

    @Suppress("DEPRECATION")
    private fun notificar(ctx: Context, titulo: String, texto: String, intent: Intent) {
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            val pi = PendingIntent.getActivity(ctx, 7103, intent, flags)
            val b = if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(CANAL, "Versiones nuevas", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "Aviso cuando la versión nueva terminó de bajar" })
                Notification.Builder(ctx, CANAL)
            } else Notification.Builder(ctx)
            nm.notify(ID_NOTIF, b.setSmallIcon(ICONO).setContentTitle(titulo).setContentText(texto)
                .setContentIntent(pi).setAutoCancel(true).build())
        }
    }

    /** Al abrir ya actualizada: borra los instaladores bajados y el aviso de «descargada». */
    @Suppress("DEPRECATION")
    private fun limpiarSiActualizada(ctx: Context) {
        val p = ctx.getSharedPreferences(PREFS, 0)
        val tag = p.getString("tag", null) ?: return
        if (comparar(instalada(ctx), tag) < 0) return
        runCatching {
            val carpetas = mutableListOf(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))
            if (Build.VERSION.SDK_INT < 24) carpetas += Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            carpetas.filterNotNull().forEach { d ->
                d.listFiles()?.filter { it.name.startsWith("$APK-") && it.name.endsWith(".apk") }?.forEach { it.delete() }
            }
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID_NOTIF)
        }
        p.edit().remove("tag").remove("id").remove("url").apply()
    }
}

/** Fin de una descarga de DownloadManager (Android la envía solo a esta app). */
class DescargaReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        Actualizador.terminada(ctx, intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1))
    }
}
