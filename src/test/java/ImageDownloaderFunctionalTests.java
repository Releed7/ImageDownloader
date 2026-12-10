import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Suite de pruebas funcionales (P01 a P12 + actividad complementaria) que levanta
 * un servidor HTTP local autorizado con {@link HttpServer} (API estándar del JDK)
 * y valida cada requisito de {@link ImageDownloader} sin bibliotecas externas.
 */
public class ImageDownloaderFunctionalTests {

    // Cabeceras mínimas válidas de PNG y JPEG para pruebas binarias reales
    private static final byte[] SAMPLE_PNG = {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01
    };
    private static final byte[] SAMPLE_JPG = {
        (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
        (byte) 0xFF, (byte) 0xD9
    };

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        String baseUrl = "http://127.0.0.1:" + port;

        server.createContext("/vacia.html", ex -> {
            byte[] body = "<html><body><h1>Sin imágenes</h1></body></html>".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(body); }
        });

        server.createContext("/noticias/galeria.html", ex -> {
            String html = "<html><body>"
                + "<img src=\"" + baseUrl + "/assets/logo.png\" alt=\"Logo\">"
                + "<img src=\"../fotos/paisaje.jpg\" alt=\"Paisaje\">"
                + "<img src=\"" + baseUrl + "/assets/logo.png\" alt=\"Logo duplicado\">"
                + "<img src=\"/no-existe.png\" alt=\"404\">"
                + "<img src=\"/archivo.txt\" alt=\"No es imagen\">"
                + "<img src=\"data:image/png;base64,AAAA\" alt=\"Data URI\">"
                + "</body></html>";
            byte[] body = html.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(body); }
        });

        server.createContext("/assets/logo.png", ex -> {
            ex.getResponseHeaders().set("Content-Type", "image/png");
            ex.sendResponseHeaders(200, SAMPLE_PNG.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(SAMPLE_PNG); }
        });

        server.createContext("/fotos/paisaje.jpg", ex -> {
            ex.getResponseHeaders().set("Content-Type", "image/jpeg");
            ex.sendResponseHeaders(200, SAMPLE_JPG.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(SAMPLE_JPG); }
        });

        server.createContext("/archivo.txt", ex -> {
            byte[] body = "Esto no es una imagen".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(body); }
        });

        server.createContext("/grande.png", ex -> {
            // Envía 200 KB en modo chunked (sin Content-Length) para probar el límite real de bytes leídos
            ex.getResponseHeaders().set("Content-Type", "image/png");
            ex.sendResponseHeaders(200, 0);
            byte[] chunk = new byte[1024];
            try (OutputStream os = ex.getResponseBody()) {
                for (int i = 0; i < 200; i++) {
                    os.write(chunk);
                }
            }
        });

        server.start();
        Path tempDir = Files.createTempDirectory("imagedownloader-tests-");

        try {
            // P01: Sin argumentos (probamos invocando proceso externo para verificar exit code y mensaje)
            runTest("P01: Sin argumentos muestra uso y sale con error", () -> {
                Process p = new ProcessBuilder("java", "-cp", "out", "ImageDownloader")
                        .redirectErrorStream(true).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                int code = p.waitFor();
                assertTrue(code != 0 && out.contains("Uso: java ImageDownloader"), "Salida inesperada: " + out);
            });

            // P02: URL inválida
            runTest("P02: URL inválida lanza IllegalArgumentException", () -> {
                boolean lanzo = false;
                try {
                    ImageDownloader.validarURL("http://[url invalida");
                } catch (IllegalArgumentException | MalformedURLException e) {
                    lanzo = true;
                }
                assertTrue(lanzo, "Debió rechazar la URL inválida");
            });

            // P03: Protocolo no admitido
            runTest("P03: Protocolo no admitido (ftp) es rechazado", () -> {
                boolean lanzo = false;
                try {
                    ImageDownloader.validarURL("ftp://ejemplo.org/index.html");
                } catch (IllegalArgumentException e) {
                    lanzo = e.getMessage().contains("Protocolo no admitido");
                }
                assertTrue(lanzo, "Debió rechazar ftp://");
            });

            // P04: HTML sin imágenes
            runTest("P04: HTML sin imágenes reporta 0 referencias", () -> {
                String html = ImageDownloader.obtenerHTML(new URL(baseUrl + "/vacia.html"));
                Set<String> refs = ImageDownloader.extraerImagenes(html);
                assertTrue(refs.isEmpty(), "Esperaba 0 imágenes, obtuvo " + refs.size());
            });

            // P05: URL absoluta de imagen
            runTest("P05: Descarga de imagen con URL absoluta (PNG)", () -> {
                Path dir = tempDir.resolve("p05");
                ImageDownloader.ResultadoDescarga res = ImageDownloader.descargarImagenDetallado(
                        new URL(baseUrl + "/assets/logo.png"), dir, 1, ImageDownloader.MAX_IMAGE_BYTES);
                assertTrue(res.isExitosa(), "Falló descarga: " + res.getEstado());
                assertTrue("imagen_001.png".equals(res.getArchivoLocal()), "Nombre inesperado: " + res.getArchivoLocal());
                assertTrue(Files.size(dir.resolve("imagen_001.png")) == SAMPLE_PNG.length, "Tamaño PNG no coincide");
            });

            // P06: URL relativa de imagen
            runTest("P06: Resolución y descarga de URL relativa (../fotos/paisaje.jpg)", () -> {
                URL pagina = new URL(baseUrl + "/noticias/galeria.html");
                URL resuelta = ImageDownloader.resolverImagen(pagina, "../fotos/paisaje.jpg");
                assertTrue((baseUrl + "/fotos/paisaje.jpg").equals(resuelta.toString()), "Resolución incorrecta: " + resuelta);
                Path dir = tempDir.resolve("p06");
                ImageDownloader.ResultadoDescarga res = ImageDownloader.descargarImagenDetallado(
                        resuelta, dir, 2, ImageDownloader.MAX_IMAGE_BYTES);
                assertTrue(res.isExitosa() && "imagen_002.jpg".equals(res.getArchivoLocal()), "Falló JPEG relativo");
            });

            // P07: Imagen duplicada
            runTest("P07: Imagen duplicada se extrae y descarga una sola vez", () -> {
                String html = ImageDownloader.obtenerHTML(new URL(baseUrl + "/noticias/galeria.html"));
                Set<String> refs = ImageDownloader.extraerImagenes(html);
                long countLogo = refs.stream().filter(r -> r.endsWith("logo.png")).count();
                assertTrue(countLogo == 1, "logo.png debería aparecer 1 vez, apareció " + countLogo);
            });

            // P08: Imagen inexistente (HTTP 404)
            runTest("P08: Imagen inexistente (404) registra error sin detener la ejecución", () -> {
                Path dir = tempDir.resolve("p08");
                ImageDownloader.ResultadoDescarga res = ImageDownloader.descargarImagenDetallado(
                        new URL(baseUrl + "/no-existe.png"), dir, 1, ImageDownloader.MAX_IMAGE_BYTES);
                assertTrue(!res.isExitosa() && res.getEstado().contains("404"), "Esperaba error 404: " + res.getEstado());
            });

            // P09: Recurso que no es imagen (text/plain)
            runTest("P09: Recurso no imagen (text/plain) es rechazado por MIME", () -> {
                Path dir = tempDir.resolve("p09");
                ImageDownloader.ResultadoDescarga res = ImageDownloader.descargarImagenDetallado(
                        new URL(baseUrl + "/archivo.txt"), dir, 1, ImageDownloader.MAX_IMAGE_BYTES);
                assertTrue(!res.isExitosa() && res.getEstado().contains("no es imagen"), "Debió rechazar text/plain");
            });

            // P10: Servidor no disponible
            runTest("P10: Servidor no disponible lanza IOException controlada", () -> {
                int closedPort;
                try (ServerSocket ss = new ServerSocket(0)) {
                    closedPort = ss.getLocalPort();
                }
                boolean fallo = false;
                try {
                    ImageDownloader.obtenerHTML(new URL("http://127.0.0.1:" + closedPort + "/index.html"));
                } catch (IOException e) {
                    fallo = true;
                }
                assertTrue(fallo, "Debió lanzar IOException ante puerto cerrado");
            });

            // P11: Archivo mayor al límite (chunked sin Content-Length) + borrado de parcial
            runTest("P11: Archivo mayor al límite cancela descarga y elimina archivo parcial", () -> {
                Path dir = tempDir.resolve("p11");
                long limitePrueba = 50L * 1024L; // 50 KB vs 200 KB reales
                ImageDownloader.ResultadoDescarga res = ImageDownloader.descargarImagenDetallado(
                        new URL(baseUrl + "/grande.png"), dir, 1, limitePrueba);
                assertTrue(!res.isExitosa() && res.getEstado().contains("límite"), "Debió cancelar por límite: " + res.getEstado());
                assertTrue(!Files.exists(dir.resolve("imagen_001.png")), "No eliminó el archivo parcial");
            });

            // P12: Archivo existente no se sobrescribe
            runTest("P12: Archivo existente se conserva intacto y se asigna nombre alternativo", () -> {
                Path dir = tempDir.resolve("p12");
                Files.createDirectories(dir);
                Path existente = dir.resolve("imagen_001.png");
                byte[] original = "CONTENIDO_ORIGINAL".getBytes(StandardCharsets.UTF_8);
                Files.write(existente, original);

                ImageDownloader.ResultadoDescarga res = ImageDownloader.descargarImagenDetallado(
                        new URL(baseUrl + "/assets/logo.png"), dir, 1, ImageDownloader.MAX_IMAGE_BYTES);
                assertTrue(res.isExitosa(), "Falló descarga alternativa: " + res.getEstado());
                assertTrue("imagen_001_1.png".equals(res.getArchivoLocal()), "Esperaba imagen_001_1.png, fue " + res.getArchivoLocal());
                assertTrue(new String(Files.readAllBytes(existente), StandardCharsets.UTF_8).equals("CONTENIDO_ORIGINAL"),
                        "El archivo existente fue modificado");
            });

            // Prueba integral CLI + Actividad complementaria (2do argumento + descargas.csv)
            runTest("CLI + CSV: Ejecución completa con directorio personalizado y descargas.csv", () -> {
                Path dirCli = tempDir.resolve("galeria_cli");
                Process p = new ProcessBuilder(
                        "java", "-cp", "out", "ImageDownloader",
                        baseUrl + "/noticias/galeria.html", dirCli.toString()
                ).redirectErrorStream(true).start();
                String salida = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                int code = p.waitFor();
                assertTrue(code == 0, "Código CLI != 0:\n" + salida);
                Path csv = dirCli.resolve("descargas.csv");
                assertTrue(Files.exists(csv), "No se generó descargas.csv");
                List<String> lineas = Files.readAllLines(csv, StandardCharsets.UTF_8);
                assertTrue(lineas.size() >= 5, "CSV incompleto: " + lineas);
                System.out.println("\n--- Salida CLI completa ---\n" + salida);
                System.out.println("--- Contenido descargas.csv ---");
                lineas.forEach(System.out::println);
            });

        } finally {
            server.stop(0);
            try (Stream<Path> walk = Files.walk(tempDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (IOException ignored) {}
                });
            }
        }

        System.out.printf("%nResumen funcional: %d aprobadas, %d fallidas (Total: %d)%n",
                passed, failed, passed + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    @FunctionalInterface
    private interface TestCase {
        void run() throws Exception;
    }

    private static void runTest(String name, TestCase tc) {
        try {
            tc.run();
            System.out.println("[PASS] " + name);
            passed++;
        } catch (Throwable t) {
            System.out.println("[FAIL] " + name + " -> " + t.getMessage());
            failed++;
        }
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
