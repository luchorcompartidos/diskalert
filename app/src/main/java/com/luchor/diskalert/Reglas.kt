package com.luchor.diskalert

import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import android.widget.Switch

/** Lista de reglas de auto-borrado. */
class ReglasActivity : Pantalla() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Reglas de borrado"
    }

    override fun onResume() {
        super.onResume()
        nuevaColumna()
        if (Datos.pausaAuto) texto("⏸ El auto-borrado está pausado (Ajustes): las reglas automáticas piden confirmación.")
        val reglas = Datos.copiaReglas()
        if (reglas.isEmpty()) texto("Todavía no hay reglas. Ninguna regla borra nada hasta que la crees y la configures.")
        for (r in reglas) {
            val c = tarjeta(if (!r.activa) -1 else if (r.modo == Modo.AUTOMATICO) 1 else 0)
            texto(r.nombre, c, 16f).setTypeface(null, android.graphics.Typeface.BOLD)
            texto(r.resumen(), c, 13f)
            val ultima = if (r.ultimaCorrida > 0) "última corrida ${fmtFecha(r.ultimaCorrida)}" else "sin corridas"
            texto((if (r.activa) "Activa" else "Pausada") + " · cada ${r.horas} h · $ultima", c, 12f)
            c.setOnClickListener { startActivity(Intent(this, EditarReglaActivity::class.java).putExtra("id", r.id)) }
        }
        boton("+ Agregar regla") { startActivity(Intent(this, EditarReglaActivity::class.java)) }
    }
}

/** Alta y edición de una regla. El modo automático solo se activa confirmando con una simulación. */
class EditarReglaActivity : Pantalla() {
    private lateinit var r: Regla
    private var modoOriginal: Modo? = null
    private var eNombre: EditText? = null
    private var eValor: EditText? = null
    private var eMax: EditText? = null
    private var sActiva: Switch? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("id")
        val existente = Datos.copiaReglas().firstOrNull { it.id == id }
        r = existente?.copia() ?: Regla()
        modoOriginal = existente?.modo
        title = if (existente == null) "Nueva regla" else "Editar regla"
        dibujar()
    }

    private fun leer() {
        eNombre?.let { r.nombre = it.text.toString().trim() }
        eValor?.let { r.valor = parseNum(it.text.toString()) ?: r.valor }
        eMax?.let { r.maxGb = parseNum(it.text.toString()) ?: 0.0 }
        sActiva?.let { r.activa = it.isChecked }
    }

    private fun dibujar() {
        nuevaColumna()
        eNombre = campo("Nombre (opcional)", r.nombre, numerico = false)
        selector("Sobre qué archivos", Objetivo.deArchivos, r.objetivo, { it.etiqueta }) { o ->
            if (o != r.objetivo) { leer(); r.objetivo = o; r.param = ""; dibujar() }
        }
        if (r.objetivo == Objetivo.CARPETA) {
            texto("Carpeta: " + r.param.ifBlank { "(sin elegir)" })
            boton("Elegir carpeta") { leer(); elegirCarpeta(r.param) { r.param = it; dibujar() } }
        }
        if (r.objetivo != Objetivo.WA_BACKUPS)
            selector("Tipo de archivo", Filtro.values().toList(), r.filtro, { it.etiqueta }) { r.filtro = it }
        selector("Condición", Condicion.values().toList(), r.condicion, { it.etiqueta }) { c ->
            if (c != r.condicion) { leer(); r.condicion = c; dibujar() }
        }
        eValor = campo("Valor (${r.condicion.unidad})", fmtNum(r.valor))
        if (r.objetivo == Objetivo.WA_BACKUPS && r.condicion == Condicion.CONSERVAR)
            texto("Con 1 se conserva solo el último backup de WhatsApp.", col, 12f)
        selector("Acción", Accion.values().toList(), r.accion, { it.etiqueta }) { r.accion = it }
        selector("Modo", Modo.values().toList(), r.modo, { it.etiqueta }) { r.modo = it }
        texto("Simulación: solo informa. Con confirmación: avisa y vos aplicás. Automático: borra solo (se confirma una vez al activarlo).", col, 12f)
        eMax = campo("Máximo por corrida (GB, 0 = sin límite)", fmtNum(r.maxGb))
        selector("Cada cuánto correr", HORAS, r.horas, { "Cada $it h" }) { r.horas = it }
        sActiva = interruptor("Activa", r.activa)
        boton("Simular ahora") { leer(); simular { n, b, l -> mostrarSimulacion(n, b, l) } }
        boton("Ver archivos y aplicar ahora") {
            leer()
            if (!valida()) return@boton
            guardarFinal(false)
            startActivity(Intent(this, VistaPreviaActivity::class.java).putExtra("regla", r.id))
        }
        boton("Guardar") { guardar() }
        if (modoOriginal != null) boton("Eliminar") {
            confirmar("Eliminar regla", "¿Eliminar «${r.nombre}»?", "Eliminar") { Datos.borrarRegla(this, r.id); finish() }
        }
    }

    private fun valida(): Boolean {
        if (r.objetivo == Objetivo.CARPETA && r.param.isBlank()) { aviso("Elegí la carpeta"); return false }
        if (r.valor <= 0 && r.condicion != Condicion.TOTAL_MAX) { aviso("El valor tiene que ser mayor que 0"); return false }
        if (r.condicion == Condicion.CONSERVAR && r.valor < 1) { aviso("Hay que conservar al menos 1 archivo"); return false }
        if (!Medidor.permisoArchivos(this)) { aviso("Falta el permiso de archivos"); Medidor.pedirArchivos(this); return false }
        return true
    }

    private fun simular(listo: (Int, Long, List<Archivo>) -> Unit) {
        if (!valida()) return
        var l: List<Archivo> = emptyList()
        enSegundoPlano({ l = Motor.candidatos(r, null) }) { listo(l.size, l.sumOf { it.bytes }, l) }
    }

    private fun mostrarSimulacion(n: Int, b: Long, l: List<Archivo>) {
        val verbo = if (r.accion == Accion.PAPELERA) "mandaría a la papelera" else "borraría"
        val msg = if (n == 0) "Hoy no se tocaría nada: ningún archivo cumple la condición."
        else "Hoy $verbo $n archivos (${fmtBytes(b)}).\nDel ${fmtDia(l.first().fecha)} al ${fmtDia(l.last().fecha)}."
        AlertDialog.Builder(this).setTitle("Simulación").setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun guardar() {
        leer()
        if (!valida()) return
        if (r.modo == Modo.AUTOMATICO && modoOriginal != Modo.AUTOMATICO) {
            simular { n, b, _ ->
                val verbo = if (r.accion == Accion.PAPELERA) "mandar a la papelera" else "BORRAR DEFINITIVAMENTE"
                AlertDialog.Builder(this).setTitle("Activar modo automático")
                    .setMessage("Con las condiciones de hoy, esta regla va a $verbo $n archivos (${fmtBytes(b)}) y lo va a seguir haciendo cada ${r.horas} h sin preguntar.\n\n¿Activar?")
                    .setPositiveButton("Activar") { _, _ -> guardarFinal(true) }
                    .setNegativeButton("Cancelar", null).show()
            }
        } else guardarFinal(true)
    }

    private fun guardarFinal(cerrar: Boolean) {
        if (r.nombre.isBlank()) r.nombre = r.objetivo.etiqueta + " · " + r.condicion.etiqueta.lowercase()
        Datos.guardarRegla(this, r)
        modoOriginal = r.modo
        if (cerrar) finish()
    }
}

/** Muestra lo que una regla borraría ahora, con el botón Aplicar (se abre desde la notificación). */
class VistaPreviaActivity : Pantalla() {
    private var lista: List<Archivo> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Revisar regla"
        val r = Datos.copiaReglas().firstOrNull { it.id == intent.getStringExtra("regla") }
        nuevaColumna()
        if (r == null) { texto("La regla ya no existe."); return }
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(Avisos.idRegla(r))
        titulo(r.nombre)
        texto(r.resumen(), col, 13f)
        texto("Buscando archivos…")
        enSegundoPlano({ lista = Motor.candidatos(r, null) }) { mostrar(r) }
    }

    private fun mostrar(r: Regla) {
        nuevaColumna()
        titulo(r.nombre)
        texto(r.resumen(), col, 13f)
        if (lista.isEmpty()) { texto("Ahora no hay archivos que cumplan la condición."); return }
        val total = lista.sumOf { it.bytes }
        texto("${lista.size} archivos · ${fmtBytes(total)}")
        boton(if (r.accion == Accion.PAPELERA) "Aplicar: mandar a la papelera" else "Aplicar: borrar definitivamente") {
            val hacer = {
                var res = 0 to 0L
                enSegundoPlano({ res = Motor.ejecutar(this, lista, r.accion, "Regla «${r.nombre}» (confirmada)", "Regla «${r.nombre}»") }) {
                    aviso("Listo: ${res.first} archivos (${fmtBytes(res.second)})")
                    finish()
                }
            }
            if (r.accion == Accion.DEFINITIVO)
                confirmar("Borrar definitivamente", "Se van a borrar ${lista.size} archivos (${fmtBytes(total)}) sin pasar por la papelera. ¿Seguro?", "Borrar") { hacer() }
            else hacer()
        }
        boton("Cancelar") { finish() }
        titulo("Archivos (del más viejo al más nuevo)")
        val muestra = lista.take(300)
        texto(muestra.joinToString("\n") { "${fmtDia(it.fecha)} · ${fmtBytes(it.bytes)} · ${it.nombre}" }, col, 12f)
        if (lista.size > muestra.size) texto("… y ${lista.size - muestra.size} más.", col, 12f)
    }
}
