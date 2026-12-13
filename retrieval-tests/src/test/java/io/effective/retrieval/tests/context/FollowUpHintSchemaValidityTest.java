package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.context.FollowUpHint;
import io.effective.retrieval.core.runtime.context.RankedResource;
import io.effective.retrieval.core.runtime.context.RelatedContextHintPlanner;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T021 / SC-012) — EVERY emitted follow-up hint must be VALID against the named target tool's
 * REAL input schema: the named tool exists, all schema-{@code required} params present, exact param names.
 * The XOR constraints (trace_boundary_flow entrypoint XOR tableName; get_cluster_info clusterId XOR
 * artifactId) are PLANNER-enforced (the target schemas declare no input required/oneOf), so we assert the
 * planner's emitted hint directly. Also asserts the seed→arg derivation predicates.
 */
class FollowUpHintSchemaValidityTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Artifact artifact(String id, String kind, Map<String, Object> fields) {
        Evidence ev = new Evidence("fixture", "src/X.java", 1, 2, "decl", "declaration", Confidence.EXACT);
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary", "", "src/X.java", fields, "fixture",
                "gen-1", List.of(ev));
    }

    private static RankedResource resource(Artifact a) {
        return new RankedResource(1, a.id(), a.kind(), a.name(), a.qualifiedName(), a.module(), a.producer(),
                100, "primary", null, List.of("why"), null, List.of(), List.of(), null);
    }

    private static JsonNode loadSchema(String tool) throws Exception {
        try (InputStream in = FollowUpHintSchemaValidityTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/" + tool + ".schema.json")) {
            assertThat(in).as("schema for %s exists", tool).isNotNull();
            return MAPPER.readTree(in);
        }
    }

    private void assertHintValid(FollowUpHint hint) throws Exception {
        JsonNode schema = loadSchema(hint.tool());
        JsonNode input = schema.path("inputSchema");
        JsonNode properties = input.path("properties");
        // exact param names — every emitted arg key is a declared property.
        for (String key : hint.arguments().keySet()) {
            assertThat(properties.has(key))
                    .as("hint %s arg '%s' is a declared schema property", hint.tool(), key).isTrue();
        }
        // all schema-required params present.
        JsonNode required = input.path("required");
        if (required.isArray()) {
            for (JsonNode req : required) {
                assertThat(hint.arguments()).as("hint %s has required param %s", hint.tool(), req.asText())
                        .containsKey(req.asText());
            }
        }
    }

    @Test
    void modifyMethodSeedEmitsSchemaValidHints() throws Exception {
        Artifact method = artifact("java.method:a.b.Svc#save()", "java.method", Map.of());
        List<FollowUpHint> hints = new RelatedContextHintPlanner().plan(RelatedIntent.MODIFY, method,
                List.of(resource(method)), false, false, "save method", id -> method, id -> null, 8);

        for (FollowUpHint hint : hints) {
            assertHintValid(hint);
        }
        // validate_refactoring carries the schema-required changeType; recommend_tests uses array artifactIds.
        FollowUpHint validate = hints.stream().filter(h -> h.tool().equals("validate_refactoring")).findFirst().orElseThrow();
        assertThat(validate.arguments()).containsEntry("changeType", "rename").containsKey("artifactId");
        FollowUpHint recommend = hints.stream().filter(h -> h.tool().equals("recommend_tests")).findFirst().orElseThrow();
        assertThat(recommend.arguments().get("artifactIds")).isInstanceOf(List.class);
    }

    @Test
    void entrypointHintEmittedOnlyForEntrypointSeed() throws Exception {
        Artifact entry = artifact("web.servlet:a.b.Foo", "web.servlet", Map.of("role", "entry"));
        Artifact plain = artifact("java.class:a.b.Plain", "java.class", Map.of());
        RelatedContextHintPlanner planner = new RelatedContextHintPlanner();

        List<FollowUpHint> entryHints = planner.plan(RelatedIntent.UNDERSTAND, entry, List.of(resource(entry)),
                false, false, "foo", id -> entry, id -> null, 8);
        FollowUpHint trace = entryHints.stream().filter(h -> h.tool().equals("trace_boundary_flow"))
                .findFirst().orElseThrow();
        assertThat(trace.arguments()).containsKey("entrypoint").doesNotContainKey("tableName")
                .doesNotContainKey("artifactId");
        assertHintValid(trace);

        // a plain class does NOT yield a trace_boundary_flow entrypoint hint.
        List<FollowUpHint> plainHints = planner.plan(RelatedIntent.UNDERSTAND, plain, List.of(resource(plain)),
                false, false, "plain", id -> plain, id -> null, 8);
        assertThat(plainHints.stream().anyMatch(h -> h.tool().equals("trace_boundary_flow"))).isFalse();
    }

    @Test
    void tableSeedEmitsTableNameHintOnly() throws Exception {
        Artifact table = artifact("db.table:invoice", "db.table", Map.of());
        List<FollowUpHint> hints = new RelatedContextHintPlanner().plan(RelatedIntent.UNDERSTAND, table,
                List.of(resource(table)), false, false, "invoice", id -> table, id -> null, 8);
        FollowUpHint trace = hints.stream().filter(h -> h.tool().equals("trace_boundary_flow"))
                .findFirst().orElseThrow();
        assertThat(trace.arguments()).containsKey("tableName").doesNotContainKey("entrypoint");
        assertHintValid(trace);
    }

    @Test
    void clusterHintIsExactlyOneOfClusterIdOrArtifactId() throws Exception {
        Artifact method = artifact("java.method:a.b.Svc#save()", "java.method", Map.of());
        List<FollowUpHint> hints = new RelatedContextHintPlanner().plan(RelatedIntent.UNDERSTAND, method,
                List.of(resource(method)), false, false, "save", id -> method, id -> "cluster-7", 8);
        FollowUpHint cluster = hints.stream().filter(h -> h.tool().equals("get_cluster_info"))
                .findFirst().orElseThrow();
        boolean hasCluster = cluster.arguments().containsKey("clusterId");
        boolean hasArtifact = cluster.arguments().containsKey("artifactId");
        assertThat(hasCluster ^ hasArtifact).as("exactly one of clusterId/artifactId").isTrue();
        assertHintValid(cluster);
    }

    @Test
    void traverseHintUsesFromArtifactId() throws Exception {
        Artifact method = artifact("java.method:a.b.Svc#save()", "java.method", Map.of());
        List<FollowUpHint> hints = new RelatedContextHintPlanner().plan(RelatedIntent.UNDERSTAND, method,
                List.of(resource(method)), false, true, "save", id -> method, id -> null, 8);
        FollowUpHint traverse = hints.stream().filter(h -> h.tool().equals("traverse"))
                .findFirst().orElseThrow();
        assertThat(traverse.arguments()).containsKey("fromArtifactId").doesNotContainKey("artifactId");
        assertHintValid(traverse);
    }
}
