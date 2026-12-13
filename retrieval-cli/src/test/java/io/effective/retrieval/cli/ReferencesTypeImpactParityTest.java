package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T027, SC-001, FR-013a) end to end: a real index with {@code referencesType: on}, then
 * {@code impact} on the referenced type through the CLI and through MCP's {@code ImpactTool} on the same
 * service. Both surfaces return the same rows for {@code includeImportOnly} off and on, and those rows are
 * pinned: the import-only dependent appears only with the widen or an explicit link scope.
 *
 * <p>Feature 492 (T008): links come from the dependent type, carry {@code linkMembers}, and are leaf links,
 * so each dependent type is a distance-1 row and {@code C#use()} keeps its calls row through {@code a()}
 * (the roll-up; it no longer holds a references_type link of its own).
 */
class ReferencesTypeImpactParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String T = "java.class:p.T";

    @Test
    void cliAndMcpAgreeAndTheImportOnlyDependentNeedsTheWiden(@TempDir Path project) throws Exception {
        write(project, "retrieval-profile.yml", "pluginSettings:\n  java-source:\n    referencesType: on\n");
        write(project, "src/main/java/p/T.java", "package p;\n\npublic class T {\n    public static int a() {\n"
                + "        return 1;\n    }\n}\n");
        write(project, "src/main/java/q/U.java", "package q;\n\nimport p.T;\n\npublic class U {\n    T t;\n}\n");
        write(project, "src/main/java/q/V.java", "package q;\n\nimport p.T;\n\npublic class V {\n}\n");
        write(project, "src/main/java/q/C.java", "package q;\n\npublic class C {\n    int use() {\n"
                + "        return p.T.a();\n    }\n}\n");
        var service = RetrievalRuntimeFactory.localDefault().create(project);
        var cli = new RetrievalCliFacade(service);
        try {
            assertThat(cli(cli, "index", project.toString(), "--format", "json").path("freshness").asText())
                    .isEqualTo("FRESH");

            List<Row> narrow = cliRows(cli(cli, "impact", T, "--max-depth", "1", "--format", "json"));
            List<Row> wide = cliRows(cli(cli, "impact", T, "--max-depth", "1", "--include-import-only",
                    "--format", "json"));
            List<Row> scoped = cliRows(cli(cli, "impact", T, "--max-depth", "1", "--link-types",
                    "references_type", "--format", "json"));

            Row c = new Row("java.class:q.C", 1, "references_type", null, "static-member",
                    "java.method:q.C#use()");
            Row u = new Row("java.class:q.U", 1, "references_type", null, "field,import-used", "java.field:q.U#t");
            Row v = new Row("java.class:q.V", 1, "references_type", null, "import-unused", null);
            Row use = new Row("java.method:q.C#use()", 1, "calls", "java.method:p.T#a()", null, null);
            assertThat(narrow).containsExactly(c, u, use);
            assertThat(wide).containsExactly(c, u, v, use);
            assertThat(scoped).containsExactly(c, u, v);

            ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));
            assertThat(mcpRows(tool, Map.of("artifactId", T, "maxDepth", 1))).isEqualTo(narrow);
            assertThat(mcpRows(tool, Map.of("artifactId", T, "maxDepth", 1, "includeImportOnly", true)))
                    .isEqualTo(wide);
        } finally {
            service.release();
        }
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
                value(row, defaults, "viaMember").asText(null), sites(value(row, defaults, "linkSites")),
                sites(value(row, defaults, "linkMembers")))));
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

    private static String sites(JsonNode node) {
        if (!node.isArray()) {
            return null;
        }
        List<String> sites = new ArrayList<>();
        node.forEach(site -> sites.add(site.asText()));
        return String.join(",", sites);
    }

    private record Row(String id, int distance, String linkType, String viaMember, String linkSites,
            String linkMembers) {}
}
