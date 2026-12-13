package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 178 (T016/US2, FR-015/SC-004): registry build + query output is deterministic across repeated
 * builds AND across JVM runs with different hash seeds. The 173 lesson: {@code Map.copyOf} reseeds per
 * JVM, so record-equality alone would miss ordering drift — this test REALLY FORKS a new process and
 * compares the serialized {@code all()} output byte-for-byte against an in-process build.
 */
class EdgeTypeRegistryDeterminismTest {

    @Test
    void twoInProcessBuildsAreByteIdentical() {
        String first = EdgeTypeRegistryDeterminismMain.serialize(
                EdgeTypeRegistryDeterminismMain.buildFromServiceLoader());
        String second = EdgeTypeRegistryDeterminismMain.serialize(
                EdgeTypeRegistryDeterminismMain.buildFromServiceLoader());
        assertThat(second).isEqualTo(first);
    }

    @Test
    void forkedJvmWithDifferentHashSeedProducesIdenticalOrdering() throws Exception {
        EdgeTypeRegistry inProcess = EdgeTypeRegistryDeterminismMain.buildFromServiceLoader();
        String expected = EdgeTypeRegistryDeterminismMain.serialize(inProcess);

        // Fork a genuinely separate JVM. -XX:+UseParallelGC is irrelevant; the key is a fresh process
        // with its own randomized hash seed (and we further force string-hash alt-hashing on) so that a
        // Map.copyOf reseed would surface as a different ordering — which a sorted store must NOT exhibit.
        String forked = runForked(
                "-Djdk.map.althashing.threshold=1",
                EdgeTypeRegistryDeterminismMain.class.getName());

        assertThat(forked).isEqualTo(expected);
    }

    private static String runForked(String jvmArg, String mainClass) throws Exception {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");
        List<String> command = List.of(javaBin, "-cp", classpath, jvmArg, mainClass);
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(false);
        Process process = pb.start();
        String stdout;
        try (InputStream in = process.getInputStream()) {
            stdout = readAll(in);
        }
        String stderr;
        try (InputStream err = process.getErrorStream()) {
            stderr = readAll(err);
        }
        int exit = process.waitFor();
        assertThat(exit).as("forked JVM exit code; stderr=%s", stderr).isZero();
        return stdout;
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toString(StandardCharsets.UTF_8);
    }
}
