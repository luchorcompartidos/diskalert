package com.luchor.diskalert

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.net.Uri
import android.os.Build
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

enum class AccionApp { FORZAR, CACHE, LIMPIAR, PLAY, COPIA_WA }

class Asistente : AccessibilityService() {

    class Tarea(val pkg: String, val accion: AccionApp, val vig: String?) {
        val desde = System.currentTimeMillis()
        var paso = 0
        var scrolls = 0
        var ficha: String? = null      // paquete de la pantalla de Ajustes donde se encontró el botón
        @Volatile var cache = 0L       // caché medida antes de borrarla (para el total aproximado)
        var vistaDesde = 0L            // cuándo apareció la ficha (se espera a que cargue antes de deslizar)
        var haciaAtras = false         // ya llegó al final deslizando: ahora busca hacia arriba
        var ultimo = 0L                // último toque o deslizamiento (Play Store)
        var firma = ""                 // textos de la pantalla en el deslizamiento anterior (para saber si llegó al final)
        var iguales = 0
        var etapaDesde = System.currentTimeMillis()   // cuándo empezó el paso actual (Play Store: cada paso tiene su espera)
        var reintentos = 0
        var botones: List<String> = emptyList()   // COPIA_WA: textos del botón de WhatsApp
        var origen = ""                           // COPIA_WA: automática / a mano / pantalla de alarma
    }

    companion object {
        @Volatile var instancia: Asistente? = null
        @Volatile var tarea: Tarea? = null
        /** App que el usuario tiene en pantalla (la detención automática no la toca). */
        @Volatile var enPantalla: String? = null
        private const val ESPERA = 15_000L

        private val T_FORZAR = listOf("Forzar detención", "Forzar detencion", "Forzar la detención", "Forzar cierre",
            "Forzar parada", "Force stop", "Force close")
        private val ID_FORZAR = listOf("com.android.settings:id/force_stop_button", "com.android.settings:id/right_button")
        private val T_ACEPTAR = listOf("Aceptar", "OK", "Forzar detención", "Forzar cierre", "Forzar parada", "Sí", "Force stop")
        private val T_ALMACENAMIENTO = listOf("Almacenamiento y caché", "Almacenamiento y memoria caché",
            "Almacenamiento", "Storage & cache", "Storage and cache", "Storage")
        private val T_BORRAR_CACHE = listOf("Borrar memoria caché", "Borrar caché", "Borrar la caché", "Vaciar caché",
            "Limpiar caché", "Clear cache")

        // ---------------------------------------------------------- Rutina «Destrabar Play Store»
        const val PLAY = "com.android.vending"
        const val GMS = "com.google.android.gms"
        private const val ESPERA_PLAY = 45_000L
        // Play Store actual: perfil → «Administrar apps y dispositivo» → «Ver detalles». Play Store viejo (tablets): menú → «Mis apps y juegos».
        private val T_ADMINISTRAR = listOf("Administrar apps y dispositivo", "Administrar apps y el dispositivo",
            "Gestionar apps y dispositivo", "Manage apps & device", "Manage apps and device",
            "Mis apps y juegos", "Mis aplicaciones y juegos", "My apps & games", "My apps and games")
        private val T_VER_DETALLES = listOf("Ver detalles", "Ver los detalles", "See details", "View details")
        // Pantalla «Administrar dispositivo y apps» (Descripción general): mientras se vea, se espera «Ver detalles».
        private val T_RESUMEN = listOf("descripcion general", "buscando actualizaciones", "ver actualizaciones recientes",
            "overview", "checking for updates", "see recent updates")
        private val T_AL_DIA = listOf("estan actualizadas", "apps actualizadas", "up to date")
        /** Espera máxima de cada paso de la rutina en Play Store: llegar al menú, esperar «Ver detalles», deslizar. */
        private fun esperaPlay(paso: Int): Long = when (paso) { 2 -> 180_000L; 3 -> 150_000L; else -> ESPERA_PLAY }
        private val T_PERFIL = listOf("cuenta y config", "menu de la cuenta", "cuenta de google", "accediste como",
            "sesion iniciada", "account and settings", "account menu", "signed in as", "google account",
            "abrir panel", "menu de navegacion", "mostrar menu", "open navigation", "navigation drawer")

        // ---------------------------------------------------------- Copia de seguridad de WhatsApp
        const val WA = "com.whatsapp"
        private const val ESPERA_COPIA = 60_000L
        private val T_MAS_OPCIONES = listOf("Más opciones", "Mas opciones", "More options")
        private val T_AJUSTES = listOf("Ajustes", "Configuración", "Configuracion", "Settings")
        private val T_CHATS = listOf("Chats")
        private val T_COPIA = listOf("Copia de seguridad", "Copia de seguridad de chats", "Copia de seguridad de los chats", "Chat backup")

        /** Abre WhatsApp y va a Ajustes → Chats → Copia de seguridad → botón (uno de [botones], texto exacto). */
        fun copiaWhatsApp(ctx: Context, botones: List<String>, origen: String): Boolean {
            val s = instancia ?: return false
            if (tarea != null || loteActivo || rutinaActiva) return false
            val i = ctx.packageManager.getLaunchIntentForPackage(WA) ?: run {
                Registro.agregar(ctx, "Copia de WhatsApp ($origen): WhatsApp no está instalado"); return false
            }
            tarea = Tarea(WA, AccionApp.COPIA_WA, null).also { it.botones = botones; it.origen = origen }
            s.arrancar()
            Registro.agregar(ctx, "Copia de WhatsApp ($origen): empieza")
            return try {
                // Desde el servicio (Android deja que la accesibilidad abra apps aunque DiskAlert no esté a la vista).
                s.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
                true
            } catch (e: Exception) {
                tarea = null
                Registro.agregar(ctx, "Copia de WhatsApp ($origen): no se pudo abrir WhatsApp")
                false
            }
        }

        private val rutina = ArrayDeque<Pair<String, AccionApp>>()
        @Volatile var rutinaActiva = false
        private val rutinaNotas = ArrayList<String>()

        /** Fuerza la detención de Play Store, borra su caché y la de Servicios de Google Play (sin detenerlos),
         *  abre Play Store, entra a las actualizaciones disponibles («Ver detalles») y baja hasta el final. */
        fun rutinaPlayStore(a: Activity) {
            if (instancia == null) {
                Toast.makeText(a, "Activá el asistente de DiskAlert en Accesibilidad para usar la rutina.", Toast.LENGTH_LONG).show()
                abrirAjustes(a); return
            }
            if (loteActivo) terminarLote(a, false)
            rutina.clear()
            rutina.add(PLAY to AccionApp.FORZAR)
            rutina.add(PLAY to AccionApp.LIMPIAR)
            rutina.add(GMS to AccionApp.LIMPIAR)
            rutina.add(PLAY to AccionApp.PLAY)
            rutinaNotas.clear()
            rutinaHechas = 0; rutinaBytes = 0
            rutinaActiva = true
            Registro.agregar(a, "Rutina «Destrabar Play Store»: empieza")
            siguienteRutina(a.applicationContext)
        }

        fun cortarRutina(ctx: Context, motivo: String) {
            if (!rutinaActiva) return
            rutinaActiva = false
            rutina.clear()
            tarea = null
            anotarRutina(ctx)
            Registro.agregar(ctx, "Rutina «Destrabar Play Store»: cortada ($motivo)")
        }

        fun siguienteRutina(ctx: Context) {
            val s = instancia
            if (!rutinaActiva) return
            if (s == null) { cortarRutina(ctx, "se desactivó el asistente"); return }
            if (rutina.isEmpty()) {
                rutinaActiva = false
                anotarRutina(ctx)
                Registro.agregar(ctx, "Rutina «Destrabar Play Store»: terminó" + (if (rutinaNotas.isEmpty()) "" else " — " + rutinaNotas.joinToString("; ")))
                return
            }
            val (pkg, accion) = rutina.removeFirst()
            val nueva = Tarea(pkg, accion, null)
            // Para el total de espacio liberado: se mide la caché mientras se abre la ficha.
            if (accion == AccionApp.LIMPIAR) Thread { nueva.cache = try { Medidor.tamanio(ctx, pkg)?.cache ?: 0L } catch (e: Throwable) { 0L } }.start()
            tarea = nueva
            s.arrancar()
            try {
                val i = if (accion == AccionApp.PLAY)
                    (ctx.packageManager.getLaunchIntentForPackage(PLAY) ?: throw IllegalStateException("sin Play Store"))
                else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            } catch (e: Exception) {
                tarea = null
                rutinaNotas.add("no se pudo abrir ${if (accion == AccionApp.PLAY) "Play Store" else Medidor.nombreApp(ctx, pkg)}")
                siguienteRutina(ctx)
            }
        }

        @Volatile var rutinaHechas = 0
        @Volatile var rutinaBytes = 0L

        private fun anotarRutina(ctx: Context) {
            if (rutinaHechas > 0) Liberado.agregar(ctx, "Destrabar Play Store", TipoLiberado.CACHE, rutinaHechas, rutinaBytes)
            rutinaHechas = 0; rutinaBytes = 0
        }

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
            Liberado.agregar(ctx, "Caché de apps", TipoLiberado.CACHE, loteHechas, loteBytes)
            if (volver) try {
                ctx.startActivity(Intent(ctx, AppsActivity::class.java).putExtra("resultado", texto)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } catch (e: Exception) { }
        }

        // ---------------------------------------------------------- Detención automática (varias apps)
        private val colaDetener = ArrayDeque<String>()
        @Volatile var detenerActivo = false
        private val detHechas = ArrayList<String>()
        private val detFallas = ArrayList<String>()
        private var detOrigen = ""

        /** Fuerza la detención de varias apps, una por una. Devuelve false si el asistente está apagado u ocupado. */
        fun detenerLote(ctx: Context, pkgs: List<String>, origen: String): Boolean {
            if (instancia == null) return false
            if (tarea != null || loteActivo || rutinaActiva || detenerActivo) return false
            colaDetener.clear(); colaDetener.addAll(pkgs)
            detHechas.clear(); detFallas.clear(); detOrigen = origen
            detenerActivo = colaDetener.isNotEmpty()
            if (detenerActivo) siguienteDetener(ctx.applicationContext)
            return true
        }

        fun siguienteDetener(ctx: Context) {
            val s = instancia
            if (!detenerActivo) return
            if (s == null) { terminarDetener(ctx, "se desactivó el asistente"); return }
            if (colaDetener.isEmpty()) { terminarDetener(ctx, null); return }
            val pkg = colaDetener.removeFirst()
            if (Medidor.enEjecucion(ctx, pkg) != true) { siguienteDetener(ctx); return }   // ya se detuvo
            tarea = Tarea(pkg, AccionApp.FORZAR, null)
            s.arrancar()
            try {
                s.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            } catch (e: Exception) { tarea = null; detFallas.add(Medidor.nombreApp(ctx, pkg)); siguienteDetener(ctx) }
        }

        private fun terminarDetener(ctx: Context, motivo: String?) {
            if (!detenerActivo) return
            detenerActivo = false
            colaDetener.clear()
            val partes = ArrayList<String>()
            if (detHechas.isNotEmpty()) partes.add("detuvo " + detHechas.joinToString(", "))
            if (detFallas.isNotEmpty()) partes.add("no pudo con " + detFallas.joinToString(", "))
            if (motivo != null) partes.add("cortada: $motivo")
            val texto = partes.joinToString("; ").ifEmpty { "ya estaban detenidas" }
            Registro.agregar(ctx, "Detención automática ($detOrigen): $texto")
            DetenerAuto.terminado(ctx, texto.replaceFirstChar { it.uppercase() })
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

    // Al desbloquear: si la detención automática quedó pendiente, aparece su pantalla (USER_PRESENT no llega
    // a receptores del manifiesto desde Android 8, así que lo escucha el asistente mientras está activo).
    private val desbloqueo = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_USER_PRESENT)
                h.postDelayed({ try { DetenerAuto.alDesbloquear(applicationContext) } catch (x: Throwable) { } }, 800)
        }
    }
    private var escuchando = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instancia = this
        try {
            val f = IntentFilter(Intent.ACTION_USER_PRESENT)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(desbloqueo, f, Context.RECEIVER_EXPORTED) else registerReceiver(desbloqueo, f)
            escuchando = true
        } catch (x: Exception) { }
        Thread { try { DetenerAuto.asegurar(applicationContext) } catch (x: Throwable) { } }.start()
    }

    private fun dejarDeEscuchar() {
        if (escuchando) try { unregisterReceiver(desbloqueo) } catch (x: Exception) { }
        escuchando = false
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instancia = null
        dejarDeEscuchar()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instancia = null
        dejarDeEscuchar()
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
        enPantalla = pkg
        val previo = ultimoPkg
        if (pkg == previo) return
        ultimoPkg = pkg
        try { Arranques.abierta(applicationContext, pkg) } catch (x: Throwable) { }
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
        val vencido = when (t.accion) {
            AccionApp.PLAY -> System.currentTimeMillis() - t.etapaDesde > esperaPlay(t.paso)
            AccionApp.COPIA_WA -> System.currentTimeMillis() - t.desde > ESPERA_COPIA
            else -> System.currentTimeMillis() - t.desde > ESPERA
        }
        if (vencido) {
            diagnostico(t)
            fin(t, false, if (t.accion == AccionApp.COPIA_WA) "No se pudo hacer la copia sola: hacela a mano en WhatsApp."
                          else "No se encontró el botón a tiempo: hacelo a mano en la ficha.")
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
            AccionApp.PLAY -> playStore(t, root, paqueteVentana)
            AccionApp.COPIA_WA -> copiaWa(t, root, paqueteVentana)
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
            if (ok) {
                if (rutinaActiva) { rutinaHechas++; if (habilitado) rutinaBytes += t.cache }
                else { loteHechas++; if (habilitado) loteBytes += t.cache }
            }
            h.postDelayed({ fin(t, ok, null) }, 700)
            return
        }
        if (t.paso == 0) {
            val b = buscar(root, T_ALMACENAMIENTO)
            if (b == null) { desplazar(t, root); return }
            if (clic(b)) t.paso = 1
        }
    }

    /** Dentro de Play Store: perfil → «Administrar apps y dispositivo» → «Ver detalles» y desliza hasta el final.
     *  Mira qué hay en pantalla en cada vuelta (no depende de por dónde entró). */
    private fun playStore(t: Tarea, root: AccessibilityNodeInfo, ventana: String) {
        // El menú de la cuenta es una ventana aparte: se busca en todas las ventanas de Play Store (la de arriba primero).
        val raices = raicesDe(PLAY, root, ventana)
        if (raices.isEmpty()) return
        val ahora = System.currentTimeMillis()
        if (t.vistaDesde == 0L) { t.vistaDesde = ahora; t.ultimo = ahora }
        if (ahora - t.ultimo < (if (t.paso == 3) 800 else 1500)) return     // deja que cargue/termine de deslizar
        if (t.paso < 3) {
            val ver = enAlguna(raices) { buscar(it, T_VER_DETALLES) }
            if (ver != null) {
                // Recién en la pantalla que abre «Ver detalles» (la lista de apps a actualizar) se desliza.
                if (tocar(ver)) { t.paso = 3; t.ultimo = ahora + 1500; t.etapaDesde = ahora; t.scrolls = 0; t.iguales = 0; t.firma = "" }
                return
            }
            if (t.paso == 2) {
                val resumen = enAlguna(raices) { contiene(it, T_RESUMEN) } != null
                if (resumen) {
                    // «Administrar dispositivo y apps»: Play Store sigue buscando. Reintenta cada 2 s hasta que aparezca «Ver detalles».
                    if (enAlguna(raices) { contiene(it, T_AL_DIA) } != null && enAlguna(raices) { contiene(it, listOf("buscando", "checking")) } == null) {
                        t.reintentos++
                        if (t.reintentos >= 5) { fin(t, true, "Play Store: todas las apps están actualizadas"); return }
                    }
                    t.ultimo = ahora + 500        // próxima mirada en 2 s
                    return
                }
                // Play Store viejo (tablets): «Mis apps y juegos» abre directo en la lista de «Actualizaciones» (sin «Ver detalles»).
                if (ahora - t.etapaDesde > 5000) { t.paso = 3; t.ultimo = ahora; t.etapaDesde = ahora; t.scrolls = 0; t.iguales = 0; t.firma = "" }
                return
            }
            val adm = enAlguna(raices) { buscar(it, T_ADMINISTRAR) }
            if (adm != null) {
                if (tocar(adm)) { t.paso = 2; t.ultimo = ahora; t.etapaDesde = ahora }
                return
            }
            if (t.paso == 0) {
                val p = enAlguna(raices) { contiene(it, T_PERFIL) }
                if (p != null && tocar(p)) { t.paso = 1; t.ultimo = ahora }
                return
            }
            // Paso 1: el menú no mostró la opción a tiempo → anota la pantalla y entra directo con el atajo de Play Store.
            if (ahora - t.ultimo > 5000) {
                Registro.agregar(applicationContext, "Rutina Play Store: no encontró «Mis apps y juegos». Pantalla: " +
                    raices.joinToString(" || ") { textos(it, 25).joinToString(" | ") })
                try {
                    startActivity(Intent("com.google.android.finsky.VIEW_MY_DOWNLOADS").setPackage(PLAY)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (x: Exception) { }
                t.paso = 2; t.ultimo = ahora; t.etapaDesde = ahora
            }
            return
        }
        // Paso 3: lista de actualizaciones. Desliza la lista principal (la más grande) hasta abajo de todo:
        // termina cuando ya no se puede deslizar y su contenido dejó de cambiar (deja cargar lo que aparece al final).
        val s = enAlguna(raices) { mayorDesplazable(it) }
        val firma = textos(s ?: raices[0], 400).joinToString("|")
        if (t.scrolls > 0 && firma == t.firma) t.iguales++ else t.iguales = 0
        t.firma = firma
        val puede = s != null && s.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
        if (t.scrolls >= 120 || t.iguales >= 3 || (s == null && t.scrolls > 0)) {
            fin(t, true, "Play Store: listo, estás al final de las actualizaciones")
            return
        }
        if (puede) s!!.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) else deslizarGesto(s ?: raices[0])
        t.scrolls++
        t.ultimo = ahora
    }

    /** Raíces de las ventanas de esa app en pantalla (la de arriba primero); si no hay lista de ventanas, la activa. */
    private fun raicesDe(pkg: String, root: AccessibilityNodeInfo, ventana: String): List<AccessibilityNodeInfo> {
        val l = ArrayList<AccessibilityNodeInfo>()
        try {
            val ws = windows.sortedByDescending { it.layer }
            for (w in ws) {
                val r = w.root ?: continue
                if (r.packageName?.toString() == pkg) l.add(r)
            }
        } catch (x: Exception) { }
        if (l.isEmpty() && ventana == pkg) l.add(root)
        return l
    }

    /** WhatsApp: menú ⋮ → «Ajustes» → «Chats» → «Copia de seguridad» → botón configurado (solo texto exacto, para no
     *  tocar por error filas como «Guardar en Google Drive»). Si un paso no se ve, desliza la pantalla buscándolo. */
    private fun copiaWa(t: Tarea, root: AccessibilityNodeInfo, ventana: String) {
        if (t.paso >= 9) return
        val raices = raicesDe(WA, root, ventana)
        if (raices.isEmpty()) return
        val ahora = System.currentTimeMillis()
        if (ahora - t.ultimo < 1200) return          // deja que abra cada pantalla
        fun siguiente(n: Int) { t.paso = n; t.ultimo = ahora; t.vistaDesde = 0; t.scrolls = 0; t.haciaAtras = false }
        when (t.paso) {
            0 -> {
                val aj = enAlguna(raices) { exacto(it, T_AJUSTES) }
                if (aj != null) { if (tocar(aj)) siguiente(1); return }
                val mas = enAlguna(raices) { buscar(it, T_MAS_OPCIONES) }
                if (mas != null && tocar(mas)) t.ultimo = ahora
            }
            1 -> {
                val c = enAlguna(raices) { exacto(it, T_CHATS) }
                if (c != null) { if (tocar(c)) siguiente(2) } else desplazar(t, raices[0])
            }
            2 -> {
                val c = enAlguna(raices) { buscar(it, T_COPIA) }
                if (c != null) { if (tocar(c)) siguiente(3) } else desplazar(t, raices[0])
            }
            3 -> {
                val b = enAlguna(raices) { exacto(it, t.botones) }
                if (b == null) { desplazar(t, raices[0]); return }
                if (!b.isEnabled) return                 // WhatsApp todavía está guardando otra copia
                if (tocar(b)) {
                    t.paso = 9
                    t.firma = (b.text ?: b.contentDescription)?.toString()?.trim() ?: ""
                    h.postDelayed({ fin(t, true, "WhatsApp está haciendo la copia de seguridad") }, 1500)
                }
            }
        }
    }

    /** Nodo cuyo texto o descripción es exactamente uno de los textos (sin acentos ni mayúsculas). */
    private fun exacto(root: AccessibilityNodeInfo, textos: List<String>): AccessibilityNodeInfo? {
        val buscados = textos.map { normal(it) }
        val pila = ArrayList<AccessibilityNodeInfo>(); pila.add(root)
        var vistos = 0
        while (pila.isNotEmpty() && vistos < 2000) {
            val n = pila.removeAt(0); vistos++
            val tx = normal(n.text ?: n.contentDescription)
            if (tx.isNotEmpty() && tx in buscados) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { pila.add(it) }
        }
        return null
    }

    private fun <T> enAlguna(raices: List<AccessibilityNodeInfo>, f: (AccessibilityNodeInfo) -> T?): T? {
        for (r in raices) f(r)?.let { return it }
        return null
    }

    /** La zona deslizable más grande de la pantalla (la lista, no una fila de botones). */
    private fun mayorDesplazable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var mejor: AccessibilityNodeInfo? = null
        var area = 0L
        val r = android.graphics.Rect()
        val pila = ArrayList<AccessibilityNodeInfo>(); pila.add(root)
        var vistos = 0
        while (pila.isNotEmpty() && vistos < 3000) {
            val n = pila.removeAt(pila.size - 1); vistos++
            if (n.isScrollable) {
                n.getBoundsInScreen(r)
                val a = r.width().toLong() * r.height().toLong()
                if (r.height() >= r.width() / 3 && a > area) { area = a; mejor = n }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { pila.add(it) }
        }
        return mejor
    }

    /** Toca el nodo (o su contenedor tocable); si nada se deja tocar, toca su centro con un gesto (Android 7+). */
    private fun tocar(n: AccessibilityNodeInfo): Boolean {
        if (clic(n)) return true
        if (android.os.Build.VERSION.SDK_INT < 24) return false
        val r = android.graphics.Rect(); n.getBoundsInScreen(r)
        if (r.isEmpty) return false
        val p = android.graphics.Path(); p.moveTo(r.exactCenterX(), r.exactCenterY())
        return gesto(p, 80)
    }

    /** Desliza con el dedo de abajo hacia arriba dentro de la zona (Android 7+), para listas que no aceptan «deslizar». */
    private fun deslizarGesto(n: AccessibilityNodeInfo) {
        if (android.os.Build.VERSION.SDK_INT < 24) return
        val r = android.graphics.Rect(); n.getBoundsInScreen(r)
        if (r.isEmpty) return
        val p = android.graphics.Path()
        p.moveTo(r.exactCenterX(), r.top + r.height() * 0.85f)
        p.lineTo(r.exactCenterX(), r.top + r.height() * 0.15f)
        gesto(p, 300)
    }

    @android.annotation.TargetApi(24)
    private fun gesto(p: android.graphics.Path, ms: Long): Boolean = try {
        dispatchGesture(android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, ms)).build(), null, null)
    } catch (x: Exception) { false }

    /** Busca un nodo tocable cuyo texto o descripción contenga alguno de los textos (sin acentos ni mayúsculas). */
    private fun contiene(root: AccessibilityNodeInfo, partes: List<String>): AccessibilityNodeInfo? {
        val pila = ArrayList<AccessibilityNodeInfo>(); pila.add(root)
        var vistos = 0
        while (pila.isNotEmpty() && vistos < 2000) {
            val n = pila.removeAt(0); vistos++
            val t = normal(n.contentDescription ?: n.text)
            if (t.isNotEmpty() && partes.any { t.contains(it) }) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { pila.add(it) }
        }
        return null
    }

    private fun fin(t: Tarea, ok: Boolean, mensaje: String?) {
        if (tarea === t) tarea = null
        h.removeCallbacks(procesar)
        ultimoPkg = null
        if (rutinaActiva) {
            val que = when (t.accion) {
                AccionApp.FORZAR -> "detener Play Store"
                AccionApp.PLAY -> "navegar en Play Store"
                else -> "borrar la caché de ${Medidor.nombreApp(this, t.pkg)}"
            }
            if (!ok) rutinaNotas.add("no se pudo $que" + (if (mensaje != null) " ($mensaje)" else ""))
            if (t.accion == AccionApp.PLAY && mensaje != null) h.post { Toast.makeText(applicationContext, mensaje, Toast.LENGTH_LONG).show() }
            h.postDelayed({ siguienteRutina(applicationContext) }, 500)
            return
        }
        if (t.accion == AccionApp.COPIA_WA) {
            val boton = t.firma.ifBlank { t.botones.joinToString(" / ") }
            Registro.agregar(applicationContext, "Copia de WhatsApp (${t.origen}): " +
                (if (ok) "tocó «$boton»" else "no la pudo hacer (${mensaje ?: "sin detalle"})"))
            // Revisa de nuevo en unos minutos (la subida a Google también la detecta el oyente de notificaciones).
            if (ok) CopiaWa.programarRevision(applicationContext, System.currentTimeMillis() + 3 * 60_000L)
            if (mensaje != null) h.post { Toast.makeText(applicationContext, mensaje, Toast.LENGTH_LONG).show() }
            return
        }
        if (t.accion == AccionApp.FORZAR && detenerActivo) {
            (if (ok) detHechas else detFallas).add(Medidor.nombreApp(this, t.pkg))
            h.postDelayed({ siguienteDetener(applicationContext) }, 900)
            return
        }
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

/** Acceso directo «Destrabar Play Store» (mantener apretado el ícono de DiskAlert): arranca la rutina y se cierra. */
class RutinaPlayActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Asistente.rutinaPlayStore(this)
        finish()
    }
}
