package com.luchor.diskalert

import android.app.AppOpsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import java.text.Normalizer
import java.util.Calendar

// ---------------------------------------------------------------------------------------------
// «Buscar app»: filtra las apps instaladas por texto y abre la ficha de Ajustes de la elegida.
// «Apps en ejecución»: apps que corrieron desde su última detención forzada, ordenables; tocar una
// fuerza su detención con el asistente. Android no deja ver la memoria (RAM) de otras apps.
// ---------------------------------------------------------------------------------------------

class FilaApp(val pkg: String, val nombre: String, val sistema: Boolean) {
    var ultimoUso = 0L
    var usoHoy = 0L
    var uso7 = 0L
    var inicio = 0L              // en ejecución desde (0 = no se sabe)
    var inicioAprox = false      // true = «al menos desde»
    @Volatile var tam = -1L
    @Volatile var cache = -1L
    val clave: String = sinTildes("$nombre $pkg")
    /** Tamaño de la app sin la caché (-1 si todavía no se midió). `tam` es app + caché. */
    val app: Long get() = if (tam < 0) -1L else (tam - cache.coerceAtLeast(0)).coerceAtLeast(0)
}

// Nombres de los criterios de tamaño, iguales en todas las pantallas que ordenan apps.
const val ET_TAM_APP = "Tamaño de app (sin caché)"
const val ET_TAM_APP_CACHE = "Tamaño de app + caché"
const val ET_CACHE = "Caché"

/** Texto de tamaños de una app: «App … · Caché … · App + caché …». */
fun fmtTamanios(app: Long, cache: Long, total: Long) =
    "App ${fmtBytes(app)} · Caché ${fmtBytes(cache)} · App + caché ${fmtBytes(total)}"

fun sinTildes(s: String): String =
    Normalizer.normalize(s.lowercase(ES), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

fun fmtDuracion(ms: Long): String {
    val min = ms / 60_000
    return when {
        min < 1 -> "menos de 1 min"
        min < 60 -> "$min min"
        min < 1440 -> "${min / 60} h ${min % 60} min"
        else -> "${min / 1440} d ${(min % 1440) / 60} h"
    }
}

fun esSistema(i: ApplicationInfo): Boolean =
    (i.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0

/** Lista con buscador fijo arriba (fuera del desplazamiento) y opciones debajo. */
abstract class PantallaLista : Pantalla() {
    lateinit var cabecera: LinearLayout
    lateinit var lista: ListView
    lateinit var estado: TextView
    var filas: List<FilaApp> = emptyList()
    var vista: List<FilaApp> = emptyList()

    fun armar() {
        val raiz = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cabecera = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        raiz.addView(cabecera)
        estado = TextView(this).apply { textSize = 13f; setPadding(dp(16), dp(4), dp(16), dp(4)) }
        raiz.addView(estado)
        lista = ListView(this)
        lista.adapter = adaptador
        raiz.addView(lista, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(raiz)
    }

    abstract fun detalle(f: FilaApp): String

    fun usoPermitido(): Boolean = try {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
    } catch (e: Throwable) { false }

    val adaptador = object : BaseAdapter() {
        override fun getCount() = vista.size
        override fun getItem(p: Int) = vista[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, conv: View?, padre: ViewGroup?): View {
            val v = (conv as? LinearLayout) ?: nuevaFilaApp()
            val f = vista[p]
            llenarFilaApp(v, f.pkg, f.nombre, detalle(f))
            return v
        }
    }
}

// ------------------------------------------------------------------ Buscar app

enum class OrdenBuscar(val etiqueta: String) {
    APP(ET_TAM_APP), APP_CACHE(ET_TAM_APP_CACHE), CACHE(ET_CACHE), NOMBRE("Nombre")
}

class BuscarAppsActivity : PantallaLista() {
    private val CLAVE_ORDEN = "ordenBuscar"
    private var orden = OrdenBuscar.APP
    private lateinit var busca: EditText
    private var conSistema = false
    @Volatile private var midiendo = false
    private var sinPermisoTam = false
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Buscar app"
        armar()
        busca = EditText(this).apply {
            hint = "Escribí parte del nombre…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
        }
        cabecera.addView(busca)
        orden = enumDe(getSharedPreferences("ajustes", Context.MODE_PRIVATE).getString(CLAVE_ORDEN, null), OrdenBuscar.APP)
        selector("Ordenar por (mayor arriba)", OrdenBuscar.values().toList(), orden, { it.etiqueta }, cabecera) {
            if (it != orden) {
                orden = it
                getSharedPreferences("ajustes", Context.MODE_PRIVATE).edit().putString(CLAVE_ORDEN, it.name).apply()
                filtrar()
            }
        }
        val sw = Switch(this).apply { text = "Mostrar apps del sistema"; textSize = 14f; setPadding(0, dp(6), 0, dp(6)) }
        cabecera.addView(sw)
        sw.setOnCheckedChangeListener { _, b -> conSistema = b; filtrar() }
        busca.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { filtrar() }
        })
        lista.setOnItemClickListener { _, _, p, _ -> Medidor.abrirFichaApp(this, vista[p].pkg) }
        lista.setOnItemLongClickListener { _, _, p, _ ->
            val f = vista[p]
            confirmar("Forzar detención", "¿Forzar la detención de ${f.nombre}?", "Forzar") {
                Asistente.ejecutar(this, f.pkg, AccionApp.FORZAR, null)
            }
            true
        }
        estado.text = "Cargando apps…"
        enSegundoPlano({
            val pm = packageManager
            filas = pm.getInstalledApplications(0)
                .filter { it.packageName != packageName }
                .map { FilaApp(it.packageName, try { it.loadLabel(pm).toString() } catch (e: Exception) { it.packageName }, esSistema(it)) }
                .sortedBy { sinTildes(it.nombre) }
        }) { filtrar(); medirTamanios() }
    }

    override fun detalle(f: FilaApp): String {
        val ej = if (Medidor.enEjecucion(this, f.pkg) == true) " · en ejecución" else ""
        val tam = when {
            f.tam >= 0 -> fmtTamanios(f.app, f.cache, f.tam)
            sinPermisoTam -> "Tamaño: falta «Acceso a uso»"
            else -> "Midiendo tamaño…"
        }
        return "${f.pkg}\n$tam$ej"
    }

    /**
     * Mide tamaño ocupado y caché de cada app en segundo plano (primero las que se ven, después el resto)
     * y va refrescando la lista. Android 8+ necesita «Acceso a uso»; Android 5–7.1 no.
     */
    private fun medirTamanios() {
        if (midiendo) return
        sinPermisoTam = Build.VERSION.SDK_INT >= 26 && !usoPermitido()
        if (sinPermisoTam) { adaptador.notifyDataSetChanged(); return }
        midiendo = true
        val visibles = vista.toHashSet()
        val pendientes = vista + filas.filter { it !in visibles }
        filtrar()   // muestra el aviso de que el orden se completa al terminar
        Thread {
            var n = 0
            for (f in pendientes) {
                if (isFinishing || isDestroyed()) break
                if (f.tam >= 0) continue
                val t = Medidor.tamanio(this, f.pkg)
                f.cache = t?.cache ?: 0L
                f.tam = t?.total ?: 0L
                if (++n % 15 == 0) h.post { adaptador.notifyDataSetChanged() }
            }
            midiendo = false
            h.post { if (!isFinishing) filtrar() }   // al terminar de medir se ordena por tamaño
        }.start()
    }

    private fun filtrar() {
        val q = sinTildes(busca.text.toString().trim())
        val partes = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val l = filas.filter { (conSistema || !it.sistema) && partes.all { p -> it.clave.contains(p) } }
        val porNombre = compareBy<FilaApp> { sinTildes(it.nombre) }
        // Las que todavía no se midieron (-1) quedan abajo.
        vista = when (orden) {
            OrdenBuscar.APP -> l.sortedWith(compareByDescending<FilaApp> { it.app }.then(porNombre))
            OrdenBuscar.APP_CACHE -> l.sortedWith(compareByDescending<FilaApp> { it.tam }.then(porNombre))
            OrdenBuscar.CACHE -> l.sortedWith(compareByDescending<FilaApp> { it.cache }.then(porNombre))
            OrdenBuscar.NOMBRE -> l.sortedWith(porNombre)
        }
        val aviso = if (midiendo && orden != OrdenBuscar.NOMBRE) " · midiendo tamaños: el orden se completa al terminar" else ""
        estado.text = "${vista.size} apps$aviso · tocá una para abrir sus ajustes · mantené apretada para forzar su detención"
        adaptador.notifyDataSetChanged()
    }

    override fun onResume() {
        super.onResume()
        adaptador.notifyDataSetChanged()   // vuelve de los ajustes: actualiza «en ejecución» sin perder el filtro
        if (filas.isNotEmpty() && sinPermisoTam) medirTamanios()   // volvió de dar «Acceso a uso»
    }
}

// ------------------------------------------------------------------ Apps en ejecución

enum class Orden(val etiqueta: String) {
    EJECUCION("Tiempo en ejecución"), ULTIMO("Último uso"), HOY("Tiempo de uso hoy"), SEMANA("Tiempo de uso en 7 días"),
    TAMANIO(ET_TAM_APP), TAMANIO_CACHE(ET_TAM_APP_CACHE), NOMBRE("Nombre")
}

class EjecucionActivity : PantallaLista() {
    // Clave nueva desde v0.0.19: así todos arrancan con «Tiempo en ejecución» y, si cambian el orden, se recuerda.
    private val CLAVE_ORDEN = "ordenEjecucion3"
    private var orden = Orden.EJECUCION
    private var conSistema = false
    private var midiendo = false
    private var tamaniosListos = false
    private var conUso = false
    private val h = Handler(Looper.getMainLooper())
    private lateinit var avisoUso: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Apps en ejecución"
        orden = enumDe(getSharedPreferences("ajustes", Context.MODE_PRIVATE).getString(CLAVE_ORDEN, null), Orden.EJECUCION)
        armar()
        selector("Ordenar por", Orden.values().toList(), orden, { it.etiqueta }, cabecera) {
            if (it != orden) {
                orden = it
                getSharedPreferences("ajustes", Context.MODE_PRIVATE).edit().putString(CLAVE_ORDEN, it.name).apply()
                if (porTamanio(it) && !tamaniosListos) medirTamanios() else ordenar()
            }
        }
        val sw = Switch(this).apply { text = "Mostrar apps del sistema"; textSize = 14f; setPadding(0, dp(6), 0, dp(6)) }
        cabecera.addView(sw)
        sw.setOnCheckedChangeListener { _, b -> conSistema = b; cargar() }
        avisoUso = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cabecera.addView(avisoUso)
        lista.setOnItemClickListener { _, _, p, _ -> Asistente.ejecutar(this, vista[p].pkg, AccionApp.FORZAR, null) }
    }

    override fun onResume() {
        super.onResume()
        // Al volver de la ficha (después de forzar la detención) se espera un momento para que Android marque la app detenida.
        h.removeCallbacksAndMessages(null)
        h.postDelayed({ if (!isFinishing) cargar() }, 600)
    }

    override fun detalle(f: FilaApp): String {
        val partes = ArrayList<String>()
        if (f.inicio > 0) {
            val dur = fmtDuracion(System.currentTimeMillis() - f.inicio)
            partes.add("En ejecución $dur (${if (f.inicioAprox) "al menos desde" else "desde"} ${fmtFecha(f.inicio)})")
        }
        if (conUso) {
            partes.add(if (f.ultimoUso > 0) "Usada ${fmtFecha(f.ultimoUso)}" else "Sin uso en 7 días")
            partes.add("hoy ${fmtDuracion(f.usoHoy)}")
            partes.add("7 días ${fmtDuracion(f.uso7)}")
        }
        if (f.tam >= 0) partes.add("app ${fmtBytes(f.app)} · app + caché ${fmtBytes(f.tam)}")
        return partes.joinToString(" · ").ifEmpty { f.pkg }
    }

    private fun cargar() {
        conUso = usoPermitido()
        avisoUso.removeAllViews()
        if (!conUso) {
            texto("⚠ Sin «Acceso a uso» no se puede ordenar por uso (buscá DiskAlert en la lista).", avisoUso, 13f)
            Button(this).apply { text = "Dar acceso a uso"; isAllCaps = false; setOnClickListener { Medidor.pedirUso(this@EjecucionActivity) } }
                .also { avisoUso.addView(it) }
        }
        if (!Asistente.activado(this)) {
            texto("Sin el asistente, tocar una app abre su ficha y tenés que tocar «Forzar detención» vos.", avisoUso, 13f)
            Button(this).apply { text = "Activar el asistente"; isAllCaps = false; setOnClickListener { Asistente.abrirAjustes(this@EjecucionActivity) } }
                .also { avisoUso.addView(it) }
        }
        estado.text = "Buscando apps en ejecución…"
        val tamAnteriores = filas.associate { it.pkg to (it.tam to it.cache) }
        var nuevas: List<FilaApp> = emptyList()
        enSegundoPlano({
            val pm = packageManager
            val l = pm.getInstalledApplications(0).filter {
                it.packageName != packageName && (it.flags and ApplicationInfo.FLAG_STOPPED) == 0 &&
                    (conSistema || !esSistema(it))
            }.map { FilaApp(it.packageName, try { it.loadLabel(pm).toString() } catch (e: Exception) { it.packageName }, esSistema(it)) }
            if (conUso) completarUso(l)
            val arr = Arranques.actualizar(this)
            l.forEach { f -> arr[f.pkg]?.let { f.inicio = it.inicio; f.inicioAprox = it.aprox } }
            l.forEach { f -> tamAnteriores[f.pkg]?.let { f.tam = it.first; f.cache = it.second } }
            nuevas = l
        }) {
            filas = nuevas
            if (porTamanio(orden) && filas.any { it.tam < 0 }) medirTamanios() else ordenar()
        }
    }

    private fun completarUso(l: List<FilaApp>) {
        val usm = getSystemService("usagestats") as? UsageStatsManager ?: return
        val ahora = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val hoy: Map<String, UsageStats> = try { usm.queryAndAggregateUsageStats(cal.timeInMillis, ahora) } catch (e: Throwable) { emptyMap() }
        val sem: Map<String, UsageStats> = try { usm.queryAndAggregateUsageStats(ahora - 7 * 86_400_000L, ahora) } catch (e: Throwable) { emptyMap() }
        for (f in l) {
            hoy[f.pkg]?.let { f.usoHoy = it.totalTimeInForeground }
            sem[f.pkg]?.let { f.uso7 = it.totalTimeInForeground; f.ultimoUso = it.lastTimeUsed.takeIf { t -> t in 1..ahora } ?: 0L }
        }
    }

    private fun medirTamanios() {
        if (midiendo) return
        midiendo = true
        estado.text = "Midiendo el tamaño de ${filas.size} apps…"
        val copia = filas
        enSegundoPlano({
            for (f in copia) if (f.tam < 0) {
                val t = Medidor.tamanio(this, f.pkg)
                f.cache = t?.cache ?: 0L
                f.tam = t?.total ?: 0L
            }
        }) {
            midiendo = false
            tamaniosListos = true
            ordenar()
        }
    }

    private fun porTamanio(o: Orden) = o == Orden.TAMANIO || o == Orden.TAMANIO_CACHE

    private fun ordenar() {
        vista = when (orden) {
            // Más tiempo en ejecución arriba = inicio más viejo; sin inicio conocido, al final.
            Orden.EJECUCION -> filas.sortedWith(compareBy<FilaApp> { if (it.inicio > 0) it.inicio else Long.MAX_VALUE }
                .thenByDescending { it.usoHoy }.thenBy { sinTildes(it.nombre) })
            Orden.ULTIMO -> filas.sortedWith(compareByDescending<FilaApp> { it.ultimoUso }.thenBy { sinTildes(it.nombre) })
            Orden.HOY -> filas.sortedWith(compareByDescending<FilaApp> { it.usoHoy }.thenByDescending { it.ultimoUso }.thenBy { sinTildes(it.nombre) })
            Orden.SEMANA -> filas.sortedWith(compareByDescending<FilaApp> { it.uso7 }.thenByDescending { it.ultimoUso }.thenBy { sinTildes(it.nombre) })
            Orden.TAMANIO -> filas.sortedWith(compareByDescending<FilaApp> { it.app }.thenBy { sinTildes(it.nombre) })
            Orden.TAMANIO_CACHE -> filas.sortedWith(compareByDescending<FilaApp> { it.tam }.thenBy { sinTildes(it.nombre) })
            Orden.NOMBRE -> filas.sortedBy { sinTildes(it.nombre) }
        }
        estado.text = "${vista.size} apps en ejecución · tocá una para forzar su detención"
        adaptador.notifyDataSetChanged()
    }
}
