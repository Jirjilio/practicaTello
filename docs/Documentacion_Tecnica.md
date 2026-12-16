# Tello Mission Control Hub

**Documento técnico — Broker concurrente en Kotlin para el control exclusivo de un DJI Tello**

| Campo | Valor |
|---|---|
| Módulo | 0490 — Programación de servicios y procesos |
| Proyecto | Tello Mission Control Hub |
| Modalidad | Trabajo en grupos de dos |
| Tecnologías | Kotlin 2.2, corrutinas, Git, TCP/TLS, UDP, HttpServer, OpenAPI, ProcessBuilder |
| Curso | 2026-2027 |
| Repositorio local | `C:\2 DAM\Proyecto Tello` |
| Autores | Joel Pérez Gómez del Pulgar / [compañero/a] |

## 1. Resumen y arquitectura general

Tello Mission Control Hub es un broker central en Kotlin que coordina el acceso concurrente de varios clientes a un dron DJI Tello o a su simulador UDP local. El Tello solo admite un flujo de control UDP en el puerto 8889, por lo que el broker concede el control exclusivo mediante una cola FIFO y un token UUID temporal de 60 segundos. Los clientes se autentican y dialogan con el broker mediante TCP/TLS; el broker habla con el dron por UDP y expone el estado del sistema mediante una API REST HTTP documentada con OpenAPI.

![Arquitectura del broker, clientes y dron](assets/arquitectura.png)

*Figura 1. Arquitectura del broker, los clientes y el dron/simulador.*

| Componente | Responsabilidad |
|---|---|
| `TcpControlServer` | Acepta conexiones `SSLServerSocket`, autentica usuarios y gestiona el protocolo de texto. |
| `FlightQueueManager` | Cola FIFO, `Mutex`, `CompletableDeferred`, token UUID, timeout y watchdog. |
| `UdpTelloClient` | Envía comandos al puerto UDP 8889 y recibe telemetría en el 8890. |
| `HttpApiServer` | Publica `/api/v1/queue`, `/api/v1/history` y `/api/v1/telemetry` en JSON. |
| `SimulatorProcessManager` | Lanza, supervisa y detiene el simulador con `ProcessBuilder`. |
| `PasswordStore` | Valida credenciales almacenadas con SHA-256 + salt. |
| `TelemetryStore` | Guarda la última telemetría y la difunde mediante `SharedFlow`. |
| `CommandService` | Valida el token y la lista blanca de comandos antes de enviarlos por UDP. |

El cliente gráfico `Wasd.kt` (Swing + teclado) y el cliente de consola `Main.kt` parten del proyecto inicial del alumno y se han adaptado para pasar siempre por el broker; nunca envían UDP directamente al dron.

## 2. RA1: programación multiproceso y autodetección

Al arrancar, `TelloDetector` envía el comando `command` a `192.168.10.1:8889` mediante un `DatagramSocket` con un timeout corto de 800 ms. Si recibe `ok`, el broker entra en **modo real**. Si no hay respuesta, entra en **modo simulación** y lanza el simulador UDP local.

`SimulatorProcessManager` construye el proceso hijo con `ProcessBuilder`, usando el mismo ejecutable Java y el mismo classpath del broker, redirige `stderr` a `stdout` (`redirectErrorStream(true)`) y lee el flujo en una corrutina de E/S para evitar bloqueos del hilo principal. El simulador imprime `SIM_READY` cuando ya escucha en UDP 8889; el broker espera esa señal con un timeout de 8 segundos. Si no llega, detiene el proceso para no dejar procesos zombis.

```kotlin
ProcessBuilder(javaExecutable, "-cp", classpath, "com.tello.hub.simulator.TelloSimulatorKt", ...)
    .redirectErrorStream(true)
    .start()
```

`ServerMain` registra un shutdown hook de la JVM. Al pulsar `Ctrl+C` o recibir una señal de apagado, el hook detiene TCP y HTTP, envía `land` por UDP, cierra los sockets, cancela la cola y llama a `SimulatorProcessManager.stop()`. Este método usa `destroy()`, espera con `waitFor(3, TimeUnit.SECONDS)` y recurre a `destroyForcibly()` si el proceso no termina, garantizando el cierre limpio y evitando descriptores de E/S colgados.

## 3. RA2: concurrencia con corrutinas

`FlightQueueManager` concentra todo el estado compartido de la cola. Las mutaciones de `activeSession` y `waiters` se realizan bajo un `Mutex` de `kotlinx.coroutines.sync`, de modo que no existen condiciones de carrera. La cola es un `ArrayDeque<Waiter>`; cada waiter tiene un `CompletableDeferred<ControlGrant>`. Si el dron está libre, el primer cliente recibe el token inmediatamente; si está ocupado, la corrutina del cliente queda suspendida en `await()` sin bloquear ningún hilo del sistema.

![Estados de la cola FIFO, token y watchdog](assets/cua.png)

*Figura 2. Estados de la cola FIFO, concesión del token y revocación.*

Un vigilante (watchdog) se ejecuta cada segundo y comprueba dos condiciones:

1. Que el token no haya superado el timeout máximo de 60 segundos.
2. Que la telemetría no lleve más de 5 segundos sin recibirse.

Si se cumple alguna, el watchdog envía `land` al dron, invalida el token, registra el evento `CONTROL_REVOKED` en el historial, emite `QueueEvent.Revoked` y concede el turno al siguiente cliente de la cola. `validateToken()` comprueba además que el token pertenece al usuario y que no ha expirado, incluso antes de que el watchdog actúe.

La telemetría se difunde con `SharedFlow` (`replay = 1`, buffer 32, `DROP_OLDEST`) para que todos los clientes conectados la reciban sin bloquear al productor. El estado de la cola se publica con `StateFlow`, lo que permite leer el snapshot actual desde la API HTTP y notificar cambios a los clientes TCP.

| Elemento | Decisión | Motivo |
|---|---|---|
| `Mutex` | Exclusión del estado de la cola | Evita condiciones de carrera. |
| `CompletableDeferred` | Espera asíncrona del turno | No bloquea hilos. |
| `ArrayDeque` | Orden FIFO de waiters | Justicia entre clientes. |
| `StateFlow` | Snapshot de la cola | Lectura concurrente segura. |
| `SharedFlow` | Difusión de telemetría | Reparto sin bloqueo a todos los clientes. |
| Watchdog | Timeout de 60 s y pérdida de telemetría | Seguridad del vuelo. |

## 4. RA3: comunicación en red TCP/UDP

![Puertos y flujos de red](assets/xarxa.png)

*Figura 3. Puertos y flujos TCP/TLS, UDP y HTTP.*

| Segmento | Protocolo | Puerto | Función |
|---|---|---|---|
| Cliente ↔ Broker | TCP sobre SSL/TLS | 9443 | Autenticación, petición de turno y órdenes con token. |
| Broker → Dron/Simulador | UDP | 8889 | Envío de comandos de control de vuelo. |
| Dron/Simulador → Broker | UDP | 8890 | Recepción continua de telemetría. |
| Supervisor → Broker | HTTP plano | 8080 | Consulta REST de solo lectura. |

El protocolo TCP/TLS es de líneas de texto UTF-8. Los mensajes principales son:

```text
AUTH:usuario:password                 -> AUTH_OK:usuario | AUTH_ERROR:credenciales
REQUEST_CONTROL                       -> GRANTED:uuid:expira | ERROR:...
COMMAND:forward 50;TOKEN:uuid         -> OK:forward 50:ok | ERROR:token invalido o expirado
RELEASE_CONTROL:uuid                  -> RELEASED | ERROR:token_invalido
STATUS                                -> QUEUE:{...}
```

El broker envía las órdenes al puerto UDP 8889 y escucha la telemetría en el 8890 con un `DatagramSocket` ligado a ese puerto. La telemetría del Tello (`pitch`, `roll`, `yaw`, `vgx`, `vgy`, `vgz`, `templ`, `temph`, `h`, `bat`, etc.) se interpreta como pares `clave:valor` en `TelemetryParser`; la velocidad se calcula con la norma de los tres ejes de velocidad. El simulador implementa el mismo protocolo que el dron real, por lo que el código del broker no cambia entre ambos modos.

## 5. RA4: enfoque API-First y servicio HTTP

Antes de implementar el servidor HTTP se definió el contrato formal en `openapi.yaml` (OpenAPI 3.0.3). El servidor utiliza `com.sun.net.httpserver.HttpServer` sobre HTTP plano dentro del mismo proceso JVM del broker y cumple estrictamente los tres endpoints del contrato:

| Método | Ruta | Respuesta |
|---|---|---|
| GET | `/api/v1/queue` | `{ "active": {...} \| null, "waiting": [...], "timeoutSeconds": 60 }` |
| GET | `/api/v1/history` | Array de entradas `{timestamp, username, clientId, command, accepted, detail}` |
| GET | `/api/v1/telemetry` | `{timestamp, battery, heightCm, temperatureC, speed, raw}` o `{}` si aún no hay datos |

Cualquier otro método devuelve `405 Method Not Allowed` y cualquier otra ruta devuelve `404 Not Found`, ambos con cuerpo JSON. `Content-Type` es `application/json; charset=utf-8`. El contrato OpenAPI define los esquemas `QueueSnapshot`, `ActivePilot`, `WaitingClient`, `HistoryEntry`, `Telemetry` y `ErrorResponse`.

Ejemplo de respuesta de `/api/v1/queue`:

```json
{
  "active": {"username": "pilot", "clientId": "2a29f97a-...", "expiresAt": "2026-12-16T16:06:00Z"},
  "waiting": [{"username": "observer", "clientId": "3f4dfda5-..."}],
  "timeoutSeconds": 60
}
```

## 6. RA5: programación segura

- **Autenticación con contraseñas protegidas:** `PasswordStore` guarda los usuarios en `data/users.properties` con el formato `usuario=saltHex:hashHex`. El salt es aleatorio de 16 bytes (`SecureRandom`) y el hash se calcula con SHA-256 sobre `salt + contraseña`. La comparación se hace con `MessageDigest.isEqual` para evitar ataques de temporización. Las contraseñas nunca se escriben en claro.
- **Cifrado en tránsito:** todo el tráfico TCP entre cliente y broker viaja por `SSLServerSocket` / `SSLSocket` con TLS. El broker carga su keystore PKCS12 (`server.p12`) y el cliente confía en el certificado del servidor mediante `client-truststore.p12`.
- **Token de sesión UUID:** cuando un cliente obtiene el turno, el servidor genera `UUID.randomUUID().toString()` y lo envía por el canal TLS. Cada orden de vuelo debe incluir `TOKEN:<uuid>`. El servidor valida el token contra la sesión activa y su expiración antes de transmitir la orden al dron; si no coincide o ha expirado, la orden se rechaza y se registra como no aceptada.
- **Lista blanca de comandos:** `CommandService` solo admite comandos de vuelo válidos (`takeoff`, `land`, `emergency`, `stop`, movimientos con distancia, giros, `flip`, cámara y consultas). Cualquier otro texto se rechaza.
- **Separación de roles:** un cliente autenticado sin turno es observador: recibe telemetría y estado de la cola, pero no puede enviar órdenes de vuelo.

## 7. Manual de instalación y pruebas

### Requisitos

JDK 21 o superior (probado con Java 25), conexión a Internet la primera vez para descargar dependencias y `ffplay` opcional para la cámara. No es necesario instalar Maven: se incluye el wrapper `mvnw.cmd` / `mvnw`.

### Compilación y servidor

```powershell
cd "C:\2 DAM\Proyecto Tello"
.\mvnw.cmd clean package
.\run-server.cmd
```

El broker crea `logs/tello-hub.log` y `data/users.properties` (usuarios demo `pilot/tello123` y `observer/observer123`). Al arrancar sin Tello real responde en modo simulación y abre TCP/TLS 9443, HTTP 8080, UDP 8889 y UDP 8890.

### Clientes

```powershell
.\run-client.cmd
.\run-client.cmd --user observer --password observer123
java -cp target\tello-mission-control-hub.jar com.tello.hub.client.MainKt --user pilot --password tello123
```

En el cliente gráfico se pulsa `Enter` para pedir turno y `Retroceso` para liberarlo. Las teclas `T`/`G` despegan y aterrizan, `WASD` y flechas mueven, `Q`/`E` giran, `I`/`K`/`J`/`L` hacen flips, `C`/`V` controlan la cámara y `Espacio` es la emergencia.

### Pruebas realizadas

1. **Tests unitarios:** `.\mvnw.cmd test` ejecuta 6 tests JUnit 5 en 3 clases (hash+salt y credenciales, parser de telemetría, cola FIFO y tokens). Resultado: 6/6 correctos.
2. **Arranque y autodetección:** sin Tello real se registra `MODO SIMULACION`, `SIM_READY` y el proceso hijo del simulador.
3. **Integración con dos clientes:** `pilot` pide turno, `observer` queda en espera FIFO; se consulta `/api/v1/queue`; `pilot` ejecuta `takeoff`, `forward 50`, `streamon` y `land`; se comprueban `/api/v1/history` y `/api/v1/telemetry`; al liberar `pilot`, `observer` recibe el token automáticamente.
4. **Contrato HTTP:** `/health` devuelve 404, `POST /api/v1/queue` devuelve 405 y las rutas desconocidas devuelven 404.
5. **Cierre ordenado:** el shutdown hook registra `Apagando...`, envía `land`, detiene TCP/HTTP y el simulador (`Simulador detenido.` y `Apagado completado.`).

```powershell
Invoke-RestMethod http://localhost:8080/api/v1/queue
Invoke-RestMethod http://localhost:8080/api/v1/history
Invoke-RestMethod http://localhost:8080/api/v1/telemetry
```

## 8. Limitaciones y alcance

El certificado autofirmado, las credenciales demo y el token en memoria son adecuados para la práctica y la demostración, pero no para producción. El modo real no se ha probado con un dron físico; las pruebas se han realizado con el simulador UDP. El vídeo de la cámara requiere `ffplay` y una red real del Tello; en simulación el comando `streamon` responde `ok` pero no genera flujo de vídeo. El repositorio local incluye ramas `main`, `develop` y `feature/*`; la publicación en GitHub y las Pull Requests deben completarse con las cuentas de ambos miembros.
