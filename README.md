# mic-appadministration

Servicio Java 21 y Spring Boot de administración de aplicaciones del servidor.

Implementa el contrato compartido `platform/openapi.yaml` del repositorio
`xabierscs-developer/app-hub`. Los despliegues se identifican por aplicación y
entorno (`pre` o `pro`). La primera aplicación es `libreria-punto-aparte`.

La rama base de desarrollo es `develop`.

## Arranque local

Requiere Java 21, Maven y Docker Compose v2 en el servidor que contiene los
despliegues. Los tres repositorios deben estar en directorios hermanos.

Copia `.env.example` a `.env` y sustituye `ADMIN_PASSWORD` por una contraseña
aleatoria de al menos 20 caracteres. Spring Boot carga ese fichero al arrancar.
El origen local configurado es `http://localhost:5173`, donde se sirve el panel React.

```sh
mvn test
mvn package
java -jar target/mic-appadministration-1.0.0.jar
```

La API escucha en `127.0.0.1:8090/api/administration/v1`. Para operar sobre
Librería Punto Aparte, prepara los ficheros `.env.pre` y `.env.pro` en
`app-hub/apps/libreria-punto-aparte` y construye su imagen siguiendo el README
de `app-hub`. Arrancar utiliza la imagen existente con `--no-build`.

## Operaciones y acceso

`start` arranca aplicación y MySQL. `stop` detiene la aplicación. `restart`
reinicia la aplicación con MySQL saludable. `shutdown` detiene ambos servicios.
Los datos se conservan. PRE y PRO utilizan proyectos Compose independientes.

La sesión dura ocho horas y se invalida al reiniciar el microservicio. Las
escrituras requieren un origen permitido y el token CSRF de la sesión.
`Idempotency-Key` identifica cada solicitud y sus reintentos. Las operaciones
se guardan en `ADMIN_DATA_DIR`, incluyendo el administrador y el resultado.
El almacén permite un único proceso y mantiene las claves de idempotencia.
Al recuperar una ejecución interrumpida, se registra como fallida para consultar
el estado real antes de enviar una nueva acción.

## Servidor

Configura `ADMIN_ORIGIN` con el origen HTTPS del panel y `ADMIN_COOKIE_SECURE=true`.
Sirve el `dist` de `spa-appadministration` mediante un proxy que envíe
`/api/administration/` a `127.0.0.1:8090`, conservando `Origin` y las cookies.
El proceso necesita permisos para ejecutar Docker y leer los ficheros de los
despliegues. `ADMIN_DATA_DIR` debe permanecer en un directorio persistente de
escritura exclusiva del usuario del servicio.
