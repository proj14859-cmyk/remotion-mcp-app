# Dots Phone Bridge · prototipo 0.2

App Android y servidor para una sesión visible de control de Alight Motion. Incluye capturas JPEG, lectura básica de elementos, toques, pulsaciones prolongadas, arrastres, sustitución de texto en un campo enfocado y volver atrás.

Admite Android 11 o posterior. Está preparado para el Android 12 del POCO X3 NFC. El alcance se limita a Alight Motion (com.alightcreative.motion) y a la pantalla de prueba (com.dots.bridge). Cada acción comprueba la aplicación activa y que el dispositivo esté desbloqueado.

## Servidor

Instala Python 3.12 y ejecuta desde la raíz del proyecto:

~~~sh
python3 -m pip install -r requirements.txt
~~~

Configura BRIDGE_OPERATOR_KEY con un secreto aleatorio de al menos 32 caracteres. Puedes generarlo con:

~~~sh
python3 -c 'import secrets; print(secrets.token_urlsafe(32))'
~~~

Guarda el secreto como variable de entorno del servidor y del cliente MCP. Nunca lo introduzcas en la APK.

Arranque de prueba local:

~~~sh
python3 -m uvicorn server.app:create_app --factory --host 127.0.0.1 --port 8000 --no-access-log
~~~

Para conectar el teléfono, publica el servidor detrás de HTTPS. El Dockerfile escucha en PORT, por defecto 8000. Configura BRIDGE_PUBLIC_HOST con el host público exacto, por ejemplo tu-puente.onrender.com, sin esquema ni ruta. BRIDGE_ALLOWED_ORIGINS es una lista opcional de orígenes web autorizados separados por comas.

El archivo render.yaml ofrece un despliegue de prueba con plan gratuito y almacenamiento temporal. Su disponibilidad depende de tu cuenta. Al reiniciar, se detienen las sesiones y hay que vincular de nuevo. Usa una sola instancia y un proceso de Uvicorn. BRIDGE_DB permite escoger otra ruta de base de datos si dispones de un volumen.

## Teléfono

1. Instala Dots-Phone-Bridge-0.2-debug.apk. Es una compilación de prueba para instalación manual.
2. Abre la app, lee el alcance y pulsa Abrir Accesibilidad. Habilita Dots Phone Bridge en los ajustes de Android. Android o MIUI pueden requerir autorizar ajustes restringidos para una app instalada manualmente.
3. El controlador genera un código temporal con phone_pairing_code o el cliente de consola.
4. Introduce en la app la URL raíz HTTPS del servidor y el código. Pulsa Vincular y después INICIAR sesión.
5. Mantén abierta la pantalla de prueba o Alight Motion y el teléfono desbloqueado. Resuelve manualmente los diálogos del sistema.
6. Para terminar, pulsa DETENER en la app o su notificación. Un gesto ya entregado a Android puede terminar, con duración máxima de dos segundos. Las acciones siguientes quedan bloqueadas.

El código dura cinco minutos y sirve una vez. La credencial del dispositivo vive solo en memoria, dura como máximo una hora y no reinicia una sesión detenida. Una interrupción de red detiene el control local y exige una nueva vinculación.

Las capturas son de pantalla completa, escaladas a 1280 píxeles de lado mayor. Pueden incluir barras del sistema. Solo se envían a petición durante la sesión. Los resultados y capturas quedan en la base de la sesión y se borran de los resultados al detenerla o vencerla. Mantén fuera de pantalla la información que no quieras compartir.

## Conexión del agente

El endpoint remoto es https://TU_HOST/mcp/ y usa MCP Streamable HTTP. Requiere una cabecera Authorization con el valor Bearer seguido del secreto del operador. El cliente debe admitir ese método. Esta versión no incluye un proveedor OAuth.

Para clientes MCP capaces de ejecutar procesos, el adaptador local se inicia con python3 -m server.stdio desde este directorio. Define BRIDGE_URL con la dirección HTTPS del servidor y BRIDGE_OPERATOR_KEY con el secreto.

Instalar la APK no añade automáticamente herramientas a dots. Debes configurar un conector compatible. Si el cliente exige OAuth, hará falta añadir esa integración.

| Herramienta | Función |
|---|---|
| phone_pairing_code | Generar código temporal |
| phone_sessions | Consultar sesiones |
| phone_screenshot | Capturar imagen de una app permitida |
| phone_action | Enviar gesto, texto, árbol o volver |
| phone_batch | Ejecutar hasta 20 pasos locales comprobados |
| phone_result | Consultar un intento sin repetirlo |

El agente debe observar antes de actuar, indicar el paquete esperado, enviar una acción y esperar el resultado. Debe reutilizar el identificador de intento ante una respuesta incierta. Si una acción vence, primero debe observar qué pasó. Un gesto completado por Android no certifica que el botón previsto haya respondido.

## Prueba mínima

La APK contiene un botón con contador y un campo editable. Inicia la sesión, pide una captura, toca el contador y pide otra captura para comprobar el cambio. Después enfoca el campo y prueba escritura.

Las coordenadas de gestos son fracciones de la pantalla completa entre cero y uno. Usa x = pixel_x / (ancho - 1), e igual para y. Después de girar el teléfono, solicita otra captura. El árbol de elementos devuelve sus límites en píxeles físicos.

Ejemplo de acción REST:

~~~json
{
  "request_id": "prueba-toque-001",
  "expected_package": "com.dots.bridge",
  "action": {"type": "tap", "x": 0.5, "y": 0.7}
}
~~~

Rutas del operador, autenticadas con el secreto:

- POST /v1/operator/pairing, con cuerpo vacío {}.
- GET /v1/operator/sessions.
- POST /v1/operator/sessions/{id}/commands.
- GET /v1/operator/commands/{id}.

El cliente de consola ofrece python3 -m server.client con subcomandos pair, sessions, send y result. Usa --help para los argumentos. Configura antes BRIDGE_URL y BRIDGE_OPERATOR_KEY.

## Construcción y pruebas

Con JDK 17, Android SDK 35, Build Tools 35 y Gradle 8.9:

~~~sh
gradle -p android assembleDebug
python3 -m pip install -r requirements-dev.txt
python3 -m unittest discover -s tests -v
~~~

Para compilar sin descargar el complemento Gradle, el script scripts/build-apk.sh usa directamente las herramientas oficiales del SDK. Define ANDROID_HOME y ten disponibles javac, jar, keytool, Python y zip. El script conserva el certificado debug local para futuras compilaciones y no lo incorpora al paquete de código.

GitHub Actions incluye Build Android APK para compilar al subir el proyecto a tu repositorio. El artefacto puede descargarse desde el teléfono. La versión debug se firma automáticamente para pruebas.

## Alcance pendiente

El puente requiere pruebas físicas en tu teléfono y tu versión de Alight Motion. No contiene recetas automáticas para crear capas, fotogramas clave o exportar animaciones. Esas operaciones se prepararán después de validar capturas, gestos y texto. Los controles dibujados por Alight Motion pueden requerir coordenadas y reconocimiento de imagen.

## Ejecución rápida en 0.2

Un lote ejecuta hasta 20 pasos en el teléfono sin viajes de red por paso. Cada paso admite `before`, `action`, `settle_ms` y `after`. El límite total es de 500 a 20000 ms (12000 por defecto). La captura final es opcional. Un fallo detiene los pasos siguientes y devuelve el índice, la fase, los pasos completados y los tiempos locales.

Los selectores comparan exactamente `resource_id`, `text`, `description`, `class_name`, `editable` y `focused`. Deben identificar un único control visible y habilitado. Los ID pertenecen al paquete esperado. Los gestos y volver atrás dentro de un lote requieren condición previa; la escritura requiere selector. Los controles de Alight Motion sin accesibilidad siguen necesitando gestos comprobados.

`examples/smoke-batch.json` comprueba el contador inicial, lo pulsa y escribe en el campo de prueba. Requiere la pantalla de prueba visible con el contador en cero. Consulta `python3 -m server.client send --help` para enviarlo. La opción `--wait` espera el resultado en la misma petición.

Las rutas POST de órdenes y GET de resultados aceptan `wait_ms` hasta 25000. El teléfono espera órdenes hasta 15000 ms y reutiliza conexiones HTTPS. Ocho pasos se transportan como una orden, una entrega y un envío de resultado.

No repitas automáticamente un lote parcial: consulta el ID original y observa la pantalla. `actions_complete=true` indica que terminaron las acciones aunque pudiera fallar la captura posterior. `execution_ms` y `duration_ms` miden ejecución local y no incluyen toda la latencia del agente.

Los clientes 0.1 conservan las órdenes básicas. El servidor rechaza funciones nuevas hasta que la APK anuncie las capacidades correspondientes. Al reiniciar el servidor hay que vincular de nuevo.

## Instalación de esta compilación

La clave de firma anterior no está disponible en este entorno. Esta APK utiliza una firma nueva: desinstala únicamente Dots Phone Bridge 0.1 antes de instalar 0.2. Se borra la configuración del puente; no es necesario desinstalar Alight Motion. Habilita Accesibilidad y vincula con el mismo servidor y un código nuevo. Para próximas compilaciones conserva privadamente la clave indicada por `BRIDGE_DEBUG_KEYSTORE`.

## Validación de esta entrega

Se verificaron 19 pruebas del servidor, nueve del ejecutor Java y la firma de la APK. Cubren migración, compatibilidad, entrega única, esperas de red, validación, fallos parciales, caducidad y cancelación. Los tiempos simulados no son mediciones del teléfono. La comparación real requiere instalar 0.2 y repetir una operación equivalente en Alight Motion.

Las pruebas Java usan JDK 17 y org.json 20240303 (solo dependencia de pruebas). Compila BatchRunner.java y tests/java/com/dots/bridge/BatchRunnerTest.java con ese JAR en el classpath y ejecuta com.dots.bridge.BatchRunnerTest. La APK usa org.json incluido en Android.
