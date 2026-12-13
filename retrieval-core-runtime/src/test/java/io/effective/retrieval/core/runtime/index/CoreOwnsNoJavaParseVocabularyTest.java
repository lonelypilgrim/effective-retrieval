package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Feature 347 (T022, Constitution Principle I) — the plugin-first pin for the transient-slot design.
 *
 * <p>The source branch made core name the parse cache and the bytecode fact index so that
 * {@link RoleAssignmentService} could release them. This test is why that shape is not what shipped:
 * core releases whatever the parse seam declared transient and names nothing.
 *
 * <p><b>Scope, stated honestly.</b> Core is not free of the string {@code "java-parse."} in general —
 * feature 241 has {@code IndexingCoordinator} installing {@code java-parse.maven-compiler-major}, a
 * value core itself computes and owns. That is a pre-existing, deliberate arrangement and this test
 * does not relitigate it. What is pinned here is narrower and is exactly what 347 could have got
 * wrong: no core module compiles against the {@code retrieval-java-parse} library, and the release
 * path names no slot at all.
 */
class CoreOwnsNoJavaParseVocabularyTest {

    private static final Path CORE_RUNTIME = Path.of("src/main/java");
    private static final Path CORE_API = Path.of("../retrieval-core-api/src/main/java");

    @Test
    void noCoreSourceImportsTheJavaParseLibrary() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path root : List.of(CORE_RUNTIME, CORE_API)) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> sources = Files.walk(root)) {
                for (Path source : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                    String text = Files.readString(source);
                    if (text.contains("import io.effective.retrieval.javaparse")
                            || text.contains("io.effective.retrieval.javaparse.")) {
                        offenders.add(root.resolve(root.relativize(source)).toString());
                    }
                }
            }
        }
        assertThat(offenders)
                .as("core modules referencing the retrieval-java-parse library — core owns the "
                        + "run-state mechanism, the parse seam owns what goes in it")
                .isEmpty();
    }

    @Test
    void theReleasePathNamesNoSlotKey() throws IOException {
        String source = Files.readString(CORE_RUNTIME.resolve(
                "io/effective/retrieval/core/runtime/index/RoleAssignmentService.java"));
        assertThat(source)
                .as("RoleAssignmentService must call releaseTransient() and never name a slot; the "
                        + "branch's JAVA_PARSE_CACHE_SLOT / JAVA_PARSE_ASM_INDEX_SLOT constants are "
                        + "exactly what this rejects")
                .contains("releaseTransient()")
                .doesNotContain("java-parse.parse-cache")
                .doesNotContain("java-parse.asm-fact-index")
                .doesNotContain("JAVA_PARSE_CACHE_SLOT")
                .doesNotContain("JAVA_PARSE_ASM_INDEX_SLOT");
    }

    @Test
    void parseRunStateDeclaresNoLibrarySpecificSlotConstants() throws IOException {
        String source = Files.readString(CORE_API.resolve(
                "io/effective/retrieval/core/api/plugin/ParseRunState.java"));
        assertThat(source)
                .as("the run-state holder stays opaque: a public constant naming a java-parse slot "
                        + "would put that vocabulary in core-api for a core-side caller's benefit")
                .doesNotContain("JAVA_PARSE_CACHE_SLOT")
                .doesNotContain("JAVA_PARSE_ASM_INDEX_SLOT");
    }
}
