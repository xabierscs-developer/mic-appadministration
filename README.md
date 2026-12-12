# mic-appadministration

API de administración de aplicaciones del servidor (Java 21, Spring Boot 3.5, Maven).
Implementa el contrato compartido `app-hub/platform/openapi.yaml` **v1.3.0** (48 operaciones).

La API **no habla con Docker ni monta `docker.sock`**. Toda operación sobre contenedores pasa por el puerto
`RuntimePort`, cuyo adaptador es un cliente HTTP del servicio **executor** (`exec-appadministration`).

## Arquitectura hexagonal

```
com.apphub.administration
├── domain                      Reglas puras (sin Spring, sin Jackson, sin servlet)
│                               Role, Actor, DeploymentId, DependencyResolver (orden topológico),
│                               RateLimiter, Validation, Models, Catalog, AdministrationException
├── application
│   ├── port.in                 Casos de uso (Auth, User, CiToken, Catalog, Operation, Release,
│   │                           Environment, Observability, Event, Alert, NotificationChannel, Audit, Host)
│   ├── port.out                RuntimePort, MetricsPort, NotifierPort, EventPublisherPort,
│   │                           SecretCipherPort, PasswordHasherPort, Repositories.*
│   └── service                 Implementación de los casos de uso (Java plano, sin anotaciones Spring)
├── adapters.in                 REST (controladores + SSE + webhook), interceptor de acceso, cabeceras, errores
└── adapters.out
    ├── runtime                 ExecutorHttpRuntime (HTTP al executor) y FakeRuntime (memoria, dev/test)
    ├── persistence             SQLite (JDBC) + importador del operations.json antiguo
    ├── metrics                 Prometheus (API HTTP)
    ├── notification            ntfy / telegram / webhook (HTTP) y email (SMTP opcional)
    └── crypto                  AES-GCM y BCrypt
configuration                   Raíz de composición: único sitio que conecta puertos y adaptadores
```

`ArchitectureTest` (ArchUnit) impone: `domain` no depende de Spring, Jackson, servlet ni de capas externas;
`application` no depende de Spring, `adapters`, `configuration`, `java.sql`; `adapters.in` y `adapters.out`
son independientes entre sí; nadie depende de `configuration`; ninguna clase usa `ProcessBuilder`/`Runtime`.

### ¿Generar las interfaces desde el contrato?

Decisión: **implementación manual + tests de contrato**. El generador (como en `libreria-punto-aparte`) exige
el `openapi.yaml` dentro del contexto de build; el contrato vive en otro repositorio y el Dockerfile/CI de este
repo solo ve su propio árbol. `ContractTest` compara la copia `src/test/resources/openapi.yaml`
(v1.3.0) con los mapeos registrados en Spring: toda operación del contrato debe existir (método + ruta) y
no puede haber operaciones sin documentar bajo `/api/administration/v1`. Al subir de versión el contrato,
copia el fichero y el test marca qué falta. Si se decide vendorizar el contrato, el generador se puede
añadir sin cambiar los puertos.

## Contrato con el executor (cliente HTTP)

`Authorization: Bearer <token>` (token leído de `EXECUTOR_TOKEN_FILE` en cada petición, admite rotación).

| Uso | Petición |
|---|---|
| Catálogo (se cachea 30 s; si cae se sirve la última copia) | `GET /v1/catalog` |
| Estado | `GET /v1/deployments/{app:env}/status` |
| Acciones start/stop/restart/shutdown/pause/unpause | `POST /v1/deployments/{id}/actions {action, requestId}` → 202 `{operationId}` |
| Release / rollback por digest | `POST /v1/deployments/{id}/release` y `/rollback {image, requestId}` |
| Seguimiento | `GET /v1/operations/{operationId}` → `{state, message, startedAt, finishedAt, rolledBackTo?}` |
| Logs | `GET /v1/deployments/{id}/logs?tail=&since=&service=&follow=` (SSE, `data:` JSON `{ts,service,stream,line}`) |
| Stats | `GET /v1/deployments/{id}/stats` |
| Host | `POST /v1/host/operations {op, requestId}`, `GET /v1/host/info` |

La API del executor es la fuente de verdad: `ExecutorClientTest` valida el cliente con respuestas capturadas del
executor real (`src/test/resources/executor/`) y `ExecutorRealIntegrationTest` lo prueba contra una instancia real
(ver "Prueba contra el executor real"). Formas que consume el cliente:

| Endpoint | Respuesta del executor | Mapeo |
|---|---|---|
| `GET /v1/catalog` | `{"apps":[{"id","name","repo","dependsOn":["<appId>"],"environments":{"<env>":{"project","autostart","selfManaged","capabilities":["pause"],"images","health"}}}],"hostOperations","actions"}` | un despliegue por entorno; `dependsOn` (ids de app) se resuelve en el mismo entorno; `capabilities` solo puede contener `pause`; `selfManaged` solo admite release/rollback; `project` se usa como etiqueta compose en las series de Prometheus |
| `GET /v1/deployments/{id}/status` | `{"state":"running/stopped/paused/degraded/missing","services":[{"name","state","health":"none/healthy/unhealthy/starting","image","imageDigest","startedAt","restarts"}],"selfManaged","components"}` | `health:"none"` = sin healthcheck (null) |
| `GET /v1/deployments/{id}/stats` | `{"services":[{"service","cpu":"1.88%","memUsage":"13.65MiB / 7.708GiB","memPercent","netIO":"1.75kB / 126B","blockIO"}]}` (salida de `docker stats`, en texto) | CPU y memoria/límite convertidos a números; solo hay totales acumulados de red, no tasas (`networkRx/TxBytesPerSec` = null) |
| `GET /v1/host/info` | `{"uptimeSeconds","temperatures":[{"chip","label","celsius"}],"power":null}` | sensor = `chip label` |
| `POST …/actions`, `/release`, `/rollback`, `/v1/host/operations` | `202 {"operationId"}` | idempotente por `requestId` (= id de operación de la API) |
| `GET /v1/operations/{id}` | `{"operationId","state":"pending/running/succeeded/failed","message","rolledBackTo"?,"startedAt","finishedAt"}` | `rolledBackTo` se expone en `Operation.rolledBackTo` (solo en `failed`, cuando el executor ya revirtió) |
| `GET …/logs` (SSE) | `data: {"ts","service","stream","line"}`; error: `event: error` + `data: {"error"}` | el evento `error` corta el stream como no disponible |
| errores | `{"error":"…","code"?}` con 400/404/409/422/429/502 | 409/422 incluyen el mensaje del executor |

Las operaciones son asíncronas: la API crea la operación (`queued`), la sigue con el executor y actualiza el
estado, la release asociada (`succeeded`/`failed`/`rolled_back` si el executor devuelve `rolledBackTo`) y emite
`operation.updated`. Al reiniciar la API se retoman las operaciones con id de executor y se marcan `failed`
las demás.

## Funcionalidad

- Catálogo, dependencias (orden de arranque/parada por niveles, dependientes) y aviso de dependientes al parar
  (cabecera `Warning` y auditoría).
- Historial de releases, rollback por digest (`previousImage` de la release vigente o `releaseId`), versiones.
- PRE on/off: activa/desactiva los despliegues `autostart` del catálogo en orden topológico de `dependsOn`,
  con TTL opcional; un scheduler apaga PRE al caducar.
- Logs en tiempo real por SSE (proxy del stream del executor; máximo 20 streams globales y 3 por usuario),
  `GET /events` SSE (`operation.updated`, `deployment.status`, `alert.fired|resolved`, `environment.changed`)
  con bus interno, búfer de 500 eventos y reanudación por `Last-Event-ID`; heartbeat cada 15 s.
- Métricas: host (Prometheus + `GET /v1/host/info`) y por despliegue (stats del executor); series consultando
  Prometheus (`available:false` si no está disponible). Backups: métrica `backup_last_success_timestamp`
  (opcionales `backup_last_size_bytes`, `restore_test_last_success_timestamp`).
- Alertas de Alertmanager (webhook con HMAC o bearer) y notificadores ntfy/telegram/webhook/email tras `NotifierPort`.

## Seguridad

- Sesión por cookie `admin_session` (HttpOnly, SameSite=Strict, Secure) + CSRF (`X-CSRF-Token`) + comprobación de
  `Origin` en escrituras. Cada petición recarga el usuario: desactivar a alguien corta su sesión al instante.
- Contraseñas con BCrypt. Administrador inicial desde `ADMIN_PASSWORD`/`ADMIN_PASSWORD_FILE` solo si `users` está vacía.
- Roles `viewer < operator < deployer < admin` con permiso por entorno (`permissions.pre|pro` limitan el rol global).
  Ciclo de vida (start/stop/restart/shutdown/pause/unpause): `operator` en PRE, `admin` en PRO. Release/rollback:
  `deployer`. Activar/desactivar PRE: `operator`. Host, usuarios, tokens CI, canales, auditoría: `admin`.
- Tokens CI (`Authorization: Bearer ci_…`, sin CSRF): exactamente `POST /deployments/{id}/releases`,
  `POST /deployments/{id}/rollback` y `GET /apps/{app}/environments/{env}/operations/{id}`, siempre sobre
  despliegues del entorno de su scope `release:pre|pro` (y de `deploymentIds` si lo restringe; también para
  consultar operaciones). Se guarda el SHA-256, el secreto solo se devuelve al crearlo; caducidad máxima 1 año;
  revocación inmediata. Cualquier otro endpoint o entorno con un token CI es 403 (y queda auditado).
- Límite de intentos: 5 fallos/min por IP en login (429), 10 fallos/15 min por cuenta (bloqueo 15 min), 5
  reautenticaciones fallidas/min, 30 releases/min por actor.
- `/host/operations` y `/backups/run` exigen rol admin, `reauthPassword`, `confirm` = operación e `Idempotency-Key`.
- Webhook de Alertmanager: `X-Signature: sha256=<HMAC-SHA256 del cuerpo>` o `Authorization: Bearer <secreto>` con
  `ALERTMANAGER_WEBHOOK_SECRET` (o `ALERTMANAGER_WEBHOOK_SECRET_FILE`); el bearer se compara en tiempo constante
  (digest SHA-256). Sin secreto configurado se rechaza todo con 401.
- Secretos de canales cifrados en reposo con AES-256-GCM (clave derivada de `ADMIN_SECRET_KEY_FILE`) y
  enmascarados (`********`) en las respuestas.
- Auditoría append-only (`audit_log`, triggers SQLite que prohíben UPDATE/DELETE): actor, rol, IP, acción,
  recurso, resultado, requestId. Se registran todas las acciones mutantes, los accesos denegados, los logins y la
  finalización asíncrona de operaciones.
- Cabeceras: `Cache-Control: no-store`, `X-Content-Type-Options`, `X-Frame-Options: DENY`, CSP restrictiva,
  `Referrer-Policy`, `Permissions-Policy`, HSTS si la cookie es Secure. JSON estricto (campos desconocidos → 400).

## Persistencia

SQLite embebida (xerial) en `ADMIN_DATA_DIR/admin.db`, modo WAL, esquema versionado con Flyway
(`src/main/resources/db/migration`). Tablas: `users`, `ci_tokens`, `releases`, `operations`, `audit_log`,
`alerts`, `notification_channels`, `settings`. Si existe `operations.json` (repositorio antiguo) se importa una
sola vez al arrancar y se renombra a `operations.json.imported`. Una única instancia por volumen.

## Variables de entorno

| Variable | Por defecto | Descripción |
|---|---|---|
| `ADMIN_HOST` / `ADMIN_PORT` | `127.0.0.1` / `8090` | Dirección de escucha (la imagen usa `0.0.0.0`) |
| `ADMIN_MANAGEMENT_PORT` | `8092` | Actuator (`/actuator/health/{liveness,readiness}`, `/actuator/prometheus`); no publicar |
| `ADMIN_ORIGIN` | `https://localhost:8090` | Origen público exacto (HTTPS si la cookie es Secure) |
| `ADMIN_COOKIE_SECURE` | `true` | `false` solo para HTTP en localhost |
| `ADMIN_DATA_DIR` | `./data` | Volumen de SQLite |
| `ADMIN_PASSWORD` / `ADMIN_PASSWORD_FILE` | – | Contraseña del admin inicial (≥ 12 caracteres) |
| `ADMIN_SECRET_KEY_FILE` | – | Clave AES-GCM de secretos (obligatoria fuera de dev/test) |
| `EXECUTOR_URL` | `http://executor:8091` | Base del executor |
| `EXECUTOR_TOKEN_FILE` | – | Fichero con el token Bearer (obligatorio fuera de dev/test) |
| `PROMETHEUS_URL` | – | API de Prometheus (sin ella: `available:false`) |
| `ALERTMANAGER_WEBHOOK_SECRET` | – | Secreto HMAC del webhook |
| `ADMIN_MAIL_FROM`, `SPRING_MAIL_HOST/PORT/USERNAME/PASSWORD` | – | SMTP opcional (canales email) |

Los secretos también se leen de `/run/secrets/` (configtree de Spring: un fichero `ADMIN_PASSWORD` o
`ALERTMANAGER_WEBHOOK_SECRET` equivale a esa variable, como hace el compose de app-hub) y de `.env` en desarrollo.
Variables del compose que la API no lee (se ignoran sin efecto): `ADMIN_HUB_ROOT`, `ADMIN_LIBRERIA_PROJECT_PREFIX`;
el proyecto compose de cada despliegue sale del catálogo del executor (`project`). Con `X-Forwarded-Proto: https`
de un proxy de la red interna la cookie también es Secure (aunque `ADMIN_COOKIE_SECURE=false`).

## Ejecución local con FakeRuntime

```
mvn spring-boot:run -Dspring-boot.run.profiles=dev      # o: java -jar target/*.jar --spring.profiles.active=dev
```

El perfil `dev` (y `test`) sustituye al executor por `FakeRuntime`, un executor simulado en memoria con
`shared-postgres` y `libreria-punto-aparte` (PRE/PRO), logs y operaciones con latencia. Contraseña inicial
`dev-password-change-me`, origen `http://localhost:5173`, cookie no Secure. No usar fuera de desarrollo.

```
curl -i -X POST http://127.0.0.1:8090/api/administration/v1/session -H 'Origin: http://localhost:5173' \
  -H 'Content-Type: application/json' -d '{"password":"dev-password-change-me"}'
```

## Docker

```
docker build -t app-hub/mic-appadministration .
docker run --rm --read-only --tmpfs /tmp -v admin-data:/var/lib/appadministration \
  -e ADMIN_ORIGIN=https://admin.example.ts.net -e EXECUTOR_URL=http://executor:8091 \
  -v ./secrets:/run/secrets:ro -e EXECUTOR_TOKEN_FILE=/run/secrets/executor_token \
  -e ADMIN_SECRET_KEY_FILE=/run/secrets/admin_secret_key -e ADMIN_PASSWORD_FILE=/run/secrets/admin_password \
  -p 8090:8090 app-hub/mic-appadministration
```

Imagen multietapa `eclipse-temurin:21-jre-noble`, usuario no root (uid 10001), **sin docker CLI ni socket**,
healthcheck sobre `/actuator/health/readiness` (puerto de gestión), compatible con `--read-only` (escribe solo en
el volumen y en `/tmp`; el `tmpfs` de `/tmp` puede ser `noexec`: la librería nativa de sqlite-jdbc va ya extraída en `/opt/sqlite` y se carga con `-Dorg.sqlite.lib.path`).
Límites de JVM para contenedor (`MaxRAMPercentage=70`, `ExitOnOutOfMemoryError`) y apagado ordenado
(`server.shutdown=graceful`, 30 s; los streams SSE abiertos se cierran al iniciar el apagado). Logs JSON (Logstash) en stdout fuera del perfil `dev`.

## Tests

`mvn -B verify` — dominio (orden topológico, roles, rate limiter), aplicación (servicios sin Spring sobre SQLite
temporal y FakeRuntime: idempotencia, operación activa, rollback, reanudación, auditoría, bus de eventos),
persistencia (WAL, auditoría append-only, importación del JSON antiguo, cifrado), cliente del executor (servidor
HTTP simulado), MockMvc (sesión, CSRF, Origin, roles por entorno, tokens CI (release, rollback y consulta de operaciones por entorno), host/reauth, webhook HMAC/bearer, cookie Secure y apagado con streams abiertos (HTTP real),
secretos enmascarados, PRE con TTL), contrato OpenAPI y arquitectura (ArchUnit).

## Prueba contra el executor real

```
docker build -t executor:itest ../exec-appadministration
docker run -d --name exec-itest --user 0:0 -p 18091:8091 -e EXECUTOR_TOKEN_FILE=/run/secrets/executor_token \
  -e EXECUTOR_HUB_ROOT=/srv/hub -v ./token:/run/secrets/executor_token:ro \
  -v ../exec-appadministration/testdata/hub:/srv/hub:ro -v /var/run/docker.sock:/var/run/docker.sock executor:itest
# arrancar demo:pro: POST /v1/deployments/demo:pro/actions {"action":"start","requestId":"x"}
EXECUTOR_ITEST_URL=http://127.0.0.1:18091 EXECUTOR_ITEST_TOKEN=<token> mvn test -Dtest=ExecutorRealIntegrationTest
```

Sin esas variables el test se omite (CI usa el servidor simulado de `ExecutorClientTest`).

## Desviaciones y pendientes conocidos

- Las consultas PromQL asumen node_exporter y cAdvisor; el proyecto compose sale del catálogo del executor.
- El executor no expone tasas de red por servicio (solo contadores acumulados de `docker stats`) ni potencia
  (`power` es siempre null).
