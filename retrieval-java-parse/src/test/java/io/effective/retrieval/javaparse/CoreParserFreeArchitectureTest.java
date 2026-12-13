package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 T027 (FR-016, plugin-first guard): {@code retrieval-core-api} and
 * {@code retrieval-core-runtime} production sources MUST NOT import {@code com.github.javaparser} or
 * {@code org.objectweb.asm}. The parse seam lives in this shared library; core holds the per-run
 * parse-state opaquely (an {@code Object}-valued {@code ParseRunState}), so the parser/bytecode types
 * never leak into core.
 */
class CoreParserFreeArchitectureTest {

    private static final List<String> FORBIDDEN = List.of(
            "import com.github.javaparser", "import org.objectweb.asm");

    @Test
    void coreModulesDoNotImportJavaParserOrAsm() throws IOException {
        Path repoRoot = repoRoot();
        for (String module : List.of("retrieval-core-api", "retrieval-core-runtime")) {
            Path mainSrc = repoRoot.resolve(module).resolve("src/main/java");
            assertThat(Files.isDirectory(mainSrc))
                    .as("expected source dir %s", mainSrc).isTrue();
            try (Stream<Path> files = Files.walk(mainSrc)) {
                List<String> offenders = files
                        .filter(Files::isRegularFile)
                        .filter(p -> p.toString().endsWith(".java"))
                        .filter(CoreParserFreeArchitectureTest::importsForbidden)
                        .map(Path::toString)
                        .toList();
                assertThat(offenders)
                        .as("%s must not import JavaParser/ASM", module)
                        .isEmpty();
            }
        }
    }

    private static boolean importsForbidden(Path file) {
        try {
            String source = Files.readString(file);
            return FORBIDDEN.stream().anyMatch(source::contains);
        } catch (IOException ex) {
            return false;
        }
    }

    /** Walk up from the module working directory to the repo root (the dir holding {@code pom.xml} + modules). */
    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isDirectory(dir.resolve("retrieval-core-api"))
                    && Files.isDirectory(dir.resolve("retrieval-core-runtime"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("could not locate repo root from " + Path.of("").toAbsolutePath());
    }
}
