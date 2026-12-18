package com.luchor.diskalert

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL

enum class OrdenCache(val etiqueta: String) { CACHE(ET_CACHE), APP(ET_TAM_APP), APP_CACHE(ET_TAM_APP_CACHE) }

/** Apps ordenadas por caché, tamaño de app o app + caché, con borrado de caché (una app o en lote). */
class AppsActivity : Pantalla() {
    private var orden = OrdenCache.CACHE
    private var lista: List<TamApp> = emptyList()
    private var cargado = false
    private var volverDe: String? = null      // app cuya caché se fue a borrar: se vuelve a medir al regresar
    private val abiertas = HashSet<String>()   // categorías desplegadas (se recuerdan mientras la pantalla está abierta)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Apps y caché"
        mostrarResultado(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        mostrarResultado(intent)
    }

    /** Al volver de un borrado de caché: aviso y volver a medir todo. */
    private fun mostrarResultado(i: Intent?) {
        val r = i?.getStringExtra("resultado") ?: return
        i?.removeExtra("resultado")
        aviso(r)
        cargado = false
        volverDe = null
    }

    override fun onResume() {
        super.onResume()
        if (Asistente.loteActivo) Asistente.terminarLote(this, false)   // volvió a mano: se corta el lote
        if (Asistente.rutinaActiva) Asistente.cortarRutina(this, "volviste a DiskAlert")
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
        if (cargado) dibujar() else medir()
    }

    private fun medir() {
        nuevaColumna()
        texto("Midiendo las apps…")
        var l: List<TamApp> = emptyList()
        enSegundoPlano({ l = Medidor.apps(this) }) { lista = l; cargado = true; dibujar() }
    }

    private fun umbral(): Int = umbralCache(this)

    /** Borra la caché con el asistente; sin él, abre la ficha (como antes). */
    private fun borrarCache(apps: List<TamApp>) {
        if (!Asistente.activado(this) || Asistente.instancia == null) {
            if (apps.size == 1) { volverDe = apps[0].pkg; Asistente.ejecutar(this, apps[0].pkg, AccionApp.CACHE, null) }
            else pedirAsistente()
            return
        }
        Asistente.limpiar(this, apps.map { it.pkg to it.cache })
    }

    /** Rutina: detener Play Store, borrar su caché y la de Servicios de Google Play, abrir las actualizaciones y bajar al final. */
    private fun rutinaPlay() {
        if (!Asistente.activado(this) || Asistente.instancia == null) { pedirAsistente(); return }
        confirmar("Destrabar Play Store", "DiskAlert va a: 1) forzar la detención de Play Store, 2) borrar su caché, 3) borrar la caché de Servicios de Google Play (sin detenerlo), 4) abrir Play Store, 5) entrar a «Administrar apps y dispositivo» → «Ver detalles» y 6) bajar hasta el final. No toques la pantalla hasta que termine. También está como acceso directo: mantené apretado el ícono de DiskAlert.", "Empezar") {
            Asistente.rutinaPlayStore(this)
        }
    }

    private fun pedirAsistente() {
        AlertDialog.Builder(this).setTitle("Activar el asistente")
            .setMessage("Para borrar la caché sin tocar nada en cada app, activá «DiskAlert» en Ajustes → Accesibilidad (puede estar dentro de «Apps instaladas» o «Servicios descargados»). Solo actúa cuando se lo pedís y nunca toca «Borrar datos».")
            .setPositiveButton("Ir a Accesibilidad") { _, _ -> Asistente.abrirAjustes(this) }
            .setNegativeButton("Cancelar", null).show()
    }

    /** Pide confirmar y borra en lote la caché de varias apps (las que tienen caché). */
    private fun borrarLote(apps: List<TamApp>, que: String) {
        val conCache = apps.filter { it.cache > 0 }.sortedByDescending { it.cache }
        if (conCache.isEmpty()) { aviso("Ninguna app de $que tiene caché para borrar"); return }
        if (!Asistente.activado(this)) { pedirAsistente(); return }
        confirmar("Borrar caché de $que", "Se van a abrir una por una las fichas de ${conCache.size} apps (≈ ${fmtBytes(conCache.sumOf { it.cache })}) y DiskAlert va a tocar «Borrar memoria caché» en cada una. No toques la pantalla hasta que vuelva a DiskAlert.", "Empezar") {
            borrarCache(conCache)
        }
    }

    private fun ordenar(l: List<TamApp>) = when (orden) {
        OrdenCache.CACHE -> l.sortedByDescending { it.cache }
        OrdenCache.APP -> l.sortedByDescending { it.app }
        OrdenCache.APP_CACHE -> l.sortedByDescending { it.total }
    }

    private fun dibujar() {
        nuevaColumna()
        texto("Caché total: ${fmtBytes(lista.sumOf { it.cache })} · ${lista.size} apps")
        val asis = Asistente.activado(this)
        texto(if (asis) "Tocá una app y DiskAlert borra su caché solo (entra a «Almacenamiento y caché» y toca «Borrar memoria caché»). Mantenela apretada para más opciones."
              else "Android no deja que otra app borre la caché: tocá una app para abrir su ficha (Almacenamiento → Borrar caché). Con el asistente activado, DiskAlert la borra solo. Mantenela apretada para más opciones.", col, 12f)
        if (!asis) boton("Activar el asistente (Accesibilidad)") { Asistente.abrirAjustes(this) }
        selector("Ordenar por (mayor arriba)", OrdenCache.values().toList(), orden, { it.etiqueta }) { c ->
            if (c != orden) { orden = c; dibujar() }
        }
        boton("Volver a medir") { medir() }
        boton("Destrabar Play Store") { rutinaPlay() }

        // ---- Apps con caché grande (≥ umbral, configurable en Ajustes)
        val mb = umbral()
        val limite = mb * 1048576L
        val grandes = ordenar(lista.filter { it.cache >= limite })
        val resto = lista.filter { it.cache < limite }
        titulo("Caché de $mb MB o más · ${grandes.size} apps (≈ ${fmtBytes(grandes.sumOf { it.cache })})")
        texto("El tamaño se cambia en Ajustes → «Apps y caché».", col, 12f).setOnClickListener {
            startActivity(Intent(this, AjustesActivity::class.java))
        }
        if (grandes.isEmpty()) texto("Ninguna app llega a $mb MB de caché.", col, 13f)
        else {
            boton("Borrar caché de estas ${grandes.size} apps") { borrarLote(grandes, "las apps de $mb MB o más") }
            for (a in grandes.take(200)) tarjetaApp(a, col)
        }

        // ---- El resto, agrupado por categoría (colapsable, con borrado de toda la categoría)
        titulo("Menos de $mb MB · ${resto.size} apps (≈ ${fmtBytes(resto.sumOf { it.cache })})")
        if (resto.isEmpty()) return
        texto("Tocá una categoría para ver sus apps. «Borrar» borra la caché de toda la categoría sin abrirla.", col, 12f)
        val grupos = resto.groupBy { it.categoria }.entries.sortedByDescending { e -> e.value.sumOf { it.cache } }
        for ((cat, apps) in grupos) {
            val abierta = cat in abiertas
            val fila = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setGravity(Gravity.CENTER_VERTICAL)
                setBackgroundColor(colorNivel(-1))
                setPadding(dp(8), dp(2), dp(4), dp(2))
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.setMargins(0, dp(6), 0, dp(2))
                layoutParams = lp
            }
            col.addView(fila)
            val t = TextView(this).apply {
                text = "${if (abierta) "▾" else "▸"} $cat\n${apps.size} apps · ≈ ${fmtBytes(apps.sumOf { it.cache })}"
                textSize = 15f; setPadding(0, dp(8), 0, dp(8)); setTypeface(null, Typeface.BOLD)
                setOnClickListener { if (abierta) abiertas.remove(cat) else abiertas.add(cat); dibujar() }
            }
            fila.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val b = Button(this).apply {
                text = "Borrar"; isAllCaps = false
                isEnabled = apps.any { it.cache > 0 }
                setOnClickListener { borrarLote(apps, "«$cat»") }
            }
            fila.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (abierta) for (a in ordenar(apps)) tarjetaApp(a, col)
        }
    }

    private fun tarjetaApp(a: TamApp, padre: ViewGroup) {
        val c = tarjeta(0, padre)
        c.orientation = LinearLayout.HORIZONTAL
        c.setGravity(Gravity.CENTER_VERTICAL)
        c.addView(iconoApp(a.pkg))
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        texto(a.nombre, t, 15f).setTypeface(null, Typeface.BOLD)
        texto(fmtTamanios(a.app, a.cache, a.total), t, 13f)
        c.setOnClickListener { borrarCache(listOf(a)) }
        c.setOnLongClickListener {
            AlertDialog.Builder(this).setTitle(a.nombre)
                .setItems(arrayOf("Vigilar el tamaño de esta app", "Avisar cuando quede en ejecución",
                    "Forzar detención", "Ir a «Almacenamiento y caché» (sin borrar)", "Abrir la ficha de la app")) { _, i ->
                    when (i) {
                        0, 1 -> startActivity(Intent(this, EditarVigilanciaActivity::class.java)
                            .putExtra("objetivo", (if (i == 0) Objetivo.APP else Objetivo.EN_EJECUCION).name).putExtra("param", a.pkg))
                        2 -> Asistente.ejecutar(this, a.pkg, AccionApp.FORZAR, null)
                        3 -> { volverDe = a.pkg; Asistente.ejecutar(this, a.pkg, AccionApp.CACHE, null) }
                        else -> Medidor.abrirFichaApp(this, a.pkg)
                    }
                }.show()
            true
        }
    }
}

/** Caché a partir de la cual una app va arriba en «Apps y caché» (MB). Se cambia en Ajustes. */
val OPCIONES_UMBRAL_CACHE = listOf(5, 10, 20, 30, 50, 100, 200, 500)
fun umbralCache(ctx: Context): Int = ctx.getSharedPreferences("ajustes", Context.MODE_PRIVATE).getInt("umbralCacheGrandeMb", 30)
fun guardarUmbralCache(ctx: Context, mb: Int) =
    ctx.getSharedPreferences("ajustes", Context.MODE_PRIVATE).edit().putInt("umbralCacheGrandeMb", mb).apply()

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

        val oyente = OyenteWa.activado(this)
        texto((if (oyente) "✓" else "✗") + " Acceso a notificaciones: saber cuándo WhatsApp terminó de subir la copia a Google (solo lee las de WhatsApp)")
        if (!oyente) {
            boton("Dar acceso a notificaciones") { OyenteWa.abrirAjustes(this) }
            if (Build.VERSION.SDK_INT >= 33) texto("Si Android dice «Configuración restringida»: Ajustes → Apps → DiskAlert → menú ⋮ → «Permitir configuración restringida», y volvé a activarlo.", col, 12f)
        }

        titulo("Apps y caché")
        selector("Arriba van las apps con caché de al menos (el resto se agrupa por categoría)", OPCIONES_UMBRAL_CACHE, umbralCache(this), { "$it MB" }) {
            if (it != umbralCache(this)) guardarUmbralCache(this, it)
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
