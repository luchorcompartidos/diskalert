# DESARROLLO — DiskAlert

> Se carga solo en cada chat (lo importa `CLAUDE.md`). Por eso: **corto**. Solo lo vigente.
> Lo terminado y el historial van a `CHANGELOG.md`. Lecciones para otras apps: `plantilla/GUIA-TECNICA.md` del repo home.

---

## 1. Ficha rápida
| Campo | Valor |
|---|---|
| App | DiskAlert (antes «CLEANER») |
| Repo | luchorcompartidos/diskalert |
| URL publicada | — (APK: https://github.com/luchorcompartidos/diskalert/releases/latest/download/diskalert.apk) |
| Tipo | Android APK (Kotlin nativo, sin librerías, pantallas armadas con código) |
| Estado | Prototipo |
| Última versión (Release) | v0.0.10 — 2026-12-15 |
| Se conecta con | ninguno (solo GitHub para buscar versión nueva) |
| Dispositivos viejos (Android 5/6) | Sí |
| Guías del repo home que aplican | ESTANDAR-VERSIONES.md (sección APK nativo), APK-DISPOSITIVOS-VIEJOS.md (sección 7, Kotlin) |

## 2. Etapa actual
**Etapa 1 — Versión completa inicial (v0.0.1–v0.0.10)**
- Objetivo: alertas de espacio por umbrales (aviso / alerta) y velocidad de crecimiento; focos (backups y archivos de WhatsApp, caché de apps, una app, cámara, capturas, carpeta); explorador por períodos; reglas de auto-borrado; papelera propia.
- En curso: primera compilación en GitHub Actions y pruebas en los 3 equipos.

## 3. Pendientes (en orden: el primero es la próxima tarea)
1. Probar v0.0.10 en el celular (Android 15) y en las 2 tablets — listo cuando: instala, abre, da permisos, mide almacenamiento, WhatsApp, cámara, capturas y apps, una regla en «Simulación» avisa, y con el asistente activado: una vigilancia «App en ejecución» avisa al salir de la app, «Forzar detención» de la notificación la detiene sola tocar una app en «Apps y caché» borra su caché sola, y el botón de lote borra la de las apps de 30 MB o más y vuelve a DiskAlert con el total. En «Apps y caché»: arriba solo las de 30 MB o más; abajo las categorías se abren y cierran, y «Borrar» de una categoría borra todas sus apps sin abrirla; al cambiar el tamaño en Ajustes las apps pasan de una lista a la otra. Ver qué categorías aparecen en las tablets (Android 5/6 solo distingue Juegos, Sistema y Otras). Rutina «Destrabar Play Store» (botón en «Apps y caché» y acceso directo al mantener apretado el ícono): detiene Play Store, borra su caché y la de Servicios de Google Play, abre Play Store, toca el perfil → «Mis apps y juegos», espera reintentando hasta que aparezca «Ver detalles», lo toca y en la lista de apps baja hasta abajo de todo; el Registro anota inicio, fin y lo que no pudo (si se traba en el menú, anota sus textos y entra con el atajo de Play Store). Si no anda tras actualizar, apagar y prender el asistente en Accesibilidad. Visor grande del explorador (v0.0.10): en la grilla de un período, tocar ⤢ (arriba a la izquierda de cada celda) o mantener apretada una celda abre el archivo a pantalla completa con nombre, tamaño, fecha y carpeta; deslizar o ‹ › pasa al anterior/siguiente; dos dedos o doble toque amplían; las fotos salen derechas; «Papelera» la manda sin preguntar y pasa a la que sigue, «Borrar» pide confirmación; «Seleccionar» marca en la grilla; «Compartir» y «Abrir con…» (también tocar ▶ en videos) abren otra app; al cerrar, la grilla queda en el mismo lugar; girar la pantalla no vuelve a buscar los archivos. Ver en las tablets si las fotos grandes cargan (memoria) y que la barra de abajo no quede tapada en Android 15.
2. Actualizador dentro de la app (como Recordatorios/ANote: bajar e instalar desde el aviso). Hoy «Buscar versión nueva» abre el navegador.
3. Evaluar integrarla como módulo de otra app (diskcompare): el núcleo (Modelo, Medidor, Motor, Papelera) no depende de las pantallas.
- Dudas abiertas: textos/ids de los botones de Ajustes en cada equipo (Motorola Android 15, tablets 5 y 6) para el asistente; si alguno no lo encuentra, el Registro anota «Asistente (…): no encontró el botón… Pantalla …» con los textos que veía: sumar ese texto en `Asistente.kt` (listas `T_…`). Rutina Play Store: el ícono de perfil se busca por su descripción (lista `T_PERFIL`, por partes); si no lo encuentra, el Registro anota la pantalla: sumar el texto. Caso NoteIn (v0.0.4): deslizaba hasta abajo sin entrar a «Almacenamiento y caché». Tamaño de apps en Android 5/6 usa `getPackageSizeInfo` (oculto) por reflexión: confirmar que mide en las tablets.

## 4. Decisiones vigentes
- 2026-12-15 Visor grande en el explorador (`Visor.kt`, diálogo a pantalla completa, sin librerías): se abre con ⤢ en la celda o manteniéndola apretada (reemplaza al viejo diálogo de detalle); tocar la celda sigue seleccionando. Desde el visor: Seleccionar, Papelera (sin confirmación, se puede restaurar), Borrar definitivamente (con confirmación), Compartir, Abrir con…, Excluir; al quitar un archivo pasa al siguiente y si no queda ninguno se cierra. Foto reducida al tamaño de la pantalla (tope 4096 px) y enderezada según EXIF; videos: cuadro grande + ▶ que abre otra app. Para pasar el archivo a otra app se pide su dirección a la galería (`MediaScannerConnection`); si está en una carpeta oculta, ruta directa.
- 2026-12-14 Nombre DiskAlert (repo diskalert); app independiente, núcleo separado de las pantallas para integrarla después a otra app.
- 2026-12-14 Kotlin nativo sin librerías, `minSdk 21`, un solo APK universal (no tiene código nativo).
- 2026-12-14 Modo por cada regla: Simulación / Con confirmación (por defecto) / Automático. El automático se activa solo eligiéndolo y aceptando un aviso con la simulación del momento. Interruptor global «Pausar auto-borrado».
- 2026-12-14 Papelera propia en todas las versiones (`/sdcard/.DiskAlertPapelera`, con `.nomedia`, retención configurable, 30 días por defecto): la del sistema (Android 11+) pide confirmar cada vez y no sirve para el auto-borrado.
- 2026-12-15 Borrado de caché con el asistente: tocar una app abre su ficha, entra a «Almacenamiento y caché» y toca «Borrar memoria caché» (Android 5: «Borrar caché» en la misma ficha); nunca toca «Borrar datos». Lote: apps con caché ≥ umbral, o todas las de una categoría (solo las que tienen caché), una por una, 15 s máximo por app, y al final vuelve a «Apps y caché» con el total (también en el Registro). Volver a DiskAlert a mano corta el lote. Sin el asistente, tocar una app abre su ficha.
- 2026-12-15 «Apps y caché»: arriba las apps con caché ≥ umbral (30 MB por defecto; se cambia en Ajustes → «Apps y caché»: 5/10/20/30/50/100/200/500 MB) con su botón de lote; abajo el resto agrupado por categoría, colapsado, con botón «Borrar» por categoría. Categorías: Android 8+ usa la que declara la app (`ApplicationInfo.category`); si no declara o en Android 5–7.1: Juegos (`FLAG_IS_GAME`), Sistema u Otras. El umbral se guarda en `umbralCacheGrandeMb` (el viejo selector de la pantalla se sacó).
- 2026-12-15 Rutina «Destrabar Play Store»: forzar detención de Play Store → borrar su caché → borrar la caché de Servicios de Google Play (sin detenerlo) → abrir Play Store → perfil → «Mis apps y juegos» (o «Administrar apps y dispositivo») → en «Administrar dispositivo y apps» mirar cada 2 s hasta que aparezca «Ver detalles» (hasta 3 min; si dice que todas están actualizadas, termina) → tocarlo → recién en esa lista de apps deslizar la lista más grande hasta abajo de todo (nunca en la pantalla anterior) (hasta que no se pueda deslizar más y su contenido deje de cambiar 3 veces; si la lista no acepta «deslizar», con gesto de dedo en Android 7+). El menú del perfil es otra ventana: el asistente busca en todas las ventanas de Play Store (`flagRetrieveInteractiveWindows`). Si un paso falla, sigue con el próximo y lo anota. Play Store viejo (tablets): «Mis apps y juegos» abre en «Actualizaciones» y desliza ahí. Volver a DiskAlert la corta. Solo con el asistente activado.
- 2026-12-14 Alertas por velocidad de crecimiento (24 h y 7 días) con el historial de revisiones (35 días).
- 2026-12-15 Vigilancia «Una app en ejecución» (una por app; al crearla se pueden elegir varias). «En ejecución» = la app corrió desde su última detención forzada (`FLAG_STOPPED`; es cuando Ajustes deja tocar «Forzar detención»): Android no deja ver procesos de otras apps.
- 2026-12-15 Asistente de accesibilidad opcional: abre la ficha y toca «Forzar detención» + «Aceptar» (1 toque desde la notificación) o «Almacenamiento y caché» (al tocar una app). Avisa al instante al salir de una app vigilada. Sin el asistente, todo cae en abrir la ficha de la app.
- 2026-12-14 Notificación con sonido / silenciosa / solo panel, por vigilancia. Se avisa al subir de nivel y se recuerda cada 24 h mientras siga.

## 5. Datos técnicos de esta app
- Archivos: `Modelo.kt` (Vigilancia, Regla, Datos, Historial, Registro), `Medidor.kt` (permisos, archivos, apps), `Motor.kt` (revisión, reglas, notificaciones, JobScheduler, atrapador de cierres), `Papelera.kt`, `Asistente.kt` (servicio de accesibilidad y pantalla invisible de la notificación), `Ui.kt` (base de pantallas y formatos), `Principal.kt`, `Reglas.kt`, `Explorar.kt`, `Otras.kt`.
- Permisos por versión: archivos (5: al instalar; 6–10: en la app, con `requestLegacyExternalStorage`; 11+: «Acceso a todos los archivos»). Apps: 8+ «Acceso a uso» (`StorageStatsManager`); 5–7.1 `GET_PACKAGE_SIZE` + `IPackageStatsObserver` (AIDL en `src/main/aidl`). Notificaciones: se piden desde Android 13.
- Revisión periódica: `JobScheduler` cada 1 h (persistente); cada vigilancia y regla decide si le toca según sus horas.
- Datos en la carpeta privada: `datos.json`, `historial.json`, `registro.json`, `papelera.json`.
- Cómo se publica: push a main → `compilar.yml` (GitHub Actions) compila, revisa con lint que no haya funciones más nuevas que Android 5.0 y publica la Release según la marca del commit. Firma fija con los Secrets `KEYSTORE_B64` y `KEYSTORE_PASS` (el alias se detecta solo).
- Cómo se prueba: en el celular y las 2 tablets. En el entorno de Claude no hay SDK de Android: solo se revisa la sintaxis con el compilador de Kotlin de Gradle.
- Releases: según `ESTANDAR-VERSIONES.md` del repo home (`[major]` / `[minor]` / `[patch]` / `[skip release]` en el commit).
