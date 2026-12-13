package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.ClaimType;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.review.ArchitectureFactsIndex;
import io.effective.retrieval.core.runtime.review.LegacyClaimCheckAdapter;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.CheckFactsTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 493 (US2, TQ-001 red-first, SC-003) end to end: {@code depends-only-on a} on real sources indexed by the
 * java-source plugin, through {@code check_facts} (CLI and MCP) and the review-context claim check.
 *
 * <ul>
 *   <li>{@code a.Subject} only imports {@code b.Unused}: the import is provably unused, so the claim is CONFIRMED
 *       (before 493: REFUTED on the dead import);</li>
 *   <li>{@code a.Subject2} holds a field written {@code c.Outside} with no import: REFUTED on {@code c.Outside}
 *       (before 493: CONFIRMED, the reference was invisible);</li>
 *   <li>{@code a.Sup extends Base} through {@code import b.Base;}: the supertype clause is not a site, so the
 *       import looks unused, and the same-file {@code extends} link keeps it — REFUTED both before and after;</li>
 *   <li>{@code a.Outer}'s nested {@code Inner extends Base2} through {@code import b.Base2;}: the {@code extends}
 *       source is the nested type in the same file, which keeps the token for {@code Outer} too;</li>
 *   <li>{@code a.Ext} imports {@code java.util.List} unused and {@code a.Stat} has an unused static and an unused
 *       on-demand import: external, static and on-demand tokens are never removed — REFUTED both times;</li>
 *   <li>{@code a.M#m(c.Outside)}: the member subject reads its declaring type's link listing it — REFUTED (before
 *       493: CONFIRMED).</li>
 * </ul>
 */
class DependsOnlyOnTypeReferenceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private record Expect(String subject, String verdict, List<String> witnesses, String sources) {}

    private static String held(int added, int removed) {
        return "dependency sources: calls, supertypes, imports, type references (+" + added + " added, -" + removed
                + " unused imports removed)";
    }

    @Test
    void theClaimReadsWhatTheCodeUses(@TempDir Path project) throws Exception {
        fixture(project);
        var service = RetrievalRuntimeFactory.localDefault().create(project);
        var cli = new RetrievalCliFacade(service);
        try {
            assertThat(cli(cli, "index", project.toString(), "--format", "json").path("freshness").asText())
                    .isEqualTo("FRESH");
            GraphSnapshot graph = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(project));
            String method = methodId(graph, "a.M#m");
            assertLinks(graph, method);

            List<Expect> expected = List.of(
                    new Expect("java.class:a.Subject", "confirmed", List.of(), held(0, 1)),
                    new Expect("java.class:a.Subject2", "refuted", List.of("c.Outside"), held(1, 0)),
                    new Expect("java.class:a.Sup", "refuted", List.of("b.Base"), held(0, 0)),
                    new Expect("java.class:a.Outer", "refuted", List.of("b.Base2"), held(0, 0)),
                    new Expect("java.class:a.Outer.Inner", "refuted", List.of("b.Base2"), held(0, 0)),
                    new Expect("java.class:a.Ext", "refuted", List.of("java.util.List"), held(0, 0)),
                    new Expect("java.class:a.Stat", "refuted", List.of("b.*"), held(0, 0)),
                    new Expect(method, "refuted", List.of("c.Outside"), held(1, 0)));

            CheckFactsTool tool = new CheckFactsTool(new McpRetrievalFacade(service));
            LegacyClaimCheckAdapter adapter = new LegacyClaimCheckAdapter();
            ArchitectureFactsIndex index = ArchitectureFactsIndex.of(graph);
            for (Expect e : expected) {
                JsonNode viaCli = cli(cli, "check-facts", "--predicate", "depends-only-on", "--subject", e.subject(),
                        "--value", "a", "--format", "json").path("results").path(0);
                Map<String, Object> claim = new LinkedHashMap<>();
                claim.put("predicate", "depends-only-on");
                claim.put("subject", Map.of("ref", e.subject()));
                claim.put("value", "a");
                JsonNode viaMcp = JSON.valueToTree(tool.handle(Map.of("claims", List.of(claim)))).path("results")
                        .path(0);
                for (JsonNode r : List.of(viaCli, viaMcp)) {
                    assertThat(r.path("verdict").asText()).as(e.subject()).isEqualTo(e.verdict());
                    assertThat(strings(r.path("witnesses"))).as(e.subject()).containsExactlyElementsOf(e.witnesses());
                    assertThat(details(r.path("evidence"))).as(e.subject()).containsExactly(
                            "architecture claim over module/type metadata; no single source line", e.sources());
                }
                // The CLI renderer omits nulls and empty arrays that MCP sends; everything else is equal.
                assertThat(withoutNullsOrEmptyArrays(viaMcp)).as("MCP parity " + e.subject())
                        .isEqualTo(withoutNullsOrEmptyArrays(viaCli));
                ClaimCheck legacy = adapter.evaluate(graph, index, ClaimType.DEPENDS_ONLY_ON, e.subject(),
                        e.subject(), "a");
                assertThat(legacy.verdict().name().toLowerCase()).as("review claim check " + e.subject())
                        .isEqualTo(e.verdict());
                assertThat(legacy.evidence()).as("review claim check " + e.subject())
                        .containsExactlyElementsOf(e.witnesses());
            }
        } finally {
            service.release();
        }
    }

    /** The extractor facts the verdicts rest on, so a changed extractor fails here first. */
    private static void assertLinks(GraphSnapshot graph, String method) {
        assertThat(referencesType(graph, "java.class:a.Subject")).containsExactly("java.class:b.Unused|importOnly");
        assertThat(referencesType(graph, "java.class:a.Subject2")).containsExactly("java.class:c.Outside|used");
        assertThat(referencesType(graph, "java.class:a.Sup")).containsExactly("java.class:b.Base|importOnly");
        assertThat(referencesType(graph, "java.class:a.Outer")).containsExactly("java.class:b.Base2|importOnly");
        assertThat(referencesType(graph, "java.class:a.Ext")).isEmpty();
        List<Link> m = new ArrayList<>();
        graph.linksFrom("java.class:a.M").forEach(l -> {
            if (l.type().equals("references_type")) {
                m.add(l);
            }
        });
        assertThat(m).hasSize(1);
        assertThat(m.get(0).targetId()).isEqualTo("java.class:c.Outside");
        assertThat(m.get(0).fields().get("members")).isEqualTo(List.of(method));
    }

    private static List<String> referencesType(GraphSnapshot graph, String source) {
        List<String> out = new ArrayList<>();
        graph.linksFrom(source).forEach(l -> {
            if (l.type().equals("references_type")) {
                out.add(l.targetId() + "|" + (Boolean.TRUE.equals(l.fields().get("importOnly")) ? "importOnly" : "used"));
            }
        });
        return out;
    }

    private static String methodId(GraphSnapshot graph, String prefix) {
        for (Artifact a : graph.artifacts()) {
            if (a.kind().equals("java.method") && a.qualifiedName() != null && a.qualifiedName().startsWith(prefix)) {
                return a.id();
            }
        }
        throw new AssertionError("no method " + prefix);
    }

    private static void fixture(Path project) throws Exception {
        write(project, "a/Subject.java", "package a;\n\nimport b.Unused;\n\npublic class Subject {\n}\n");
        write(project, "a/Subject2.java", "package a;\n\npublic class Subject2 {\n    c.Outside f;\n}\n");
        write(project, "a/Sup.java", "package a;\n\nimport b.Base;\n\npublic class Sup extends Base {\n}\n");
        write(project, "a/Outer.java", "package a;\n\nimport b.Base2;\n\npublic class Outer {\n"
                + "    public static class Inner extends Base2 {\n    }\n}\n");
        write(project, "a/Ext.java", "package a;\n\nimport java.util.List;\n\npublic class Ext {\n}\n");
        write(project, "a/Stat.java", "package a;\n\nimport static b.Consts.X;\nimport b.*;\n\npublic class Stat {\n}\n");
        write(project, "a/M.java", "package a;\n\npublic class M {\n    void m(c.Outside o) {\n    }\n}\n");
        write(project, "b/Unused.java", "package b;\n\npublic class Unused {\n}\n");
        write(project, "b/Base.java", "package b;\n\npublic class Base {\n}\n");
        write(project, "b/Base2.java", "package b;\n\npublic class Base2 {\n}\n");
        write(project, "b/Consts.java", "package b;\n\npublic class Consts {\n    public static final int X = 1;\n}\n");
        write(project, "c/Outside.java", "package c;\n\npublic class Outside {\n}\n");
    }

    private static void write(Path project, String relative, String text) throws Exception {
        Path file = project.resolve("src/main/java").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static JsonNode cli(RetrievalCliFacade cli, String... args) throws Exception {
        var invocation = CliTestFixture.run(cli, args);
        assertThat(invocation.exitCode()).as("CLI stderr: %s", invocation.stderr()).isZero();
        return JSON.readTree(invocation.stdout());
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    private static JsonNode withoutNullsOrEmptyArrays(JsonNode node) {
        JsonNode copy = node.deepCopy();
        if (copy instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
            List<String> empty = new ArrayList<>();
            object.fields().forEachRemaining(f -> {
                if (f.getValue().isNull() || (f.getValue().isArray() && f.getValue().isEmpty())) {
                    empty.add(f.getKey());
                } else {
                    object.set(f.getKey(), withoutNullsOrEmptyArrays(f.getValue()));
                }
            });
            object.remove(empty);
        }
        return copy;
    }

    private static List<String> details(JsonNode evidence) {
        List<String> out = new ArrayList<>();
        evidence.forEach(n -> out.add(n.path("detail").asText()));
        return out;
    }
}
