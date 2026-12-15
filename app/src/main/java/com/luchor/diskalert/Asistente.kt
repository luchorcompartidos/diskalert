package com.luchor.diskalert

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

// ---------------------------------------------------------------------------------------------
// Asistente (servicio de accesibilidad). Android no deja que una app fuerce la detención de otra
// ni abra directo la pantalla de «Almacenamiento y caché» de otra app: el asistente abre la ficha
// de la app y toca los botones por el usuario. Además avisa al instante cuando se sale de una app
// vigilada y quedó en ejecución.
// ---------------------------------------------------------------------------------------------

enum class AccionApp { FORZAR, CACHE, LIMPIAR }

class Asistente : AccessibilityService() {

    class Tarea(val pkg: String, val accion: AccionApp, val vig: String?) {
        val desde = System.currentTimeMillis()
        var paso = 0
        var scrolls = 0
        var ficha: String? = null      // paquete de la pantalla de Ajustes donde se encontró el botón
        var cache = 0L                 // caché medida antes de borrarla (para el total aproximado)
        var vistaDesde = 0L            // cuándo apareció la ficha (se espera a que cargue antes de deslizar)
        var haciaAtras = false         // ya llegó al final deslizando: ahora busca hacia arriba
    }

    companion object {
        @Volatile var instancia: Asistente? = null
        @Volatile var tarea: Tarea? = null
        private const val ESPERA = 15_000L

        private val T_FORZAR = listOf("Forzar detención", "Forzar detencion", "Forzar la detención", "Forzar cierre",
            "Forzar parada", "Force stop", "Force close")
        private val ID_FORZAR = listOf("com.android.settings:id/force_stop_button", "com.android.settings:id/right_button")
        private val T_ACEPTAR = listOf("Aceptar", "OK", "Forzar detención", "Forzar cierre", "Forzar parada", "Sí", "Force stop")
        private val T_ALMACENAMIENTO = listOf("Almacenamiento y caché", "Almacenamiento y memoria caché",
            "Almacenamiento", "Storage & cache", "Storage and cache", "Storage")
        private val T_BORRAR_CACHE = listOf("Borrar memoria caché", "Borrar caché", "Borrar la caché", "Vaciar caché",
            "Limpiar caché", "Clear cache")

        // ---------------------------------------------------------- Borrado de caché (una app o en lote)
        private val cola = ArrayDeque<Pair<String, Long>>()
        @Volatile var loteActivo = false
        private var loteHechas = 0
        private var loteBytes = 0L
        private var loteSalteadas = 0

        /** Borra la caché de una o varias apps: abre cada ficha, entra a «Almacenamiento y caché» y toca «Borrar». */
        fun limpiar(a: Activity, apps: List<Pair<String, Long>>) {
            cola.clear()
            cola.addAll(apps.filter { it.first != a.packageName })
            loteHechas = 0; loteBytes = 0; loteSalteadas = 0
            loteActivo = cola.isNotEmpty()
            if (loteActivo) siguienteLimpieza(a.applicationContext)
        }

        fun siguienteLimpieza(ctx: Context) {
            val s = instancia
            if (s == null || cola.isEmpty()) { terminarLote(ctx); return }
            val (pkg, cache) = cola.removeFirst()
            tarea = Tarea(pkg, AccionApp.LIMPIAR, null).also { it.cache = cache }
            s.arrancar()
            try {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            } catch (e: Exception) { tarea = null; loteSalteadas++; siguienteLimpieza(ctx) }
        }

        /** Fin del lote (o corte): registro y vuelta a «Apps y caché» con el resultado. */
        fun terminarLote(ctx: Context, volver: Boolean = true) {
            if (!loteActivo) return
            loteActivo = false
            cola.clear()
            if (tarea?.accion == AccionApp.LIMPIAR) tarea = null
            val texto = "Caché borrada en $loteHechas apps (≈ ${fmtBytes(loteBytes)})" +
                (if (loteSalteadas > 0) "; $loteSalteadas sin poder" else "")
            Registro.agregar(ctx, texto)
            if (volver) try {
                ctx.startActivity(Intent(ctx, AppsActivity::class.java).putExtra("resultado", texto)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } catch (e: Exception) { }
        }

        /** El asistente está activado en Accesibilidad. */
        fun activado(ctx: Context): Boolean {
            val s = try {
                Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            } catch (e: Exception) { null } ?: return false
            val largo = "${ctx.packageName}/${Asistente::class.java.name}"
            val corto = "${ctx.packageName}/.Asistente"
            return s.split(':').any { it.equals(largo, true) || it.equals(corto, true) }
        }

        fun abrirAjustes(a: Activity) {
            try { a.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) { }
        }

        /** Abre la ficha de la app y, si el asistente está activo, hace el resto solo. */
        fun ejecutar(a: Activity, pkg: String, accion: AccionApp, vig: String?, nuevaTarea: Boolean = false) {
            val s = instancia
            if (s != null) {
                tarea = Tarea(pkg, accion, vig)
                s.arrancar()
            } else {
                val t = if (accion == AccionApp.FORZAR) "tocá «Forzar detención»" else "entrá a «Almacenamiento»"
                Toast.makeText(a, "Para hacerlo en 1 toque activá el asistente de DiskAlert (Ajustes de la app). Ahora $t.", Toast.LENGTH_LONG).show()
            }
            try {
                val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                if (nuevaTarea) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                a.startActivity(i)
            } catch (e: Exception) { tarea = null }
        }
    }

    private val h = Handler(Looper.getMainLooper())
    private val procesar = Runnable { paso() }
    private var ultimoPkg: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instancia = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instancia = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instancia = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    fun arrancar() {
        h.removeCallbacks(procesar)
        h.postDelayed(procesar, 600)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null) return
        if (tarea != null) { h.removeCallbacks(procesar); h.postDelayed(procesar, 250); return }
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (ignorar(pkg, e.className?.toString())) return
        val previo = ultimoPkg
        if (pkg == previo) return
        ultimoPkg = pkg
        if (previo == null) return
        // Se salió de una app vigilada: si quedó en ejecución, avisa ya (sin esperar la revisión periódica).
        val vigilada = try {
            Datos.cargar(applicationContext)
            Datos.copiaVigilancias().any { it.activa && it.objetivo == Objetivo.EN_EJECUCION && it.param == previo }
        } catch (x: Throwable) { false }
        if (vigilada) Thread { try { Motor.revisarEjecucion(applicationContext, previo) } catch (x: Throwable) { } }.start()
    }

    /** Ventanas que no cuentan como "cambiar de app": DiskAlert, la barra del sistema, el teclado, diálogos de Android. */
    private fun ignorar(pkg: String, clase: String?): Boolean {
        if (pkg == packageName || pkg == "com.android.systemui" || pkg == "android") return true
        if (clase != null && clase.contains("inputmethod", true)) return true
        val ime = try { Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) } catch (x: Exception) { null }
        return ime != null && ime.substringBefore('/') == pkg
    }

    // ------------------------------------------------------------------ Tareas en la ficha de la app

    private fun paso() {
        val t = tarea ?: return
        if (System.currentTimeMillis() - t.desde > ESPERA) {
            diagnostico(t)
            fin(t, false, "No se encontró el botón a tiempo: hacelo a mano en la ficha.")
            return
        }
        h.postDelayed(procesar, 500)      // vuelve a mirar mientras la tarea siga
        val root = try { rootInActiveWindow } catch (x: Exception) { null } ?: return
        val paqueteVentana = root.packageName?.toString() ?: return
        if (paqueteVentana == packageName) return
        when (t.accion) {
            AccionApp.FORZAR -> forzar(t, root, paqueteVentana)
            AccionApp.CACHE -> cache(t, root, paqueteVentana)
            AccionApp.LIMPIAR -> limpiarCache(t, root, paqueteVentana)
        }
    }

    private fun forzar(t: Tarea, root: AccessibilityNodeInfo, ventana: String) {
        when (t.paso) {
            0 -> {
                if (ventana == t.pkg) return     // todavía se ve la app; la ficha no abrió
                val b = buscarId(root, ID_FORZAR) ?: buscar(root, T_FORZAR)
                if (b == null) { desplazar(t, root); return }
                t.ficha = ventana
                if (!b.isEnabled) {
                    Motor.marcarDetenida(applicationContext, t.pkg)
                    fin(t, true, "${Medidor.nombreApp(this, t.pkg)} ya estaba detenida")
                    atras(ventana)
                    return
                }
                if (clic(b)) t.paso = 1
            }
            1 -> {
                if (ventana != t.ficha) return
                val ok = buscarId(root, listOf("android:id/button1")) ?: buscar(root, T_ACEPTAR) ?: return
                // Si lo único que se ve es otra vez el botón de la ficha (sin diálogo), algunos equipos no confirman.
                if (clic(ok)) {
                    t.paso = 2
                    h.postDelayed({
                        if (Medidor.enEjecucion(applicationContext, t.pkg) == true) {
                            fin(t, false, "No se pudo confirmar la detención de ${Medidor.nombreApp(this, t.pkg)}")
                        } else {
                            Motor.marcarDetenida(applicationContext, t.pkg)
                            Registro.agregar(applicationContext, "Se forzó la detención de ${Medidor.nombreApp(this, t.pkg)}")
                            fin(t, true, "${Medidor.nombreApp(this, t.pkg)}: detenida")
                        }
                        atras(t.ficha)
                    }, 700)
                }
            }
        }
    }

    private fun cache(t: Tarea, root: AccessibilityNodeInfo, ventana: String) {
        if (t.paso == 0) {
            if (ventana == t.pkg) return
            // Android 5: el botón «Borrar caché» está en la misma ficha.
            if (buscar(root, T_BORRAR_CACHE) != null) { fin(t, true, null); return }
            val b = buscar(root, T_ALMACENAMIENTO)
            if (b == null) { desplazar(t, root); return }
            t.ficha = ventana
            if (clic(b)) t.paso = 1
        } else {
            // Ya está en «Almacenamiento y caché»: listo, el usuario toca «Borrar caché».
            if (buscar(root, T_BORRAR_CACHE) != null || System.currentTimeMillis() - t.desde > 4000) fin(t, true, null)
        }
    }

    /** Borrado de caché: entra a «Almacenamiento y caché» y toca «Borrar memoria caché» (nunca «Borrar datos»). */
    private fun limpiarCache(t: Tarea, root: AccessibilityNodeInfo, ventana: String) {
        if (t.paso >= 2 || ventana == t.pkg) return
        val borrar = buscar(root, T_BORRAR_CACHE)
        if (borrar != null) {
            val habilitado = borrar.isEnabled
            val ok = !habilitado || clic(borrar)          // deshabilitado = ya estaba en 0
            t.paso = 2
            if (ok) { loteHechas++; if (habilitado) loteBytes += t.cache }
            h.postDelayed({ fin(t, ok, null) }, 700)
            return
        }
        if (t.paso == 0) {
            val b = buscar(root, T_ALMACENAMIENTO)
            if (b == null) { desplazar(t, root); return }
            if (clic(b)) t.paso = 1
        }
    }

    private fun fin(t: Tarea, ok: Boolean, mensaje: String?) {
        if (tarea === t) tarea = null
        h.removeCallbacks(procesar)
        ultimoPkg = null
        if (t.accion == AccionApp.LIMPIAR) {
            if (!ok) loteSalteadas++
            if (loteActivo) siguienteLimpieza(applicationContext)
            return
        }
        if (mensaje != null) h.post { Toast.makeText(applicationContext, mensaje, if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show() }
    }

    /** Cierra la ficha (solo si sigue en pantalla) para volver adonde estaba el usuario. */
    private fun atras(ficha: String?) {
        val r = try { rootInActiveWindow } catch (x: Exception) { null }
        if (r?.packageName?.toString() == ficha) performGlobalAction(GLOBAL_ACTION_BACK)
    }

    // ------------------------------------------------------------------ Utilidades de nodos

    private fun normal(c: CharSequence?): String =
        java.text.Normalizer.normalize(c?.toString() ?: "", java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").replace('\u00A0', ' ').lowercase().trim()

    /** Textos visibles en la pantalla (para el diagnóstico). */
    private fun textos(root: AccessibilityNodeInfo, max: Int): List<String> {
        val out = ArrayList<String>()
        val pila = ArrayList<AccessibilityNodeInfo>(); pila.add(root)
        var vistos = 0
        while (pila.isNotEmpty() && out.size < max && vistos < 2000) {
            val n = pila.removeAt(0); vistos++
            val t = (n.text ?: n.contentDescription)?.toString()?.trim()
            if (!t.isNullOrEmpty() && t !in out) out.add(t)
            for (i in 0 until n.childCount) n.getChild(i)?.let { pila.add(it) }
        }
        return out
    }

    /** Si no encontró el botón, anota qué veía (para sumar el texto de ese equipo en las listas T_…). */
    private fun diagnostico(t: Tarea) {
        try {
            val r = rootInActiveWindow
            val ventana = r?.packageName?.toString() ?: "?"
            val vistos = if (r != null) textos(r, 40).joinToString(" | ") else "(sin pantalla)"
            Registro.agregar(applicationContext, "Asistente (${t.accion.name.lowercase()}, ${Medidor.nombreApp(this, t.pkg)}): no encontró el botón en el paso ${t.paso}. Pantalla $ventana: $vistos")
        } catch (x: Throwable) { }
    }

    private fun buscar(root: AccessibilityNodeInfo, textos: List<String>): AccessibilityNodeInfo? {
        rapido(root, textos)?.let { return it }
        // Recorrido completo comparando sin acentos ni mayúsculas (algunos equipos no responden bien a la búsqueda rápida).
        val buscados = textos.map { normal(it) }
        var empieza: AccessibilityNodeInfo? = null
        val pila = ArrayList<AccessibilityNodeInfo>(); pila.add(root)
        var vistos = 0
        while (pila.isNotEmpty() && vistos < 2000) {
            val n = pila.removeAt(pila.size - 1); vistos++
            val t = normal(n.text ?: n.contentDescription)
            if (t.isNotEmpty() && !t.contains("datos") && !t.contains("liberar")) {
                if (buscados.any { t == it }) return n
                if (empieza == null && buscados.any { t.startsWith(it) }) empieza = n
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { pila.add(it) }
        }
        return empieza
    }

    private fun rapido(root: AccessibilityNodeInfo, textos: List<String>): AccessibilityNodeInfo? {
        for (t in textos) {
            val l = try { root.findAccessibilityNodeInfosByText(t) } catch (x: Exception) { null } ?: continue
            // Primero coincidencia exacta (sin mayúsculas); después la que empieza igual.
            val exacta = l.firstOrNull { (it.text ?: it.contentDescription)?.toString()?.trim().equals(t, true) }
            if (exacta != null) return exacta
            val empieza = l.firstOrNull { (it.text ?: it.contentDescription)?.toString()?.trim()?.startsWith(t, true) == true }
            if (empieza != null) return empieza
        }
        return null
    }

    private fun buscarId(root: AccessibilityNodeInfo, ids: List<String>): AccessibilityNodeInfo? {
        for (id in ids) {
            val l = try { root.findAccessibilityNodeInfosByViewId(id) } catch (x: Exception) { null } ?: continue
            l.firstOrNull { it.isVisibleToUser }?.let { return it }
        }
        return null
    }

    /** Toca el nodo o el primer contenedor que se pueda tocar. */
    private fun clic(n: AccessibilityNodeInfo): Boolean {
        var x: AccessibilityNodeInfo? = n
        var vueltas = 0
        while (x != null && vueltas < 6) {
            if (x.isClickable) return x.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            x = x.parent
            vueltas++
        }
        return false
    }

    /** Desliza la ficha buscando el botón: espera a que cargue, baja hasta el final y después sube. */
    private fun desplazar(t: Tarea, root: AccessibilityNodeInfo) {
        val ahora = System.currentTimeMillis()
        if (t.vistaDesde == 0L) t.vistaDesde = ahora
        if (ahora - t.vistaDesde < 1500) return
        if (t.scrolls >= 14) return
        val s = desplazable(root, 0) ?: return
        if (!t.haciaAtras) {
            if (t.scrolls < 6 && s.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) { t.scrolls++; return }
            t.haciaAtras = true
        }
        if (s.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) t.scrolls++ else t.scrolls = 14
    }

    private fun desplazable(n: AccessibilityNodeInfo, prof: Int): AccessibilityNodeInfo? {
        if (n.isScrollable) return n
        if (prof > 12) return null
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            desplazable(c, prof + 1)?.let { return it }
        }
        return null
    }
}

/** Pantalla invisible que usa la notificación: arranca la tarea del asistente y se cierra. */
class AccionAppActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg")
        if (pkg != null) {
            Datos.cargar(this)
            Asistente.ejecutar(this, pkg, enumDe(intent.getStringExtra("accion"), AccionApp.FORZAR), intent.getStringExtra("vig"), true)
        }
        finish()
    }
}
