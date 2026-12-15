package com.luchor.diskalert

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.media.ExifInterface
import android.media.MediaScannerConnection
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.StrictMode
import android.provider.MediaStore
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Visor a pantalla completa del explorador: muestra un archivo en grande con su nombre, tamaño, fecha y carpeta,
 * deja pasar al anterior / siguiente (deslizando o con ‹ ›), ampliar con dos dedos o doble toque, y actuar sin salir:
 * seleccionar, mandar a la papelera, borrar, compartir, abrir con otra app y excluir.
 */
class Visor(
    private val act: Pantalla,
    private val lista: () -> List<Archivo>,
    private val seleccionado: (Archivo) -> Boolean,
    private val alternar: (Archivo) -> Unit,
    /** Borra el archivo y después llama a `listo` (en la pantalla principal) con la lista ya actualizada. */
    private val borrar: (Archivo, Accion, () -> Unit) -> Unit,
    private val excluir: (Archivo, () -> Unit) -> Unit,
    private val alCerrar: (Int) -> Unit
) {
    private var pos = 0
    private var actual: Archivo? = null
    private var carga = 0                     // para descartar imágenes que terminan de cargar tarde
    private var barrasVisibles = true

    private val dialogo = Dialog(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    private val imagen = ZoomImagen(act)
    private val centro = TextView(act)
    private val rueda = ProgressBar(act)
    private val arriba = LinearLayout(act)
    private val abajo = HorizontalScrollView(act)
    private val contador = TextView(act)
    private val info = TextView(act)
    private val btnSel = boton("☐ Seleccionar") { actual?.let { alternar(it); pintarSeleccion() } }
    private val anterior = flecha("‹") { mover(-1) }
    private val siguiente = flecha("›") { mover(1) }

    init {
        val raiz = FrameLayout(act).apply { setBackgroundColor(Color.BLACK) }
        val todo = ViewGroup.LayoutParams.MATCH_PARENT
        raiz.addView(imagen, FrameLayout.LayoutParams(todo, todo))
        imagen.alTocar = { mostrarBarras(!barrasVisibles) }
        imagen.alDeslizar = { mover(it) }

        // Centro: ▶ para videos o aviso «sin vista previa»; tocarlo abre el archivo con otra app.
        centro.apply {
            setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(dp(24), dp(24), dp(24), dp(24))
            setOnClickListener { abrirCon() }
        }
        raiz.addView(centro, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        raiz.addView(rueda, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))

        // Arriba: cerrar, contador y datos del archivo.
        arriba.apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#B0000000")); setPadding(dp(8), dp(4), dp(12), dp(8)) }
        val fila = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fila.addView(TextView(act).apply {
            text = "✕"; textSize = 22f; setTextColor(Color.WHITE); setPadding(dp(12), dp(6), dp(16), dp(6))
            setOnClickListener { dialogo.dismiss() }
        })
        contador.apply { textSize = 14f; setTextColor(Color.LTGRAY) }
        fila.addView(contador)
        arriba.addView(fila)
        info.apply { textSize = 14f; setTextColor(Color.WHITE); setPadding(dp(12), 0, 0, 0) }
        arriba.addView(info)
        raiz.addView(arriba, FrameLayout.LayoutParams(todo, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Abajo: acciones (con desplazamiento horizontal si no entran).
        abajo.setBackgroundColor(Color.parseColor("#B0000000"))
        val acciones = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), dp(2), dp(4), dp(2)) }
        acciones.addView(btnSel)
        acciones.addView(boton("🗑 Papelera") { actual?.let { a -> borrar(a, Accion.PAPELERA) { despuesDeQuitar() } } })
        acciones.addView(boton("✖ Borrar") { actual?.let { a -> borrar(a, Accion.DEFINITIVO) { despuesDeQuitar() } } })
        acciones.addView(boton("Compartir") { compartir() })
        acciones.addView(boton("Abrir con…") { abrirCon() })
        acciones.addView(boton("Excluir") { actual?.let { a -> excluir(a) { despuesDeQuitar() } } })
        abajo.addView(acciones)
        raiz.addView(abajo, FrameLayout.LayoutParams(todo, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        raiz.addView(anterior, FrameLayout.LayoutParams(dp(48), dp(96), Gravity.START or Gravity.CENTER_VERTICAL))
        raiz.addView(siguiente, FrameLayout.LayoutParams(dp(48), dp(96), Gravity.END or Gravity.CENTER_VERTICAL))

        // Android 15 dibuja debajo de las barras del sistema: correr arriba y abajo para que no queden tapados.
        val pArriba = arriba.paddingTop; val pAbajo = abajo.paddingBottom
        @Suppress("DEPRECATION")
        raiz.setOnApplyWindowInsetsListener { _, ins ->
            arriba.setPadding(arriba.paddingLeft, pArriba + ins.systemWindowInsetTop, arriba.paddingRight, arriba.paddingBottom)
            abajo.setPadding(abajo.paddingLeft, abajo.paddingTop, abajo.paddingRight, pAbajo + ins.systemWindowInsetBottom)
            ins
        }

        dialogo.setContentView(raiz)
        dialogo.setOnDismissListener { carga++; imagen.setImageDrawable(null); alCerrar(pos) }
    }

    fun abrir(desde: Int) {
        pos = desde
        mostrarBarras(true)
        dialogo.show()
        mostrar()
    }

    private fun dp(v: Int) = act.dp(v)

    private fun boton(t: String, accion: () -> Unit) = Button(act).apply {
        text = t; isAllCaps = false; setTextColor(Color.WHITE); setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { accion() }
    }

    private fun flecha(t: String, accion: () -> Unit) = TextView(act).apply {
        text = t; textSize = 34f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        setBackgroundColor(Color.parseColor("#50000000")); setOnClickListener { accion() }
    }

    private fun mostrarBarras(si: Boolean) {
        barrasVisibles = si
        val v = if (si) View.VISIBLE else View.GONE
        arriba.visibility = v; abajo.visibility = v
        pintarFlechas()
    }

    private fun pintarFlechas() {
        val n = lista().size
        anterior.visibility = if (barrasVisibles && pos > 0) View.VISIBLE else View.GONE
        siguiente.visibility = if (barrasVisibles && pos < n - 1) View.VISIBLE else View.GONE
    }

    private fun pintarSeleccion() {
        val a = actual ?: return
        btnSel.text = if (seleccionado(a)) "☑ Seleccionado" else "☐ Seleccionar"
    }

    private fun mover(d: Int) {
        val n = lista().size
        val p = pos + d
        if (p < 0 || p >= n) { act.aviso(if (d < 0) "Es el primero" else "Es el último"); return }
        pos = p
        mostrar()
    }

    /** Después de borrar o excluir: queda en el mismo lugar (el que seguía) o se cierra si no queda nada. */
    private fun despuesDeQuitar() {
        val n = lista().size
        if (n == 0) { dialogo.dismiss(); return }
        pos = pos.coerceAtMost(n - 1)
        mostrar()
    }

    private fun mostrar() {
        val l = lista()
        if (l.isEmpty()) { dialogo.dismiss(); return }
        pos = pos.coerceIn(0, l.size - 1)
        val a = l[pos]
        actual = a
        contador.text = "${pos + 1} de ${l.size}"
        val carpeta = a.path.substringBeforeLast('/').removePrefix(Medidor.ext().path).ifBlank { "/" }
        info.text = "${a.nombre}\n${fmtBytes(a.bytes)} · ${fmtFecha(a.fecha)}\n$carpeta"
        pintarSeleccion()
        pintarFlechas()

        val foto = Medidor.esFoto(a.path); val video = Medidor.esVideo(a.path)
        centro.visibility = View.GONE
        imagen.mostrar(Miniaturas.enCache(a.path))     // la miniatura de la grilla, mientras carga la grande
        if (!foto && !video) { imagen.mostrar(null); rueda.visibility = View.GONE; sinVista(); return }
        rueda.visibility = View.VISIBLE
        val n = ++carga
        val dm = act.resources.displayMetrics
        val lado = max(dm.widthPixels, dm.heightPixels)
        Thread {
            val b = if (video) miniaturaVideo(a.path) else cargarFoto(a.path, lado)
            act.runOnUiThread {
                if (n != carga || !dialogo.isShowing) return@runOnUiThread
                rueda.visibility = View.GONE
                if (b != null) imagen.mostrar(b) else if (imagen.drawable == null) sinVista()
                if (video) { centro.text = "▶"; centro.textSize = 64f; centro.setBackgroundColor(Color.parseColor("#60000000")); centro.visibility = View.VISIBLE }
            }
        }.start()
    }

    private fun sinVista() {
        centro.text = "Sin vista previa\n\nTocá para abrirlo con otra app"
        centro.textSize = 16f
        centro.setBackgroundColor(Color.parseColor("#40808080"))
        centro.visibility = View.VISIBLE
    }

    // ---- Compartir / abrir con otra app (sin librerías: se pide la dirección a la galería del sistema) ----

    private fun mime(p: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(Medidor.extension(p)) ?: "*/*"

    private fun conUri(hacer: (Uri, String) -> Unit) {
        val a = actual ?: return
        val m = mime(a.path)
        MediaScannerConnection.scanFile(act, arrayOf(a.path), arrayOf(m)) { _, uri ->
            act.runOnUiThread {
                if (uri != null) hacer(uri, m)
                else {
                    // Carpetas ocultas (con .nomedia) no entran a la galería: se pasa la ruta directa.
                    StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().build())
                    hacer(Uri.fromFile(File(a.path)), m)
                }
            }
        }
    }

    private fun lanzar(i: Intent, titulo: String) {
        try { act.startActivity(Intent.createChooser(i, titulo)) }
        catch (e: ActivityNotFoundException) { act.aviso("No hay ninguna app para eso") }
        catch (e: Exception) { act.aviso("No se pudo: ${e.message}") }
    }

    private fun compartir() = conUri { u, m ->
        lanzar(Intent(Intent.ACTION_SEND).setType(m).putExtra(Intent.EXTRA_STREAM, u)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartir")
    }

    private fun abrirCon() = conUri { u, m ->
        lanzar(Intent(Intent.ACTION_VIEW).setDataAndType(u, m).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Abrir con")
    }

    // ---- Carga de la imagen grande ----

    @Suppress("DEPRECATION")
    private fun miniaturaVideo(p: String): Bitmap? = try {
        ThumbnailUtils.createVideoThumbnail(p, MediaStore.Images.Thumbnails.FULL_SCREEN_KIND)
    } catch (e: Throwable) { null }

    /** Foto reducida al tamaño de la pantalla (hasta 4096 px, el máximo que dibujan los equipos viejos) y enderezada. */
    private fun cargarFoto(p: String, lado: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(p, o)
        val mayor = max(o.outWidth, o.outHeight)
        val tope = min(lado * 2, 4096)
        var s = 1
        while (mayor / s > tope) s *= 2
        var b = BitmapFactory.decodeFile(p, BitmapFactory.Options().apply { inSampleSize = s })
        val giro = try {
            when (ExifInterface(p).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (e: Exception) { 0f }
        if (b != null && giro != 0f) {
            val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(giro) }, true)
            if (r != b) b.recycle()
            b = r
        }
        b
    } catch (e: Throwable) { null }       // incluye falta de memoria: queda la miniatura
}

/** Imagen que se amplía con dos dedos o doble toque, se mueve con un dedo y, sin ampliar, desliza al anterior / siguiente. */
class ZoomImagen(ctx: Context) : ImageView(ctx) {
    var alTocar: () -> Unit = {}
    var alDeslizar: (Int) -> Unit = {}        // 1 = siguiente, -1 = anterior

    private val m = Matrix()
    private var escala = 1f                   // 1 = encajada en la pantalla
    private var huboPellizco = false

    init { scaleType = ScaleType.MATRIX }

    fun mostrar(b: Bitmap?) {
        setImageBitmap(b)
        encajar()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        encajar()
    }

    private fun encajar() {
        escala = 1f
        val d = drawable
        m.reset()
        if (d != null && width > 0 && height > 0 && d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
            val dw = d.intrinsicWidth.toFloat(); val dh = d.intrinsicHeight.toFloat()
            val e = min(width / dw, height / dh)
            m.postScale(e, e)
            m.postTranslate((width - dw * e) / 2f, (height - dh * e) / 2f)
        }
        imageMatrix = m
    }

    private val ampliada get() = escala > 1.02f

    /** No deja que la imagen se vaya de la pantalla; si es más chica que la pantalla, la centra. */
    private fun limitar() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        m.mapRect(r)
        val dx = when {
            r.width() <= width -> (width - r.width()) / 2f - r.left
            r.left > 0 -> -r.left
            r.right < width -> width - r.right
            else -> 0f
        }
        val dy = when {
            r.height() <= height -> (height - r.height()) / 2f - r.top
            r.top > 0 -> -r.top
            r.bottom < height -> height - r.bottom
            else -> 0f
        }
        m.postTranslate(dx, dy)
        imageMatrix = m
    }

    private fun escalar(f: Float, x: Float, y: Float) {
        val nueva = (escala * f).coerceIn(1f, 8f)
        val real = nueva / escala
        escala = nueva
        m.postScale(real, real, x, y)
        limitar()
    }

    private val pellizco = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            huboPellizco = true
            escalar(d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    })

    private val gestos = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { alTocar(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (ampliada) encajar() else escalar(2.5f, e.x, e.y)
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (ampliada && !pellizco.isInProgress) { m.postTranslate(-dx, -dy); limitar() }
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (ampliada || huboPellizco || e1 == null) return false
            val ddx = e2.x - e1.x; val ddy = e2.y - e1.y
            if (abs(ddx) > abs(ddy) && abs(ddx) > width / 6f) { alDeslizar(if (ddx < 0) 1 else -1); return true }
            return false
        }
    })

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) huboPellizco = false
        pellizco.onTouchEvent(e)
        gestos.onTouchEvent(e)
        return true
    }
}
