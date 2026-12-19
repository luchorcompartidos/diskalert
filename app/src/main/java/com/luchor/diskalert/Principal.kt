package com.luchor.diskalert

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ProgressBar

/** Panel: estado del almacenamiento, vigilancias y accesos a las herramientas. */
class MainActivity : Pantalla() {
    private var revisando = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Programador.programar(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 20)
        }
        mostrarErrorAnterior()
    }

    override fun onResume() {
        super.onResume()
        dibujar()
        revisar(false)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        dibujar()
    }

    private fun revisar(forzar: Boolean) {
        if (revisando) return
        revisando = true
        if (forzar) aviso("Revisando…")
        enSegundoPlano({ Motor.revisar(this, forzar) }) { revisando = false; dibujar() }
    }

    private fun dibujar() {
        nuevaColumna()
        val t = Medidor.total()
        titulo("Almacenamiento")
        val pct = if (t.total > 0) (t.ocupado * 100 / t.total).toInt() else 0
        val tj = tarjeta(if (pct >= 90) 2 else if (pct >= 80) 1 else 0)
        texto("Ocupado: ${fmtBytes(t.ocupado)} de ${fmtBytes(t.total)} ($pct %)", tj)
        ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = pct }
            .also { tj.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(14))) }
        texto("Libre: ${fmtBytes(t.libre)}", tj)
        val ahora = System.currentTimeMillis()
        val d1 = Historial.crecimiento("_total", Motor.DIA, ahora, t.ocupado)
        val d7 = Historial.crecimiento("_total", 7 * Motor.DIA, ahora, t.ocupado)
        val tendencia = listOfNotNull(
            d1?.let { "24 h: " + (if (it > 0) "+" else "") + fmtBytes(it) },
            d7?.let { "7 días: " + (if (it > 0) "+" else "") + fmtBytes(it) }
        ).joinToString(" · ")
        texto(if (tendencia.isBlank()) "Tendencia: se va a ver cuando haya datos de al menos un día." else "Tendencia: $tendencia", tj, 13f)

        if (!Medidor.permisoArchivos(this)) {
            texto("⚠ Falta el permiso de archivos: sin él no se revisan WhatsApp, cámara, capturas ni carpetas.")
            boton("Dar permiso de archivos") { Medidor.pedirArchivos(this) }
        }
        if (!Medidor.tieneUso(this)) {
            texto("⚠ Falta el «Acceso a uso» (buscá DiskAlert en la lista): sin él no se mide el tamaño ni la caché de las apps.")
            boton("Dar acceso a uso") { Medidor.pedirUso(this) }
        }

        titulo("Vigilancias")
        for (v in Datos.copiaVigilancias()) {
            val c = tarjeta(if (!v.activa) -1 else if (v.error != null) 1 else v.nivel)
            val estado = when {
                !v.activa -> "Pausada"
                v.error != null -> "⚠ ${v.error}"
                v.ultimaRevision == 0L -> "Sin revisar todavía"
                v.nivel == 2 -> "ALERTA"
                v.nivel == 1 -> "Aviso"
                else -> "OK"
            }
            texto(v.nombre, c, 16f).setTypeface(null, android.graphics.Typeface.BOLD)
            texto("${fmtValor(v, v.valor)} · $estado", c)
            val umbrales = listOfNotNull(v.aviso?.let { "aviso ${fmtUmbral(v, it)}" }, v.alerta?.let { "alerta ${fmtUmbral(v, it)}" })
                .joinToString(" · ")
            val revisado = if (v.ultimaRevision > 0) " · revisado ${fmtFecha(v.ultimaRevision)}" else ""
            if (v.objetivo == Objetivo.WA_BACKUP_DIA) {
                v.motivo?.let { if (v.nivel > 0) texto(it, c, 12f) }
                texto(Avisos.detalleCopiaWa(this, v.archivoBackup), c, 12f)
                val ahora = System.currentTimeMillis()
                val estadoCopia = when {
                    v.anuladaHasta > ahora -> " · anulada hasta ${fmtFecha(v.anuladaHasta)}"
                    v.pospuestaHasta > ahora -> " · pospuesta hasta ${fmtFecha(v.pospuestaHasta)}"
                    else -> ""
                }
                texto("Desde las ${fmtHora(v.horaInicio)} cada ${v.horas} h: «${v.archivoBackup}» de las últimas 24 h · ${v.alFallar.etiqueta}$estadoCopia$revisado", c, 12f)
            }
            else if (v.objetivo == Objetivo.EN_EJECUCION)
                texto("Avisa al salir de la app y cada ${v.horas} h si sigue en ejecución$revisado", c, 12f)
            else texto("${v.metrica.etiqueta}: $umbrales · cada ${v.horas} h$revisado", c, 12f)
            c.setOnClickListener { startActivity(Intent(this, EditarVigilanciaActivity::class.java).putExtra("id", v.id)) }
            when {
                v.objetivo == Objetivo.WA_BACKUP_DIA -> c.setOnLongClickListener {
                    startActivity(Intent(this, ExplorarActivity::class.java).putExtra("objetivo", Objetivo.WA_BACKUPS.name))
                    true
                }
                v.objetivo.deArchivos -> c.setOnLongClickListener {
                    startActivity(Intent(this, ExplorarActivity::class.java)
                        .putExtra("objetivo", v.objetivo.name).putExtra("param", v.param).putExtra("filtro", v.filtro.name))
                    true
                }
                v.objetivo == Objetivo.EN_EJECUCION && v.param.isNotBlank() -> c.setOnLongClickListener {
                    Asistente.ejecutar(this, v.param, AccionApp.FORZAR, v.id); true
                }
                v.objetivo == Objetivo.APP && v.param.isNotBlank() -> c.setOnLongClickListener {
                    Asistente.ejecutar(this, v.param, AccionApp.CACHE, v.id); true
                }
            }
        }
        texto("Tocá una vigilancia para editarla. Mantenela apretada para explorar sus archivos, forzar la detención (app en ejecución) o ir a su caché (una app).", col, 12f)
        boton("+ Agregar vigilancia") { startActivity(Intent(this, EditarVigilanciaActivity::class.java)) }
        boton("Revisar ahora") { revisar(true) }

        titulo("Herramientas")
        boton("Explorar archivos por período") { startActivity(Intent(this, ExplorarActivity::class.java)) }
        boton("Apps y caché") { startActivity(Intent(this, AppsActivity::class.java)) }
        boton("Buscar app (abrir sus ajustes)") { startActivity(Intent(this, BuscarAppsActivity::class.java)) }
        boton("Apps en ejecución (forzar detención)") { startActivity(Intent(this, EjecucionActivity::class.java)) }
        boton("Detención automática de apps (${DetenerAuto.apps(this).size}${if (DetenerAuto.activa(this)) ", activada" else ""})") { startActivity(Intent(this, DetenerAutoActivity::class.java)) }
        boton("Reglas de borrado (${Datos.reglas.size})") { startActivity(Intent(this, ReglasActivity::class.java)) }
        boton("Papelera (${fmtBytes(Papelera.total())})") { startActivity(Intent(this, PapeleraActivity::class.java)) }
        boton("Espacio liberado") { startActivity(Intent(this, LiberadoActivity::class.java)) }
        boton("Registro") { startActivity(Intent(this, RegistroActivity::class.java)) }
        boton("Ajustes, permisos y versión") { startActivity(Intent(this, AjustesActivity::class.java)) }
        texto("DiskAlert ${versionApp(this)}", col, 12f)
    }

    private fun mostrarErrorAnterior() {
        val prefs = getSharedPreferences("errores", Context.MODE_PRIVATE)
        val e = prefs.getString("ultimo", null) ?: return
        prefs.edit().remove("ultimo").apply()
        AlertDialog.Builder(this).setTitle("La app se cerró por un error")
            .setMessage(e.take(3000))
            .setPositiveButton("Copiar") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Error DiskAlert", e))
                aviso("Copiado")
            }
            .setNegativeButton("Cerrar", null).show()
    }
}

/** Alta y edición de una vigilancia. */
class EditarVigilanciaActivity : Pantalla() {
    private lateinit var v: Vigilancia
    private var nueva = false
    private var eNombre: android.widget.EditText? = null
    private var eArchivo: android.widget.EditText? = null
    private var eBoton: android.widget.EditText? = null
    private var eDias: android.widget.EditText? = null
    private var eAviso: android.widget.EditText? = null
    private var eAlerta: android.widget.EditText? = null
    private var sActiva: android.widget.Switch? = null
    private var paquetes: List<String> = emptyList()     // alta de varias apps en ejecución de una vez

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("id")
        val existente = Datos.copiaVigilancias().firstOrNull { it.id == id }
        nueva = existente == null
        v = existente?.copia() ?: Vigilancia().also { n ->
            n.objetivo = enumDe(intent.getStringExtra("objetivo"), Objetivo.TOTAL)
            n.param = intent.getStringExtra("param") ?: ""
            n.metrica = Metrica.para(n.objetivo).first()
            n.aviso = null; n.alerta = null
        }
        title = if (nueva) "Nueva vigilancia" else "Editar vigilancia"
        dibujar()
    }

    /** Pasa lo escrito en los campos a la vigilancia (antes de redibujar o guardar). */
    private fun leer() {
        eNombre?.let { v.nombre = it.text.toString().trim() }
        eArchivo?.let { v.archivoBackup = it.text.toString().trim() }
        eBoton?.let { v.botonCopia = it.text.toString().trim() }
        eDias?.let { v.dias = parseNum(it.text.toString())?.toInt() ?: v.dias }
        eAviso?.let { v.aviso = parseNum(it.text.toString()) }
        eAlerta?.let { v.alerta = parseNum(it.text.toString()) }
        sActiva?.let { v.activa = it.isChecked }
    }

    private fun dibujar() {
        nuevaColumna()
        eDias = null; eArchivo = null; eBoton = null
        eNombre = campo("Nombre (opcional)", v.nombre, numerico = false)
        selector("Qué vigilar", Objetivo.values().toList(), v.objetivo, { it.etiqueta }) { o ->
            if (o != v.objetivo) {
                leer(); v.objetivo = o; v.param = ""; paquetes = emptyList()
                if (v.metrica !in Metrica.para(o)) v.metrica = Metrica.para(o).first()
                if (o == Objetivo.EN_EJECUCION) v.horas = 1
                dibujar()
            }
        }
        if (v.objetivo == Objetivo.CARPETA) {
            texto("Carpeta: " + v.param.ifBlank { "(sin elegir)" })
            boton("Elegir carpeta") { leer(); elegirCarpeta(v.param) { v.param = it; dibujar() } }
        }
        if (v.objetivo == Objetivo.APP) {
            texto("App: " + if (v.param.isBlank()) "(sin elegir)" else Medidor.nombreApp(this, v.param))
            boton("Elegir app") { leer(); elegirApp { v.param = it; dibujar() } }
        }
        if (v.objetivo == Objetivo.EN_EJECUCION) { dibujarEjecucion(); return }
        if (v.objetivo == Objetivo.WA_BACKUP_DIA) { dibujarBackup(); return }
        if (v.objetivo.deArchivos && v.objetivo != Objetivo.WA_BACKUPS) {
            selector("Tipo de archivo", Filtro.values().toList(), v.filtro, { it.etiqueta }) { v.filtro = it }
        }
        selector("Qué medir", Metrica.para(v.objetivo), v.metrica, { it.etiqueta }) { m ->
            if (m != v.metrica) { leer(); v.metrica = m; dibujar() }
        }
        if (v.metrica == Metrica.VIEJOS) eDias = campo("Días de antigüedad (N)", v.dias.toString())
        val u = v.metrica.unidad
        if (v.metrica.inversa) {
            eAviso = campo("Aviso cuando baje de ($u)", v.aviso?.let { fmtNum(it) } ?: "")
            eAlerta = campo("Alerta cuando baje de ($u)", v.alerta?.let { fmtNum(it) } ?: "")
        } else {
            eAviso = campo("Aviso (se está acercando) desde ($u)", v.aviso?.let { fmtNum(it) } ?: "")
            eAlerta = campo("Alerta (se pasó) desde ($u)", v.alerta?.let { fmtNum(it) } ?: "")
        }
        if (v.metrica == Metrica.CRECE_DIA || v.metrica == Metrica.CRECE_SEMANA)
            texto("El crecimiento se calcula con las revisiones guardadas: el primer valor aparece después de 24 horas (o 7 días).", col, 12f)
        texto("Podés dejar vacío uno de los dos umbrales.", col, 12f)
        selector("Cada cuánto revisar", HORAS, v.horas, { "Cada $it h" }) { v.horas = it }
        selector("Cómo avisar", Canal.values().toList(), v.canal, { it.etiqueta }) { v.canal = it }
        sActiva = interruptor("Activa", v.activa)
        boton("Guardar") { guardar() }
        if (!nueva) boton("Eliminar") {
            confirmar("Eliminar vigilancia", "¿Eliminar «${v.nombre}»?", "Eliminar") {
                Datos.borrarVigilancia(this, v.id); Historial.quitar(v.id); Avisos.quitar(this, v.id); finish()
            }
        }
    }

    /** Vigilancia de una app en ejecución: sin umbrales; avisa si la app quedó corriendo. */
    private fun dibujarEjecucion() {
        eAviso = null; eAlerta = null; eDias = null
        v.metrica = Metrica.EN_EJECUCION
        if (nueva) {
            val nombres = (if (paquetes.isEmpty() && v.param.isNotBlank()) listOf(v.param) else paquetes)
                .map { Medidor.nombreApp(this, it) }
            texto("Apps: " + if (nombres.isEmpty()) "(sin elegir)" else nombres.joinToString(", "))
            boton("Elegir apps (una vigilancia por cada una)") { leer(); elegirApps(paquetes.ifEmpty { listOfNotNull(v.param.ifBlank { null }) }) { paquetes = it; v.param = ""; dibujar() } }
        } else {
            texto("App: " + if (v.param.isBlank()) "(sin elegir)" else Medidor.nombreApp(this, v.param))
            boton("Elegir app") { leer(); elegirApp { v.param = it; dibujar() } }
        }
        texto("Avisa cuando la app quedó en ejecución (Ajustes deja tocar «Forzar detención»). Con el asistente activado avisa apenas salís de la app y la notificación la detiene en 1 toque.", col, 12f)
        if (!Asistente.activado(this)) {
            texto("⚠ El asistente está apagado: el aviso llega en la revisión periódica y «Forzar detención» solo abre la ficha de la app.", col, 13f)
            boton("Activar el asistente (Accesibilidad)") { leer(); Asistente.abrirAjustes(this) }
        }
        selector("Revisión periódica", HORAS, v.horas, { "Cada $it h" }) { v.horas = it }
        selector("Cómo avisar", Canal.values().toList(), v.canal, { it.etiqueta }) { v.canal = it }
        sActiva = interruptor("Activa", v.activa)
        boton("Guardar") { guardar() }
        if (!nueva) boton("Eliminar") {
            confirmar("Eliminar vigilancia", "¿Eliminar «${v.nombre}»?", "Eliminar") {
                Datos.borrarVigilancia(this, v.id); Historial.quitar(v.id); Avisos.quitar(this, v.id); finish()
            }
        }
    }

    /** Copia de seguridad de WhatsApp del día: sin umbrales; hora de inicio y frecuencia. */
    private fun dibujarBackup() {
        eAviso = null; eAlerta = null; eDias = null
        v.metrica = Metrica.BACKUP_DIA
        texto("Busca la copia de seguridad (nombre exacto) en las carpetas de WhatsApp y, con el acceso a notificaciones, anota cuándo WhatsApp termina de subir la copia a Google. Toma la más nueva de las dos: si no hay ninguna de las últimas 24 horas, o si el archivo más nuevo de la carpeta de copias no tiene ese nombre, avisa «Copia de Seguridad WA Pendiente».", col, 12f)
        eArchivo = campo("Nombre del archivo de la copia", v.archivoBackup, numerico = false)
        texto(Avisos.detalleCopiaWa(this, v.archivoBackup), col, 12f)
        if (!OyenteWa.activado(this)) {
            texto("⚠ Sin el acceso a notificaciones solo mira el archivo local, no la copia en Google.", col, 13f)
            boton("Dar acceso a notificaciones") { leer(); OyenteWa.abrirAjustes(this) }
        }
        selector("Empezar a vigilar cada día desde las", (0..23).toList(), v.horaInicio, { fmtHora(it) + " h" }) { v.horaInicio = it }
        selector("Frecuencia (desde esa hora)", HORAS, v.horas, { "Cada $it h" }) { v.horas = it }
        texto("Antes de esa hora no revisa. Mientras siga pendiente, avisa en cada revisión. «Revisar ahora» la revisa a cualquier hora.", col, 12f)
        if (!Medidor.permisoArchivos(this)) texto("⚠ Falta el permiso de archivos: sin él no puede ver la copia.", col, 13f)
        selector("Si está pendiente", AlFallar.values().toList(), v.alFallar, { it.etiqueta }) { if (it != v.alFallar) { leer(); v.alFallar = it; dibujar() } }
        when (v.alFallar) {
            AlFallar.COPIA_SOLA -> texto("Con el teléfono desbloqueado, el asistente abre WhatsApp → Ajustes → Chats → Copia de seguridad y toca el botón (como mucho cada 20 min). Bloqueado: queda la notificación con «Hacer copia ahora» y se vuelve a intentar en la próxima revisión.", col, 12f)
            AlFallar.PREGUNTAR -> {
                texto("Aparece una pantalla como la de una alarma (también con el teléfono bloqueado) con: Hacer copia ahora, Posponer, Anular (hasta mañana a la hora de inicio) o Ir a DiskAlert.", col, 12f)
                selector("Posponer", listOf(5, 10, 15, 30, 60, 120), v.posponerMin, { "$it min" }) { v.posponerMin = it }
                if (!Avisos.puedePantallaCompleta(this)) {
                    texto("⚠ Falta el permiso «Notificaciones de pantalla completa»: sin él, con el teléfono bloqueado solo llega la notificación.", col, 13f)
                    boton("Dar permiso de pantalla completa") {
                        leer()
                        try { startActivity(android.content.Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT", android.net.Uri.parse("package:$packageName"))) }
                        catch (e: Exception) { aviso("Buscalo en Ajustes → Apps → DiskAlert") }
                    }
                }
            }
            AlFallar.AVISAR -> texto("Solo la notificación, con el botón «Hacer copia ahora».", col, 12f)
        }
        eBoton = campo("Texto del botón de copia en WhatsApp (si hay varios, separados por coma)", v.botonCopia, numerico = false)
        texto("Se toca el primero que aparezca con ese texto exacto (sin importar mayúsculas ni tildes).", col, 12f)
        if (v.alFallar != AlFallar.AVISAR && !Asistente.activado(this)) {
            texto("⚠ Para hacer la copia sola hay que activar el asistente de DiskAlert en Accesibilidad.", col, 13f)
            boton("Activar el asistente") { leer(); Asistente.abrirAjustes(this) }
        }
        boton("Probar la copia ahora") {
            leer()
            if (!Asistente.activado(this)) { aviso("Primero activá el asistente de DiskAlert en Accesibilidad"); Asistente.abrirAjustes(this) }
            else CopiaWa.hacer(this, v, "prueba")
        }
        selector("Cómo avisar", Canal.values().toList(), v.canal, { it.etiqueta }) { v.canal = it }
        sActiva = interruptor("Activa", v.activa)
        boton("Guardar") { guardar() }
        if (!nueva) boton("Eliminar") {
            confirmar("Eliminar vigilancia", "¿Eliminar «${v.nombre}»?", "Eliminar") {
                Datos.borrarVigilancia(this, v.id); Historial.quitar(v.id); Avisos.quitar(this, v.id); finish()
            }
        }
    }

    private fun guardarEjecucion() {
        val lista = if (nueva && paquetes.isNotEmpty()) paquetes else listOfNotNull(v.param.ifBlank { null })
        if (lista.isEmpty()) { aviso("Elegí la app"); return }
        v.aviso = null; v.alerta = 1.0
        for ((i, pkg) in lista.withIndex()) {
            val n = if (i == 0) v else v.copia().also { it.id = java.util.UUID.randomUUID().toString() }
            n.param = pkg
            if (n.nombre.isBlank() || lista.size > 1) n.nombre = "En ejecución: " + Medidor.nombreApp(this, pkg)
            n.ultimaRevision = 0; n.nivel = 0; n.ultimoAviso = 0; n.valor = null; n.error = null
            Datos.guardarVigilancia(this, n)
            Avisos.quitar(this, n.id)
        }
        Thread { try { Motor.revisar(applicationContext, false) } catch (e: Throwable) { } }.start()
        finish()
    }

    override fun onResume() {
        super.onResume()
        // Al volver de Accesibilidad se actualiza el aviso del asistente.
        if (::v.isInitialized && (v.objetivo == Objetivo.EN_EJECUCION || v.objetivo == Objetivo.WA_BACKUP_DIA)) { leer(); dibujar() }
    }

    private fun guardar() {
        leer()
        if (v.objetivo == Objetivo.EN_EJECUCION) { guardarEjecucion(); return }
        if (v.objetivo == Objetivo.WA_BACKUP_DIA) {
            v.aviso = null; v.alerta = 24.0
            if (v.nombre.isBlank()) v.nombre = "Copia de seguridad de WhatsApp"
            if (v.archivoBackup.isBlank()) { aviso("Poné el nombre del archivo de la copia"); return }
            if (v.botonCopia.isBlank()) v.botonCopia = BOTONES_COPIA_WA
            v.pospuestaHasta = 0; v.anuladaHasta = 0; v.ultimoIntentoCopia = 0; v.motivo = null
            Avisos.quitarAlarma(this, v)
        }
        if (v.aviso == null && v.alerta == null) { aviso("Poné al menos un umbral (aviso o alerta)"); return }
        if (v.objetivo == Objetivo.CARPETA && v.param.isBlank()) { aviso("Elegí la carpeta"); return }
        if (v.objetivo == Objetivo.APP && v.param.isBlank()) { aviso("Elegí la app"); return }
        if (v.nombre.isBlank()) {
            val base = when (v.objetivo) {
                Objetivo.APP -> "App " + Medidor.nombreApp(this, v.param)
                Objetivo.CARPETA -> "Carpeta " + v.param.substringAfterLast('/')
                else -> v.objetivo.etiqueta
            }
            v.nombre = base + " · " + v.metrica.etiqueta.lowercase()
        }
        // Al cambiar la configuración se vuelve a revisar y a avisar desde cero.
        v.ultimaRevision = 0; v.nivel = 0; v.ultimoAviso = 0; v.valor = null; v.error = null
        Datos.guardarVigilancia(this, v)
        Avisos.quitar(this, v.id)
        Thread { try { Motor.revisar(applicationContext, false) } catch (e: Throwable) { } }.start()
        finish()
    }
}
