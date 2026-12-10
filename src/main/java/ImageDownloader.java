import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Aplicación Java de línea de comandos que obtiene un documento HTML mediante
 * {@link URL}, {@link URLConnection} y {@link HttpURLConnection}, identifica
 * las etiquetas {@code <img>}, resuelve sus direcciones relativas y descarga
 * cada imagen en formato binario generando un reporte {@code descargas.csv}.
 */
public class ImageDownloader {

    public static final int CONNECT_TIMEOUT_MS = 10_000;
    public static final int READ_TIMEOUT_MS = 15_000;
    public static final long MAX_IMAGE_BYTES = 10L * 1024L * 1024L; // 10 MB
    private static final int BUFFER_SIZE = 8192;
    private static final int MAX_REDIRECTS = 3;
    private static final String USER_AGENT = "ImageDownloader/1.0 (Java URLConnection)";

    private static final Pattern CHARSET_PATTERN =
            Pattern.compile("charset\\s*=\\s*\"?([^;\\s\"]+)\"?", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMG_PATTERN =
            Pattern.compile("<img\\b[^>]*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SRC_PATTERN =
            Pattern.compile("\\bsrc\\s*=\\s*([\"'])(.*?)\\1", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Map<String, String> MIME_TO_EXTENSION;

    static {
        Map<String, String> mapa = new HashMap<>();
        mapa.put("image/png", ".png");
        mapa.put("image/jpeg", ".jpg");
        mapa.put("image/jpg", ".jpg");
        mapa.put("image/gif", ".gif");
        mapa.put("image/webp", ".webp");
        mapa.put("image/bmp", ".bmp");
        mapa.put("image/x-icon", ".ico");
        mapa.put("image/vnd.microsoft.icon", ".ico");
        mapa.put("image/svg+xml", ".svg");
        MIME_TO_EXTENSION = Collections.unmodifiableMap(mapa);
    }

    /** Registro del resultado de cada descarga individual para consola y CSV. */
    public static class ResultadoDescarga {
        private final String urlImagen;
        private final String archivoLocal;
        private final boolean exitosa;
        private final String estado;
        private final long bytesDescargados;

        public ResultadoDescarga(String urlImagen, String archivoLocal, boolean exitosa, String estado, long bytesDescargados) {
            this.urlImagen = urlImagen;
            this.archivoLocal = archivoLocal;
            this.exitosa = exitosa;
            this.estado = estado;
            this.bytesDescargados = bytesDescargados;
        }

        public String getUrlImagen() { return urlImagen; }
        public String getArchivoLocal() { return archivoLocal; }
        public boolean isExitosa() { return exitosa; }
        public String getEstado() { return estado; }
        public long getBytesDescargados() { return bytesDescargados; }
    }

    public static void main(String[] args) {
        if (args.length < 1 || args.length > 2) {
            System.err.println("Uso: java ImageDownloader <URL> [directorio_salida]");
            System.exit(1);
        }

        Path directorioSalida = args.length == 2 ? Path.of(args[1]) : Path.of("imagenes");

        System.out.println("ImageDownloader");
        System.out.println("---------------------------------------");

        URL urlPagina;
        try {
            urlPagina = validarURL(args[0]);
        } catch (IllegalArgumentException | MalformedURLException e) {
            System.err.println("Error de URL: " + e.getMessage());
            System.exit(2);
            return;
        }

        System.out.println("Conectando con: " + urlPagina);

        String html;
        try {
            html = obtenerHTML(urlPagina);
        } catch (IOException e) {
            System.err.println("Error al obtener la página HTML: " + e.getMessage());
            System.exit(3);
            return;
        }

        System.out.println("\nAnalizando documento HTML...");
        Set<String> referencias = extraerImagenes(html);

        // Resolver y deduplicar por URL final absoluta
        Set<String> urlsUnicas = new LinkedHashSet<>();
        List<URL> urlsResueltas = new ArrayList<>();
        List<ResultadoDescarga> resultados = new ArrayList<>();

        for (String ref : referencias) {
            try {
                URL urlImagen = resolverImagen(urlPagina, ref);
                if (urlsUnicas.add(urlImagen.toString())) {
                    urlsResueltas.add(urlImagen);
                }
            } catch (IllegalArgumentException | MalformedURLException e) {
                resultados.add(new ResultadoDescarga(ref, "—", false, "Referencia rechazada: " + e.getMessage(), 0));
            }
        }

        int total = urlsResueltas.size();
        System.out.println("\nImágenes encontradas: " + total + "\n");

        if (total == 0) {
            System.out.println("No se encontraron imágenes descargables en el documento HTML.");
        }

        int exitosas = 0;
        int fallidas = resultados.size();

        try {
            Files.createDirectories(directorioSalida);
        } catch (IOException e) {
            System.err.println("No se pudo crear el directorio de salida '" + directorioSalida + "': " + e.getMessage());
            System.exit(4);
            return;
        }

        for (int i = 0; i < total; i++) {
            URL urlImagen = urlsResueltas.get(i);
            int numero = i + 1;
            ResultadoDescarga res = descargarImagenDetallado(urlImagen, directorioSalida, numero, MAX_IMAGE_BYTES);
            resultados.add(res);
            if (res.isExitosa()) {
                exitosas++;
                System.out.printf("[%d/%d] %-24s OK (%d bytes)%n",
                        numero, total, res.getArchivoLocal(), res.getBytesDescargados());
            } else {
                fallidas++;
                System.out.printf("[%d/%d] %-24s ERROR (%s)%n",
                        numero, total, urlImagen, res.getEstado());
            }
        }

        Path rutaCsv = directorioSalida.resolve("descargas.csv");
        try {
            generarReporteCsv(resultados, rutaCsv);
        } catch (IOException e) {
            System.err.println("Advertencia: no se pudo generar descargas.csv: " + e.getMessage());
        }

        System.out.println("\n---------------------------------------");
        System.out.println("Descargas exitosas: " + exitosas);
        System.out.println("Descargas fallidas: " + fallidas);
        System.out.println("Directorio: " + directorioSalida + "/");
        System.out.println("Reporte CSV: " + rutaCsv);
    }

    /**
     * Valida que el argumento corresponda a una URL HTTP/HTTPS sintácticamente válida con host.
     */
    public static URL validarURL(String argumento) throws MalformedURLException {
        if (argumento == null || argumento.isBlank()) {
            throw new IllegalArgumentException("La URL proporcionada está vacía.");
        }

        URI uri;
        try {
            uri = URI.create(argumento.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("URL inválida: " + e.getMessage(), e);
        }

        String esquema = uri.getScheme();
        if (esquema == null || (!esquema.equalsIgnoreCase("http") && !esquema.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException(
                "Protocolo no admitido ('" + esquema + "'). Solo se permiten HTTP y HTTPS."
            );
        }

        URL url = uri.toURL();
        if (url.getHost() == null || url.getHost().isBlank()) {
            throw new IllegalArgumentException("La URL no contiene un nombre de servidor (host) válido.");
        }

        return url;
    }

    /**
     * Abre una conexión HTTP/HTTPS usando {@link URL#openConnection()}, verifica el código de respuesta,
     * detecta la codificación declarada en {@code Content-Type} y devuelve el documento HTML completo.
     */
    public static String obtenerHTML(URL url) throws IOException {
        HttpURLConnection connection = abrirConexionHttp(url);
        try {
            int codigo = connection.getResponseCode();
            String contentType = connection.getContentType();

            System.out.println("\nCódigo HTTP: " + codigo);
            System.out.println("Tipo de contenido: " + (contentType != null ? contentType : "desconocido"));

            if (codigo < 200 || codigo >= 300) {
                throw new IOException("Respuesta HTTP no exitosa al obtener HTML: código " + codigo);
            }

            Charset charset = extraerCharset(contentType);
            StringBuilder html = new StringBuilder();
            try (InputStream input = connection.getInputStream();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(input, charset))) {
                String linea;
                while ((linea = reader.readLine()) != null) {
                    html.append(linea).append('\n');
                }
            }
            return html.toString();
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Identifica etiquetas {@code <img>} y extrae los valores {@code src} en un {@link Set} sin duplicados.
     */
    public static Set<String> extraerImagenes(String html) {
        Set<String> referencias = new LinkedHashSet<>();
        if (html == null || html.isBlank()) {
            return referencias;
        }

        Matcher imgMatcher = IMG_PATTERN.matcher(html);
        while (imgMatcher.find()) {
            String etiqueta = imgMatcher.group();
            Matcher srcMatcher = SRC_PATTERN.matcher(etiqueta);
            if (srcMatcher.find()) {
                String src = srcMatcher.group(2).trim();
                if (!src.isEmpty()) {
                    referencias.add(src);
                }
            }
        }
        return referencias;
    }

    /**
     * Resuelve una referencia relativa o absoluta respecto a la URL base de la página.
     * Solo acepta HTTP y HTTPS; rechaza referencias vacías y esquemas como {@code data:} o {@code javascript:}.
     */
    public static URL resolverImagen(URL urlPagina, String referencia) throws MalformedURLException {
        if (urlPagina == null) {
            throw new IllegalArgumentException("La URL base de la página no puede ser nula.");
        }
        if (referencia == null || referencia.isBlank()) {
            throw new IllegalArgumentException("La referencia de imagen está vacía.");
        }

        String limpia = referencia.trim();
        String lower = limpia.toLowerCase();
        if (lower.startsWith("data:") || lower.startsWith("javascript:") || lower.startsWith("mailto:")
                || lower.startsWith("blob:") || lower.startsWith("about:")) {
            throw new IllegalArgumentException("Esquema no admitido: '" + limpia + "'");
        }

        URL resuelta = new URL(urlPagina, limpia);
        String protocolo = resuelta.getProtocol();
        if (!"http".equalsIgnoreCase(protocolo) && !"https".equalsIgnoreCase(protocolo)) {
            throw new IllegalArgumentException("Protocolo no admitido tras resolver: '" + protocolo + "'");
        }
        if (resuelta.getHost() == null || resuelta.getHost().isBlank()) {
            throw new IllegalArgumentException("La URL resuelta no contiene un servidor válido: " + resuelta);
        }
        return resuelta;
    }

    /**
     * Descarga una imagen mediante {@link URL#openConnection()} aplicando validación HTTP,
     * verificación MIME {@code image/*}, límite de 10 MB y protección contra sobrescritura.
     *
     * @param urlImagen  URL absoluta de la imagen
     * @param directorio carpeta destino
     * @param numero     número consecutivo sugerido
     * @return {@code true} si la descarga fue exitosa, {@code false} en caso contrario
     */
    public static boolean descargarImagen(URL urlImagen, Path directorio, int numero) {
        return descargarImagenDetallado(urlImagen, directorio, numero, MAX_IMAGE_BYTES).isExitosa();
    }

    /**
     * Versión detallada de {@link #descargarImagen(URL, Path, int)} que devuelve el estado y bytes leídos
     * para el reporte {@code descargas.csv} y permite inyectar un límite personalizado en pruebas.
     */
    public static ResultadoDescarga descargarImagenDetallado(
            URL urlImagen, Path directorio, int numero, long limiteBytes) {
        HttpURLConnection connection = null;
        Path destino = null;
        boolean archivoCreado = false;

        try {
            Files.createDirectories(directorio);
            connection = abrirConexionHttp(urlImagen);

            int codigo = connection.getResponseCode();
            if (codigo < 200 || codigo >= 300) {
                return new ResultadoDescarga(urlImagen.toString(), "—", false, "Error HTTP " + codigo, 0);
            }

            String contentType = connection.getContentType();
            String mimeBase = normalizarMime(contentType);
            if (mimeBase == null || !mimeBase.startsWith("image/")) {
                return new ResultadoDescarga(
                    urlImagen.toString(), "—", false,
                    "Tipo de contenido no es imagen (" + (contentType != null ? contentType : "desconocido") + ")",
                    0
                );
            }

            String extension = obtenerExtensionPorMime(mimeBase);
            if (extension == null) {
                return new ResultadoDescarga(
                    urlImagen.toString(), "—", false,
                    "Tipo MIME de imagen no soportado (" + mimeBase + ")", 0
                );
            }

            long contentLength = connection.getContentLengthLong();
            if (contentLength > limiteBytes) {
                return new ResultadoDescarga(
                    urlImagen.toString(), "—", false,
                    "Excede el límite máximo (" + contentLength + " > " + limiteBytes + " bytes)", 0
                );
            }

            destino = obtenerRutaSinSobrescritura(directorio, numero, extension);

            long totalLeido = 0;
            try (InputStream input = connection.getInputStream();
                 OutputStream output = Files.newOutputStream(destino, StandardOpenOption.CREATE_NEW)) {
                archivoCreado = true;
                byte[] buffer = new byte[BUFFER_SIZE];
                int bytesLeidos;
                while ((bytesLeidos = input.read(buffer)) != -1) {
                    totalLeido += bytesLeidos;
                    if (totalLeido > limiteBytes) {
                        throw new IOException("La imagen superó el límite máximo de " + limiteBytes + " bytes durante la descarga.");
                    }
                    output.write(buffer, 0, bytesLeidos);
                }
            }

            if (totalLeido == 0) {
                Files.deleteIfExists(destino);
                return new ResultadoDescarga(urlImagen.toString(), "—", false, "Respuesta de imagen vacía (0 bytes)", 0);
            }

            return new ResultadoDescarga(urlImagen.toString(), destino.getFileName().toString(), true, "Correcto", totalLeido);
        } catch (IOException e) {
            if (archivoCreado && destino != null) {
                try {
                    Files.deleteIfExists(destino);
                } catch (IOException ignored) {
                    // Mejor esfuerzo al limpiar archivos parciales
                }
            }
            return new ResultadoDescarga(urlImagen.toString(), "—", false, e.getMessage(), 0);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * Calcula una ruta de archivo consecutiva segura ({@code imagen_001.png}, etc.)
     * evitando sobrescribir cualquier archivo ya existente en el directorio.
     */
    public static Path obtenerRutaSinSobrescritura(Path directorio, int numeroBase, String extension) throws IOException {
        Path candidato = directorio.resolve(String.format("imagen_%03d%s", numeroBase, extension));
        if (!Files.exists(candidato)) {
            return candidato;
        }
        int sufijo = 1;
        while (sufijo < 10_000) {
            Path alternativo = directorio.resolve(String.format("imagen_%03d_%d%s", numeroBase, sufijo, extension));
            if (!Files.exists(alternativo)) {
                return alternativo;
            }
            sufijo++;
        }
        throw new FileAlreadyExistsException("No se encontró un nombre disponible para la imagen " + numeroBase);
    }

    /**
     * Genera el reporte {@code descargas.csv} con las columnas requeridas en la actividad complementaria.
     */
    public static void generarReporteCsv(List<ResultadoDescarga> resultados, Path rutaCsv) throws IOException {
        try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(rutaCsv, StandardCharsets.UTF_8))) {
            writer.println("URL de imagen,Archivo local,Estado,Tamaño (bytes)");
            for (ResultadoDescarga r : resultados) {
                writer.printf("%s,%s,%s,%d%n",
                        escaparCsv(r.getUrlImagen()),
                        escaparCsv(r.getArchivoLocal()),
                        escaparCsv(r.getEstado()),
                        r.getBytesDescargados());
            }
        }
    }

    private static String escaparCsv(String valor) {
        if (valor == null) {
            return "";
        }
        if (valor.contains(",") || valor.contains("\"") || valor.contains("\n")) {
            return "\"" + valor.replace("\"", "\"\"") + "\"";
        }
        return valor;
    }

    private static String normalizarMime(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        int puntoYComa = contentType.indexOf(';');
        String base = puntoYComa >= 0 ? contentType.substring(0, puntoYComa) : contentType;
        return base.trim().toLowerCase();
    }

    public static String obtenerExtensionPorMime(String mimeBase) {
        return MIME_TO_EXTENSION.get(mimeBase);
    }

    /**
     * Abre una conexión {@link HttpURLConnection} mediante {@link URL#openConnection()}
     * con tiempos máximos configurados y validación controlada de redirecciones HTTP/HTTPS.
     */
    protected static HttpURLConnection abrirConexionHttp(URL urlInicial) throws IOException {
        URL actual = urlInicial;

        for (int salto = 0; salto <= MAX_REDIRECTS; salto++) {
            URLConnection rawConnection = actual.openConnection();
            if (!(rawConnection instanceof HttpURLConnection)) {
                throw new IOException("La URL no produjo una conexión HTTP válida: " + actual);
            }

            HttpURLConnection conn = (HttpURLConnection) rawConnection;
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);

            int codigo = conn.getResponseCode();
            if (esRedireccion(codigo)) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isBlank()) {
                    throw new IOException("Redirección HTTP " + codigo + " sin encabezado Location.");
                }
                if (salto == MAX_REDIRECTS) {
                    throw new IOException("Se excedió el máximo de redirecciones permitidas (" + MAX_REDIRECTS + ").");
                }
                URL destino = new URL(actual, location.trim());
                actual = validarURL(destino.toString());
                continue;
            }
            return conn;
        }
        throw new IOException("No se pudo completar la conexión HTTP para: " + urlInicial);
    }

    private static boolean esRedireccion(int codigo) {
        return codigo == HttpURLConnection.HTTP_MOVED_PERM
                || codigo == HttpURLConnection.HTTP_MOVED_TEMP
                || codigo == HttpURLConnection.HTTP_SEE_OTHER
                || codigo == 307
                || codigo == 308;
    }

    /**
     * Extrae la codificación declarada en {@code Content-Type}, usando UTF-8 por defecto.
     */
    public static Charset extraerCharset(String contentType) {
        if (contentType != null) {
            Matcher matcher = CHARSET_PATTERN.matcher(contentType);
            if (matcher.find()) {
                String nombre = matcher.group(1).trim();
                try {
                    return Charset.forName(nombre);
                } catch (IllegalCharsetNameException | UnsupportedCharsetException ignored) {
                    // Respaldo seguro a UTF-8
                }
            }
        }
        return StandardCharsets.UTF_8;
    }
}
