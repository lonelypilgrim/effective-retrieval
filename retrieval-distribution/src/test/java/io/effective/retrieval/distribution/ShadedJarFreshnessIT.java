package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Feature 347 (FR-029/FR-030, T004/T006) — the packaged fat jar must contain the bytecode this build
 * just compiled, and must say which build it is.
 *
 * <p><b>Why this exists.</b> {@code maven-shade-plugin} merges into an EXISTING output jar rather than
 * replacing it, and a changed class already present in that jar keeps its first-run entry. A developer
 * who edits a class and runs {@code package} WITHOUT {@code clean} therefore gets a jar containing the
 * OLD bytes while {@code target/classes} holds the new ones. That is not a hypothetical: the
 * 2026-08-16 index-time heap investigation measured two full corpus runs against a stale jar and had
 * to discard them. Every number this feature publishes comes from running this jar, so a stale-jar
 * hazard is a measurement-integrity defect, not a build nicety.
 *
 * <p><b>What is asserted.</b> For every reactor class that made it into the jar, the jar's bytes are
 * byte-identical to the module's freshly compiled {@code target/classes} bytes. Under a clean build
 * this holds trivially; under the incremental-package hazard it fails on exactly the classes that
 * changed — which is the developer workflow that poisoned the branch's measurements. Third-party
 * dependency classes are not reactor output and are not compared.
 *
 * <p><b>Why not "run Maven twice from a test".</b> A recursive build inside a test would be slow,
 * environment-dependent, and would not assert the property that actually matters at measurement time:
 * that the jar sitting on disk right now agrees with the compiled tree. This check is that property,
 * evaluated every {@code verify}.
 */
class ShadedJarFreshnessIT {

    /** Reactor classes are compared in full; the count is asserted so a silent zero cannot pass. */
    private static final int MINIMUM_COMPARED_CLASSES = 500;

    @Test
    void shadedJarCarriesTheBytecodeThisBuildCompiled() throws IOException {
        Path jar = locateShadedJar();
        Path reactorRoot = repositoryRoot();
        // A `-pl retrieval-distribution` build without `-am` leaves sibling modules uncompiled, so
        // there is nothing to compare against and a hard failure would be false. `clean verify` --
        // the build this project actually gates on -- always satisfies this.
        Assumptions.assumeTrue(Files.isDirectory(reactorRoot.resolve("retrieval-java-parse/target/classes"))
                        && Files.isDirectory(reactorRoot.resolve("retrieval-core-api/target/classes")),
                "sibling modules are not compiled in this build; freshness is not decidable here");
        List<String> stale = new ArrayList<>();
        int compared = 0;

        try (JarFile jarFile = new JarFile(jar.toFile())) {
            for (JarEntry entry : (Iterable<JarEntry>) jarFile.stream()::iterator) {
                if (entry.isDirectory() || !entry.getName().endsWith(".class")) {
                    continue;
                }
                Path compiled = compiledCounterpart(reactorRoot, entry.getName());
                if (compiled == null) {
                    continue; // third-party dependency class: not reactor output
                }
                compared++;
                byte[] inJar;
                try (InputStream in = jarFile.getInputStream(entry)) {
                    inJar = in.readAllBytes();
                }
                if (!Arrays.equals(inJar, Files.readAllBytes(compiled))) {
                    stale.add(entry.getName());
                }
            }
        }

        assertThat(compared)
                .as("reactor classes compared between %s and the compiled tree", jar.getFileName())
                .isGreaterThanOrEqualTo(MINIMUM_COMPARED_CLASSES);
        assertThat(stale)
                .as("classes whose bytes in the fat jar differ from the compiled tree — the jar is "
                        + "stale, and any measurement taken from it is void (FR-029)")
                .isEmpty();
    }

    @Test
    void shadedJarCarriesAReadableBuildStamp() throws IOException {
        Path jar = locateShadedJar();
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            Manifest manifest = jarFile.getManifest();
            assertThat(manifest).as("fat jar manifest").isNotNull();
            assertThat(manifest.getMainAttributes().getValue("Implementation-Version"))
                    .as("Implementation-Version — identifies WHAT was built (FR-030)")
                    .isNotBlank();
            assertThat(manifest.getMainAttributes().getValue("Build-Timestamp"))
                    .as("Build-Timestamp — identifies WHICH build a measurement ran (FR-030)")
                    .isNotBlank();
        }
    }

    /**
     * Maps a jar entry to the reactor module that compiled it, or {@code null} for a dependency class.
     * A class is reactor output when exactly one module's {@code target/classes} holds that same path.
     */
    private static Path compiledCounterpart(Path reactorRoot, String entryName) throws IOException {
        try (Stream<Path> modules = Files.list(reactorRoot)) {
            List<Path> hits = modules
                    .filter(Files::isDirectory)
                    .map(module -> module.resolve("target/classes").resolve(entryName))
                    .filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
            return hits.size() == 1 ? hits.get(0) : null;
        }
    }

    private static Path locateShadedJar() throws IOException {
        String targetDir = System.getProperty("distribution.target.dir");
        assertThat(targetDir).as("distribution.target.dir system property").isNotBlank();
        try (Stream<Path> files = Files.list(Path.of(targetDir))) {
            return files
                    .filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .filter(path -> !path.getFileName().toString().endsWith("-sources.jar"))
                    .filter(path -> !path.getFileName().toString().endsWith("-javadoc.jar"))
                    .filter(path -> !path.getFileName().toString().startsWith("original-"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no shaded jar in " + targetDir));
        }
    }

    private static Path repositoryRoot() {
        String targetDir = System.getProperty("distribution.target.dir");
        return Path.of(targetDir).getParent().getParent();
    }
}
