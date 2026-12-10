import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;

/**
 * Aplicación de línea de comandos para descargar imágenes de una página web
 * utilizando exclusivamente {@link URL}, {@link java.net.URLConnection} y
 * {@link java.net.HttpURLConnection}.
 */
public class ImageDownloader {

    public static void main(String[] args) {
        if (args.length < 1 || args.length > 2) {
            System.err.println("Uso: java ImageDownloader <URL> [directorio_salida]");
            System.exit(1);
        }

        try {
            URL url = validarURL(args[0]);
            System.out.println("Protocolo: " + url.getProtocol());
            System.out.println("Servidor:  " + url.getHost());
            System.out.println("Puerto:    " + url.getPort());
            System.out.println("Ruta:      " + url.getPath());
        } catch (IllegalArgumentException | MalformedURLException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(2);
        }
    }

    /**
     * Valida que el argumento corresponda a una URL sintácticamente correcta
     * con protocolo HTTP o HTTPS y un servidor (host) válido.
     *
     * @param argumento cadena recibida desde la línea de comandos
     * @return objeto {@link URL} validado
     * @throws MalformedURLException    si no puede convertirse a URL
     * @throws IllegalArgumentException si la URL está vacía, es inválida, usa un protocolo no permitido o carece de host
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
}
