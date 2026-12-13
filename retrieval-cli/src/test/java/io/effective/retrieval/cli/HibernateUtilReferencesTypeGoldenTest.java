package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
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

/**
 * Feature 490 (T020, TQ-007): feature 411's HibernateUtil fixture with {@code referencesType: on}. Each caller's
 * {@code HibernateUtil.mN()} also writes the type name, so every caller now reaches the type through the origin
 * walk too, and 411's tie rule (the origin is the first element) moves its row from {@code calls via m0} to
 * {@code references_type} with {@code linkSites [static-member]}. The depth-2 rows follow. The member's own
 * {@code calls}-scoped answer is unchanged, and {@code HibernateUtilImpactRegressionTest} (setting absent) still
 * pins the old rows.
 *
 * <p>Feature 492 (T008): the link now comes from each caller's type, {@code java.class:demo.CallerNN}, with
 * {@code members [CallerNN#use()]}, and it is a leaf link. So the type answer is 36 class rows from the origin
 * walk plus the 36 {@code use()} rows the member roll-up reaches through {@code m0} (no longer displaced by a
 * tie), and the default depth adds nothing: each class's distance-1 leaf row beats its distance-2
 * {@code declares} row, and a leaf row is never expanded.
 */
class HibernateUtilReferencesTypeGoldenTest {
    private static final String TYPE = "java.class:demo.HibernateUtil";
    private static final String FIRST_MEMBER = memberId(0);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void theTypeAnswerMovesToReferencesTypeAndTheMemberAnswerIsUnchanged(@TempDir Path project) throws Exception {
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
            assertThat(rows(depthOne)).containsExactlyElementsOf(referencers());
            assertRollupDiagnostic(depthOne);

            var defaultDepth = run(cli, "impact", TYPE, "--max-results", "100", "--format", "json");
            assertThat(rows(defaultDepth)).containsExactlyElementsOf(referencers());
            assertRollupDiagnostic(defaultDepth);
        } finally {
            service.release();
        }
    }

    private static void compileFixture(Path project) throws IOException {
        Path source = Files.createDirectories(project.resolve("src/main/java/demo"));
        Path classes = Files.createDirectories(project.resolve("target/classes"));
        Files.writeString(project.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  java-source:\n    referencesType: on\n");
        Files.writeString(project.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><groupId>demo</groupId>
                <artifactId>type-impact-repro</artifactId><version>1</version></project>
                """);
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
        // 36 references_type links reach the type itself: one per caller type, holding its use() method.
        assertThat(graph.linksTo(TYPE)).extracting(Link::type).containsOnly("references_type").hasSize(36);
        assertThat(graph.linksTo(TYPE)).extracting(Link::sourceId)
                .containsExactlyInAnyOrderElementsOf(IntStream.range(0, 36)
                        .mapToObj(HibernateUtilReferencesTypeGoldenTest::callerTypeId).toList());
        assertThat(graph.linksTo(TYPE)).allSatisfy(link -> {
            assertThat(DefaultWalkPolicy.membersOf(link))
                    .containsExactly(link.sourceId().replace("java.class:", "java.method:") + "#use()");
            assertThat(DefaultWalkPolicy.leaf(link)).isTrue();
        });
        assertThat(graph.linksFrom(TYPE)).filteredOn(link -> link.type().equals("declares"))
                .extracting(Link::targetId)
                .containsExactlyInAnyOrderElementsOf(IntStream.range(0, 5)
                        .mapToObj(HibernateUtilReferencesTypeGoldenTest::memberId).toList());
        for (int member = 0; member < 5; member++) {
            List<String> expected = IntStream.range(0, member == 4 ? 35 : 36)
                    .mapToObj(HibernateUtilReferencesTypeGoldenTest::callerId).toList();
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
                value(row, defaults, "viaMember").asText(null), sites(value(row, defaults, "linkSites")),
                sites(value(row, defaults, "linkMembers")))));
        return rows;
    }

    private static String sites(JsonNode node) {
        if (!node.isArray()) {
            return null;
        }
        List<String> sites = new ArrayList<>();
        node.forEach(site -> sites.add(site.asText()));
        return String.join(",", sites);
    }

    private static List<Row> referencers() {
        List<Row> rows = new ArrayList<>(IntStream.range(0, 36).mapToObj(caller -> new Row(callerTypeId(caller), 1,
                "references_type", "EXACT", null, "static-member", callerId(caller))).toList());
        rows.addAll(callers(FIRST_MEMBER));
        return rows;
    }

    private static JsonNode value(JsonNode row, JsonNode defaults, String field) {
        return row.has(field) ? row.path(field) : defaults.path(field);
    }

    private static List<Row> callers(String viaMember) {
        return IntStream.range(0, 36)
                .mapToObj(caller -> new Row(callerId(caller), 1, "calls", "EXACT", viaMember, null, null)).toList();
    }

    private static void assertRollupDiagnostic(JsonNode payload) {
        JsonNode diagnostics = payload.path("diagnostics");
        assertThat(diagnostics.size()).isEqualTo(1);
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

    private static String callerTypeId(int caller) {
        return "java.class:demo." + callerName(caller);
    }

    private static String callerId(int caller) {
        return "java.method:demo." + callerName(caller) + "#use()";
    }

    private record Row(String id, int distance, String linkType, String confidence, String viaMember,
            String linkSites, String linkMembers) {}
}
