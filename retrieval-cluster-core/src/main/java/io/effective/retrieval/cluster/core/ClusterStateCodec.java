package io.effective.retrieval.cluster.core;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cluster.api.ClusterSnapshot;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import static io.effective.retrieval.cluster.core.ClusterSnapshotLoadException.Category.*;
import static io.effective.retrieval.cluster.core.ClusterSnapshotLoadException.Operation.LOAD;

/** Structural validation precedes model constructors, which normalize null collections. */
final class ClusterStateCodec {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    record Control(String mode, ClusterStateStore.Reference current, ClusterStateStore.Reference previous) { }
    record State(String publicationId, ClusterSnapshot snapshot, List<ClusterLineageEntry> lineage,
                 String projectionSignature) { }

    Control control(byte[] bytes) {
        JsonNode root = parse(bytes);
        fields(root, Set.of("version", "mode", "current", "previous"));
        version(root, "cluster-control.v1");
        String mode = text(root, "mode");
        require(root.has("current") && root.has("previous"), "Control references are required");
        if (mode.equals("ACTIVE")) {
            var current = reference(root.get("current"));
            var previous = root.get("previous").isNull() ? null : reference(root.get("previous"));
            require(previous == null || (current.slot() != previous.slot()
                    && !current.publicationId().equals(previous.publicationId())), "Control references must be distinct");
            return new Control(mode, current, previous);
        }
        require(mode.equals("INVALIDATING") || mode.equals("RETIRED"), "Unknown control mode");
        require(root.get("current").isNull() && root.get("previous").isNull(), "Retirement has no eligible references");
        return new Control(mode, null, null);
    }

    State state(byte[] bytes, String expectedId) {
        JsonNode root = parse(bytes);
        fields(root, Set.of("version", "publicationId", "snapshot", "lineage", "projectionSignature"));
        version(root, "cluster-state.v1");
        String id = identity(root, "publicationId");
        require(id.equals(expectedId), "Publication identity does not match control");
        var state = pair(root.get("snapshot"), root.get("lineage"));
        JsonNode signature = root.get("projectionSignature");
        require(signature == null || signature.isNull() || (signature.isTextual() && !signature.asText().isBlank()),
                "Projection signature must be a nonblank string or null");
        return new State(id, state.snapshot(), state.lineage(), signature == null || signature.isNull() ? null : signature.asText());
    }

    State legacy(byte[] snapshot, byte[] lineage) { return pair(parse(snapshot), parse(lineage)); }

    byte[] encodeState(String id, ClusterSnapshot snapshot, List<ClusterLineageEntry> lineage, String signature) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("version", "cluster-state.v1");
        value.put("publicationId", id);
        value.put("snapshot", snapshot);
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("generationId", snapshot.generationId());
        wrapper.put("entries", lineage);
        value.put("lineage", wrapper);
        value.put("projectionSignature", signature);
        byte[] bytes = encode(value);
        state(bytes, id);
        return bytes;
    }

    byte[] encodeControl(Control control) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("version", "cluster-control.v1");
        value.put("mode", control.mode());
        value.put("current", control.current());
        value.put("previous", control.previous());
        byte[] bytes = encode(value);
        control(bytes);
        return bytes;
    }

    byte[] snapshotBytes(ClusterSnapshot snapshot) { return encode(snapshot); }
    byte[] lineageBytes(ClusterSnapshot snapshot, List<ClusterLineageEntry> lineage) {
        return encode(Map.of("generationId", snapshot.generationId(), "entries", lineage));
    }

    private State pair(JsonNode snapshot, JsonNode lineage) {
        require(snapshot != null && snapshot.isObject(), "Snapshot object is required");
        version(snapshot, "cluster-snapshot.v1");
        String generation = text(snapshot, "generationId");
        count(snapshot, "clusterCount");
        count(snapshot, "artifactCount");
        collection(snapshot, "clusters", true);
        collection(snapshot, "memberships", false);
        for (JsonNode cluster : snapshot.get("clusters")) {
            require(cluster.isObject(), "Cluster must be an object");
            text(cluster, "id");
            for (String field : List.of("memberArtifactIds", "bridgeArtifactIds", "entrypointArtifactIds", "topTerms",
                    "tableNames", "urlPatterns", "neighborClusterIds", "diagnostics", "riskTags")) {
                collection(cluster, field, true);
            }
            collection(cluster, "artifactKindCounts", false);
        }
        for (JsonNode membership : snapshot.get("memberships")) {
            require(membership.isObject(), "Membership must be an object");
            text(membership, "primaryClusterId");
            collection(membership, "secondaryClusterIds", true);
        }
        require(lineage != null && lineage.isObject(), "Lineage object is required");
        require(generation.equals(text(lineage, "generationId")), "Snapshot and lineage generations differ");
        collection(lineage, "entries", true);
        for (JsonNode entry : lineage.get("entries")) {
            require(entry.isObject(), "Lineage entry must be an object");
            collection(entry, "newIds", true);
            text(entry, "event");
            require(entry.path("jaccardScore").isNumber(), "Lineage score must be numeric");
        }
        try {
            ClusterSnapshot decoded = mapper.treeToValue(snapshot, ClusterSnapshot.class);
            List<ClusterLineageEntry> entries = new ArrayList<>();
            for (JsonNode entry : lineage.get("entries")) {
                entries.add(mapper.treeToValue(entry, ClusterLineageEntry.class));
            }
            return new State(null, decoded, List.copyOf(entries), null);
        } catch (IOException ex) {
            throw failure(CORRUPT, "Invalid cluster state structure", ex);
        }
    }

    private ClusterStateStore.Reference reference(JsonNode node) {
        fields(node, Set.of("slot", "publicationId"));
        require(node.path("slot").isIntegralNumber() && node.path("slot").canConvertToInt(), "Slot must be an integer");
        int slot = node.path("slot").intValue();
        require(slot >= 0 && slot <= 2, "Slot is outside the fixed store");
        return new ClusterStateStore.Reference(slot, identity(node, "publicationId"));
    }

    private String identity(JsonNode node, String field) {
        String value = text(node, field);
        try {
            require(UUID.fromString(value).toString().equals(value), "Publication identity must be a canonical UUID");
        } catch (IllegalArgumentException ex) {
            throw failure(CORRUPT, "Invalid publication identity", ex);
        }
        return value;
    }

    private JsonNode parse(byte[] bytes) {
        try {
            JsonNode root = mapper.readTree(bytes);
            require(root != null && root.isObject(), "JSON object is required");
            return root;
        } catch (IOException ex) {
            throw failure(CORRUPT, "Malformed cluster state JSON", ex);
        }
    }

    private byte[] encode(Object value) {
        try { return mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(value); }
        catch (IOException ex) { throw failure(CORRUPT, "Cluster state serialization failed", ex); }
    }

    private void version(JsonNode node, String expected) {
        String version = text(node, "version");
        if (!version.equals(expected)) { throw failure(INCOMPATIBLE, "Unsupported cluster state version", null); }
    }
    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        require(value != null && value.isTextual() && !value.asText().isBlank(), "Required string: " + field);
        return value.asText();
    }
    private void count(JsonNode node, String field) {
        JsonNode value = node.get(field);
        require(value != null && value.isIntegralNumber() && value.canConvertToInt() && value.intValue() >= 0,
                "Required nonnegative count: " + field);
    }
    private void collection(JsonNode node, String field, boolean array) {
        JsonNode value = node.get(field);
        require(value != null && (array ? value.isArray() : value.isObject()), "Required collection: " + field);
    }
    private void fields(JsonNode node, Set<String> allowed) {
        require(node != null && node.isObject(), "JSON object is required");
        node.fieldNames().forEachRemaining(field -> require(allowed.contains(field), "Unknown control/container field"));
    }
    private void require(boolean valid, String message) {
        if (!valid) { throw failure(CORRUPT, message, null); }
    }
    private ClusterSnapshotLoadException failure(ClusterSnapshotLoadException.Category category, String message, Throwable cause) {
        return new ClusterSnapshotLoadException(LOAD, category, message, cause, false, false, false);
    }
}
