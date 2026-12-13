package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ValidateRefactoringTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 493 (US1, TQ-001 red-first, SC-001) end to end: real sources indexed by the java-source plugin, then
 * {@code validate_refactoring} through the CLI and MCP.
 *
 * <ul>
 *   <li>{@code q.ParamOnly} names {@code p.Target} only as a parameter (single-type import): EXACT, BREAKING.
 *       Before 493 the answer was SAFE, the row's red-first case;</li>
 *   <li>{@code q.Wild} names it through {@code import p.*;}: INFERRED, REVIEW, dropped without inferred;</li>
 *   <li>{@code q.Unused} only imports it: an {@code importOnly} link, never a finding;</li>
 *   <li>{@code q.Sub extends Target} (its import is unused by any site): the {@code extends} link is the finding;</li>
 *   <li>{@code q.Impl implements p.Api}: the {@code implements} link;</li>
 *   <li>{@code q.NestedUser} names only {@code p.Outer.Inner}: not a finding of {@code Outer}, which carries the
 *       nested-types advisory instead.</li>
 * </ul>
 */
class ValidateRefactoringTypeReferenceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TARGET = "java.class:p.Target";
    private static final String DOMAIN = "java.type-reference";

    private static final Row PARAM_ONLY = new Row(DOMAIN, "BREAKING", "EXACT", "java.class:q.ParamOnly",
            "references_type", "src/main/java/q/ParamOnly.java", 6);
    private static final Row SUB = new Row(DOMAIN, "BREAKING", "EXACT", "java.class:q.Sub", "extends",
            "src/main/java/q/Sub.java", 5);
    private static final Row WILD = new Row(DOMAIN, "REVIEW", "INFERRED", "java.class:q.Wild", "references_type",
            "src/main/java/q/Wild.java", 6);

    @Test
    void aTypeRenameMoveOrDeleteListsTheTypesThatNameIt(@TempDir Path project) throws Exception {
        fixture(project);
        withService(project, (cli, tool) -> {
            for (String change : List.of("rename", "delete", "move")) {
                List<String> args = new ArrayList<>(List.of("validate-refactoring", TARGET, "--change-type", change,
                        "--format", "json"));
                Map<String, Object> mcp = new LinkedHashMap<>(Map.of("artifactId", TARGET, "changeType", change));
                if (change.equals("move")) {
                    args.addAll(List.of("--new-path", "r/Target.java"));
                    mcp.put("newPath", "r/Target.java");
                }
                JsonNode payload = cli(cli, args.toArray(String[]::new));
                assertThat(rows(payload, DOMAIN)).as(change).containsExactly(PARAM_ONLY, SUB, WILD);
                assertThat(payload.path("overall").asText()).as(change).isEqualTo("BREAKING");
                assertThat(strings(payload.path("uncheckedDomains"))).as(change)
                        .contains("java.type-reference.nested-types")
                        .doesNotContain("java.type-reference.not-present-in-index");
                JsonNode viaMcp = JSON.valueToTree(tool.handle(mcp));
                // Every finding of every domain, as rows: the CLI renderer omits an empty "via", MCP sends [].
                for (String d : List.of(DOMAIN, "java.caller", "junit.caller")) {
                    assertThat(rows(viaMcp, d)).as("MCP parity, " + change + ", " + d).isEqualTo(rows(payload, d));
                }
                assertThat(viaMcp.path("findings").size()).as("MCP parity, " + change)
                        .isEqualTo(payload.path("findings").size());
                assertThat(viaMcp.path("overall")).as("MCP parity, " + change).isEqualTo(payload.path("overall"));
                assertThat(viaMcp.path("uncheckedDomains")).as("MCP parity, " + change)
                        .isEqualTo(payload.path("uncheckedDomains"));
            }

            // includeInferred=false keeps the EXACT findings and drops the wildcard-import one.
            JsonNode exactOnly = cli(cli, "validate-refactoring", TARGET, "--change-type", "rename", "--no-inferred",
                    "--format", "json");
            assertThat(rows(exactOnly, DOMAIN)).containsExactly(PARAM_ONLY, SUB);

            // A same-FQN move breaks nothing the graph tracks: no type-reference finding, no advisory.
            JsonNode sameFqn = cli(cli, "validate-refactoring", TARGET, "--change-type", "move", "--new-path",
                    "p/Target.java", "--format", "json");
            assertThat(rows(sameFqn, DOMAIN)).isEmpty();
            assertThat(sameFqn.path("overall").asText()).isEqualTo("SAFE");
            assertThat(strings(sameFqn.path("uncheckedDomains"))).noneMatch(d -> d.startsWith(DOMAIN));

            // Interfaces route to the same cells; the dependent's supertype clause is the implements link.
            JsonNode api = cli(cli, "validate-refactoring", "java.interface:p.Api", "--change-type", "delete",
                    "--format", "json");
            assertThat(rows(api, DOMAIN)).containsExactly(new Row(DOMAIN, "BREAKING", "EXACT", "java.class:q.Impl",
                    "implements", "src/main/java/q/Impl.java", 3));

            // A dependent of a nested type only is not a finding of the outer type; the advisory says so.
            JsonNode outer = cli(cli, "validate-refactoring", "java.class:p.Outer", "--change-type", "rename",
                    "--format", "json");
            assertThat(rows(outer, DOMAIN)).isEmpty();
            assertThat(strings(outer.path("uncheckedDomains"))).contains("java.type-reference.nested-types");
            return null;
        });
    }

    /** The parameter-only dependent of a moved type is the row's red-first case: SAFE before this feature. */
    @Test
    void theParameterOnlyDependentOfAMovedTypeIsNotSafe(@TempDir Path project) throws Exception {
        write(project, "src/main/java/p/Target.java", "package p;\n\npublic class Target {\n}\n");
        write(project, "src/main/java/q/ParamOnly.java", "package q;\n\nimport p.Target;\n\npublic class ParamOnly {\n"
                + "    void accept(Target t) {\n    }\n}\n");
        withService(project, (cli, tool) -> {
            JsonNode payload = cli(cli, "validate-refactoring", TARGET, "--change-type", "move", "--new-path",
                    "r/Target.java", "--format", "json");
            assertThat(payload.path("overall").asText()).isEqualTo("BREAKING");
            assertThat(rows(payload, DOMAIN)).containsExactly(PARAM_ONLY);
            return null;
        });
    }

    private static void fixture(Path project) throws Exception {
        write(project, "src/main/java/p/Target.java", "package p;\n\npublic class Target {\n}\n");
        write(project, "src/main/java/p/Api.java", "package p;\n\npublic interface Api {\n}\n");
        write(project, "src/main/java/p/Outer.java", "package p;\n\npublic class Outer {\n"
                + "    public static class Inner {\n    }\n}\n");
        write(project, "src/main/java/q/ParamOnly.java", "package q;\n\nimport p.Target;\n\npublic class ParamOnly {\n"
                + "    void accept(Target t) {\n    }\n}\n");
        write(project, "src/main/java/q/Wild.java", "package q;\n\nimport p.*;\n\npublic class Wild {\n"
                + "    Target t;\n}\n");
        write(project, "src/main/java/q/Unused.java", "package q;\n\nimport p.Target;\n\npublic class Unused {\n}\n");
        write(project, "src/main/java/q/Sub.java", "package q;\n\nimport p.Target;\n\npublic class Sub extends Target {\n"
                + "}\n");
        write(project, "src/main/java/q/Impl.java", "package q;\n\npublic class Impl implements p.Api {\n}\n");
        write(project, "src/main/java/q/NestedUser.java", "package q;\n\npublic class NestedUser {\n"
                + "    p.Outer.Inner i;\n}\n");
    }

    private interface Body<T> {
        T run(RetrievalCliFacade cli, ValidateRefactoringTool tool) throws Exception;
    }

    private static <T> T withService(Path project, Body<T> body) throws Exception {
        var service = RetrievalRuntimeFactory.localDefault().create(project);
        var cli = new RetrievalCliFacade(service);
        try {
            assertThat(cli(cli, "index", project.toString(), "--format", "json").path("freshness").asText())
                    .isEqualTo("FRESH");
            return body.run(cli, new ValidateRefactoringTool(new McpRetrievalFacade(service)));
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

    private static List<Row> rows(JsonNode payload, String domain) {
        List<Row> rows = new ArrayList<>();
        payload.path("findings").forEach(f -> {
            if (domain.equals(f.path("domain").asText())) {
                JsonNode e = f.path("evidence");
                rows.add(new Row(f.path("domain").asText(), f.path("severity").asText(),
                        f.path("confidence").asText(), f.path("dependentId").asText(), f.path("linkType").asText(),
                        e.path("sourcePath").asText(null), e.path("lineStart").isMissingNode()
                                ? null : e.path("lineStart").asInt()));
            }
        });
        return rows;
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    private record Row(String domain, String severity, String confidence, String dependentId, String linkType,
            String sourcePath, Integer lineStart) {}
}
