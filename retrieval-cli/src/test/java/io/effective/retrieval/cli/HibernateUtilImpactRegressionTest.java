package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HibernateUtilImpactRegressionTest {
    private static final String TYPE = "java.class:demo.HibernateUtil";
    private static final String FIRST_MEMBER = memberId(0);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void typeImpactDeduplicates179MemberCallsFrom36Callers(@TempDir Path project) throws Exception {
        compileFixture(project);
        var service = RetrievalRuntimeFactory.localDefault().create(project);
        var cli = new RetrievalCliFacade(service);
        try {
            assertThat(run(cli, "index", project.toString(), "--format", "json").path("freshness").asText())
                    .isEqualTo("FRESH");
            assertIndexedShape(project);

            var member = run(cli, "impact", FIRST_MEMBER, "--link-types", "calls",
                    "--max-depth", "1", "--max-results", "100", "--format", "json");
            assertThat(rows(member)).containsExactlyElementsOf(callers(null));
            assertThat(member.path("diagnostics").size()).isZero();

            var depthOne = run(cli, "impact", TYPE, "--max-depth", "1", "--max-results", "100", "--format", "json");
            assertThat(rows(depthOne)).containsExactlyElementsOf(callers(FIRST_MEMBER));
            // Feature 512 (FR-003): at depth 1 the 36 caller classes are still one `declares` step away (the
            // default-depth reply below has them at depth 2), so the limit is disclosed after the roll-up note.
            assertRollupDiagnostic(depthOne, 2);
            assertThat(depthOne.path("diagnostics").path(1).path("code").asText())
                    .isEqualTo("impact.depth_limit_reached");
            assertThat(depthOne.path("diagnostics").path(1).path("details").path("maxDepth").asInt()).isEqualTo(1);
            assertThat(depthOne.path("diagnostics").path(1).path("details").path("frontierNodes").asInt())
                    .isEqualTo(36);

            var defaultDepth = run(cli, "impact", TYPE, "--max-results", "100", "--format", "json");
            List<Row> expected = new ArrayList<>(callers(FIRST_MEMBER));
            IntStream.range(0, 36).forEach(caller -> expected.add(
                    new Row("java.class:demo." + callerName(caller), 2, "declares", "EXACT", FIRST_MEMBER)));
            assertThat(rows(defaultDepth)).containsExactlyElementsOf(expected);
            assertRollupDiagnostic(defaultDepth, 1);
        } finally {
            service.release();
        }
    }

    private static void compileFixture(Path project) throws IOException {
        Path source = Files.createDirectories(project.resolve("src/main/java/demo"));
        Path classes = Files.createDirectories(project.resolve("target/classes"));
        Files.writeString(project.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><groupId>demo</groupId>
                <artifactId>type-impact-repro</artifactId><version>1</version></project>
                """);
        // Feature 492 (T051, R10 unrelated subject): this is 411's call-only roll-up; the references_type view of the
        // same fixture is HibernateUtilReferencesTypeGoldenTest. Pinned off since the default flipped on.
        Files.writeString(project.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  java-source:\n    referencesType: off\n");
        List<String> compilerArgs = new ArrayList<>(List.of("-proc:none", "-d", classes.toString()));
        StringBuilder utility = new StringBuilder("package demo; public class HibernateUtil {\n");
        for (int member = 0; member < 5; member++) {
            utility.append(String.format(Locale.ROOT, "public static int m%d() { return %d; }%n", member, member));
        }
        compilerArgs.add(Files.writeString(source.resolve("HibernateUtil.java"), utility.append('}')).toString());
        for (int caller = 0; caller < 36; caller++) {
            String name = callerName(caller);
            String calls = String.join(" + ", IntStream.range(0, caller == 35 ? 4 : 5)
                    .mapToObj(member -> "HibernateUtil.m" + member + "()").toList());
            String code = "package demo; public class " + name
                    + " { public int use() { return " + calls + "; } }";
            compilerArgs.add(Files.writeString(source.resolve(name + ".java"), code).toString());
        }
        var compilerOutput = new ByteArrayOutputStream();
        int exit = ToolProvider.getSystemJavaCompiler().run(null, compilerOutput, compilerOutput,
                compilerArgs.toArray(String[]::new));
        assertThat(exit).as("javac output: %s", compilerOutput).isZero();
    }

    private static void assertIndexedShape(Path project) {
        var graph = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(project));
        assertThat(graph.linksTo(TYPE)).isEmpty();
        assertThat(graph.linksFrom(TYPE)).filteredOn(link -> link.type().equals("declares"))
                .extracting(Link::targetId)
                .containsExactlyInAnyOrderElementsOf(IntStream.range(0, 5)
                        .mapToObj(HibernateUtilImpactRegressionTest::memberId).toList());
        for (int member = 0; member < 5; member++) {
            List<String> expected = IntStream.range(0, member == 4 ? 35 : 36)
                    .mapToObj(HibernateUtilImpactRegressionTest::callerId).toList();
            var calls = assertThat(graph.linksTo(memberId(member))).filteredOn(link -> link.type().equals("calls"));
            calls.allSatisfy(link -> assertThat(link.confidence()).isEqualTo(Confidence.EXACT));
            calls.extracting(Link::sourceId).containsExactlyInAnyOrderElementsOf(expected);
        }
    }

    private static JsonNode run(RetrievalCliFacade cli, String... args) throws IOException {
        var invocation = CliTestFixture.run(cli, args);
        assertThat(invocation.exitCode()).as("CLI stderr: %s", invocation.stderr()).isZero();
        return JSON.readTree(invocation.stdout());
    }

    private static List<Row> rows(JsonNode payload) {
        JsonNode defaults = payload.path("impactedDefaults");
        List<Row> rows = new ArrayList<>();
        payload.path("impacted").forEach(row -> rows.add(new Row(
                row.path("id").asText(), value(row, defaults, "hopDistance").asInt(),
                value(row, defaults, "linkType").asText(), value(row, defaults, "confidence").asText(),
                value(row, defaults, "viaMember").asText(null))));
        return rows;
    }

    private static JsonNode value(JsonNode row, JsonNode defaults, String field) {
        return row.has(field) ? row.path(field) : defaults.path(field);
    }

    private static List<Row> callers(String viaMember) {
        return IntStream.range(0, 36)
                .mapToObj(caller -> new Row(callerId(caller), 1, "calls", "EXACT", viaMember)).toList();
    }

    private static void assertRollupDiagnostic(JsonNode payload, int diagnosticCount) {
        JsonNode diagnostics = payload.path("diagnostics");
        assertThat(diagnostics.size()).isEqualTo(diagnosticCount);
        JsonNode note = diagnostics.path(0);
        assertThat(note.path("code").asText()).isEqualTo("impact.member_rollup");
        assertThat(note.path("severity").asText()).isEqualTo("INFO");
        assertThat(note.path("message").asText())
                .isEqualTo(TYPE + " impact includes its 5 declared members (1 of them credited with a row).");
        assertThat(note.path("details").path("members").asInt()).isEqualTo(5);
        assertThat(note.path("details").path("contributingMembers").asInt()).isEqualTo(1);
    }

    private static String memberId(int member) {
        return "java.method:demo.HibernateUtil#m" + member + "()";
    }

    private static String callerName(int caller) {
        return String.format(Locale.ROOT, "Caller%02d", caller);
    }

    private static String callerId(int caller) {
        return "java.method:demo." + callerName(caller) + "#use()";
    }

    private record Row(String id, int distance, String linkType, String confidence, String viaMember) {}
}
