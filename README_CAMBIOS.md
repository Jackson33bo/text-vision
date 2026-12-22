# Buddy: optimización de velocidad (22-12-2026)

Misma aplicación, misma interfaz, mismas funciones y mismo cerebro de IA. Solo cambia cómo se ejecutan y esperan las acciones.

## Estado de la comprobación (léelo primero)

| Comprobación | Estado |
|---|---|
| Lógica nueva (esperas, cola, detección de cambios, trayectoria del dedo): `tests/run.sh` | **21 de 21 pruebas pasan** |
| Recursos (`aapt2 compile`) | Correcto |
| Java con el `android.jar` API 23 de Ubuntu | Mismo número de errores antes y después (319, por APIs más nuevas y ML Kit que ese jar no tiene). En líneas cambiadas solo quedan 2: `isShowingHintText()` (API 26), que el código original ya usaba |
| **Compilación completa del APK** | **NO realizada.** El entorno bloquea los servidores de Google |
| **Prueba en un Realme C33** | **NO realizada** |
| Medición de velocidad real | **No hay.** Las cifras de abajo son esperas del código, no tiempos medidos |

Por tanto, considera los cambios **implementados pero sin validar en el teléfono**. No se incluye APK.

## Cambios

| Acción | Antes (espera fija en el código) | Ahora |
|---|---|---|
| Tras cada gesto | 250 ms | Sin pausa fija: se espera a los eventos de accesibilidad |
| Antes de cada gesto | 120 ms siempre | Solo si la burbuja de Buddy está en el camino del dedo |
| Pulsación | 60 ms de contacto | 40 ms |
| Pulsación larga | 700 ms | Umbral del teléfono + 150 ms |
| Scroll | 400 ms + comprobación | Termina cuando la lista deja de moverse |
| Atrás / Inicio / Recientes | 500 ms | Cambio de pantalla + 200 ms de calma |
| Abrir app | 1500 ms | De 0,9 s (ya abierta) hasta unos 5 s (arranque lento) |
| Abrir enlace | 1500 ms | De 1 a 3,5 s según responda la pantalla |
| Escribir | 150 o 300 ms | En cuanto el campo muestra el texto (mínimo 60 ms; 150 ms en web) |
| `wait_for` y rutinas | Sondeo cada 250-300 ms | Despierta con el evento |

Además:

- **Eventos bajo demanda:** los eventos de contenido se activan solo mientras un agente actúa y se apagan tras 30 s sin actividad, para no gastar batería.
- **Cola de acciones:** una acción cada vez por pantalla, por orden de llegada. Antes dos llamadas paralelas podían cancelar un gesto. Si aparece una tarjeta de aprobación o pulsas Stop, las que esperan salen de la cola.
- **`do_steps`:** espera hasta 1,5 s a que aparezca el texto del paso siguiente y a que un campo tenga el foco.
- **Hilo principal:** la respuesta de los gestos llega por un hilo propio; LiveVision consulta la accesibilidad fuera de su bloqueo.
- **LiveVision:** compara píxeles antes de crear la imagen y el JPEG; no captura con la pantalla apagada. La cadencia del modelo de visión no cambia.
- **Búsquedas:** el campo con foco se busca antes de recorrer los árboles, y solo cuando hace falta; los nombres de apps se guardan en memoria.

Archivos nuevos: `UiSignal.java`, `ActionQueue.java`, `FrameDiff.java`, `StrokeHit.java`, `tests/`.
Modificados: `Tools.java`, `BuddyService.java`, `LiveVision.java`, `ScreenCapture.java`, `Bubble.java`, `.github/workflows/build.yml` (añade las pruebas).
El detalle línea a línea está en `cambios.patch`.

## Compilar el APK con GitHub Actions

1. Descomprime el ZIP y sube su **contenido** a un repositorio tuyo (incluida la carpeta oculta `.github`), mejor en una rama nueva.
2. En la pestaña **Actions**, abre *Build Buddy APK* y espera a que termine (o usa *Run workflow*).
3. Descarga el artefacto `Buddy-RealmeC33-Android13-arm64-APK`.

Si falla, copia el error del registro: es la primera compilación real de estos cambios.

**Antes de instalar:** el workflow firma con una clave nueva en cada ejecución. Android no instalará ese APK encima de un Buddy firmado con otra clave; habría que desinstalarlo, y **se pierden sus datos**. Haz primero una copia desde los ajustes de Buddy (Backup). Para evitarlo, usa siempre tu propia clave (`KEYSTORE` en `build.sh`).

## Qué probar en el teléfono

1. Pulsar, pulsación larga, deslizar y hacer scroll en Ajustes.
2. Abrir una app que esté cerrada y leer la pantalla.
3. Escribir en un campo de una app y en una página web.
4. Una secuencia `do_steps` de varios pasos.
5. Pulsar Stop y tocar la pantalla mientras Buddy trabaja.
6. Modo Live con LiveVision.

Si alguna app se lee "a medio cargar", sube `QUIET_MS` en `Tools.java` (ahora 200 ms).

## Qué no va en este ZIP

El APK y el ZIP antiguos que había en la raíz del repositorio, porque **no contienen estos cambios**. Los submódulos `proot` y `libandroid-shmem` sí van incluidos como código fuente.
