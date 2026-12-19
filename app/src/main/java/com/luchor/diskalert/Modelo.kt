package com.luchor.diskalert

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

// ---------------------------------------------------------------------------------------------
// Modelo: Vigilancias (qué se mide y cuándo avisar) y Reglas (qué se borra y cómo).
// Todo se guarda en JSON en la carpeta privada de la app (sin dependencias externas).
// ---------------------------------------------------------------------------------------------

enum class Objetivo(val etiqueta: String, val deArchivos: Boolean) {
    TOTAL("Almacenamiento total", false),
    CARPETA("Una carpeta", true),
    APP("Una app", false),
    EN_EJECUCION("Una app en ejecución", false),
    CACHE_APPS("Caché de todas las apps", false),
    WA_BACKUPS("Backups de WhatsApp", true),
    WA_MEDIA("Archivos de WhatsApp (fotos, videos, audios…)", true),
    CAMARA("Cámara (fotos y videos)", true),
    CAPTURAS("Capturas de pantalla", true),
    WA_BACKUP_DIA("Copia de seguridad de WhatsApp del día", false);

    companion object {
        val deArchivos get() = values().filter { it.deArchivos }
    }
}

enum class Filtro(val etiqueta: String) { TODO("Todos los archivos"), FOTOS("Solo fotos"), VIDEOS("Solo videos") }

enum class Metrica(val etiqueta: String, val unidad: String, val inversa: Boolean = false) {
    OCUPADO_GB("Espacio ocupado", "GB"),
    OCUPADO_PCT("Porcentaje ocupado", "%"),
    LIBRE_GB("Espacio libre (avisa cuando baja)", "GB", true),
    CANTIDAD("Cantidad de archivos", "archivos"),
    VIEJOS("Archivos más viejos que N días", "archivos"),
    CRECE_DIA("Crecimiento en 24 horas", "GB"),
    CRECE_SEMANA("Crecimiento en 7 días", "GB"),
    EN_EJECUCION("Está en ejecución (se puede forzar la detención)", ""),
    BACKUP_DIA("Copia de seguridad de las últimas 24 h", "h");

    companion object {
        fun para(o: Objetivo): List<Metrica> = when {
            o == Objetivo.EN_EJECUCION -> listOf(EN_EJECUCION)
            o == Objetivo.WA_BACKUP_DIA -> listOf(BACKUP_DIA)
            o == Objetivo.TOTAL -> listOf(OCUPADO_PCT, LIBRE_GB, OCUPADO_GB, CRECE_DIA, CRECE_SEMANA)
            o.deArchivos -> listOf(OCUPADO_GB, CANTIDAD, VIEJOS, CRECE_DIA, CRECE_SEMANA)
            else -> listOf(OCUPADO_GB, CRECE_DIA, CRECE_SEMANA)
        }
    }
}

/** Qué hacer cuando la copia de WhatsApp está pendiente. */
enum class AlFallar(val etiqueta: String) {
    AVISAR("Solo avisar"),
    COPIA_SOLA("Hacer la copia sola (con el asistente)"),
    PREGUNTAR("Preguntarme con pantalla de alarma")
}

const val BOTONES_COPIA_WA = "Guardar, Crear copia de seguridad, Realizar copia de seguridad, Back up"

enum class Canal(val etiqueta: String) {
    SONIDO("Notificación con sonido"),
    SILENCIOSA("Notificación silenciosa"),
    PANEL("Solo en el panel")
}

enum class Condicion(val etiqueta: String, val unidad: String) {
    MAS_VIEJOS("Más viejos que N días", "días"),
    CONSERVAR("Conservar solo los N más nuevos", "archivos"),
    TOTAL_MAX("Mantener el total debajo de X GB", "GB")
}

enum class Accion(val etiqueta: String, val verbo: String) {
    PAPELERA("Mandar a la papelera", "mandó a la papelera"),
    DEFINITIVO("Borrar definitivamente", "borró")
}

enum class Modo(val etiqueta: String) {
    SIMULACION("Simulación (solo informa)"),
    CONFIRMAR("Con confirmación"),
    AUTOMATICO("Automático (sin preguntar)")
}

val HORAS = listOf(1, 3, 6, 12, 24)

inline fun <reified T : Enum<T>> enumDe(s: String?, def: T): T =
    try { if (s == null) def else enumValueOf<T>(s) } catch (e: Exception) { def }

fun JSONObject.dbl(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeIf { !it.isNaN() } else null

class Vigilancia(
    var id: String = UUID.randomUUID().toString(),
    var nombre: String = "",
    var objetivo: Objetivo = Objetivo.TOTAL,
    var param: String = "",          // carpeta (CARPETA) o paquete (APP, EN_EJECUCION)
    var filtro: Filtro = Filtro.TODO,
    var metrica: Metrica = Metrica.OCUPADO_PCT,
    var dias: Int = 60,              // para VIEJOS
    var aviso: Double? = null,       // umbral "se está acercando"
    var alerta: Double? = null,      // umbral "se pasó"
    var horas: Int = 6,
    var canal: Canal = Canal.SONIDO,
    var activa: Boolean = true,
    var horaInicio: Int = 8,         // WA_BACKUP_DIA: desde qué hora del día se vigila
    var archivoBackup: String = Medidor.BACKUP_WA,   // WA_BACKUP_DIA: nombre exacto de la copia local
    var botonCopia: String = BOTONES_COPIA_WA,       // WA_BACKUP_DIA: texto(s) del botón de WhatsApp, separados por coma
    var alFallar: AlFallar = AlFallar.AVISAR,        // WA_BACKUP_DIA: qué hacer si está pendiente
    var posponerMin: Int = 30,
    var pospuestaHasta: Long = 0,
    var anuladaHasta: Long = 0,
    var ultimoIntentoCopia: Long = 0,
    var motivo: String? = null,      // WA_BACKUP_DIA: por qué quedó pendiente
    // Estado (lo completa el Motor)
    var ultimaRevision: Long = 0,
    var valor: Double? = null,
    var nivel: Int = 0,              // 0 normal, 1 aviso, 2 alerta
    var ultimoAviso: Long = 0,
    var error: String? = null
) {
    fun json(): JSONObject = JSONObject()
        .put("id", id).put("nombre", nombre).put("objetivo", objetivo.name).put("param", param)
        .put("filtro", filtro.name).put("metrica", metrica.name).put("dias", dias)
        .put("aviso", aviso ?: JSONObject.NULL).put("alerta", alerta ?: JSONObject.NULL)
        .put("horas", horas).put("canal", canal.name).put("activa", activa).put("horaInicio", horaInicio)
        .put("archivoBackup", archivoBackup).put("botonCopia", botonCopia).put("alFallar", alFallar.name)
        .put("posponerMin", posponerMin).put("pospuestaHasta", pospuestaHasta).put("anuladaHasta", anuladaHasta)
        .put("ultimoIntentoCopia", ultimoIntentoCopia).put("motivo", motivo ?: JSONObject.NULL)
        .put("ultimaRevision", ultimaRevision).put("valor", valor ?: JSONObject.NULL)
        .put("nivel", nivel).put("ultimoAviso", ultimoAviso).put("error", error ?: JSONObject.NULL)

    fun copia(): Vigilancia = de(json())

    companion object {
        fun de(j: JSONObject) = Vigilancia(
            id = j.optString("id", UUID.randomUUID().toString()),
            nombre = j.optString("nombre"),
            objetivo = enumDe(j.optString("objetivo"), Objetivo.TOTAL),
            param = j.optString("param"),
            filtro = enumDe(j.optString("filtro"), Filtro.TODO),
            metrica = enumDe(j.optString("metrica"), Metrica.OCUPADO_GB),
            dias = j.optInt("dias", 60),
            aviso = j.dbl("aviso"),
            alerta = j.dbl("alerta"),
            horas = j.optInt("horas", 6),
            canal = enumDe(j.optString("canal"), Canal.SONIDO),
            activa = j.optBoolean("activa", true),
            horaInicio = j.optInt("horaInicio", 8),
            archivoBackup = j.optString("archivoBackup").ifBlank { Medidor.BACKUP_WA },
            botonCopia = j.optString("botonCopia").ifBlank { BOTONES_COPIA_WA },
            alFallar = enumDe(j.optString("alFallar"), AlFallar.AVISAR),
            posponerMin = j.optInt("posponerMin", 30),
            pospuestaHasta = j.optLong("pospuestaHasta"),
            anuladaHasta = j.optLong("anuladaHasta"),
            ultimoIntentoCopia = j.optLong("ultimoIntentoCopia"),
            motivo = if (j.isNull("motivo")) null else j.optString("motivo").ifBlank { null },
            ultimaRevision = j.optLong("ultimaRevision"),
            valor = j.dbl("valor"),
            nivel = j.optInt("nivel"),
            ultimoAviso = j.optLong("ultimoAviso"),
            error = if (j.isNull("error")) null else j.optString("error")
        )
    }
}

class Regla(
    var id: String = UUID.randomUUID().toString(),
    var nombre: String = "",
    var objetivo: Objetivo = Objetivo.CAPTURAS,
    var param: String = "",
    var filtro: Filtro = Filtro.TODO,
    var condicion: Condicion = Condicion.MAS_VIEJOS,
    var valor: Double = 90.0,
    var accion: Accion = Accion.PAPELERA,
    var modo: Modo = Modo.CONFIRMAR,
    var maxGb: Double = 0.0,         // máximo por corrida (0 = sin límite)
    var horas: Int = 24,
    var activa: Boolean = true,
    var ultimaCorrida: Long = 0
) {
    fun json(): JSONObject = JSONObject()
        .put("id", id).put("nombre", nombre).put("objetivo", objetivo.name).put("param", param)
        .put("filtro", filtro.name).put("condicion", condicion.name).put("valor", valor)
        .put("accion", accion.name).put("modo", modo.name).put("maxGb", maxGb)
        .put("horas", horas).put("activa", activa).put("ultimaCorrida", ultimaCorrida)

    fun copia(): Regla = de(json())

    fun resumen(): String {
        val v = fmtNum(valor)
        val cond = when (condicion) {
            Condicion.MAS_VIEJOS -> "más viejos que $v días"
            Condicion.CONSERVAR -> "conservar los $v más nuevos"
            Condicion.TOTAL_MAX -> "mantener debajo de $v GB"
        }
        return "${objetivo.etiqueta} · $cond · ${accion.etiqueta.lowercase()} · ${modo.etiqueta.lowercase()}"
    }

    companion object {
        fun de(j: JSONObject) = Regla(
            id = j.optString("id", UUID.randomUUID().toString()),
            nombre = j.optString("nombre"),
            objetivo = enumDe(j.optString("objetivo"), Objetivo.CAPTURAS),
            param = j.optString("param"),
            filtro = enumDe(j.optString("filtro"), Filtro.TODO),
            condicion = enumDe(j.optString("condicion"), Condicion.MAS_VIEJOS),
            valor = j.optDouble("valor", 90.0),
            accion = enumDe(j.optString("accion"), Accion.PAPELERA),
            modo = enumDe(j.optString("modo"), Modo.CONFIRMAR),
            maxGb = j.optDouble("maxGb", 0.0),
            horas = j.optInt("horas", 24),
            activa = j.optBoolean("activa", true),
            ultimaCorrida = j.optLong("ultimaCorrida")
        )
    }
}

/** Escribe un archivo de forma segura (primero a uno temporal y después lo renombra). */
fun escribirSeguro(f: File, texto: String) {
    val tmp = File(f.path + ".tmp")
    tmp.writeText(texto)
    if (!tmp.renameTo(f)) { f.writeText(texto); tmp.delete() }
}

object Datos {
    val vigilancias = mutableListOf<Vigilancia>()
    val reglas = mutableListOf<Regla>()
    val excluidos = mutableListOf<String>()
    var pausaAuto = false
    var diasPapelera = 30
    private var cargado = false

    private fun archivo(ctx: Context) = File(ctx.filesDir, "datos.json")

    @Synchronized
    fun cargar(ctx: Context) {
        if (cargado) return
        cargado = true
        val f = archivo(ctx)
        if (!f.exists()) { vigilancias.addAll(porDefecto()); guardar(ctx); return }
        try {
            val j = JSONObject(f.readText())
            j.optJSONArray("vigilancias")?.let { a -> for (i in 0 until a.length()) vigilancias.add(Vigilancia.de(a.getJSONObject(i))) }
            j.optJSONArray("reglas")?.let { a -> for (i in 0 until a.length()) reglas.add(Regla.de(a.getJSONObject(i))) }
            j.optJSONArray("excluidos")?.let { a -> for (i in 0 until a.length()) excluidos.add(a.getString(i)) }
            pausaAuto = j.optBoolean("pausaAuto", false)
            diasPapelera = j.optInt("diasPapelera", 30)
        } catch (e: Exception) {
            if (vigilancias.isEmpty()) vigilancias.addAll(porDefecto())
        }
    }

    @Synchronized
    fun guardar(ctx: Context) {
        val j = JSONObject()
            .put("vigilancias", JSONArray().also { a -> vigilancias.forEach { a.put(it.json()) } })
            .put("reglas", JSONArray().also { a -> reglas.forEach { a.put(it.json()) } })
            .put("excluidos", JSONArray().also { a -> excluidos.forEach { a.put(it) } })
            .put("pausaAuto", pausaAuto)
            .put("diasPapelera", diasPapelera)
        try { escribirSeguro(archivo(ctx), j.toString()) } catch (e: Exception) { }
    }

    @Synchronized fun copiaVigilancias(): List<Vigilancia> = vigilancias.toList()
    @Synchronized fun copiaReglas(): List<Regla> = reglas.toList()
    @Synchronized fun copiaExcluidos(): List<String> = excluidos.toList()

    @Synchronized
    fun guardarVigilancia(ctx: Context, v: Vigilancia) {
        val i = vigilancias.indexOfFirst { it.id == v.id }
        if (i >= 0) vigilancias[i] = v else vigilancias.add(v)
        guardar(ctx)
    }

    @Synchronized
    fun borrarVigilancia(ctx: Context, id: String) { vigilancias.removeAll { it.id == id }; guardar(ctx) }

    @Synchronized
    fun guardarRegla(ctx: Context, r: Regla) {
        val i = reglas.indexOfFirst { it.id == r.id }
        if (i >= 0) reglas[i] = r else reglas.add(r)
        guardar(ctx)
    }

    @Synchronized
    fun borrarRegla(ctx: Context, id: String) { reglas.removeAll { it.id == id }; guardar(ctx) }

    @Synchronized
    fun agregarExcluidos(ctx: Context, rutas: Collection<String>) {
        rutas.forEach { if (it !in excluidos) excluidos.add(it) }
        guardar(ctx)
    }

    @Synchronized
    fun quitarExcluido(ctx: Context, ruta: String) { excluidos.remove(ruta); guardar(ctx) }

    private fun porDefecto(): List<Vigilancia> = listOf(
        Vigilancia(nombre = "Almacenamiento ocupado", objetivo = Objetivo.TOTAL, metrica = Metrica.OCUPADO_PCT,
            aviso = 80.0, alerta = 90.0, horas = 6),
        Vigilancia(nombre = "Espacio libre", objetivo = Objetivo.TOTAL, metrica = Metrica.LIBRE_GB,
            aviso = 5.0, alerta = 2.0, horas = 3),
        Vigilancia(nombre = "Crecimiento en 24 horas", objetivo = Objetivo.TOTAL, metrica = Metrica.CRECE_DIA,
            aviso = 1.0, alerta = 3.0, horas = 6),
        Vigilancia(nombre = "Backups de WhatsApp", objetivo = Objetivo.WA_BACKUPS, metrica = Metrica.CANTIDAD,
            aviso = 3.0, alerta = 6.0, horas = 24),
        Vigilancia(nombre = "Caché de apps", objetivo = Objetivo.CACHE_APPS, metrica = Metrica.OCUPADO_GB,
            aviso = 2.0, alerta = 4.0, horas = 24),
        Vigilancia(nombre = "Cámara", objetivo = Objetivo.CAMARA, metrica = Metrica.OCUPADO_GB,
            aviso = 10.0, alerta = 20.0, horas = 24),
        Vigilancia(nombre = "Capturas de más de 60 días", objetivo = Objetivo.CAPTURAS, metrica = Metrica.VIEJOS,
            dias = 60, aviso = 30.0, alerta = 100.0, horas = 24, canal = Canal.SILENCIOSA)
    )
}

/** Puntos (fecha, bytes) de cada vigilancia, para la velocidad de crecimiento. Se guardan 35 días. */
object Historial {
    private val datos = HashMap<String, MutableList<LongArray>>()
    private var cargado = false
    private const val MEDIA_HORA = 30 * 60_000L
    private const val RETENCION = 35 * Motor.DIA

    private fun archivo(ctx: Context) = File(ctx.filesDir, "historial.json")

    @Synchronized
    fun cargar(ctx: Context) {
        if (cargado) return
        cargado = true
        try {
            val j = JSONObject(archivo(ctx).readText())
            for (k in j.keys()) {
                val a = j.getJSONArray(k)
                val l = ArrayList<LongArray>()
                for (i in 0 until a.length()) { val p = a.getJSONArray(i); l.add(longArrayOf(p.getLong(0), p.getLong(1))) }
                datos[k] = l
            }
        } catch (e: Exception) { }
    }

    @Synchronized
    fun guardar(ctx: Context) {
        val j = JSONObject()
        for ((k, l) in datos) j.put(k, JSONArray().also { a -> l.forEach { p -> a.put(JSONArray().put(p[0]).put(p[1])) } })
        try { escribirSeguro(archivo(ctx), j.toString()) } catch (e: Exception) { }
    }

    @Synchronized
    fun agregar(clave: String, t: Long, bytes: Long) {
        val l = datos.getOrPut(clave) { ArrayList() }
        // Un punto cada media hora como mucho (si no, se reemplaza el último).
        if (l.size >= 2 && t - l[l.size - 2][0] < MEDIA_HORA) l[l.size - 1] = longArrayOf(t, bytes)
        else l.add(longArrayOf(t, bytes))
        l.removeAll { t - it[0] > RETENCION }
    }

    /** Bytes que creció en la ventana (null si todavía no hay datos de hace tanto tiempo). */
    @Synchronized
    fun crecimiento(clave: String, ventana: Long, ahora: Long, actual: Long): Long? {
        val l = datos[clave] ?: return null
        val p = l.lastOrNull { it[0] <= ahora - ventana } ?: return null
        return actual - p[1]
    }

    @Synchronized
    fun quitar(clave: String) { datos.remove(clave) }
}

/** Registro de lo que hizo la app (borrados, simulaciones, problemas). */
object Registro {
    private val lineas = ArrayList<String>()
    private var cargado = false
    private fun archivo(ctx: Context) = File(ctx.filesDir, "registro.json")

    @Synchronized
    fun cargar(ctx: Context) {
        if (cargado) return
        cargado = true
        try {
            val a = JSONArray(archivo(ctx).readText())
            for (i in 0 until a.length()) lineas.add(a.getString(i))
        } catch (e: Exception) { }
    }

    @Synchronized
    fun agregar(ctx: Context, texto: String) {
        cargar(ctx)
        lineas.add(0, "${fmtFecha(System.currentTimeMillis())} · $texto")
        while (lineas.size > 300) lineas.removeAt(lineas.size - 1)
        try { escribirSeguro(archivo(ctx), JSONArray(lineas).toString()) } catch (e: Exception) { }
    }

    @Synchronized
    fun todas(ctx: Context): List<String> { cargar(ctx); return lineas.toList() }

    @Synchronized
    fun limpiar(ctx: Context) { lineas.clear(); archivo(ctx).delete() }
}
