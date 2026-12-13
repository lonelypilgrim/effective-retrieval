package io.effective.retrieval.cluster.core;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Fresh-process complement to the controlled in-process identity and weighting witnesses. */
class ClusterDeterminismProcessTest {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int OUTPUT_LIMIT = 64 * 1024;

    @ParameterizedTest
    @ValueSource(strings = {"wcc", "leiden"})
    void freshProcessesMatchIndependentSnapshotAndLineageOracles(String algorithm, @TempDir Path temp)
            throws Exception {
        String first = null;
        for (String order : List.of("forward", "reverse", "shuffle")) {
            String wire = runChild(temp, algorithm, order);
            assertEquals(expected(), JSON.readTree(wire), algorithm + " / " + order);
            if (first == null) first = wire;
            else assertEquals(first, wire, "Only map keys are normalized; semantic list order must already agree");
        }
    }

    private static String runChild(Path temp, String algorithm, String order) throws Exception {
        String label = algorithm + "-" + order;
        Path output = temp.resolve(label + ".json");
        Path error = temp.resolve(label + ".stderr");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx128m", "-cp", classpath, ClusterDeterminismWorker.class.getName(), algorithm, order)
                .redirectOutput(output.toFile()).redirectError(error.toFile()).start();
        try {
            assertTrue(child.waitFor(20, TimeUnit.SECONDS), label + " exceeded the fixed child deadline");
            String stdout = readBounded(output);
            String stderr = readBounded(error);
            assertEquals(0, child.exitValue(), label + " stderr=" + stderr + " stdout=" + stdout);
            assertFalse(stdout.isBlank(), label + " emitted no semantic result");
            return stdout.strip();
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                assertTrue(child.waitFor(5, TimeUnit.SECONDS), label + " child must be reaped");
            }
        }
    }

    private static String readBounded(Path path) throws Exception {
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes(OUTPUT_LIMIT + 1);
            assertTrue(bytes.length <= OUTPUT_LIMIT, path + " exceeded the captured-output limit");
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static JsonNode expected() {
        // Fixed published SHA-256 values of the literal anchors / newline-joined sorted member lists.
        // The parent does not call the production ID/name generator or the child's fixture helpers.
        ClusterRecord alpha = expectedRecord("alpha", "Alpha",
                List.of("java.class:Alpha", "java.class:Beta", "java.class:Gamma"),
                "cluster:96fa457306eddfb7b47b28723f00394ef8858916545aa716e418f953b203453a",
                "cluster:65fbd7657b3a0922abf163f28620ddf0158cf5879071c26a96d5bcb1c079016e");
        ClusterRecord lima = expectedRecord("lima", "Lima",
                List.of("java.class:Lima", "java.class:Mike", "java.class:November"),
                "cluster:70629c34317615ecd1ee4d6ade0bfb16af35a34dacb355cf94bd3f4f26ae88d8",
                "cluster:146fec6bbb007593b0d7ed5750425dde510385561fd5750b5c21f4f405947b7a");
        Map<String, ClusterMembership> memberships = new LinkedHashMap<>();
        for (ClusterRecord cluster : List.of(alpha, lima)) {
            for (String member : cluster.memberArtifactIds()) {
                memberships.put(member, new ClusterMembership(member, cluster.id(), List.of(), 1.0));
            }
        }
        // The seventh input artifact, java.class:Abandoned, is an isolated dropped orphan.
        ClusterSnapshot snapshot = new ClusterSnapshot("cluster-snapshot.v1", "process-430-current", 2, 6,
                List.of(alpha, lima), memberships);
        List<ClusterLineageEntry> lineage = List.of(
                new ClusterLineageEntry(alpha.id(), List.of(alpha.id()), "STABLE", 1.0),
                new ClusterLineageEntry(null, List.of(lima.id()), "NEW", 0.0));
        return JSON.valueToTree(Map.of("snapshot", snapshot, "lineageEntries", lineage));
    }

    private static ClusterRecord expectedRecord(String stableKey, String name, List<String> members,
                                                String id, String memberHash) {
        return new ClusterRecord(id, stableKey, name, members, List.of(),
                List.of(members.getFirst()), Map.of("java.class", 3), List.of(), List.of(), List.of(), List.of(),
                List.of(), memberHash, "process-430-current", List.of());
    }
}
