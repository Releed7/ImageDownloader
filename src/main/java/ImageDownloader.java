import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Aplicación de línea de comandos para descargar imágenes de una página web
 * utilizando exclusivamente {@link URL}, {@link URLConnection} y {@link HttpURLConnection}.
 */
public class ImageDownloader {

    public static final int CONNECT_TIMEOUT_MS = 10_000;
    public static final int READ_TIMEOUT_MS = 15_000;
    private static final int MAX_REDIRECTS = 3;
    private static final String USER_AGENT = "ImageDownloader/1.0 (Java URLConnection)";

    private static final Pattern CHARSET_PATTERN =
            Pattern.compile("charset\\s*=\\s*\"?([^;\\s\"]+)\"?", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMG_PATTERN =
            Pattern.compile("<img\\b[^>]*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SRC_PATTERN =
            Pattern.compile("\\bsrc\\s*=\\s*([\"'])(.*?)\\1", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    public static void main(String[] args) {
        if (args.length < 1 || args.length > 2) {
            System.err.println("Uso: java ImageDownloader <URL> [directorio_salida]");
            System.exit(1);
        }

        try {
            URL url = validarURL(args[0]);
            System.out.println("Conectando con: " + url);
            String html = obtenerHTML(url);
            int limite = Math.min(500, html.length());
            System.out.println("\nVista previa HTML (" + limite + " caracteres):");
            System.out.println(html.substring(0, limite));
        } catch (IllegalArgumentException | IOException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(2);
        }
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

    /**
     * Identifica etiquetas {@code <img>} en el HTML y extrae las referencias del atributo {@code src}
     * en un {@link LinkedHashSet} para eliminar duplicados conservando el orden de aparición.
     *
     * @param html documento HTML completo
     * @return conjunto ordenado de valores {@code src} sin duplicados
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
     * Resuelve una referencia relativa o absoluta contra la URL de la página base.
     * Rechaza referencias vacías y esquemas distintos a HTTP/HTTPS (como {@code data:} o {@code javascript:}).
     *
     * @param urlPagina  URL base del documento HTML
     * @param referencia valor del atributo {@code src}
     * @return URL absoluta validada de la imagen
     * @throws MalformedURLException    si la URL resultante está mal formada
     * @throws IllegalArgumentException si la referencia es vacía o usa un esquema no admitido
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
            throw new IllegalArgumentException("Esquema de referencia no admitido: '" + limpia + "'");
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
}
