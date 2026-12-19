package com.luchor.diskalert

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.text.InputType
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.ListView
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
import java.util.concurrent.Executors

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
        Metrica.BACKUP_DIA -> when {
            x < 0 -> "No hay copia (${Medidor.BACKUP_WA})"
            x > 24 -> "Copia vieja: de hace ${fmtHoras(x)}"
            else -> "Copia al día: de hace ${fmtHoras(x)}"
        }
        else -> fmtUmbral(v, x)
    }
}

fun fmtHoras(h: Double): String = when {
    h < 1 -> "${(h * 60).toInt()} min"
    h < 48 -> "${h.toInt()} h"
    else -> "${(h / 24).toInt()} días"
}

fun fmtHora(h: Int): String = String.format(java.util.Locale.US, "%02d:00", h)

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

    // Versión nueva: consulta al abrir, al volver y cada 30 min con la app a la vista (Actualizador.kt).
    override fun onResume() { super.onResume(); Actualizador.mostrada(this) }
    override fun onPause() { Actualizador.oculta(this); super.onPause() }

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

    /** Fila de una lista de apps: ícono a la izquierda, nombre en negrita y detalle chico (y casilla si [conCasilla]). */
    fun nuevaFilaApp(conCasilla: Boolean = false): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setGravity(android.view.Gravity.CENTER_VERTICAL)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        addView(ImageView(this@Pantalla).apply { scaleType = ImageView.ScaleType.FIT_CENTER },
            LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) })
        val textos = LinearLayout(this@Pantalla).apply { orientation = LinearLayout.VERTICAL }
        textos.addView(TextView(this@Pantalla).apply { textSize = 16f; setTypeface(null, Typeface.BOLD) })
        textos.addView(TextView(this@Pantalla).apply { textSize = 12f })
        addView(textos, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (conCasilla) addView(CheckBox(this@Pantalla).apply { isClickable = false; isFocusable = false })
    }

    fun llenarFilaApp(v: LinearLayout, pkg: String, nombre: String, detalle: String, marcada: Boolean = false) {
        Iconos.poner(v.getChildAt(0) as ImageView, pkg, dp(40))
        val textos = v.getChildAt(1) as LinearLayout
        (textos.getChildAt(0) as TextView).text = nombre
        (textos.getChildAt(1) as TextView).apply { text = detalle; visibility = if (detalle.isEmpty()) View.GONE else View.VISIBLE }
        (v.getChildAt(2) as? CheckBox)?.isChecked = marcada
    }

    /** Ícono chico de una app para tarjetas armadas a mano. */
    fun iconoApp(pkg: String): ImageView = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) }
        Iconos.poner(this, pkg, dp(40))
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
            val ad = object : BaseAdapter() {
                override fun getCount() = lista.size
                override fun getItem(p: Int) = lista[p]
                override fun getItemId(p: Int) = p.toLong()
                override fun getView(p: Int, conv: View?, padre: ViewGroup?): View {
                    val v = (conv as? LinearLayout) ?: nuevaFilaApp()
                    llenarFilaApp(v, lista[p].first, lista[p].second, lista[p].first)
                    return v
                }
            }
            AlertDialog.Builder(this).setTitle("Elegí la app")
                .setAdapter(ad) { _, i -> alElegir(lista[i].first) }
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
            val ad = object : BaseAdapter() {
                override fun getCount() = lista.size
                override fun getItem(p: Int) = lista[p]
                override fun getItemId(p: Int) = p.toLong()
                override fun getView(p: Int, conv: View?, padre: ViewGroup?): View {
                    val v = (conv as? LinearLayout) ?: nuevaFilaApp(true)
                    llenarFilaApp(v, lista[p].first, lista[p].second, "", sel[p])
                    return v
                }
            }
            val lv = ListView(this)
            lv.adapter = ad
            lv.setOnItemClickListener { _, _, i, _ -> sel[i] = !sel[i]; ad.notifyDataSetChanged() }
            AlertDialog.Builder(this).setTitle("Elegí las apps")
                .setView(lv)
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

/**
 * Íconos de apps para las listas: se cargan en un hilo aparte, achicados al tamaño de la fila
 * (así no se guardan íconos grandes en memoria, importante en las tablets viejas) y se recuerdan.
 */
object Iconos {
    private val memoria = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val hilo = Executors.newSingleThreadExecutor()
    private val principal = Handler(Looper.getMainLooper())

    fun poner(iv: ImageView, pkg: String, px: Int) {
        iv.tag = pkg
        val b = memoria.get(pkg)
        if (b != null) { iv.setImageBitmap(b); return }
        iv.setImageDrawable(null)
        val ctx = iv.context.applicationContext
        hilo.execute {
            if (iv.tag != pkg) return@execute   // la fila ya se reutilizó para otra app
            val bm = cargar(ctx, pkg, px)
            if (bm != null) memoria.put(pkg, bm)
            principal.post { if (iv.tag == pkg && bm != null) iv.setImageBitmap(bm) }
        }
    }

    private fun cargar(ctx: Context, pkg: String, px: Int): Bitmap? = try {
        val d = ctx.packageManager.getApplicationIcon(pkg)
        val bm = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, px, px)
        d.draw(Canvas(bm))
        bm
    } catch (e: Throwable) { null }
}
