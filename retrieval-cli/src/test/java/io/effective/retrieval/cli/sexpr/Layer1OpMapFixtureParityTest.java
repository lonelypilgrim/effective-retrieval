package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Feature 184 (T027): the embedded {@link Layer1OpMap} constant cannot silently drift from the
 * authoritative {@code layer1-op-map.json} fixture. The fixture is a tool-name→{op,keys} COVERAGE map
 * (keyed by MCP tool name); the DSL per-op key set (grammar §4) is intentionally NARROWER than the
 * fixture union for {@code related}/{@code explain} (the fixture unions keys across several tools per op).
 *
 * <p>Invariants asserted: embedded OPS == fixture operations; embedded KEYS == fixture keys (20); and for
 * every op, the embedded {@code allowedKeys(op)} is a SUBSET of the fixture's per-op key union plus the
 * positional {@code target} (so no embedded key is outside the fixture's coverage for that op).
 */
class Layer1OpMapFixtureParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void embeddedOpsAndKeysEqualFixture() throws Exception {
        JsonNode fixture = loadFixture();

        Set<String> ops = new TreeSet<>();
        fixture.path("operations").forEach(n -> ops.add(n.asText()));
        assertThat(new TreeSet<>(Layer1OpMap.OPS)).isEqualTo(ops);

        Set<String> keys = new HashSet<>();
        fixture.path("keys").forEach(n -> keys.add(n.asText()));
        assertThat(Layer1OpMap.KEYS).isEqualTo(keys);
        assertThat(Layer1OpMap.KEYS).hasSize(20);
    }

    @Test
    void embeddedPerOpKeysAreSubsetOfFixtureUnionPlusTarget() throws Exception {
        JsonNode fixture = loadFixture();
        TreeMap<String, Set<String>> union = new TreeMap<>();
        JsonNode tools = fixture.path("tools");
        tools.fieldNames().forEachRemaining(tool -> {
            JsonNode entry = tools.path(tool);
            String op = entry.path("op").asText();
            Set<String> ks = union.computeIfAbsent(op, k -> new TreeSet<>());
            entry.path("keys").forEach(k -> ks.add(k.asText()));
        });

        for (String op : Layer1OpMap.OPS) {
            Set<String> allowedPlusTarget = new TreeSet<>(union.getOrDefault(op, new TreeSet<>()));
            allowedPlusTarget.add("target");
            assertThat(Layer1OpMap.allowedKeys(op))
                    .as("embedded keys for op " + op + " must be covered by the fixture union (+target)")
                    .isSubsetOf(allowedPlusTarget);
        }
    }

    private static JsonNode loadFixture() throws Exception {
        return JSON.readTree(Files.readString(fixturePath()));
    }

    private static Path fixturePath() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-api/pom.xml"))) {
            current = current.getParent();
        }
        return current.resolve("retrieval-tests/src/test/resources/layer1-op-map.json");
    }
}
