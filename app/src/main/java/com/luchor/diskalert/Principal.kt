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
            texto("${v.metrica.etiqueta}: $umbrales · cada ${v.horas} h$revisado", c, 12f)
            c.setOnClickListener { startActivity(Intent(this, EditarVigilanciaActivity::class.java).putExtra("id", v.id)) }
            if (v.objetivo.deArchivos) c.setOnLongClickListener {
                startActivity(Intent(this, ExplorarActivity::class.java)
                    .putExtra("objetivo", v.objetivo.name).putExtra("param", v.param).putExtra("filtro", v.filtro.name))
                true
            }
        }
        texto("Tocá una vigilancia para editarla; mantenela apretada para explorar sus archivos.", col, 12f)
        boton("+ Agregar vigilancia") { startActivity(Intent(this, EditarVigilanciaActivity::class.java)) }
        boton("Revisar ahora") { revisar(true) }

        titulo("Herramientas")
        boton("Explorar archivos por período") { startActivity(Intent(this, ExplorarActivity::class.java)) }
        boton("Apps y caché") { startActivity(Intent(this, AppsActivity::class.java)) }
        boton("Reglas de borrado (${Datos.reglas.size})") { startActivity(Intent(this, ReglasActivity::class.java)) }
        boton("Papelera (${fmtBytes(Papelera.total())})") { startActivity(Intent(this, PapeleraActivity::class.java)) }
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
    private var eDias: android.widget.EditText? = null
    private var eAviso: android.widget.EditText? = null
    private var eAlerta: android.widget.EditText? = null
    private var sActiva: android.widget.Switch? = null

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
        eDias?.let { v.dias = parseNum(it.text.toString())?.toInt() ?: v.dias }
        eAviso?.let { v.aviso = parseNum(it.text.toString()) }
        eAlerta?.let { v.alerta = parseNum(it.text.toString()) }
        sActiva?.let { v.activa = it.isChecked }
    }

    private fun dibujar() {
        nuevaColumna()
        eDias = null
        eNombre = campo("Nombre (opcional)", v.nombre, numerico = false)
        selector("Qué vigilar", Objetivo.values().toList(), v.objetivo, { it.etiqueta }) { o ->
            if (o != v.objetivo) {
                leer(); v.objetivo = o; v.param = ""
                if (v.metrica !in Metrica.para(o)) v.metrica = Metrica.para(o).first()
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

    private fun guardar() {
        leer()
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
