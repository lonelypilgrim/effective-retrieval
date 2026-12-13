package io.effective.retrieval.cluster.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.cluster.api.ClusterMembership;
import io.effective.retrieval.cluster.api.ClusterRecord;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class ClusterStateFixtures {
    static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    static final String GENERATION = "same-graph-generation";
    static final String ID_A = "00000000-0000-0000-0000-00000000000a";
    static final String ID_B = "00000000-0000-0000-0000-00000000000b";
    static final String ID_C = "00000000-0000-0000-0000-00000000000c";

    static ClusterSnapshot snapshot(String label) {
        String member = "java.class:" + label;
        ClusterRecord record = new ClusterRecord(label, "stable-" + label, label, List.of(member),
                List.of(), List.of(), Map.of("java.class", 1), List.of(label), List.of(), List.of(),
                List.of(), List.of(), "members-" + label, GENERATION, List.of());
        return new ClusterSnapshot("cluster-snapshot.v1", GENERATION, 1, 1, List.of(record),
                Map.of(member, new ClusterMembership(member, label, List.of(), 1.0)));
    }

    static List<ClusterLineageEntry> lineage(String label) {
        return List.of(new ClusterLineageEntry("prior-" + label, List.of(label), "STABLE", 0.8));
    }

    static ClusterStateStore.PublishOutcome publish(Path workspace, String label) {
        return new ClusterStateStore().publish(workspace, snapshot(label), lineage(label), "signature-" + label);
    }

    static void legacy(Path workspace, String label) throws IOException {
        Files.createDirectories(workspace);
        JSON.writeValue(workspace.resolve("cluster-snapshot.json").toFile(), snapshot(label));
        JSON.writeValue(workspace.resolve("cluster-lineage.json").toFile(),
                Map.of("generationId", GENERATION, "entries", lineage(label)));
    }

    static ObjectNode state(String label, String publicationId) {
        ObjectNode state = JSON.createObjectNode();
        state.put("version", "cluster-state.v1");
        state.put("publicationId", publicationId);
        state.set("snapshot", JSON.valueToTree(snapshot(label)));
        state.set("lineage", JSON.valueToTree(Map.of("generationId", GENERATION, "entries", lineage(label))));
        state.put("projectionSignature", "signature-" + label);
        return state;
    }

    static ObjectNode reference(int slot, String id) {
        ObjectNode ref = JSON.createObjectNode();
        ref.put("slot", slot);
        ref.put("publicationId", id);
        return ref;
    }

    static ObjectNode control(int slot, String id, JsonNode previous) {
        ObjectNode control = JSON.createObjectNode();
        control.put("version", "cluster-control.v1");
        control.put("mode", "ACTIVE");
        control.set("current", reference(slot, id));
        control.set("previous", previous == null ? JSON.nullNode() : previous);
        return control;
    }

    static Path directory(Path workspace) { return workspace.resolve("cluster-state"); }
    static Path controlPath(Path workspace) { return directory(workspace).resolve("control.json"); }
    static Path slot(Path workspace, int slot) { return directory(workspace).resolve("slot-" + slot + ".json"); }
    static Path currentSlot(Path workspace) throws IOException {
        return slot(workspace, JSON.readTree(controlPath(workspace).toFile()).path("current").path("slot").asInt());
    }
    static void write(Path path, JsonNode json) throws IOException {
        Files.createDirectories(path.getParent());
        JSON.writeValue(path.toFile(), json);
    }

    static Map<String, byte[]> inventory(Path workspace) throws IOException {
        Map<String, byte[]> result = new TreeMap<>();
        if (!Files.exists(workspace)) { return result; }
        try (var files = Files.walk(workspace)) {
            for (Path path : files.filter(Files::isRegularFile).toList()) {
                result.put(workspace.relativize(path).toString(), Files.readAllBytes(path));
            }
        }
        return result;
    }

    static void assertInventory(Map<String, byte[]> expected, Path workspace) throws IOException {
        Map<String, byte[]> actual = inventory(workspace);
        org.junit.jupiter.api.Assertions.assertEquals(expected.keySet(), actual.keySet());
        for (String path : expected.keySet()) {
            org.junit.jupiter.api.Assertions.assertArrayEquals(expected.get(path), actual.get(path), path);
        }
    }

    static Map<String, byte[]> committedBytes(Path workspace) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        JsonNode control = JSON.readTree(controlPath(workspace).toFile());
        result.put("control.json", Files.readAllBytes(controlPath(workspace)));
        for (String role : List.of("current", "previous")) {
            if (!control.path(role).isNull()) {
                int slot = control.path(role).path("slot").asInt();
                result.put("slot-" + slot + ".json", Files.readAllBytes(slot(workspace, slot)));
            }
        }
        return result;
    }

    static void assertCommittedBytes(Map<String, byte[]> expected, Path workspace) throws IOException {
        for (var entry : expected.entrySet()) {
            org.junit.jupiter.api.Assertions.assertArrayEquals(entry.getValue(),
                    Files.readAllBytes(directory(workspace).resolve(entry.getKey())), entry.getKey());
        }
    }
}
