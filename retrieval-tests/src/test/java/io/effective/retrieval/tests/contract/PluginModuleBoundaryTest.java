package io.effective.retrieval.tests.contract;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 367 — {@code T-bound-2}: FR-012 (ii) / SC-007 (ii) / R-2 / R-3, enforced mechanically rather
 * than by review. <b>Pins</b>: green before the widening and after.
 *
 * <p>The roadmap row's defect is a kind allowlist; the obvious "fix" is for
 * {@code retrieval-plugin-spring-beans} to depend on {@code retrieval-plugin-jaxrs} so it can name the
 * foreign kind constant instead of a string. That is a worse version of the same closed set — it makes
 * one plugin's build depend on another's — so both directions are forbidden, and both are checked here.
 *
 * <p><b>Two independent oracles, because they fail differently.</b> The POM check catches the declared
 * dependency, which is how such a coupling actually lands; the compiled-class check catches a reference
 * that arrived some other way (a shaded class, a hand-edited classpath, a dependency inherited through
 * a parent). A POM check alone would pass over bytecode that already names the other module's package.
 */
class PluginModuleBoundaryTest {

    private static final String SPRING_MODULE = "retrieval-plugin-spring-beans";
    private static final String JAXRS_MODULE = "retrieval-plugin-jaxrs";
    private static final String SPRING_PACKAGE_PATH = "io/effective/retrieval/plugin/spring/";
    private static final String JAXRS_PACKAGE_PATH = "io/effective/retrieval/plugin/jaxrs/";

    // ===== build time =====

    /**
     * Build time, both directions. The assertion is on the {@code <artifactId>} element rather than on
     * the bare module name so a comment or a {@code <module>} listing cannot satisfy or break it.
     */
    @Test
    void neitherPluginPomDeclaresTheOtherAsADependency() throws IOException {
        String springPom = pom(SPRING_MODULE);
        String jaxrsPom = pom(JAXRS_MODULE);
        // Anti-vacuity: these really are the plugin poms, and they really do declare dependencies —
        // an empty or misread file would make both absences below true by construction.
        assertThat(springPom).contains("<artifactId>" + SPRING_MODULE + "</artifactId>")
                .contains("<artifactId>retrieval-core-api</artifactId>");
        assertThat(jaxrsPom).contains("<artifactId>" + JAXRS_MODULE + "</artifactId>")
                .contains("<artifactId>retrieval-core-api</artifactId>");

        assertThat(springPom)
                .as("R-2: spring-beans must not gain a build dependency on the JAX-RS plugin — a kind "
                        + "allowlist that imports its entries is the same closed set with a compile edge")
                .doesNotContain("<artifactId>" + JAXRS_MODULE + "</artifactId>");
        assertThat(jaxrsPom)
                .as("R-3: and not in the other direction either")
                .doesNotContain("<artifactId>" + SPRING_MODULE + "</artifactId>");
    }

    // ===== runtime =====

    /**
     * Runtime, both directions: no compiled class in either plugin module names the other's package.
     * The scan is over the constant-pool bytes of every {@code .class} the module produced, so an
     * import, a field type, a method signature, a {@code Class.forName} literal or an annotation value
     * would all be caught.
     */
    @Test
    void neitherPluginsCompiledClassesReferenceTheOthersPackage() throws IOException {
        List<Path> springClasses = compiledClasses(SPRING_MODULE);
        List<Path> jaxrsClasses = compiledClasses(JAXRS_MODULE);
        // Anti-vacuity: the modules really were compiled before this module's tests ran, and each really
        // names its OWN package — so "names neither package" cannot be mistaken for "names no package".
        assertThat(springClasses).isNotEmpty();
        assertThat(jaxrsClasses).isNotEmpty();
        assertThat(referencing(springClasses, SPRING_PACKAGE_PATH)).isNotEmpty();
        assertThat(referencing(jaxrsClasses, JAXRS_PACKAGE_PATH)).isNotEmpty();

        assertThat(referencing(springClasses, JAXRS_PACKAGE_PATH))
                .as("R-2 at runtime: a spring-beans class naming the jaxrs package")
                .isEmpty();
        assertThat(referencing(jaxrsClasses, SPRING_PACKAGE_PATH))
                .as("R-3 at runtime: a jaxrs class naming the spring-beans package")
                .isEmpty();
    }

    // ===== harness =====

    private static List<String> referencing(List<Path> classFiles, String packagePath) throws IOException {
        byte[] needle = packagePath.getBytes(StandardCharsets.UTF_8);
        List<String> hits = new java.util.ArrayList<>();
        for (Path classFile : classFiles) {
            if (indexOf(Files.readAllBytes(classFile), needle) >= 0) {
                hits.add(classFile.getFileName().toString());
            }
        }
        return hits;
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static List<Path> compiledClasses(String module) throws IOException {
        Path classes = repositoryRoot().resolve(module).resolve("target/classes");
        assertThat(classes)
                .as("the reactor builds %s before this module, so its classes must be on disk; a missing "
                        + "directory would silently turn this check into a no-op", module)
                .isDirectory();
        try (Stream<Path> walk = Files.walk(classes)) {
            return walk.filter(path -> path.getFileName().toString().endsWith(".class")).sorted().toList();
        }
    }

    private static String pom(String module) throws IOException {
        return Files.readString(repositoryRoot().resolve(module).resolve("pom.xml"), StandardCharsets.UTF_8);
    }

    private static Path repositoryRoot() {
        Path candidate = Path.of("").toAbsolutePath();
        while (candidate != null) {
            if (Files.isDirectory(candidate.resolve(SPRING_MODULE))
                    && Files.isDirectory(candidate.resolve(JAXRS_MODULE))) {
                return candidate;
            }
            candidate = candidate.getParent();
        }
        throw new AssertionError("repository root not found from " + Path.of("").toAbsolutePath());
    }
}
