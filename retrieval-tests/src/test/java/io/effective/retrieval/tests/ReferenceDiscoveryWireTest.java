package io.effective.retrieval.tests;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.AssembleReviewContextTool;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import io.effective.retrieval.mcp.tools.RecommendTestsTool;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

@Sequential
class ReferenceDiscoveryWireTest {
    private static final String FLAG = "er.testReferences";
    private static final String ID = "java.class:prod.Subject";
    private static final String METHOD = "java.method:prod.Subject#process()";
    private static final String REVIEW = "/deterministic/targets/0/coverage";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String previous = System.getProperty(FLAG);
    private RetrievalService service;
    private RetrievalCliFacade cli;
    private GetTestCoverageTool coverage;
    private RecommendTestsTool recommend;
    private AssembleReviewContextTool review;
    @TempDir Path root;

    private void write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file,content);
    }

    @BeforeEach
    void setup() throws IOException {
        System.clearProperty(FLAG);
        write("retrieval-profile.yml","sourceRoots:\n  java.source: [ custom/main ]\n"
                + "  java.test: [ custom/checks ]\n");
        write("custom/main/prod/Subject.java","package prod;\npublic class Subject {\n"
                + " public static void process() {}\n}\n");
        String header = "package checks;\nimport org.junit.jupiter.api.Test;\nimport prod.Subject;\n";
        for (int i=0; i<12; i++) {
            String name = "Example"+i;
            write("custom/checks/checks/"+name+".java",header+"class "+name+" {\n"
                    +" Subject reference;\n @Test void independent() {}\n}\n");
        }
        write("custom/checks/checks/Real.java",header+"class Real {\n"
                +" @Test void invoke() { Subject.process(); }\n}\n");
        write("custom/checks/checks/Unused.java",header+"class Unused {\n"
                +" @Test void noUse() { String s = \"Subject.process()\"; }\n}\n");
        write("custom/checks/checks/Mixed.java",header+"class Mixed {\n"
                +" @Test void neighbor() {}\n}\nclass Sibling { Subject field; }\n");
        service = RetrievalRuntimeFactory.localDefault().create(root);
        service.indexProject(root);
        cli = new RetrievalCliFacade(service);
        var facade = new McpRetrievalFacade(service);
        coverage = new GetTestCoverageTool(facade);
        recommend = new RecommendTestsTool(facade);
        review = new AssembleReviewContextTool(facade);
    }

    @AfterEach
    void close() {
        if (previous == null) System.clearProperty(FLAG);
        else System.setProperty(FLAG,previous);
        if (cli != null) cli.close();
        if (service != null) service.release();
    }

    private static void enable() {
        System.setProperty(FLAG,"true");
    }

    private String run(String... args) {
        var stdout = new ByteArrayOutputStream();
        var stderr = new ByteArrayOutputStream();
        try (var out = new PrintStream(stdout,true,StandardCharsets.UTF_8);
             var err = new PrintStream(stderr,true,StandardCharsets.UTF_8)) {
            int code = JavaRetrievalCli.execute(args,cli,out,err);
            assertThat(code).as(stderr.toString(StandardCharsets.UTF_8)).isZero();
        }
        assertThat(stderr.size()).isZero();
        return stdout.toString(StandardCharsets.UTF_8).stripTrailing();
    }

    private String mcp(String tool, String subject) {
        return ResponseJson.toJson(switch (tool) {
            case "test-coverage" -> coverage.handle(Map.of("artifactId",subject));
            case "recommend-tests" -> recommend.handle(Map.of("artifactIds",List.of(subject)));
            case "review-context" -> review.handle(Map.of("role","test-reviewer",
                    "targets",List.of(Map.of("kind","artifactId","ref",subject))));
            default -> throw new AssertionError(tool);
        });
    }

    private String command(String tool, String subject, String format) {
        if (tool.equals("review-context")) {
            return run(tool,"--role","test-reviewer","--target",subject+":artifactId","--format",format);
        }
        return run(tool,subject,"--format",format);
    }

    private static ObjectNode section(JsonNode result, String tool) {
        return (ObjectNode) (tool.equals("review-context") ? result.at(REVIEW) : result);
    }

    private static JsonNode legacy(JsonNode input, String tool) {
        JsonNode copy = input.deepCopy();
        section(copy,tool).remove("testReferences");
        if (tool.equals("review-context")) ((ObjectNode) copy.at("/meta/bounds")).remove("serializedByteSize");
        return copy;
    }

    @Test
    void cliAndMcpMatchIncludingCompactedDefaultsAndUnchangedOriginalProjection() throws Exception {
        JsonNode expected = null;
        for (String tool : List.of("test-coverage","recommend-tests","review-context")) {
            System.clearProperty(FLAG);
            String off = mcp(tool,ID);
            assertThat(command(tool,ID,"json")).as(tool).isEqualTo(off);
            JsonNode before = JSON.readTree(off);
            assertThat(section(before,tool).has("testReferences")).isFalse();
            enable();
            String on = mcp(tool,ID);
            assertThat(command(tool,ID,"json")).as(tool).isEqualTo(on);
            assertThat(on.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(262144);
            JsonNode after = JSON.readTree(on);
            assertThat(legacy(after,tool)).isEqualTo(legacy(before,tool));
            JsonNode refs = section(after,tool).path("testReferences");
            assertThat(refs.path("items").size()).as(tool).isEqualTo(13);
            assertThat(refs.path("itemsDefaults").isObject()).isTrue();
            assertThat(refs.path("partial").asBoolean(true)).isFalse();
            assertThat(refs.path("caveat").asText()).contains("execution","invocation");
            if (expected == null) expected = refs;
            else assertThat(refs).as(tool).isEqualTo(expected);
            assertThat(mcp(tool,ID)).isEqualTo(on);
        }
    }

    @Test
    void witnessesResolveAgainstColdSnapshotAndVerbatimSourceLocations() throws Exception {
        enable();
        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        var response = JSON.readTree(mcp("test-coverage",ID));
        assertThat(response.at("/entries/0/targetId").asText()).isEqualTo("test.junit.method:checks.Real#invoke");
        assertThat(response.at("/entries/0/evidence").asText()).isEqualTo("call-evidence");
        assertThat(response.at("/notes/callEvidenceCount").asInt()).isOne();
        assertThat(response.at("/notes/namingOnlyCount").asInt()).isZero();
        var refs = response.path("testReferences");
        var seen = new TreeSet<String>();
        for (JsonNode item : refs.path("items")) {
            ObjectNode row = ((ObjectNode)refs.path("itemsDefaults")).deepCopy();
            row.setAll((ObjectNode)item);
            String name = row.path("testClass").asText();
            assertThat(seen.add(name)).isTrue();
            assertThat(name).matches("checks[.](Example[0-9]+|Real)");
            assertThat(row.path("subjectId").asText()).isEqualTo(ID);
            assertThat(row.path("sourceId").asText()).isEqualTo("java.class:"+name);
            assertThat(row.path("testClassId").asText()).isEqualTo("java.class:"+name);
            assertThat(row.has("snippet")).isFalse();
            assertThat(row.has("selector")).isFalse();
            assertThat(row.has("tier")).isFalse();
            assertThat(row.has("runHint")).isFalse();
            var owner = snapshot.artifact(row.path("ownerId").asText()).orElseThrow();
            assertThat(owner.kind()).isEqualTo("test.junit.method");
            assertThat(owner.fields().get("testClass")).isEqualTo(name);
            String path = row.path("sourcePath").asText();
            assertThat(path).startsWith("custom/checks/").isEqualTo(owner.sourceLocation());
            int line = row.path("lineStart").asInt();
            assertThat(row.path("lineEnd").asInt()).isEqualTo(line);
            assertThat(line).isEqualTo(5);
            assertThat(Files.readAllLines(root.resolve(path)).get(line-1)).contains("Subject");
            assertThat(snapshot.linksTo(ID)).filteredOn(link -> link.id().equals(row.path("linkId").asText()))
                    .singleElement().satisfies(link -> {
                        assertThat(link.sourceId()).isEqualTo(row.path("sourceId").asText());
                        assertThat(link.type()).isEqualTo("references_type");
                        assertThat(link.confidence().name()).isEqualTo(row.path("confidence").asText());
                        assertThat(link.producer()).isEqualTo(row.path("producer").asText());
                        var evidence = link.evidence().getFirst();
                        assertThat(evidence.reason()).isEqualTo(row.path("reason").asText());
                        assertThat(evidence.precision().name()).isEqualTo(row.path("precision").asText());
                        assertThat(evidence.lineStart()).isEqualTo(line);
                        assertThat(evidence.sourcePath()).isEqualTo(path);
                    });
        }
        assertThat(seen).hasSize(13);
    }

    @Test
    void unaffectedSubjectsAndTextRemainByteIdentical() {
        for (String command : List.of("test-coverage","recommend-tests","review-context")) {
            System.clearProperty(FLAG);
            String method = mcp(command,METHOD);
            String text = command(command,ID,"plain");
            enable();
            assertThat(mcp(command,METHOD)).isEqualTo(method);
            assertThat(command(command,METHOD,"json")).isEqualTo(method);
            assertThat(command(command,ID,"plain")).isEqualTo(text);
        }
    }

    private String review(int maxBytes) {
        return ResponseJson.toJson(review.handle(Map.of("role","test-reviewer",
                "targets",List.of(Map.of("kind","artifactId","ref",ID)),
                "controls",Map.of("include",List.of("coverage"),"maxResponseSize",maxBytes))));
    }

    @Test
    void budgetClipsReferencesBeforeTheSingleKnownCall() throws Exception {
        String baseline = review(4096);
        enable();
        String full = review(262144);
        int size = full.getBytes(StandardCharsets.UTF_8).length;
        assertThat(JSON.readTree(full).at("/meta/bounds/serializedByteSize").asInt()).isEqualTo(size);
        assertThat(size).isGreaterThan(4096);
        String tight = review(4096);
        JsonNode small = JSON.readTree(tight);
        assertThat(tight.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(4096);
        assertThat(small.at("/meta/bounds/serializedByteSize").asInt())
                .isEqualTo(tight.getBytes(StandardCharsets.UTF_8).length);
        assertThat(legacy(small,"review-context")).isEqualTo(legacy(JSON.readTree(baseline),"review-context"));
        var refs = small.at(REVIEW+"/testReferences");
        if (!refs.isMissingNode()) {
            assertThat(refs.path("partial").asBoolean()).isTrue();
            assertThat(refs.path("items").size()).isLessThan(13);
        }
        assertThat(small.at(REVIEW+"/coveringTests/0/artifactId").asText())
                .isEqualTo("test.junit.method:checks.Real#invoke");
        assertThat(JSON.readTree(full).at(REVIEW+"/testReferences/items").size()).isEqualTo(13);
    }
}
