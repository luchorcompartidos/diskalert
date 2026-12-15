package com.luchor.diskalert

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import java.net.HttpURLConnection
import java.net.URL

/** Apps ordenadas por caché o por tamaño total. */
class AppsActivity : Pantalla() {
    private var porCache = true
    private var lista: List<TamApp> = emptyList()
    private var cargado = false
    private var volverDe: String? = null      // app cuya caché se fue a borrar: se vuelve a medir al regresar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Apps y caché"
    }

    override fun onResume() {
        super.onResume()
        if (!Medidor.tieneUso(this)) {
            nuevaColumna()
            texto("Para medir las apps hace falta el «Acceso a uso». En la lista que se abre, buscá DiskAlert y activalo.")
            boton("Dar acceso a uso") { Medidor.pedirUso(this) }
            return
        }
        val vuelta = volverDe
        if (cargado && vuelta != null) {
            volverDe = null
            var t: TamApp? = null
            enSegundoPlano({ t = Medidor.tamanio(this, vuelta) }) {
                t?.let { n -> lista = lista.map { if (it.pkg == n.pkg) n else it } }
                dibujar()
            }
            return
        }
        if (cargado) { dibujar(); return }
        nuevaColumna()
        texto("Midiendo las apps…")
        var l: List<TamApp> = emptyList()
        enSegundoPlano({ l = Medidor.apps(this) }) { lista = l; cargado = true; dibujar() }
    }

    private fun dibujar() {
        nuevaColumna()
        texto("Caché total: ${fmtBytes(lista.sumOf { it.cache })} · ${lista.size} apps")
        val asis = Asistente.activado(this)
        texto(if (asis) "Tocá una app para ir directo a «Almacenamiento y caché» y tocar «Borrar caché». Mantenela apretada para vigilarla o forzar su detención."
              else "Android no deja que otra app borre la caché: tocá una app para abrir su ficha (Almacenamiento → Borrar caché). Con el asistente activado se entra directo a la caché. Mantenela apretada para vigilarla o forzar su detención.", col, 12f)
        if (!asis) boton("Activar el asistente (Accesibilidad)") { Asistente.abrirAjustes(this) }
        selector("Ordenar por", listOf(true, false), porCache, { if (it) "Caché" else "Tamaño total" }) { c ->
            if (c != porCache) { porCache = c; dibujar() }
        }
        boton("Volver a medir") { cargado = false; onResume() }
        val orden = if (porCache) lista.sortedByDescending { it.cache } else lista.sortedByDescending { it.total }
        for (a in orden.take(200)) {
            val c = tarjeta(0)
            texto(a.nombre, c, 15f).setTypeface(null, android.graphics.Typeface.BOLD)
            texto("Caché ${fmtBytes(a.cache)} · Total ${fmtBytes(a.total)}", c, 13f)
            c.setOnClickListener { volverDe = a.pkg; Asistente.ejecutar(this, a.pkg, AccionApp.CACHE, null) }
            c.setOnLongClickListener {
                AlertDialog.Builder(this).setTitle(a.nombre)
                    .setItems(arrayOf("Vigilar el tamaño de esta app", "Avisar cuando quede en ejecución",
                        "Forzar detención", "Abrir la ficha de la app")) { _, i ->
                        when (i) {
                            0, 1 -> startActivity(Intent(this, EditarVigilanciaActivity::class.java)
                                .putExtra("objetivo", (if (i == 0) Objetivo.APP else Objetivo.EN_EJECUCION).name).putExtra("param", a.pkg))
                            2 -> Asistente.ejecutar(this, a.pkg, AccionApp.FORZAR, null)
                            else -> Medidor.abrirFichaApp(this, a.pkg)
                        }
                    }.show()
                true
            }
        }
    }
}

class PapeleraActivity : Pantalla() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Papelera"
    }

    override fun onResume() { super.onResume(); dibujar() }

    private fun dibujar() {
        nuevaColumna()
        val items = Papelera.lista()
        texto("${items.size} archivos · ${fmtBytes(Papelera.total())}. Mientras están acá siguen ocupando lugar; se borran solos a los ${Datos.diasPapelera} días.")
        if (items.isNotEmpty()) {
            boton("Vaciar papelera") {
                confirmar("Vaciar papelera", "¿Borrar definitivamente ${items.size} archivos (${fmtBytes(Papelera.total())})?", "Vaciar") {
                    var b = 0L
                    enSegundoPlano({ b = Papelera.vaciar(this) }) {
                        Registro.agregar(this, "Papelera vaciada a mano (${fmtBytes(b)})"); dibujar()
                    }
                }
            }
            boton("Restaurar todo") {
                confirmar("Restaurar todo", "¿Devolver ${items.size} archivos a su carpeta original?", "Restaurar") {
                    var n = 0
                    enSegundoPlano({ items.forEach { if (Papelera.restaurar(this, it)) n++ } }) {
                        Registro.agregar(this, "Papelera: se restauraron $n archivos"); dibujar()
                    }
                }
            }
        }
        for (item in items.take(500)) {
            val c = tarjeta(0)
            texto(item.nombre, c, 14f)
            texto("${item.original.substringBeforeLast('/')} · ${fmtBytes(item.bytes)} · ${fmtFecha(item.fecha)}", c, 12f)
            c.setOnClickListener {
                AlertDialog.Builder(this).setTitle(item.nombre)
                    .setItems(arrayOf("Restaurar", "Borrar definitivamente")) { _, i ->
                        if (i == 0) aviso(if (Papelera.restaurar(this, item)) "Restaurado" else "No se pudo restaurar")
                        else Papelera.borrar(this, item)
                        dibujar()
                    }.show()
            }
        }
        if (items.size > 500) texto("… y ${items.size - 500} más.", col, 12f)
    }
}

class RegistroActivity : Pantalla() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Registro"
        dibujar()
    }

    private fun dibujar() {
        nuevaColumna()
        val l = Registro.todas(this)
        if (l.isEmpty()) texto("Todavía no hay nada registrado.")
        else texto(l.joinToString("\n\n"), col, 13f)
        if (l.isNotEmpty()) boton("Limpiar registro") { confirmar("Limpiar", "¿Borrar el registro?") { Registro.limpiar(this); dibujar() } }
    }
}

class AjustesActivity : Pantalla() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Ajustes"
    }

    override fun onResume() { super.onResume(); dibujar() }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        dibujar()
    }

    private fun dibujar() {
        nuevaColumna()
        titulo("Permisos")
        val archivos = Medidor.permisoArchivos(this)
        texto((if (archivos) "✓" else "✗") + " Archivos" + if (Build.VERSION.SDK_INT >= 30) " («Acceso a todos los archivos»)" else "")
        if (!archivos) boton("Dar permiso de archivos") { Medidor.pedirArchivos(this) }
        val uso = Medidor.tieneUso(this)
        texto((if (uso) "✓" else "✗") + " Acceso a uso (tamaño y caché de las apps)")
        if (!uso) boton("Dar acceso a uso") { Medidor.pedirUso(this) }
        if (Build.VERSION.SDK_INT >= 33) {
            val notif = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            texto((if (notif) "✓" else "✗") + " Notificaciones")
            if (!notif) boton("Permitir notificaciones") { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 20) }
        }

        val asis = Asistente.activado(this)
        texto((if (asis) "✓" else "✗") + " Asistente de DiskAlert (Accesibilidad): forzar detención en 1 toque, ir directo a la caché y avisar al salir de una app vigilada")
        if (!asis) {
            boton("Activar el asistente") { Asistente.abrirAjustes(this) }
            if (Build.VERSION.SDK_INT >= 33) texto("Si Android dice «Configuración restringida»: Ajustes → Apps → DiskAlert → menú ⋮ → «Permitir configuración restringida», y volvé a activarlo.", col, 12f)
        }

        titulo("Auto-borrado")
        val sw = interruptor("Pausar todo el auto-borrado (las reglas automáticas pasan a pedir confirmación)", Datos.pausaAuto)
        sw.setOnCheckedChangeListener { _, v -> Datos.pausaAuto = v; Datos.guardar(this) }
        selector("La papelera se vacía sola a los", listOf(7, 15, 30, 60, 90), Datos.diasPapelera, { "$it días" }) {
            if (it != Datos.diasPapelera) { Datos.diasPapelera = it; Datos.guardar(this) }
        }

        titulo("Excluidos")
        texto("Archivos y carpetas que DiskAlert no cuenta ni borra. Tocá uno para quitarlo de la lista.", col, 12f)
        val ex = Datos.copiaExcluidos()
        if (ex.isEmpty()) texto("(ninguno)", col, 13f)
        for (e in ex) {
            val t = texto(e.removePrefix(Medidor.ext().path), col, 13f)
            t.setOnClickListener { confirmar("Quitar exclusión", e, "Quitar") { Datos.quitarExcluido(this, e); dibujar() } }
        }
        boton("+ Excluir una carpeta") { elegirCarpeta("") { Datos.agregarExcluidos(this, listOf(it)); dibujar() } }

        titulo("Versión")
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "?"
        texto("DiskAlert ${versionApp(this)} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · $abi", col, 13f)
        boton("Buscar versión nueva") { buscarVersion() }
        boton("Ver cambios de cada versión (Releases)") { abrirWeb("https://github.com/$REPO/releases") }
    }

    private fun abrirWeb(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) { aviso("No hay navegador") }
    }

    private fun buscarVersion() {
        var ultima: String? = null
        aviso("Consultando…")
        enSegundoPlano({ ultima = ultimaVersion() }) {
            val u = ultima
            val actual = versionApp(this)
            when {
                u == null -> aviso("No se pudo consultar GitHub")
                comparar(u, actual) > 0 || !actual.first().isDigit() ->
                    AlertDialog.Builder(this).setTitle("Versión $u disponible")
                        .setMessage("Tenés la $actual. Se baja el instalador desde GitHub y Android pide confirmar la instalación.")
                        .setPositiveButton("Descargar") { _, _ -> abrirWeb("https://github.com/$REPO/releases/latest/download/diskalert.apk") }
                        .setNegativeButton("Después", null).show()
                else -> aviso("Ya tenés la última versión ($actual)")
            }
        }
    }

    private fun ultimaVersion(): String? = try {
        val c = URL("https://github.com/$REPO/releases/latest").openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 10000; c.readTimeout = 10000
        val loc = c.getHeaderField("Location")
        c.disconnect()
        loc?.substringAfterLast("/tag/v", "")?.takeIf { it.isNotBlank() }
    } catch (e: Exception) { null }

    private fun comparar(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0)
            if (d != 0) return d
        }
        return 0
    }
}
