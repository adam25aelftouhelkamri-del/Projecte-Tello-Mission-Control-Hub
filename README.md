# Projecte-Tello-Mission-Control-Hub

**GitHub:** https://github.com/adam25aelftouhelkamri-del/Projecte-Tello-Mission-Control-Hub

## Descripción

Servidor broker para controlar un dron Tello mediante:
- Detección automática de dron real o simulador (ProcessBuilder)
- Servidor TCP/TLS con autenticación (SHA-256 + salt)
- API REST con endpoints /queue, /history, /telemetry
- Cola de turnos de vuelo con corrutinas (Mutex, SharedFlow)
- Comunicación UDP con el dron (órdenes puerto 8889, telemetría puerto 8890)

## Instalación

1. Generar keystore para TLS:
```bash
keytool -genkeypair -alias tello -keyalg RSA -keysize 2048 -storetype PKCS12 -keystore keystore.jks -storepass changeit -keypass changeit -dname "CN=tello-hub" -validity 3650
```

2. Compilar:
```bash
./gradlew compileKotlin
```

3. Ejecutar broker:
```bash
java -cp "build/classes/kotlin/main;<kotlin-stdlib.jar>;<kotlinx-coroutines-core-jvm.jar>" BrokerMain
```

Con dron real conectado, hará una demo automática: despega, vuela 5s, aterriza.

## Endpoints REST

- `GET /api/v1/queue` - Estado de la cola de turnos
- `GET /api/v1/history?limit=100&offset=0&userId=&since=` - Historial de órdenes
- `GET /api/v1/telemetry` - Última telemetría (503 si caducada)

## Usuarios de prueba

- admin / admin123
- marta / marta123
- jordi / jordi123
- laia / laia123