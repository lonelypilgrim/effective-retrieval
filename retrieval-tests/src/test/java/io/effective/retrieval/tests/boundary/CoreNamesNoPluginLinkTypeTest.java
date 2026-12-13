package io.effective.retrieval.tests.boundary;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T012, Constitution I, research R3): core reads the {@code defaultWalk}/{@code sites} field
 * convention and never the Java plugin's link type or its {@code importOnly} field. A walker that special-cased
 * {@code references_type} by name would compile, pass every behavioural test, and break plugin-first modularity;
 * this scan is the only thing that notices.
 */
class CoreNamesNoPluginLinkTypeTest {

    /** The modules that must stay plugin-agnostic. */
    static final List<String> CORE_MODULES = List.of("retrieval-core-api", "retrieval-graph-snapshot",
            "retrieval-core-runtime", "retrieval-mcp", "retrieval-cli");

    static final List<String> FORBIDDEN = List.of("references_type", "importOnly");

    /**
     * Files allowed to carry a forbidden literal, listed explicitly (an exemption a reader cannot see is how an
     * audit rots). Only tool descriptions qualify (contracts/impact-control.md): {@code impact}'s schema tells an
     * agent which links {@code includeImportOnly} admits today. Code and comments stay generic.
     */
    static final List<String> EXEMPT_FILES = List.of("retrieval-mcp/src/main/resources/mcp/tools/impact.schema.json");

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        while (here != null && !(Files.exists(here.resolve("pom.xml")) && Files.exists(here.resolve("retrieval-core-runtime")))) {
            here = here.getParent();
        }
        return here;
    }

    /** Every {@code module/src/main/**} file under {@code root} containing a forbidden literal, as relative paths. */
    static List<String> offenders(Path root) {
        List<String> offenders = new ArrayList<>();
        for (String module : CORE_MODULES) {
            Path main = root.resolve(module).resolve("src/main");
            if (!Files.isDirectory(main)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(main)) {
                for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                    String relative = root.relativize(file).toString().replace('\\', '/');
                    if (EXEMPT_FILES.contains(relative)) {
                        continue;
                    }
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    for (String literal : FORBIDDEN) {
                        if (text.contains(literal)) {
                            offenders.add(relative + " names " + literal);
                        }
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return offenders;
    }

    @Test
    @DisplayName("no core module's main sources name references_type or importOnly")
    void coreNeverNamesThePluginLinkType() {
        Path root = repoRoot();
        assertThat(root).as("repository root must be locatable from the test working directory").isNotNull();
        for (String module : CORE_MODULES) {
            assertThat(root.resolve(module).resolve("src/main"))
                    .as("core module %s must exist — if it moved, this audit must move with it", module)
                    .isDirectory();
        }
        assertThat(offenders(root)).isEmpty();
    }

    @Test
    @DisplayName("sabotage: a literal planted in a core file is reported")
    void plantedLiteralIsCaught(@TempDir Path copy) throws IOException {
        Path planted = copy.resolve("retrieval-graph-snapshot/src/main/java/x/Walker.java");
        Files.createDirectories(planted.getParent());
        Files.writeString(planted, "class Walker { boolean skip(String t) { return \"references_type\".equals(t); } }");
        Path resource = copy.resolve("retrieval-mcp/src/main/resources/mcp/tools/x.json");
        Files.createDirectories(resource.getParent());
        Files.writeString(resource, "{\"importOnly\": true}");

        assertThat(offenders(copy)).containsExactly(
                "retrieval-graph-snapshot/src/main/java/x/Walker.java names references_type",
                "retrieval-mcp/src/main/resources/mcp/tools/x.json names importOnly");
    }
}
