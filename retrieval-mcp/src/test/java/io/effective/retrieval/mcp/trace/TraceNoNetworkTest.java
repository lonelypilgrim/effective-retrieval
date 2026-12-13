package io.effective.retrieval.mcp.trace;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (SC-006, FR-012): the trace path opens no network connection.
 *
 * <p>Asserted structurally against the compiled classes, because the runtime alternative is
 * vacuous: {@code assertDoesNotThrow(...)} passes whether or not a socket was opened, and Java has
 * no {@code SecurityManager} left to intercept one. A class-file constant-pool scan FAILS if
 * anybody adds a networking reference to this package, which is the property SC-006 actually wants
 * -- "enforced rather than argued", in the spec's words.
 */
class TraceNoNetworkTest {

    /** Networking entry points that would appear in a class's constant pool if referenced. */
    private static final List<String> FORBIDDEN = List.of(
            "java/net/Socket",
            "java/net/URL",
            "java/net/URI",
            "java/net/http",
            "java/net/InetAddress",
            "java/net/DatagramSocket",
            "java/nio/channels/SocketChannel",
            "java/nio/channels/DatagramChannel",
            "jdk/internal/net");

    private static Path packageClassesDirectory() throws IOException {
        URL marker = TraceNoNetworkTest.class.getResource("/mcp/trace/tool-classes.json");
        assertThat(marker).as("committed trace resources must be on the test classpath").isNotNull();
        // .../retrieval-mcp/target/classes/mcp/trace/tool-classes.json
        Path resource = Path.of(marker.getPath());
        Path classes = resource.getParent().getParent().getParent();
        return classes.resolve("io/effective/retrieval/mcp/trace");
    }

    @Test
    void noClassInTheTracePackageReferencesANetworkingApi() throws IOException {
        Path directory = packageClassesDirectory();
        assertThat(Files.isDirectory(directory))
                .as("compiled trace classes not found at %s", directory)
                .isTrue();

        List<String> offenders = new ArrayList<>();
        int scanned = 0;
        try (var stream = Files.list(directory)) {
            for (Path classFile : stream.filter(p -> p.toString().endsWith(".class")).toList()) {
                scanned++;
                String constants = new String(Files.readAllBytes(classFile), StandardCharsets.ISO_8859_1);
                for (String forbidden : FORBIDDEN) {
                    if (constants.contains(forbidden)) {
                        offenders.add(classFile.getFileName() + " -> " + forbidden);
                    }
                }
            }
        }

        assertThat(scanned)
                .as("the scan must actually have read the production classes, or it certifies nothing")
                .isGreaterThanOrEqualTo(8);
        assertThat(offenders)
                .as("a trace class opened a network path; the record must never leave the machine")
                .isEmpty();
    }

    @Test
    void theScanWouldActuallyFailOnANetworkingReference() throws IOException {
        // Negative control. Feature 360 shipped three controls that could not fail; this one is
        // shown to fire by scanning a class that DOES reference java/net.
        URL marker = TraceNoNetworkTest.class.getResource(
                "/io/effective/retrieval/mcp/trace/TraceNoNetworkTest.class");
        assertThat(marker).isNotNull();

        String constants = new String(Files.readAllBytes(Path.of(marker.getPath())),
                StandardCharsets.ISO_8859_1);

        assertThat(constants)
                .as("this test class imports java.net.URL, so the detector must see it here")
                .contains("java/net/URL");
    }
}
