package com.luchor.diskalert

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ThumbnailUtils
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.Calendar
import java.util.concurrent.Executors

/** Explorador por períodos (mes / trimestre / año) con selección múltiple. */
class ExplorarActivity : Pantalla() {
    enum class Agrupar(val etiqueta: String) { MES("Por mes"), TRIMESTRE("Por trimestre"), ANIO("Por año") }

    private val TAMANIOS = listOf(0.0 to "Cualquier tamaño", 1.0 to "Desde 1 MB", 10.0 to "Desde 10 MB", 100.0 to "Desde 100 MB")
    private val MESES = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto",
        "septiembre", "octubre", "noviembre", "diciembre")

    private var objetivo = Objetivo.CAPTURAS
    private var param = ""
    private var filtro = Filtro.TODO
    private var agrupar = Agrupar.MES
    private var minMb = 0.0
    private var todos: List<Archivo> = emptyList()
    private var periodo: String? = null
    private var enPeriodo: List<Archivo> = emptyList()
    private val seleccion = HashSet<String>()
    private var cargando = false

    private lateinit var raiz: LinearLayout
    private lateinit var cabecera: LinearLayout
    private lateinit var resumen: TextView
    private lateinit var contenido: FrameLayout
    private lateinit var barra: HorizontalScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Explorar archivos"
        objetivo = enumDe(intent.getStringExtra("objetivo"), Objetivo.CAPTURAS).takeIf { it.deArchivos } ?: Objetivo.CAPTURAS
        param = intent.getStringExtra("param") ?: ""
        filtro = enumDe(intent.getStringExtra("filtro"), Filtro.TODO)
        armar()
        cargar()
    }

    private fun armar() {
        raiz = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cabecera = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(4), dp(12), 0) }
        col = cabecera
        raiz.addView(cabecera)
        dibujarCabecera()
        resumen = TextView(this).apply { textSize = 14f; setPadding(dp(12), dp(6), dp(12), dp(6)) }
        raiz.addView(resumen)
        contenido = FrameLayout(this)
        raiz.addView(contenido, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        barra = HorizontalScrollView(this)
        val fila = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        barra.addView(fila)
        fun b(t: String, a: () -> Unit) = android.widget.Button(this).apply { text = t; isAllCaps = false; setOnClickListener { a() } }.also { fila.addView(it) }
        b("Todo / nada") {
            if (seleccion.size == enPeriodo.size) seleccion.clear() else enPeriodo.forEach { seleccion.add(it.path) }
            refrescarGrilla()
        }
        b("Papelera") { aplicar(seleccionados(), Accion.PAPELERA) }
        b("Borrar") { aplicar(seleccionados(), Accion.DEFINITIVO) }
        b("Excluir") { excluir(seleccionados()) }
        raiz.addView(barra)
        setContentView(raiz)
    }

    private fun dibujarCabecera() {
        cabecera.removeAllViews()
        selector("Qué explorar", Objetivo.deArchivos, objetivo, { it.etiqueta }, cabecera) { o ->
            if (o != objetivo) { objetivo = o; param = ""; periodo = null; dibujarCabecera(); cargar() }
        }
        if (objetivo == Objetivo.CARPETA) {
            boton("Carpeta: " + param.ifBlank { "(elegir)" }, cabecera) {
                elegirCarpeta(param) { param = it; periodo = null; dibujarCabecera(); cargar() }
            }
        }
        val fila = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cabecera.addView(fila)
        fun columna() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            .also { fila.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        selector("Tipo", Filtro.values().toList(), filtro, { it.etiqueta }, columna()) { f -> if (f != filtro) { filtro = f; mostrar() } }
        selector("Agrupar", Agrupar.values().toList(), agrupar, { it.etiqueta }, columna()) { a -> if (a != agrupar) { agrupar = a; periodo = null; mostrar() } }
        selector("Tamaño", TAMANIOS, TAMANIOS.first { it.first == minMb }, { it.second }, columna()) { t -> if (t.first != minMb) { minMb = t.first; mostrar() } }
    }

    private fun cargar() {
        contenido.removeAllViews()
        barra.visibility = View.GONE
        if (!Medidor.permisoArchivos(this)) {
            resumen.text = "Falta el permiso de archivos."
            contenido.addView(android.widget.Button(this).apply {
                text = "Dar permiso de archivos"; isAllCaps = false
                setOnClickListener { Medidor.pedirArchivos(this@ExplorarActivity) }
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return
        }
        if (objetivo == Objetivo.CARPETA && param.isBlank()) { resumen.text = "Elegí una carpeta."; return }
        if (cargando) return
        cargando = true
        resumen.text = "Buscando archivos…"
        val o = objetivo; val p = param
        var l: List<Archivo> = emptyList()
        enSegundoPlano({ l = Medidor.listar(o, p, Datos.copiaExcluidos()) }) {
            cargando = false
            todos = l
            mostrar()
        }
    }

    override fun onResume() {
        super.onResume()
        // Al volver de dar el permiso.
        if (todos.isEmpty() && !cargando && Medidor.permisoArchivos(this)) cargar()
    }

    private fun filtrados(): List<Archivo> {
        val min = (minMb * 1048576).toLong()
        return todos.filter { Medidor.pasaFiltro(it.path, filtro) && it.bytes >= min }
    }

    private fun clave(t: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = t }
        val y = c.get(Calendar.YEAR); val m = c.get(Calendar.MONTH)
        return when (agrupar) {
            Agrupar.MES -> String.format(ES, "%04d-%02d", y, m + 1)
            Agrupar.TRIMESTRE -> String.format(ES, "%04d-T%d", y, m / 3 + 1)
            Agrupar.ANIO -> String.format(ES, "%04d", y)
        }
    }

    private fun etiqueta(k: String): String = when (agrupar) {
        Agrupar.MES -> MESES[k.substring(5, 7).toInt() - 1].replaceFirstChar { it.uppercase() } + " " + k.substring(0, 4)
        Agrupar.TRIMESTRE -> k.substring(5) + " " + k.substring(0, 4)
        Agrupar.ANIO -> k
    }

    private fun mostrar() {
        if (cargando) return
        contenido.removeAllViews()
        if (periodo == null) mostrarPeriodos() else mostrarArchivos()
    }

    private fun mostrarPeriodos() {
        barra.visibility = View.GONE
        val f = filtrados()
        val grupos = f.groupBy { clave(it.fecha) }.toSortedMap(reverseOrder())
        val claves = grupos.keys.toList()
        resumen.text = if (f.isEmpty()) "No hay archivos." else
            "${f.size} archivos · ${fmtBytes(f.sumOf { it.bytes })} · ${claves.size} períodos. Tocá uno para ver sus archivos; mantenelo apretado para borrarlo entero."
        val textos = claves.map { k ->
            val g = grupos.getValue(k)
            "${etiqueta(k)}\n${g.size} archivos · ${fmtBytes(g.sumOf { it.bytes })}"
        }
        val lv = ListView(this)
        lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, textos)
        lv.setOnItemClickListener { _, _, pos, _ -> periodo = claves[pos]; seleccion.clear(); mostrar() }
        lv.setOnItemLongClickListener { _, _, pos, _ ->
            val g = grupos.getValue(claves[pos])
            AlertDialog.Builder(this).setTitle(etiqueta(claves[pos]) + " · ${g.size} archivos")
                .setItems(arrayOf("Ver archivos", "Mandar todo a la papelera", "Borrar todo definitivamente")) { _, i ->
                    when (i) {
                        0 -> { periodo = claves[pos]; seleccion.clear(); mostrar() }
                        1 -> aplicar(g, Accion.PAPELERA)
                        2 -> aplicar(g, Accion.DEFINITIVO)
                    }
                }.show()
            true
        }
        contenido.addView(lv)
    }

    private lateinit var grilla: GridView

    private fun mostrarArchivos() {
        val k = periodo ?: return
        enPeriodo = filtrados().filter { clave(it.fecha) == k }.sortedByDescending { it.fecha }
        seleccion.retainAll(enPeriodo.map { it.path }.toSet())
        barra.visibility = View.VISIBLE
        val lado = resources.displayMetrics.widthPixels / 3
        grilla = GridView(this).apply {
            numColumns = 3
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            adapter = Celdas(lado)
            setOnItemClickListener { _, _, pos, _ ->
                val p = enPeriodo[pos].path
                if (!seleccion.add(p)) seleccion.remove(p)
                refrescarGrilla()
            }
            setOnItemLongClickListener { _, _, pos, _ -> verGrande(pos); true }
        }
        contenido.addView(grilla)
        if (volverA > 0) { grilla.setSelection(volverA.coerceAtMost(enPeriodo.size - 1)); volverA = 0 }
        actualizarResumen()
    }

    private fun refrescarGrilla() {
        if (periodo == null) return
        (grilla.adapter as? BaseAdapter)?.notifyDataSetChanged()
        actualizarResumen()
    }

    private fun actualizarResumen() {
        val k = periodo ?: return
        val sel = seleccionados()
        resumen.text = "${etiqueta(k)}: ${enPeriodo.size} archivos · ${fmtBytes(enPeriodo.sumOf { it.bytes })}" +
            (if (sel.isNotEmpty()) "\nSeleccionados: ${sel.size} · ${fmtBytes(sel.sumOf { it.bytes })}" else "\nTocá para seleccionar; tocá ⤢ o mantené apretado para verlo en grande.")
    }

    private fun seleccionados() = enPeriodo.filter { it.path in seleccion }

    /** Primer archivo visible de la grilla, para volver al mismo lugar después de redibujarla. */
    private var volverA = 0

    /** Visor a pantalla completa (ver Visor.kt): tamaño, fecha y acciones sin salir de la vista grande. */
    private fun verGrande(pos: Int) {
        Visor(this,
            lista = { if (periodo == null) emptyList() else enPeriodo },
            seleccionado = { it.path in seleccion },
            alternar = { a -> if (!seleccion.add(a.path)) seleccion.remove(a.path); refrescarGrilla() },
            // La papelera se puede deshacer: va sin preguntar. Borrar definitivamente pide confirmación.
            borrar = { a, acc, listo -> volverA = grilla.firstVisiblePosition; aplicar(listOf(a), acc, acc == Accion.DEFINITIVO, listo, "Explorador (visor)") },
            excluir = { a, listo -> volverA = grilla.firstVisiblePosition; excluir(listOf(a), listo) },
            alCerrar = { p -> if (periodo != null && p < enPeriodo.size &&
                    (p < grilla.firstVisiblePosition || p > grilla.lastVisiblePosition)) grilla.setSelection(p) }
        ).abrir(pos)
    }

    private fun aplicar(lista: List<Archivo>, accion: Accion, preguntar: Boolean = true, despues: () -> Unit = {}, opcion: String = "Explorador") {
        if (lista.isEmpty()) { aviso("No hay nada seleccionado"); return }
        val b = lista.sumOf { it.bytes }
        val (tit, msg, si) = if (accion == Accion.PAPELERA)
            Triple("Mandar a la papelera", "¿Mandar ${lista.size} archivos (${fmtBytes(b)}) a la papelera? Se pueden restaurar durante ${Datos.diasPapelera} días.", "Mandar")
        else Triple("Borrar definitivamente", "¿Borrar ${lista.size} archivos (${fmtBytes(b)}) sin pasar por la papelera? No se puede deshacer.", "Borrar")
        val hacer = {
            var res = 0 to 0L
            resumen.text = "Trabajando…"
            enSegundoPlano({ res = Motor.ejecutar(this, lista, accion, opcion, opcion) }) {
                aviso("Listo: ${res.first} archivos (${fmtBytes(res.second)})")
                val quitados = lista.map { it.path }.toSet()
                todos = todos.filter { it.path !in quitados }
                seleccion.clear()
                if (periodo != null && filtrados().none { clave(it.fecha) == periodo }) periodo = null
                mostrar()
                despues()
            }
        }
        if (preguntar) confirmar(tit, msg, si) { hacer() } else hacer()
    }

    private fun excluir(lista: List<Archivo>, despues: () -> Unit = {}) {
        if (lista.isEmpty()) { aviso("No hay nada seleccionado"); return }
        confirmar("Excluir", "DiskAlert no va a contar ni borrar estos ${lista.size} archivos (se puede deshacer en Ajustes).", "Excluir") {
            Datos.agregarExcluidos(this, lista.map { it.path })
            val quitados = lista.map { it.path }.toSet()
            todos = todos.filter { it.path !in quitados }
            seleccion.clear()
            mostrar()
            despues()
        }
    }

    /** Al girar la pantalla no se vuelve a buscar todo (configChanges en el manifiesto): solo se redibuja. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (periodo != null && !cargando) { volverA = grilla.firstVisiblePosition; mostrar() }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (periodo != null) { periodo = null; seleccion.clear(); mostrar() } else super.onBackPressed()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home && periodo != null) { periodo = null; seleccion.clear(); mostrar(); return true }
        return super.onOptionsItemSelected(item)
    }

    private class Celda(val img: ImageView, val txt: TextView, val chk: TextView, val ver: TextView)

    private inner class Celdas(val lado: Int) : BaseAdapter() {
        override fun getCount() = enPeriodo.size
        override fun getItem(position: Int): Any = enPeriodo[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: crear()
            val c = v.tag as Celda
            val a = enPeriodo[position]
            val media = Medidor.esFoto(a.path) || Medidor.esVideo(a.path)
            c.txt.text = (if (Medidor.esVideo(a.path)) "▶ " else "") + fmtBytes(a.bytes) + (if (media) "" else "\n" + a.nombre)
            val sel = a.path in seleccion
            c.chk.visibility = if (sel) View.VISIBLE else View.GONE
            c.img.alpha = if (sel) 0.5f else 1f
            if (media) Miniaturas.cargar(c.img, a.path, lado) else { c.img.tag = a.path; c.img.setImageDrawable(null) }
            c.ver.setOnClickListener { verGrande(position) }
            return v
        }

        private fun crear(): View {
            val f = FrameLayout(this@ExplorarActivity)
            f.layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lado)
            f.setPadding(dp(1), dp(1), dp(1), dp(1))
            val img = ImageView(this@ExplorarActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#30808080"))
            }
            f.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val txt = TextView(this@ExplorarActivity).apply {
                textSize = 11f; setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#80000000"))
                setPadding(dp(4), dp(2), dp(4), dp(2)); maxLines = 3
            }
            f.addView(txt, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            val chk = TextView(this@ExplorarActivity).apply {
                text = "✓"; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#E01E88E5"))
            }
            f.addView(chk, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.END))
            // ⤢ = ver en grande (el resto de la celda sigue seleccionando).
            val ver = TextView(this@ExplorarActivity).apply {
                text = "⤢"; textSize = 18f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#90000000"))
            }
            f.addView(ver, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP or Gravity.START))
            f.tag = Celda(img, txt, chk, ver)
            return f
        }
    }
}

/** Miniaturas de fotos y videos, en segundo plano y con caché en memoria. */
object Miniaturas {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun enCache(path: String): Bitmap? = cache.get(path)

    fun cargar(iv: ImageView, path: String, lado: Int) {
        iv.tag = path
        val c = cache.get(path)
        if (c != null) { iv.setImageBitmap(c); return }
        iv.setImageDrawable(null)
        pool.execute {
            if (iv.tag != path) return@execute       // la celda ya muestra otro archivo
            val b = crear(path, lado)
            if (b != null) cache.put(path, b)
            main.post { if (iv.tag == path) iv.setImageBitmap(b) }
        }
    }

    @Suppress("DEPRECATION")
    private fun crear(path: String, lado: Int): Bitmap? = try {
        if (Medidor.esVideo(path)) ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND)
        else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, o)
            var s = 1
            while (o.outWidth / (s * 2) >= lado && o.outHeight / (s * 2) >= lado) s *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })
        }
    } catch (e: Throwable) { null }
}
