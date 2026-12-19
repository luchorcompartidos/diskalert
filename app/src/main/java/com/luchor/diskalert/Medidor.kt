package com.luchor.diskalert

import android.Manifest
import android.annotation.TargetApi
import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.IPackageStatsObserver
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PackageStats
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class Archivo(val path: String, val bytes: Long, val fecha: Long) {
    val nombre: String get() = path.substringAfterLast('/')
}

/** total = app + caché (en Android 8+ `dataBytes` ya incluye la caché; en 5–7.1 se suma). */
class TamApp(val pkg: String, val nombre: String, val total: Long, val cache: Long, val categoria: String = "Otras") {
    /** Tamaño de la app sin la caché. */
    val app: Long get() = (total - cache).coerceAtLeast(0)
}

class Medicion(
    val bytes: Long = 0,
    val cantidad: Int = 0,
    val viejos: Int = 0,
    val total: Long = 0,
    val libre: Long = 0,
    val error: String? = null
)

/** Mide almacenamiento, carpetas y apps. Todo lo que toca archivos va en segundo plano. */
object Medidor {
    private val FOTOS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "dng")
    private val VIDEOS = setOf("mp4", "3gp", "mkv", "webm", "mov", "avi", "m4v", "ts")

    fun extension(p: String) = p.substringAfterLast('.', "").lowercase()
    fun esFoto(p: String) = extension(p) in FOTOS
    fun esVideo(p: String) = extension(p) in VIDEOS

    fun pasaFiltro(p: String, f: Filtro) = when (f) {
        Filtro.TODO -> true
        Filtro.FOTOS -> esFoto(p)
        Filtro.VIDEOS -> esVideo(p)
    }

    fun ext(): File = Environment.getExternalStorageDirectory()

    class Total(val total: Long, val libre: Long) { val ocupado: Long get() = total - libre }

    fun total(): Total = try {
        val s = StatFs(Environment.getDataDirectory().path)
        Total(s.totalBytes, s.availableBytes)
    } catch (e: Exception) { Total(0, 0) }

    // ------------------------------------------------------------------ Permisos

    fun permisoArchivos(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager()
        if (Build.VERSION.SDK_INT >= 23)
            return ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        return true
    }

    fun pedirArchivos(a: Activity) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                a.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + a.packageName)))
            } catch (e: Exception) {
                try { a.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (e2: Exception) { }
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            a.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 10)
        }
    }

    /** "Acceso a uso": hace falta desde Android 8 para medir apps. Antes alcanza con GET_PACKAGE_SIZE. */
    fun tieneUso(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 26) return true
        return try {
            val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            @Suppress("DEPRECATION")
            val m = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), ctx.packageName)
            m == AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) { false }
    }

    fun pedirUso(a: Activity) {
        try { a.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (e: Exception) { }
    }

    fun abrirFichaApp(a: Activity, pkg: String) {
        try { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))) } catch (e: Exception) { }
    }

    // ------------------------------------------------------------------ Archivos

    /** Carpetas de cada objetivo (solo las que existen). */
    fun raices(o: Objetivo, param: String): List<File> {
        val e = ext()
        val wa = listOf("com.whatsapp" to "WhatsApp", "com.whatsapp.w4b" to "WhatsApp Business")
        val l = when (o) {
            Objetivo.CARPETA -> if (param.isBlank()) emptyList() else listOf(File(param))
            Objetivo.WA_BACKUPS -> wa.flatMap { (p, n) -> listOf(File(e, "Android/media/$p/$n/Databases"), File(e, "$n/Databases")) }
            Objetivo.WA_MEDIA -> wa.flatMap { (p, n) -> listOf(File(e, "Android/media/$p/$n/Media"), File(e, "$n/Media")) }
            Objetivo.CAMARA -> listOf(File(e, "DCIM/Camera"))
            Objetivo.CAPTURAS -> listOf(File(e, "Pictures/Screenshots"), File(e, "DCIM/Screenshots"))
            else -> emptyList()
        }
        return l.filter { it.isDirectory }.distinctBy { try { it.canonicalPath } catch (x: Exception) { it.path } }
    }

    /** Todos los archivos del objetivo (sin la papelera ni lo excluido). */
    fun listar(o: Objetivo, param: String, excluidos: List<String>): List<Archivo> {
        val res = ArrayList<Archivo>()
        val papelera = Papelera.raiz().path
        val pendientes = ArrayDeque<File>()
        raices(o, param).forEach { pendientes.add(it) }
        val vistos = HashSet<String>()
        while (pendientes.isNotEmpty()) {
            val d = pendientes.removeFirst()
            val canon = try { d.canonicalPath } catch (x: Exception) { d.path }
            if (!vistos.add(canon)) continue
            val hijos = d.listFiles() ?: continue
            for (f in hijos) {
                val p = f.path
                if (p.startsWith(papelera) || excluidos.any { p == it || p.startsWith("$it/") }) continue
                if (f.isDirectory) pendientes.add(f)
                else res.add(Archivo(p, f.length(), f.lastModified()))
            }
        }
        return res
    }

    /** Lista con caché por corrida (varias vigilancias o reglas sobre la misma carpeta). */
    fun listarCache(o: Objetivo, param: String, cache: MutableMap<String, List<Archivo>>?): List<Archivo> {
        val clave = "${o.name}|$param"
        cache?.get(clave)?.let { return it }
        val l = listar(o, param, Datos.copiaExcluidos())
        cache?.put(clave, l)
        return l
    }

    // ------------------------------------------------------------------ Apps

    fun tamanio(ctx: Context, pkg: String): TamApp? {
        val pm = ctx.packageManager
        val info = try { pm.getApplicationInfo(pkg, 0) } catch (e: Exception) { null }
        val nombre = try { info?.loadLabel(pm)?.toString() } catch (e: Exception) { null } ?: pkg
        val t = if (Build.VERSION.SDK_INT >= 26) tam26(ctx, pkg, nombre) else tamViejo(pm, pkg, nombre)
        return t?.let { TamApp(it.pkg, it.nombre, it.total, it.cache, categoria(info)) }
    }

    /**
     * Categoría de la app. Android 8+ trae la que declara la app (Juegos, Social, etc.); si no declara
     * ninguna (o en Android 5–7.1) se separa en «Sistema» u «Otras». Juegos también en Android 5–7.1.
     */
    @Suppress("DEPRECATION")
    fun categoria(info: ApplicationInfo?): String {
        if (info == null) return "Otras"
        if (Build.VERSION.SDK_INT >= 26) categoria26(info)?.let { return it }
        else if ((info.flags and ApplicationInfo.FLAG_IS_GAME) != 0) return "Juegos"
        val sistema = (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        return if (sistema) "Sistema" else "Otras"
    }

    @TargetApi(26)
    private fun categoria26(info: ApplicationInfo): String? = when (info.category) {
        0 -> "Juegos"
        1 -> "Audio y música"
        2 -> "Video"
        3 -> "Fotos e imágenes"
        4 -> "Redes sociales y mensajería"
        5 -> "Noticias y revistas"
        6 -> "Mapas y navegación"
        7 -> "Productividad"
        8 -> "Accesibilidad"
        else -> null
    }

    @TargetApi(26)
    private fun tam26(ctx: Context, pkg: String, nombre: String): TamApp? = try {
        val ssm = ctx.getSystemService(Context.STORAGE_STATS_SERVICE) as StorageStatsManager
        val st = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, android.os.Process.myUserHandle())
        TamApp(pkg, nombre, st.appBytes + st.dataBytes, st.cacheBytes)
    } catch (e: Exception) { null }

    /** Android 5 a 7.1: PackageManager.getPackageSizeInfo (oculto) por reflexión. */
    @Suppress("DEPRECATION")
    private fun tamViejo(pm: PackageManager, pkg: String, nombre: String): TamApp? = try {
        val listo = CountDownLatch(1)
        var res: PackageStats? = null
        val obs = object : IPackageStatsObserver.Stub() {
            override fun onGetStatsCompleted(pStats: PackageStats?, succeeded: Boolean) {
                if (succeeded) res = pStats
                listo.countDown()
            }
        }
        val m = pm.javaClass.getMethod("getPackageSizeInfo", String::class.java, IPackageStatsObserver::class.java)
        m.invoke(pm, pkg, obs)
        listo.await(3, TimeUnit.SECONDS)
        res?.let { s ->
            val total = s.codeSize + s.dataSize + s.cacheSize + s.externalCodeSize + s.externalDataSize +
                s.externalCacheSize + s.externalMediaSize + s.externalObbSize
            TamApp(pkg, nombre, total, s.cacheSize + s.externalCacheSize)
        }
    } catch (e: Throwable) { null }

    fun apps(ctx: Context): List<TamApp> {
        val pm = ctx.packageManager
        val lista = try { pm.getInstalledApplications(0) } catch (e: Exception) { emptyList() }
        return lista.mapNotNull { tamanio(ctx, it.packageName) }
    }

    /**
     * true si la app se ejecutó desde su última detención forzada (es cuando Ajustes deja tocar
     * «Forzar detención»). Android ya no deja ver los procesos de otras apps; este dato sí. null = no existe.
     */
    fun enEjecucion(ctx: Context, pkg: String): Boolean? = try {
        val f = ctx.packageManager.getApplicationInfo(pkg, 0).flags
        (f and android.content.pm.ApplicationInfo.FLAG_STOPPED) == 0
    } catch (e: Exception) { null }

    fun nombreApp(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
    } catch (e: Exception) { pkg }

    // ------------------------------------------------------------------ Medición de una vigilancia

    fun medir(ctx: Context, v: Vigilancia, cache: MutableMap<String, List<Archivo>>?, ahora: Long): Medicion {
        when {
            v.objetivo == Objetivo.TOTAL -> {
                val t = total()
                return Medicion(bytes = t.ocupado, total = t.total, libre = t.libre)
            }
            v.objetivo == Objetivo.APP -> {
                if (!tieneUso(ctx)) return Medicion(error = "Falta el «Acceso a uso»")
                val t = tamanio(ctx, v.param) ?: return Medicion(error = "No se pudo medir la app (¿desinstalada?)")
                return Medicion(bytes = t.total)
            }
            v.objetivo == Objetivo.EN_EJECUCION -> {
                val e = enEjecucion(ctx, v.param) ?: return Medicion(error = "No se encontró la app (¿desinstalada?)")
                return Medicion(bytes = if (e) 1 else 0)
            }
            v.objetivo == Objetivo.WA_BACKUP_DIA -> {
                // La más nueva entre el archivo local y la última subida a Google que vio OyenteWa.
                val google = OyenteWa.fin(ctx)
                val permiso = permisoArchivos(ctx)
                if (!permiso && google == 0L) return Medicion(error = "Falta el permiso de archivos")
                val local = if (permiso) backupWa(v.archivoBackup)?.let { fechaBackup(it) } ?: 0L else 0L
                val t = maxOf(local, google)
                if (t == 0L) return Medicion(cantidad = 0)
                return Medicion(bytes = maxOf(0L, ahora - t), cantidad = 1)
            }
            v.objetivo == Objetivo.CACHE_APPS -> {
                if (!tieneUso(ctx)) return Medicion(error = "Falta el «Acceso a uso»")
                val l = apps(ctx)
                if (l.isEmpty()) return Medicion(error = "No se pudo medir la caché de las apps")
                return Medicion(bytes = l.sumOf { it.cache })
            }
            else -> {
                if (!permisoArchivos(ctx)) return Medicion(error = "Falta el permiso de archivos")
                if (v.objetivo == Objetivo.CARPETA && v.param.isBlank()) return Medicion(error = "Falta elegir la carpeta")
                val l = listarCache(v.objetivo, v.param, cache).filter { pasaFiltro(it.path, v.filtro) }
                val limite = ahora - v.dias * Motor.DIA
                return Medicion(bytes = l.sumOf { it.bytes }, cantidad = l.size, viejos = l.count { it.fecha < limite })
            }
        }
    }

    fun valor(v: Vigilancia, m: Medicion, ahora: Long): Double? = when (v.metrica) {
        Metrica.OCUPADO_GB -> m.bytes / GB
        Metrica.OCUPADO_PCT -> if (m.total > 0) m.bytes * 100.0 / m.total else null
        Metrica.LIBRE_GB -> m.libre / GB
        Metrica.CANTIDAD -> m.cantidad.toDouble()
        Metrica.VIEJOS -> m.viejos.toDouble()
        Metrica.CRECE_DIA -> Historial.crecimiento(v.id, Motor.DIA, ahora, m.bytes)?.let { it / GB }
        Metrica.CRECE_SEMANA -> Historial.crecimiento(v.id, 7 * Motor.DIA, ahora, m.bytes)?.let { it / GB }
        Metrica.EN_EJECUCION -> m.bytes.toDouble()
        Metrica.BACKUP_DIA -> if (m.cantidad == 0) -1.0 else m.bytes / 3_600_000.0
    }

    const val BACKUP_WA = "msgstore.db.crypt14"

    /** Carpetas de copias de WhatsApp (no Business). */
    private fun carpetasBackupWa(): List<File> {
        val e = ext()
        return listOf(File(e, "Android/media/com.whatsapp/WhatsApp/Databases"), File(e, "WhatsApp/Databases"))
    }

    /** Copia de seguridad de WhatsApp (nombre exacto) más nueva de las dos carpetas posibles; null = no está. */
    fun backupWa(nombre: String = BACKUP_WA): File? =
        carpetasBackupWa().map { File(it, nombre) }.filter { it.isFile }.maxByOrNull { fechaBackup(it) }

    /** El archivo más nuevo de las carpetas de copias de WhatsApp (cualquier nombre, sin ocultos); null = no hay ninguno.
     *  Se compara por fecha de modificación: al renombrar la copia anterior con su fecha, WhatsApp no la cambia. */
    fun masNuevoBackupWa(): File? =
        carpetasBackupWa().flatMap { d -> d.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }.orEmpty() }
            .maxByOrNull { it.lastModified() }

    /** Fecha del archivo local de copia (0 = no está o falta el permiso). */
    fun fechaBackupLocal(ctx: Context, nombre: String = BACKUP_WA): Long =
        if (permisoArchivos(ctx)) backupWa(nombre)?.let { fechaBackup(it) } ?: 0L else 0L

    /** La más nueva entre fecha de modificación y de creación (la de creación solo existe en Android 8+). */
    fun fechaBackup(f: File): Long {
        var t = f.lastModified()
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                val a = java.nio.file.Files.readAttributes(f.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
                t = maxOf(t, a.creationTime().toMillis())
            } catch (x: Exception) { }
        }
        return t
    }
}
