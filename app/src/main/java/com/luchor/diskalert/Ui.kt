package com.luchor.diskalert

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------------------------------------------------------------------------------------
// Formatos
// ---------------------------------------------------------------------------------------------
val ES: Locale = Locale("es", "AR")
const val GB = 1073741824.0
private const val MB = 1048576.0

fun fmtBytes(b: Long): String {
    val a = Math.abs(b)
    val s = when {
        a >= GB * 0.95 -> String.format(ES, "%.1f GB", a / GB)
        a >= MB * 0.95 -> String.format(ES, "%.0f MB", a / MB)
        a >= 1024 -> String.format(ES, "%.0f KB", a / 1024.0)
        else -> "$a B"
    }
    return if (b < 0) "-$s" else s
}

fun fmtNum(d: Double): String =
    if (d == Math.floor(d) && Math.abs(d) < 1e12) String.format(ES, "%.0f", d)
    else if (Math.abs(d) < 10) String.format(ES, "%.2f", d)
    else String.format(ES, "%.1f", d)

fun fmtFecha(t: Long): String = SimpleDateFormat("dd/MM/yyyy HH:mm", ES).format(Date(t))
fun fmtDia(t: Long): String = SimpleDateFormat("dd/MM/yyyy", ES).format(Date(t))

fun parseNum(s: String): Double? = s.trim().replace(',', '.').toDoubleOrNull()

fun fmtUmbral(v: Vigilancia, x: Double): String = when (v.metrica.unidad) {
    "%" -> "${fmtNum(x)} %"
    else -> "${fmtNum(x)} ${v.metrica.unidad}"
}

fun fmtValor(v: Vigilancia, x: Double?): String {
    if (x == null) return "—"
    return when (v.metrica) {
        Metrica.CRECE_DIA, Metrica.CRECE_SEMANA -> (if (x > 0) "+" else "") + fmtBytes((x * GB).toLong())
        Metrica.OCUPADO_GB, Metrica.LIBRE_GB -> fmtBytes((x * GB).toLong())
        Metrica.EN_EJECUCION -> if (x >= 1) "En ejecución" else "Detenida"
        else -> fmtUmbral(v, x)
    }
}

fun versionApp(ctx: Context): String = try {
    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
} catch (e: Exception) { "?" }

const val REPO = "luchorcompartidos/diskalert"

// ---------------------------------------------------------------------------------------------
// Pantalla base: todas las pantallas se arman con código (sin XML ni librerías), así anda en Android 5.
// ---------------------------------------------------------------------------------------------
abstract class Pantalla : Activity() {
    lateinit var col: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Datos.cargar(this); Historial.cargar(this); Papelera.cargar(this)
        if (this !is MainActivity) actionBar?.setDisplayHomeAsUpEnabled(true)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun nuevaColumna(): LinearLayout {
        val sv = ScrollView(this)
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(32))
        }
        sv.addView(col)
        setContentView(sv)
        return col
    }

    fun titulo(t: String, padre: ViewGroup = col): TextView = TextView(this).apply {
        text = t; textSize = 18f; setTypeface(null, Typeface.BOLD); setPadding(0, dp(16), 0, dp(6))
    }.also { padre.addView(it) }

    fun texto(t: CharSequence, padre: ViewGroup = col, tam: Float = 15f): TextView = TextView(this).apply {
        text = t; textSize = tam; setPadding(0, dp(4), 0, dp(4))
    }.also { padre.addView(it) }

    fun boton(t: String, padre: ViewGroup = col, accion: () -> Unit): Button = Button(this).apply {
        text = t; isAllCaps = false; setOnClickListener { accion() }
    }.also { padre.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }

    fun campo(etiqueta: String, valor: String, numerico: Boolean = true, padre: ViewGroup = col): EditText {
        texto(etiqueta, padre, 13f)
        return EditText(this).apply {
            setText(valor)
            inputType = if (numerico) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }.also { padre.addView(it) }
    }

    fun <T> selector(etiqueta: String, opciones: List<T>, actual: T, nombre: (T) -> String,
                     padre: ViewGroup = col, alCambiar: (T) -> Unit = {}): Spinner {
        texto(etiqueta, padre, 13f)
        val sp = Spinner(this)
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, opciones.map(nombre))
        sp.setSelection(opciones.indexOf(actual).coerceAtLeast(0))
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { alCambiar(opciones[pos]) }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        padre.addView(sp)
        return sp
    }

    fun interruptor(t: String, valor: Boolean, padre: ViewGroup = col): Switch = Switch(this).apply {
        text = t; isChecked = valor; textSize = 15f; setPadding(0, dp(10), 0, dp(10))
    }.also { padre.addView(it) }

    /** Tarjeta con fondo de color suave (verde/naranja/rojo según el nivel). */
    fun tarjeta(nivel: Int, padre: ViewGroup = col): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setBackgroundColor(colorNivel(nivel))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, dp(4), 0, dp(4))
        layoutParams = lp
    }.also { padre.addView(it) }

    fun colorNivel(n: Int): Int = when (n) {
        2 -> Color.parseColor("#40E53935")
        1 -> Color.parseColor("#40FB8C00")
        -1 -> Color.parseColor("#2090A4AE")
        else -> Color.parseColor("#3043A047")
    }

    fun enSegundoPlano(trabajo: () -> Unit, listo: () -> Unit) {
        Thread {
            var error: Throwable? = null
            try { trabajo() } catch (e: Throwable) { error = e }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (error != null) aviso("Error: ${error?.message}")
                listo()
            }
        }.start()
    }

    fun aviso(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    fun confirmar(titulo: String, mensaje: String, si: String = "Aceptar", accion: () -> Unit) {
        AlertDialog.Builder(this).setTitle(titulo).setMessage(mensaje)
            .setPositiveButton(si) { _, _ -> accion() }
            .setNegativeButton("Cancelar", null).show()
    }

    /** Lista de apps instaladas, por nombre. */
    fun elegirApp(alElegir: (String) -> Unit) {
        var lista: List<Pair<String, String>> = emptyList()
        enSegundoPlano({
            val pm = packageManager
            lista = pm.getInstalledApplications(0)
                .map { it.packageName to it.loadLabel(pm).toString() }
                .sortedBy { it.second.lowercase() }
        }) {
            AlertDialog.Builder(this).setTitle("Elegí la app")
                .setItems(lista.map { "${it.second}\n${it.first}" }.toTypedArray()) { _, i -> alElegir(lista[i].first) }
                .setNegativeButton("Cancelar", null).show()
        }
    }

    /** Varias apps a la vez (solo las que se abren desde el menú de apps). */
    fun elegirApps(marcadas: List<String>, alElegir: (List<String>) -> Unit) {
        var lista: List<Pair<String, String>> = emptyList()
        enSegundoPlano({
            val pm = packageManager
            lista = pm.getInstalledApplications(0)
                .filter { it.packageName != packageName && pm.getLaunchIntentForPackage(it.packageName) != null }
                .map { it.packageName to it.loadLabel(pm).toString() }
                .sortedBy { it.second.lowercase() }
        }) {
            val sel = BooleanArray(lista.size) { lista[it].first in marcadas }
            AlertDialog.Builder(this).setTitle("Elegí las apps")
                .setMultiChoiceItems(lista.map { it.second }.toTypedArray(), sel) { _, i, b -> sel[i] = b }
                .setPositiveButton("Listo") { _, _ -> alElegir(lista.filterIndexed { i, _ -> sel[i] }.map { it.first }) }
                .setNegativeButton("Cancelar", null).show()
        }
    }

    /** Navegador simple de carpetas del almacenamiento. */
    fun elegirCarpeta(inicio: String, alElegir: (String) -> Unit) {
        if (!Medidor.permisoArchivos(this)) { aviso("Primero dá el permiso de archivos"); Medidor.pedirArchivos(this); return }
        val raiz = Medidor.ext()
        var dir = File(inicio).takeIf { inicio.isNotBlank() && it.isDirectory } ?: raiz
        val subs = (dir.listFiles() ?: emptyArray()).filter { it.isDirectory && !it.name.startsWith(".") }.sortedBy { it.name.lowercase() }
        val opciones = ArrayList<String>()
        val puedeSubir = dir.path != raiz.path && dir.parentFile != null
        if (puedeSubir) opciones.add("⬆  Subir")
        subs.forEach { opciones.add("📁  " + it.name) }
        AlertDialog.Builder(this)
            .setTitle(dir.path.removePrefix(raiz.path).ifBlank { "/" })
            .setItems(opciones.toTypedArray()) { _, i ->
                dir = if (puedeSubir && i == 0) dir.parentFile!! else subs[if (puedeSubir) i - 1 else i]
                elegirCarpeta(dir.path, alElegir)
            }
            .setPositiveButton("Elegir esta") { _, _ -> alElegir(dir.path) }
            .setNegativeButton("Cancelar", null).show()
    }
}
