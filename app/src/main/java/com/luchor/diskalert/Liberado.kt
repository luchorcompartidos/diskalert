package com.luchor.diskalert

import android.content.Context
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date

// ---------------------------------------------------------------------------------------------
// Registro de espacio liberado: cada borrado queda anotado con la opción desde la que se hizo.
// ---------------------------------------------------------------------------------------------

/** DEFINITIVO y CACHE liberan espacio; PAPELERA no (sigue ocupando hasta que se vacía o vence). */
enum class TipoLiberado { DEFINITIVO, CACHE, PAPELERA }

object Liberado {
    class Mov(val fecha: Long, val opcion: String, val tipo: TipoLiberado, val n: Int, val bytes: Long) {
        fun json(): JSONObject = JSONObject().put("f", fecha).put("o", opcion).put("t", tipo.name).put("n", n).put("b", bytes)
    }

    private const val MAX = 5000
    private const val ANIOS = 3
    private val movs = ArrayList<Mov>()
    private var cargado = false
    private fun archivo(ctx: Context) = File(ctx.filesDir, "liberado.json")

    @Synchronized
    fun cargar(ctx: Context) {
        if (cargado) return
        cargado = true
        try {
            val a = JSONArray(archivo(ctx).readText())
            for (i in 0 until a.length()) {
                val j = a.getJSONObject(i)
                movs.add(Mov(j.optLong("f"), j.optString("o", "Otra"), enumDe(j.optString("t"), TipoLiberado.DEFINITIVO),
                    j.optInt("n"), j.optLong("b")))
            }
        } catch (e: Exception) { }
    }

    private fun guardar(ctx: Context) {
        try { escribirSeguro(archivo(ctx), JSONArray().also { a -> movs.forEach { a.put(it.json()) } }.toString()) } catch (e: Exception) { }
    }

    /** Anota un borrado. n = archivos (o apps, en caché). */
    @Synchronized
    fun agregar(ctx: Context, opcion: String, tipo: TipoLiberado, n: Int, bytes: Long) {
        if (n <= 0 && bytes <= 0) return
        cargar(ctx)
        movs.add(Mov(System.currentTimeMillis(), opcion.ifBlank { "Otra" }, tipo, n, bytes))
        val limite = System.currentTimeMillis() - ANIOS * 365L * Motor.DIA
        movs.removeAll { it.fecha < limite }
        while (movs.size > MAX) movs.removeAt(0)
        guardar(ctx)
    }

    @Synchronized fun todos(ctx: Context): List<Mov> { cargar(ctx); return movs.toList() }

    @Synchronized fun limpiar(ctx: Context) { cargar(ctx); movs.clear(); archivo(ctx).delete() }

    /** Comienzo del período que contiene t: 0 día, 1 semana (lunes), 2 mes, 3 año. */
    fun inicio(t: Long, p: Int): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = t
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        when (p) {
            1 -> c.add(Calendar.DAY_OF_YEAR, -((c.get(Calendar.DAY_OF_WEEK) + 5) % 7))
            2 -> c.set(Calendar.DAY_OF_MONTH, 1)
            3 -> c.set(Calendar.DAY_OF_YEAR, 1)
        }
        return c.timeInMillis
    }

    /** Totales de un grupo de movimientos. */
    class Suma {
        var borrado = 0L; var cache = 0L; var papelera = 0L
        var archivos = 0; var apps = 0; var ultima = 0L
        val liberado get() = borrado + cache
        fun sumar(m: Mov) {
            when (m.tipo) {
                TipoLiberado.DEFINITIVO -> { borrado += m.bytes; archivos += m.n }
                TipoLiberado.CACHE -> { cache += m.bytes; apps += m.n }
                TipoLiberado.PAPELERA -> { papelera += m.bytes; archivos += m.n }
            }
            if (m.fecha > ultima) ultima = m.fecha
        }
    }

    fun sumar(l: List<Mov>): Suma = Suma().also { s -> l.forEach { s.sumar(it) } }

    fun porOpcion(l: List<Mov>): List<Pair<String, Suma>> =
        l.groupBy { it.opcion }.map { (o, ms) -> o to sumar(ms) }
            .sortedWith(compareByDescending<Pair<String, Suma>> { it.second.liberado }.thenByDescending { it.second.papelera })
}

/** Pantalla «Espacio liberado»: por opción, o por período (día / semana / mes) abierto por opción. */
class LiberadoActivity : Pantalla() {
    private var vista = 0          // 0 por opción, 1 por período
    private var rango = 0          // por opción: 0 todo, 1 hoy, 2 esta semana, 3 este mes, 4 este año
    private var periodo = 2        // por período: 0 día, 1 semana, 2 mes
    private var soloOpcion: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Espacio liberado"
        savedInstanceState?.let {
            vista = it.getInt("vista"); rango = it.getInt("rango"); periodo = it.getInt("periodo", 2)
            soloOpcion = it.getString("solo")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("vista", vista); outState.putInt("rango", rango); outState.putInt("periodo", periodo)
        outState.putString("solo", soloOpcion)
    }

    override fun onResume() { super.onResume(); dibujar() }

    private fun dibujar() {
        nuevaColumna()
        val todos = Liberado.todos(this)
        selector("Ver", listOf(0, 1), vista, { if (it == 0) "Por opción" else "Por período" }) { v ->
            if (v != vista) { vista = v; dibujar() }
        }
        if (todos.isEmpty()) {
            texto("Todavía no hay borrados anotados. Se van sumando desde esta versión.")
            ayuda(); return
        }
        if (vista == 0) porOpcion(todos) else porPeriodo(todos)
        ayuda()
        boton("Borrar este historial") {
            confirmar("Borrar historial", "¿Borrar todo el historial de espacio liberado? No borra archivos, solo las cuentas.", "Borrar") {
                Liberado.limpiar(this); soloOpcion = null; dibujar()
            }
        }
    }

    private fun ayuda() {
        texto("Cuenta lo que borra DiskAlert: reglas, explorador, visor, caché con el asistente y la rutina de Play Store. " +
            "Lo mandado a la papelera va aparte porque sigue ocupando lugar; cuando se vacía o vence, suma como liberado en la misma opción. " +
            "La caché es aproximada (se mide antes de borrarla). La caché que borrás a mano en Ajustes no se puede contar.", col, 12f)
    }

    private fun resumen(s: Liberado.Suma, padre: android.view.ViewGroup, tam: Float = 14f) {
        val partes = ArrayList<String>()
        if (s.borrado > 0) partes.add("borrado ${fmtBytes(s.borrado)}")
        if (s.cache > 0) partes.add("caché ${fmtBytes(s.cache)}")
        texto("Liberado: ${fmtBytes(s.liberado)}" + (if (partes.size > 1) " (" + partes.joinToString(" + ") + ")" else ""), padre, tam)
        if (s.papelera > 0) texto("A la papelera: ${fmtBytes(s.papelera)}", padre, tam - 1)
    }

    private fun cuentas(s: Liberado.Suma): String = listOfNotNull(
        if (s.archivos > 0) "${s.archivos} archivos" else null,
        if (s.apps > 0) "caché de ${s.apps} apps" else null
    ).joinToString(" · ")

    // ---------------------------------------------------------------- Por opción

    private fun porOpcion(todos: List<Liberado.Mov>) {
        val nombres = listOf("Todo", "Hoy", "Esta semana", "Este mes", "Este año")
        selector("Desde", (0..4).toList(), rango, { nombres[it] }) { r -> if (r != rango) { rango = r; dibujar() } }
        val desde = if (rango == 0) 0L else Liberado.inicio(System.currentTimeMillis(), rango - 1)
        val l = todos.filter { it.fecha >= desde }
        val total = Liberado.sumar(l)
        titulo("Total · ${nombres[rango].lowercase()}")
        resumen(total, col, 15f)
        if (l.isEmpty()) { texto("Nada en este rango."); return }
        texto("Tocá una opción para verla por período.", col, 12f)
        for ((op, s) in Liberado.porOpcion(l)) {
            val c = tarjeta(if (s.liberado > 0) 0 else -1)
            texto(op, c, 15f).setTypeface(null, android.graphics.Typeface.BOLD)
            resumen(s, c)
            texto("${cuentas(s)} · última vez ${fmtFecha(s.ultima)}", c, 12f)
            c.setOnClickListener { soloOpcion = op; vista = 1; dibujar() }
        }
    }

    // ---------------------------------------------------------------- Por período

    private fun porPeriodo(todos: List<Liberado.Mov>) {
        val nombres = listOf("Día", "Semana", "Mes")
        selector("Período", listOf(0, 1, 2), periodo, { nombres[it] }) { p -> if (p != periodo) { periodo = p; dibujar() } }
        val solo = soloOpcion
        if (solo != null) {
            texto("Solo «$solo» · tocá acá para ver todas", col, 13f).setOnClickListener { soloOpcion = null; dibujar() }
        }
        val l = if (solo == null) todos else todos.filter { it.opcion == solo }
        if (l.isEmpty()) { texto("Nada para mostrar."); return }
        val grupos = l.groupBy { Liberado.inicio(it.fecha, periodo) }.entries.sortedByDescending { it.key }
        val ahora = System.currentTimeMillis()
        for ((ini, ms) in grupos.take(90)) {
            val s = Liberado.sumar(ms)
            val c = tarjeta(if (s.liberado > 0) 0 else -1)
            texto(etiqueta(ini, ahora), c, 15f).setTypeface(null, android.graphics.Typeface.BOLD)
            resumen(s, c)
            if (solo == null) {
                for ((op, so) in Liberado.porOpcion(ms)) {
                    val extra = if (so.papelera > 0) " (+ ${fmtBytes(so.papelera)} a la papelera)" else ""
                    texto("• $op: ${fmtBytes(so.liberado)}$extra", c, 13f)
                }
            } else texto(cuentas(s), c, 12f)
        }
        if (grupos.size > 90) texto("… y ${grupos.size - 90} períodos más antiguos.", col, 12f)
    }

    private fun etiqueta(ini: Long, ahora: Long): String = when (periodo) {
        0 -> when (ini) {
            Liberado.inicio(ahora, 0) -> "Hoy"
            Liberado.inicio(ahora - Motor.DIA, 0) -> "Ayer"
            else -> SimpleDateFormat("EEE dd/MM/yyyy", ES).format(Date(ini))
        }
        1 -> {
            val fin = Calendar.getInstance().apply { timeInMillis = ini; add(Calendar.DAY_OF_YEAR, 6) }.timeInMillis
            val txt = "Semana del ${SimpleDateFormat("dd/MM", ES).format(Date(ini))} al ${fmtDia(fin)}"
            if (ini == Liberado.inicio(ahora, 1)) "$txt (esta semana)" else txt
        }
        else -> SimpleDateFormat("MMMM yyyy", ES).format(Date(ini)).replaceFirstChar { it.uppercase() } +
            (if (ini == Liberado.inicio(ahora, 2)) " (este mes)" else "")
    }
}
