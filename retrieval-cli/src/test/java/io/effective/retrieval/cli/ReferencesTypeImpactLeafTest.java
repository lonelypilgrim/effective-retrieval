package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 492 (T020, SC-001, US1 scenarios 1-5) end to end through the CLI and MCP on one fixture:
 *
 * <ul>
 *   <li>{@code S} names {@code Target} as a field, a parameter and a return type: one link, three sites;</li>
 *   <li>{@code U extends S} and {@code V} holds a field of type {@code S}: both are reachable from
 *       {@code Target} only through {@code S}'s type reference, so the leaf rule keeps them out;</li>
 *   <li>{@code R#caller()} calls {@code Target.m()} and {@code W extends R}: {@code R} is a leaf row at distance 1
 *       and is still expanded at distance 2 through the call, so {@code W} is reported exactly as with the
 *       setting off.</li>
 * </ul>
 */
class ReferencesTypeImpactLeafTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TARGET = "java.class:p.Target";
    private static final String M = "java.method:p.Target#m()";

    private static final Row R = new Row("java.class:q.R", 1, "references_type", null, "static-member",
            "java.method:q.R#caller()");
    private static final Row S = new Row("java.class:q.S", 1, "references_type", null, "field,parameter,return",
            "java.field:q.S#f,java.method:q.S#a(p.Target),java.method:q.S#b()");
    private static final Row CALLER = new Row("java.method:q.R#caller()", 1, "calls", M, null, null);
    private static final Row W = new Row("java.class:q.W", 3, "extends", M, null, null);

    @Test
    void eachDependentTypeIsOneLeafRowAndTodaysRowsAreKept(@TempDir Path on, @TempDir Path off) throws Exception {
        fixture(on, true);
        fixture(off, false);
        List<Row> offRows = withService(off, (cli, tool) -> {
            assertThat(linksOfType(off, "references_type")).isEmpty();
            return cliRows(cli(cli, "impact", TARGET, "--format", "json"));
        });
        // Today's walk: the call chain only.
        assertThat(offRows).containsExactly(CALLER,
                new Row("java.class:q.R", 2, "declares", M, null, null), W);

        withService(on, (cli, tool) -> {
            assertLinks(on);
            List<Row> rows = cliRows(cli(cli, "impact", TARGET, "--format", "json"));
            // Scenarios 2-4: S and R once each at distance 1; U and V never; R#caller() and W as today.
            assertThat(rows).containsExactly(R, S, CALLER, W);
            assertSuperset(offRows, rows);
            assertThat(mcpRows(tool, Map.of("artifactId", TARGET, "maxDepth", 8))).isEqualTo(rows);

            // Scenario 5: a scope naming references_type crosses leaf links, so V is reached through S (CLI
            // only: MCP impact takes no link scope).
            List<Row> scoped = cliRows(cli(cli, "impact", TARGET, "--link-types", "references_type",
                    "--format", "json"));
            assertThat(scoped).containsExactly(R, S,
                    new Row("java.class:q.V", 2, "references_type", null, "field", "java.field:q.V#s"));
            return null;
        });
    }

    /** Scenario 1 at the link level: one link per dependent type, folded sites, members, leaf walk. */
    private static void assertLinks(Path project) {
        Map<String, Link> bySource = linksOfType(project, "references_type").stream()
                .collect(Collectors.toMap(Link::sourceId, Function.identity()));
        assertThat(bySource).containsOnlyKeys("java.class:q.R", "java.class:q.S", "java.class:q.V");
        Link s = bySource.get("java.class:q.S");
        assertThat(s.targetId()).isEqualTo(TARGET);
        assertThat(DefaultWalkPolicy.sitesOf(s)).containsExactly("field", "parameter", "return");
        assertThat(((Number) s.fields().get("count")).intValue()).isEqualTo(3);
        assertThat(DefaultWalkPolicy.membersOf(s)).containsExactly("java.field:q.S#f",
                "java.method:q.S#a(p.Target)", "java.method:q.S#b()");
        assertThat(bySource.values()).allSatisfy(link -> assertThat(DefaultWalkPolicy.leaf(link)).isTrue());
        assertThat(bySource.get("java.class:q.V").targetId()).isEqualTo("java.class:q.S");
    }

    /** The feature's guarantee: every setting-off row is kept, at a distance no greater, equal when tied. */
    private static void assertSuperset(List<Row> offRows, List<Row> onRows) {
        Map<String, Row> on = onRows.stream().collect(Collectors.toMap(Row::id, Function.identity()));
        for (Row row : offRows) {
            assertThat(on).containsKey(row.id());
            Row kept = on.get(row.id());
            assertThat(kept.distance()).isLessThanOrEqualTo(row.distance());
            if (kept.distance() == row.distance()) {
                assertThat(kept).isEqualTo(row);
            }
        }
    }

    private static void fixture(Path project, boolean on) throws Exception {
        // Both arms name the setting: the default is on since feature 492 (T051).
        write(project, "retrieval-profile.yml", "pluginSettings:\n  java-source:\n    referencesType: "
                + (on ? "on" : "off") + "\n");
        write(project, "src/main/java/p/Target.java",
                "package p;\n\npublic class Target {\n    public static int m() {\n        return 1;\n    }\n}\n");
        write(project, "src/main/java/q/S.java", "package q;\n\npublic class S {\n    p.Target f;\n\n"
                + "    void a(p.Target t) {\n    }\n\n    p.Target b() {\n        return null;\n    }\n}\n");
        write(project, "src/main/java/q/U.java", "package q;\n\npublic class U extends S {\n}\n");
        write(project, "src/main/java/q/V.java", "package q;\n\npublic class V {\n    S s;\n}\n");
        write(project, "src/main/java/q/R.java", "package q;\n\npublic class R {\n    int caller() {\n"
                + "        return p.Target.m();\n    }\n}\n");
        write(project, "src/main/java/q/W.java", "package q;\n\npublic class W extends R {\n}\n");
    }

    private interface Body<T> {
        T run(RetrievalCliFacade cli, ImpactTool tool) throws Exception;
    }

    private static <T> T withService(Path project, Body<T> body) throws Exception {
        var service = RetrievalRuntimeFactory.localDefault().create(project);
        var cli = new RetrievalCliFacade(service);
        try {
            assertThat(cli(cli, "index", project.toString(), "--format", "json").path("freshness").asText())
                    .isEqualTo("FRESH");
            return body.run(cli, new ImpactTool(new McpRetrievalFacade(service)));
        } finally {
            service.release();
        }
    }

    private static List<Link> linksOfType(Path project, String type) {
        var graph = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(project));
        List<Link> links = new ArrayList<>();
        graph.linksUnboundedScan().forEach(link -> {
            if (link.type().equals(type)) {
                links.add(link);
            }
        });
        return links;
    }

    private static void write(Path project, String relative, String text) throws Exception {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static JsonNode cli(RetrievalCliFacade cli, String... args) throws Exception {
        var invocation = CliTestFixture.run(cli, args);
        assertThat(invocation.exitCode()).as("CLI stderr: %s", invocation.stderr()).isZero();
        return JSON.readTree(invocation.stdout());
    }

    private static List<Row> cliRows(JsonNode payload) {
        JsonNode defaults = payload.path("impactedDefaults");
        List<Row> rows = new ArrayList<>();
        payload.path("impacted").forEach(row -> rows.add(new Row(row.path("id").asText(),
                value(row, defaults, "hopDistance").asInt(), value(row, defaults, "linkType").asText(),
                value(row, defaults, "viaMember").asText(null), joined(value(row, defaults, "linkSites")),
                joined(value(row, defaults, "linkMembers")))));
        return rows;
    }

    @SuppressWarnings("unchecked")
    private static List<Row> mcpRows(ImpactTool tool, Map<String, Object> input) {
        Map<String, Object> payload = ImpactTool.toPayload(tool.handle(new LinkedHashMap<>(input)));
        List<Row> rows = new ArrayList<>();
        for (Map<String, Object> row : (List<Map<String, Object>>) payload.get("impacted")) {
            List<String> sites = (List<String>) row.get("linkSites");
            List<String> members = (List<String>) row.get("linkMembers");
            rows.add(new Row((String) row.get("id"), (Integer) row.get("hopDistance"), (String) row.get("linkType"),
                    (String) row.get("viaMember"), sites == null ? null : String.join(",", sites),
                    members == null ? null : String.join(",", members)));
        }
        return rows;
    }

    private static JsonNode value(JsonNode row, JsonNode defaults, String field) {
        return row.has(field) ? row.path(field) : defaults.path(field);
    }

    private static String joined(JsonNode node) {
        if (!node.isArray()) {
            return null;
        }
        List<String> values = new ArrayList<>();
        node.forEach(value -> values.add(value.asText()));
        return String.join(",", values);
    }

    private record Row(String id, int distance, String linkType, String viaMember, String linkSites,
            String linkMembers) {}
}
