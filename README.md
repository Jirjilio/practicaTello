# Tello Mission Control Hub

Broker concurrente en Kotlin para coordinar el acceso exclusivo a un dron DJI Tello (real o simulado). El proyecto parte del cliente de teclado original (`Wasd.kt`) y del cliente de consola (`Main.kt`) y los adapta al broker para cubrir los RA1-RA5 del módulo 0490:

- **RA1:** autodetección del Tello real en `192.168.10.1:8889` con timeout corto y arranque/cierre del simulador mediante `ProcessBuilder` y shutdown hook.
- **RA2:** cola FIFO con corrutinas (`Mutex`, `CompletableDeferred`), `StateFlow`, `SharedFlow` y watchdog de 60 s / pérdida de telemetría.
- **RA3:** TCP/TLS cliente-servidor y UDP 8889 (órdenes) / 8890 (telemetría).
- **RA4:** contrato OpenAPI previo y `com.sun.net.httpserver.HttpServer` con los tres endpoints JSON exigidos.
- **RA5:** autenticación SHA-256 + salt, TLS con `SSLServerSocket`/`SSLSocket` y token UUID validado en cada orden.

## Requisitos

- JDK 21 o superior.
- Windows, Linux o macOS.
- Conexión a Internet la primera vez para que el wrapper de Maven descargue Maven y las dependencias.
- Para el dron real: estar conectado a la red Wi-Fi del Tello (`192.168.10.1`) y tener `ffplay` instalado si se quiere ver el vídeo.

No hace falta tener Maven instalado: el proyecto incluye `mvnw` / `mvnw.cmd`.

## Compilar

```powershell
.\mvnw.cmd clean package
```

En Linux/macOS:

```bash
./mvnw clean package
```

El ejecutable queda en:

```text
target\tello-mission-control-hub.jar
```

## Arrancar el broker

```powershell
.\run-server.cmd
```

o directamente:

```powershell
java -jar target\tello-mission-control-hub.jar
```

Al arrancar:

1. Intenta detectar un Tello real enviando `command` a `192.168.10.1:8889` con un timeout de 800 ms.
2. Si no responde, entra en **modo simulación** y lanza el simulador UDP con `ProcessBuilder`.
3. Abre:
   - TCP/TLS en el puerto `9443`.
   - HTTP en el puerto `8080`.
   - UDP de comandos del simulador/dron en `8889`.
   - UDP de recepción de telemetría en `8890`.

Opciones útiles:

```powershell
java -jar target\tello-mission-control-hub.jar --mode simulation
java -jar target\tello-mission-control-hub.jar --mode real
java -jar target\tello-mission-control-hub.jar --tcp-port 9443 --http-port 8080
```

También se pueden configurar con variables de entorno (`TELLO_MODE`, `TELLO_TCP_PORT`, `TELLO_HTTP_PORT`, etc.). Pulsa `Ctrl+C` para apagar de forma ordenada: el shutdown hook envía `land`, detiene los servidores y destruye el proceso del simulador.

La primera ejecución crea `data/users.properties` con dos usuarios demo:

```text
pilot / tello123
observer / observer123
```

Las contraseñas se guardan como `saltHex:hashHex` (SHA-256 + salt) y nunca en claro.

## Cliente gráfico con teclado

```powershell
.\run-client.cmd
```

Para un segundo cliente con rol observador:

```powershell
.\run-client.cmd --user observer --password observer123
```

También se puede indicar otro broker con `--host` y `--port`. El cliente se conecta por TLS, se autentica y recibe la cola y la telemetría en tiempo real.

Controles (se conservan los del `Wasd.kt` original):

| Tecla | Acción |
|---|---|
| `Enter` | Pedir turno de vuelo |
| `Retroceso` | Liberar turno |
| `W` / `S` | Adelante / atrás |
| `A` / `D` | Izquierda / derecha |
| `Flecha Arriba` / `Flecha Abajo` | Subir / bajar |
| `Q` / `E` | Girar izquierda / derecha |
| `T` | Despegar (`takeoff`) |
| `G` | Aterrizar (`land`) |
| `Espacio` | Parada de emergencia (`emergency`) |
| `I` / `K` / `J` / `L` | Flip adelante / atrás / izquierda / derecha |
| `C` / `V` | Encender / apagar cámara (`streamon` / `streamoff` + `ffplay`) |

Las teclas de movimiento se pueden mantener pulsadas: mientras el turno esté activo, el cliente reenvía la orden cada 250 ms. Sin turno activo no se envían órdenes de vuelo. Al cerrar la ventana se libera el turno y se cierra la conexión.

## Cliente de consola

Es el `Main.kt` original adaptado al broker:

```powershell
java -cp target\tello-mission-control-hub.jar com.tello.hub.client.MainKt --user pilot --password tello123
```

Ejemplo de sesión:

```text
Comando > request
Comando > takeoff
Comando > forward 50
Comando > cw 90
Comando > land
Comando > release
Comando > salir
```

## API REST

| Método | Ruta | Contenido |
|---|---|---|
| GET | `/api/v1/queue` | Piloto activo y cola FIFO de espera |
| GET | `/api/v1/history` | Historial cronológico de órdenes y eventos |
| GET | `/api/v1/telemetry` | Última telemetría recibida (`{}` si aún no hay datos) |

Ejemplos:

```powershell
Invoke-RestMethod http://localhost:8080/api/v1/queue
Invoke-RestMethod http://localhost:8080/api/v1/history
Invoke-RestMethod http://localhost:8080/api/v1/telemetry
```

Cualquier otro método devuelve `405` y cualquier otra ruta devuelve `404` en JSON. El contrato formal está en [`openapi.yaml`](openapi.yaml).

## Protocolo TCP/TLS

Cada mensaje es una línea de texto UTF-8:

```text
AUTH:usuario:password
AUTH_OK:usuario

REQUEST_CONTROL
GRANTED:uuid:2026-12-16T18:00:00Z
REVOKED:session_timeout
RELEASED

COMMAND:takeoff;TOKEN:uuid
COMMAND:forward 50;TOKEN:uuid
OK:forward 50:ok
ERROR:token invalido o expirado

STATUS
QUEUE:{...}
TELEMETRY:{...}
```

El servidor solo acepta comandos de la lista blanca (`takeoff`, `land`, `emergency`, `stop`, movimientos, giros, `flip`, `streamon`, `streamoff`, `battery?`, `time?`, `speed?`, `speed N`) y solo si el UUID coincide con la sesión activa y no ha expirado.

## Simulador

El broker lo arranca y lo detiene automáticamente; no hay que lanzarlo a mano. Escucha comandos UDP en `8889`, envía telemetría a `127.0.0.1:8890` cada segundo e implementa los comandos anteriores. Su salida se lee en una corrutina de E/S y se registra en `logs/tello-hub.log`.

## Certificados TLS

El proyecto incluye certificados autofirmados de demo en `src/main/resources/certs/`:

- `server.p12`: keystore del broker.
- `client-truststore.p12`: truststore del cliente.
- `server.crt`: certificado público.

Contraseña de demo: `changeit` (configurable con `TELLO_KEYSTORE_PASSWORD` si se regeneran ambos almacenes). En producción se sustituirían por certificados de una CA y gestión de secretos.

## Tests

```powershell
.\mvnw.cmd test
```

La suite JUnit 5 incluye 6 tests en 3 clases:

- `PasswordStoreTest`: SHA-256 + salt, credenciales correctas/incorrectas y ausencia de contraseñas en claro.
- `TelemetryParserTest`: parseo de telemetría del Tello/simulador.
- `FlightQueueManagerTest`: cola FIFO, token válido/ajeno, liberación y relevo.

## Estructura

```text
src/main/kotlin/com/tello/hub/
  client/        Wasd.kt (Swing + teclado), Main.kt (consola) y conexión TLS
  config/        Configuración y argumentos
  model/         Telemetría, historial y modelos de cola
  network/       TCP/TLS, UDP, HttpServer, detector y ProcessBuilder
  queue/         Cola FIFO, token UUID y watchdog
  security/      PasswordStore y TlsConfig
  server/        Main del broker
  service/       Validación y envío de comandos
  simulator/     Simulador UDP del Tello
  util/          Log y JSON
docs/
  Documentacion_Tecnica.md
  Documentacion_Tecnica.pdf
  assets/        Diagramas de arquitectura, cola y red
openapi.yaml
```

## Documentación

- [`docs/Documentacion_Tecnica.pdf`](docs/Documentacion_Tecnica.pdf) (5-8 páginas)
- [`docs/Documentacion_Tecnica.md`](docs/Documentacion_Tecnica.md)
- [`openapi.yaml`](openapi.yaml)

## Git

El repositorio local se ha organizado con `main`, `develop` y ramas `feature/*` integradas mediante merges locales. Para publicarlo en GitHub y crear las Pull Requests reales:

```powershell
git remote add origin https://github.com/USUARIO/tello-mission-control-hub.git
git push -u origin main
git push origin develop
git push origin feature/broker-core
git push origin feature/client-keyboard
git push origin feature/docs
```

Después se abren las Pull Requests de cada `feature/*` hacia `develop` y de `develop` hacia `main`. Los commits de ambos miembros deben hacerse con sus propias cuentas.

## Aviso

Proyecto académico. El certificado autofirmado, las credenciales demo y el token en memoria son suficientes para la demostración, pero no para un despliegue real. El modo real no se ha probado con un Tello físico; todas las pruebas se han realizado en modo simulación.
