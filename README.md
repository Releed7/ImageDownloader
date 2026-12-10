# ImageDownloader — Descarga de imágenes web con `URL` y `URLConnection`

Aplicación Java de línea de comandos que se conecta a una página web utilizando exclusivamente la API estándar de red de Java (**`java.net.URL`**, **`java.net.URLConnection`** y **`java.net.HttpURLConnection`**), recupera el documento HTML respetando la codificación del servidor, identifica etiquetas `<img>` mediante expresiones regulares (`Pattern`/`Matcher`), resuelve URLs relativas y absolutas, descarga cada imagen como flujo binario con validaciones de seguridad y genera un reporte `descargas.csv`.

> **Cumplimiento de restricción tecnológica:** Todas las conexiones se realizan mediante `URL.openConnection()` y `HttpURLConnection`. No se utiliza `HttpClient`, Jsoup, Apache HttpComponents ni bibliotecas externas.

---

## 1. Estructura del proyecto

```text
ImageDownloader/
├── .gitignore
├── README.md
└── src/
    ├── main/
    │   └── java/
    │       └── ImageDownloader.java
    └── test/
        └── java/
            └── ImageDownloaderFunctionalTests.java
```

*(Los directorios de salida `imagenes/` y `descargas/`, así como los archivos `.csv` y `.class`, están excluidos en `.gitignore`.)*

## 2. Arquitectura y flujo de ejecución

```mermaid
flowchart TD
    A[Recibir URL y directorio opcional] --> B[validarURL: HTTP/HTTPS y host]
    B --> C[URL.openConnection / HttpURLConnection]
    C --> D[obtenerHTML: código 2xx y charset]
    D --> E[extraerImagenes: Pattern/Matcher + LinkedHashSet]
    E --> F[resolverImagen: relativas y absolutas]
    F --> G{¿Quedan imágenes?}
    G -- Sí --> H[Abrir nueva URLConnection por imagen]
    H --> I{¿HTTP 2xx, MIME image/* y <= 10 MB?}
    I -- Sí --> J[Guardar flujo binario sin sobrescribir]
    I -- No --> K[Registrar error y eliminar parcial si existe]
    J --> G
    K --> G
    G -- No --> L[Generar descargas.csv y mostrar resumen]
```

## 3. Requisitos, compilación y ejecución

- **Requisitos:** JDK 16 o superior (solo biblioteca estándar de Java).

### Compilación

```bash
javac -encoding UTF-8 -d out src/main/java/ImageDownloader.java
```

### Ejecución

Directorio por defecto (`./imagenes`):

```bash
java -cp out ImageDownloader https://ejemplo.org/galeria.html
```

Directorio personalizado (Actividad complementaria — genera además `descargas.csv`):

```bash
java -cp out ImageDownloader https://ejemplo.org/galeria.html ./descargas
```

### Ejecutar las 12 pruebas funcionales automatizadas

```bash
javac -encoding UTF-8 -d out src/main/java/ImageDownloader.java src/test/java/ImageDownloaderFunctionalTests.java
java -cp out ImageDownloaderFunctionalTests
```

---

## 4. Medidas de seguridad y limitaciones técnicas

- **Validación de protocolos y redirecciones:** solo se aceptan `http` y `https` con host válido; se deshabilita el seguimiento automático de redirecciones (`setInstanceFollowRedirects(false)`) y cada redirección (máx. 3) se valida nuevamente antes de conectar.
- **Tiempos máximos:** `connectTimeout = 10 s`, `readTimeout = 15 s`.
- **Validación MIME y nombres seguros:** solo se descargan respuestas con `Content-Type: image/*`, determinando la extensión por tipo MIME (`image/png` → `.png`, `image/jpeg` → `.jpg`, `image/gif` → `.gif`, `image/webp` → `.webp`, etc.) y generando nombres consecutivos seguros (`imagen_001.png`, etc.).
- **No sobrescritura:** los archivos se crean con `StandardOpenOption.CREATE_NEW` y sufijo incremental (`imagen_001_1.png`) si el nombre ya existe.
- **Límite real de 10 MB y limpieza de parciales:** se verifica tanto `Content-Length` como los bytes efectivamente leídos durante el *streaming*; si se excede el límite o ocurre una `IOException`, se borra inmediatamente el archivo parcial.
- **Limitaciones del análisis HTML con regex:** las expresiones regulares constituyen una aproximación didáctica y no un parser HTML completo; no cubren atributos `src` sin comillas (`<img src=logo.png>`), imágenes dentro de comentarios HTML (`<!-- <img ...> -->`), atributos responsivos `srcset` / `<picture>`, imágenes cargadas vía CSS (`background-image`) ni elementos inyectados dinámicamente por JavaScript.

---

## 5. Evidencias de pruebas funcionales (`P01` a `P12`)

Las pruebas se ejecutaron con `ImageDownloaderFunctionalTests` contra un servidor HTTP local autorizado (`com.sun.net.httpserver.HttpServer`, API estándar del JDK):

| Caso | Condición probada | Resultado obtenido |
|---|---|---|
| P01 | Sin argumentos | **APROBADA** — Muestra `Uso: java ImageDownloader <URL> [directorio_salida]` y finaliza con código != 0 |
| P02 | URL inválida (`http://[url invalida`) | **APROBADA** — Rechazada con `IllegalArgumentException` controlada |
| P03 | Protocolo no admitido (`ftp://...`) | **APROBADA** — Rechazada por no ser HTTP/HTTPS |
| P04 | HTML sin imágenes (`/vacia.html`) | **APROBADA** — Reporta 0 imágenes |
| P05 | URL absoluta de imagen (`logo.png`) | **APROBADA** — Descargada como `imagen_001.png` (24 bytes) |
| P06 | URL relativa (`../fotos/paisaje.jpg`) | **APROBADA** — Resuelta contra `/noticias/galeria.html` y guardada como `imagen_002.jpg` |
| P07 | Imagen duplicada (`logo.png` repetida) | **APROBADA** — Deduplicada con `LinkedHashSet`, descargada 1 sola vez |
| P08 | Imagen inexistente (`/no-existe.png`, 404) | **APROBADA** — Registra `Error HTTP 404` y continúa con el resto |
| P09 | Recurso no imagen (`/archivo.txt`, `text/plain`) | **APROBADA** — Rechazada al validar `Content-Type` |
| P10 | Servidor no disponible (puerto cerrado) | **APROBADA** — `IOException` controlada |
| P11 | Archivo mayor al límite (200 KB chunked vs 50 KB) | **APROBADA** — Descarga cancelada durante lectura y archivo parcial eliminado |
| P12 | Archivo existente (`imagen_001.png`) | **APROBADA** — Conserva original intacto y guarda en `imagen_001_1.png` |
| CLI + CSV | Ejecución completa con 2.º argumento | **APROBADA** — Descarga exitosa y generación de `descargas.csv` |

### Salida verificada de ejecución integral y `descargas.csv`

```text
ImageDownloader
---------------------------------------
Conectando con: http://127.0.0.1:55964/noticias/galeria.html

Código HTTP: 200
Tipo de contenido: text/html; charset=UTF-8

Analizando documento HTML...

Imágenes encontradas: 4

[1/4] imagen_001.png           OK (24 bytes)
[2/4] imagen_002.jpg           OK (14 bytes)
[3/4] http://127.0.0.1:55964/no-existe.png ERROR (Error HTTP 404)
[4/4] http://127.0.0.1:55964/archivo.txt ERROR (Tipo de contenido no es imagen (text/plain; charset=UTF-8))

---------------------------------------
Descargas exitosas: 2
Descargas fallidas: 3
```

```csv
URL de imagen,Archivo local,Estado,Tamaño (bytes)
"data:image/png;base64,AAAA",—,"Referencia rechazada: Esquema no admitido: 'data:image/png;base64,AAAA'",0
http://127.0.0.1:55964/assets/logo.png,imagen_001.png,Correcto,24
http://127.0.0.1:55964/fotos/paisaje.jpg,imagen_002.jpg,Correcto,14
http://127.0.0.1:55964/no-existe.png,—,Error HTTP 404,0
http://127.0.0.1:55964/archivo.txt,—,Tipo de contenido no es imagen (text/plain; charset=UTF-8),0
```

---

## 6. Respuestas a las preguntas de reflexión (Sección 8)

1. **¿Qué responsabilidad desempeña la aplicación dentro de una arquitectura cliente-servidor?**  
   Actúa como el **cliente HTTP**: formula peticiones `GET` al servidor web para obtener primero el documento HTML y después cada recurso de imagen referenciado, interpreta las respuestas y encabezados y almacena los archivos localmente.

2. **¿Qué diferencias existen entre `URL`, `URLConnection` y `HttpURLConnection`?**  
   - `URL` solo **representa la dirección** de un recurso (protocolo, servidor, puerto, ruta) y no abre comunicación de red por sí misma.  
   - `URLConnection` es la clase abstracta genérica que representa un enlace de comunicación con ese recurso (permite configurar timeouts, encabezados y obtener `InputStream`/`ContentType`).  
   - `HttpURLConnection` es la subclase específica de HTTP/HTTPS que añade capacidades propias del protocolo, como `setRequestMethod()`, `getResponseCode()`, control de redirecciones y `disconnect()`.

3. **¿Qué sucede al invocar `openConnection()`?**  
   Crea y devuelve un objeto `URLConnection` (o `HttpURLConnection`) en memoria **sin abrir todavía el socket de red**, lo cual permite configurar previamente el método HTTP, encabezados y tiempos máximos de espera.

4. **¿Qué operaciones provocan que la conexión se establezca realmente?**  
   Invocar explícitamente `connect()` o cualquier método que requiera intercambiar datos con el servidor, como `getResponseCode()`, `getContentType()`, `getHeaderField()` o `getInputStream()`.

5. **¿Por qué una página HTML puede requerir múltiples conexiones?**  
   Porque el documento HTML únicamente contiene el marcado textual y referencias (`src`, `href`) a recursos externos; cada imagen, hoja de estilos o script reside en su propia URL y debe solicitarse por separado al servidor (o a servidores distintos).

6. **¿Cuál es la diferencia entre `getInputStream()` y `getContentType()`?**  
   `getContentType()` consulta el valor del encabezado HTTP `Content-Type` (metadato que indica el tipo MIME y opcionalmente la codificación, como `text/html; charset=UTF-8` o `image/png`), mientras que `getInputStream()` abre el flujo de bytes para leer el **cuerpo real** de la respuesta.

7. **¿Por qué distinguir recursos textuales y binarios?**  
   El HTML es texto codificado en caracteres (UTF-8, ISO-8859-1) y se lee con `InputStreamReader` + `BufferedReader` para interpretar líneas y cadenas. Las imágenes (PNG, JPEG, WebP) son secuencias exactas de bytes binarios: leerlas como texto con `BufferedReader` alteraría secuencias de bytes inválidas y saltos de línea, corrompiendo el archivo; por eso deben copiarse directamente mediante `InputStream` y `OutputStream`.

8. **¿Para qué sirven los tiempos máximos de conexión y lectura?**  
   `setConnectTimeout` limita cuánto tiempo espera el cliente a que el servidor acepte la conexión TCP, y `setReadTimeout` limita cuánto espera por datos una vez conectado; ambos evitan que la aplicación quede bloqueada indefinidamente si un servidor está caído, saturado o lento.

9. **¿Qué limitaciones tiene analizar HTML mediante expresiones regulares?**  
   HTML no es un lenguaje regular: las expresiones regulares fallan o se vuelven frágiles ante etiquetas comentadas, atributos sin comillas o con comillas escapadas, saltos de línea inusuales, contenido dentro de `<script>`/`<noscript>`, atributos `srcset` y nodos generados dinámicamente con JavaScript. *(Además, si se intentara descargar `logo.png` directamente sin resolver contra la URL base, fallaría con `MalformedURLException` por carecer de protocolo y host; y ante un código HTTP 404 —recurso no encontrado—, la conexión TCP funciona pero el servidor responde con error y `getInputStream()` lanza `FileNotFoundException` si no se comprueba antes `getResponseCode()`).*

10. **¿Cómo podría implementarse la descarga concurrente usando únicamente la API estándar de Java?**  
    Creando un pool fijo de hilos con `ExecutorService` (`Executors.newFixedThreadPool(n)`), enviando cada descarga de imagen como un `Callable<ResultadoDescarga>` (con su propia instancia independiente de `HttpURLConnection` y un `AtomicInteger` para numeración segura sin colisiones), recolectando los resultados con `Future<ResultadoDescarga>` y cerrando ordenadamente el pool mediante `shutdown()` y `awaitTermination()`.
