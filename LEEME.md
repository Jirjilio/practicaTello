# Joel — Núcleo del broker, concurrencia y simulador

## Responsabilidad

- RA1: autodetección del Tello real y simulador con `ProcessBuilder` + shutdown hook.
- RA2: cola FIFO con `Mutex`, `CompletableDeferred`, `StateFlow`, `SharedFlow` y watchdog.
- RA3 (parte UDP): envío de órdenes al puerto 8889 y recepción de telemetría en 8890.
- Modelos, configuración, utilidades, servicio de arranque y build Maven.

## Contenido

- `pom.xml`, `.mvn/`, `mvnw`, `mvnw.cmd`, `.gitignore`, `run-server.cmd`
- `src/main/kotlin/com/tello/hub/config/AppConfig.kt`
- `src/main/kotlin/com/tello/hub/model/{History,QueueModels,Telemetry}.kt`
- `src/main/kotlin/com/tello/hub/network/{SimulatorProcessManager,TelloDetector,UdpTelloClient}.kt`
- `src/main/kotlin/com/tello/hub/queue/FlightQueueManager.kt`
- `src/main/kotlin/com/tello/hub/server/ServerMain.kt`
- `src/main/kotlin/com/tello/hub/simulator/TelloSimulator.kt`
- `src/main/kotlin/com/tello/hub/util/{Json,Log}.kt`
- `src/test/kotlin/com/tello/hub/model/TelemetryParserTest.kt`
- `src/test/kotlin/com/tello/hub/queue/FlightQueueManagerTest.kt`

## Importante

- El proyecto completo y ejecutable sigue en `C:\2 DAM\Proyecto Tello`.
- Esta mitad no compila por separado: necesita las clases de la Mitad B (`TcpControlServer`, `HttpApiServer`, seguridad y clientes).
- No copies estos archivos de vuelta al proyecto sin revisar; el proyecto original ya los contiene.
