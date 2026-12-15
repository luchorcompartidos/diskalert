package com.luchor.diskalert

import android.content.Context
import android.media.MediaScannerConnection
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Papelera propia de la app, igual en todas las versiones de Android: los archivos se mueven a
 * /sdcard/.DiskAlertPapelera (con .nomedia, así la galería no los muestra) y se borran solos a los N días.
 * Se descartó la papelera del sistema (Android 11+) porque pide confirmar cada vez y no sirve
 * para el auto-borrado. Ojo: mientras están en la papelera siguen ocupando lugar.
 */
object Papelera {
    class Item(val id: String, val original: String, val actual: String, val bytes: Long, val fecha: Long, val opcion: String = "") {
        val nombre: String get() = original.substringAfterLast('/')
        fun json(): JSONObject = JSONObject().put("id", id).put("original", original).put("actual", actual)
            .put("bytes", bytes).put("fecha", fecha).put("opcion", opcion)
    }

    private val items = ArrayList<Item>()
    private var cargado = false
    private var contador = 0

    fun raiz(): File = File(Medidor.ext(), ".DiskAlertPapelera")
    private fun archivo(ctx: Context) = File(ctx.filesDir, "papelera.json")

    @Synchronized
    fun cargar(ctx: Context) {
        if (cargado) return
        cargado = true
        try {
            val a = JSONArray(archivo(ctx).readText())
            for (i in 0 until a.length()) {
                val j = a.getJSONObject(i)
                items.add(Item(j.getString("id"), j.getString("original"), j.getString("actual"), j.optLong("bytes"), j.optLong("fecha"), j.optString("opcion", "")))
            }
        } catch (e: Exception) { }
    }

    @Synchronized
    fun guardar(ctx: Context) {
        try { escribirSeguro(archivo(ctx), JSONArray().also { a -> items.forEach { a.put(it.json()) } }.toString()) } catch (e: Exception) { }
    }

    @Synchronized fun lista(): List<Item> = items.sortedByDescending { it.fecha }
    @Synchronized fun total(): Long = items.sumOf { it.bytes }

    /** Mueve un archivo a la papelera (sin guardar el índice: llamar a guardar() al terminar el lote). */
    @Synchronized
    fun mover(ctx: Context, f: File, opcion: String = ""): Boolean {
        cargar(ctx)
        val r = raiz()
        if (!r.exists()) r.mkdirs()
        val nomedia = File(r, ".nomedia")
        if (!nomedia.exists()) try { nomedia.createNewFile() } catch (e: Exception) { }
        val id = "${System.currentTimeMillis()}_${contador++}"
        val dest = File(r, id + "_" + f.name)
        val bytes = f.length()
        val ok = f.renameTo(dest) || (copiar(f, dest) && f.delete())
        if (ok) items.add(Item(id, f.path, dest.path, bytes, System.currentTimeMillis(), opcion))
        return ok
    }

    private fun copiar(de: File, a: File): Boolean = try {
        de.inputStream().use { i -> a.outputStream().use { o -> i.copyTo(o) } }
        true
    } catch (e: Exception) { a.delete(); false }

    @Synchronized
    fun restaurar(ctx: Context, it: Item): Boolean {
        val o = File(it.original)
        o.parentFile?.mkdirs()
        val destino = if (o.exists()) File(o.parent, "restaurado_" + o.name) else o
        val de = File(it.actual)
        val ok = de.renameTo(destino) || (copiar(de, destino) && de.delete())
        if (ok) {
            items.remove(it)
            guardar(ctx)
            MediaScannerConnection.scanFile(ctx, arrayOf(destino.path), null, null)
        }
        return ok
    }

    /** Lo borrado de la papelera recién ahí libera espacio: suma como liberado en la opción que lo mandó. */
    private fun anotar(ctx: Context, l: List<Item>) {
        l.groupBy { it.opcion.ifBlank { "Papelera" } }.forEach { (op, its) ->
            Liberado.agregar(ctx, op, TipoLiberado.DEFINITIVO, its.size, its.sumOf { it.bytes })
        }
    }

    @Synchronized
    fun borrar(ctx: Context, it: Item) {
        if (File(it.actual).delete()) anotar(ctx, listOf(it))
        items.remove(it)
        guardar(ctx)
    }

    @Synchronized
    fun vaciar(ctx: Context): Long {
        val b = total()
        anotar(ctx, items.filter { File(it.actual).delete() })
        items.clear()
        guardar(ctx)
        return b
    }

    /** Borra lo que pasó los días de retención (y quita del índice lo que ya no existe). */
    @Synchronized
    fun purgar(ctx: Context, dias: Int) {
        cargar(ctx)
        val limite = System.currentTimeMillis() - dias * Motor.DIA
        val viejos = items.filter { it.fecha < limite || !File(it.actual).exists() }
        if (viejos.isEmpty()) return
        var b = 0L
        viejos.forEach { b += it.bytes }
        anotar(ctx, viejos.filter { File(it.actual).delete() })
        items.removeAll(viejos.toSet())
        guardar(ctx)
        Registro.agregar(ctx, "Papelera: se borraron ${viejos.size} archivos de más de $dias días (${fmtBytes(b)})")
    }
}
