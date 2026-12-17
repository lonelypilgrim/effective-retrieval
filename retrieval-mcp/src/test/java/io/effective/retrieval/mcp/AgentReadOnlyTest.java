package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobState;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobStore;
import io.effective.retrieval.core.runtime.index.AsyncIndexState;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AgentReadOnlyTest {
    @TempDir Path directory;
    Path root;
    Path workspace;
    Map<String,String> env;
    RetrievalRuntimeFactory factory;

    @BeforeEach void prepare() throws Exception {
        root = directory.toRealPath();
        workspace = root.resolve(".effective-retrieval");
        env = Map.of("ER_MCP_TOOLS","er_project", "EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        Files.writeString(Files.createDirectories(root.resolve("src/main/java")).resolve("Probe.java"), "class Probe {}");
        factory = RetrievalRuntimeFactory.localDefault();
        var service = factory.create(root);
        try {
            assertThat(service.indexProject(root).freshness()).isEqualTo("FRESH");
        } finally {
            service.release();
        }
    }

    private McpToolGateway start() {
        var gateway = McpServerMain.defaultGateway(env::get, System.err);
        var initialization = McpServerMain.initializeResult(gateway, null);
        assertThat(initialization.get("instructions").toString()).contains("er_project");
        return gateway;
    }

    private Map<?,?> check(McpToolGateway gateway) {
        return (Map<?,?>) gateway.invoke("er_project", Map.of("health",true));
    }

    @Test void neitherInitializationNorBindingRecoversADeadJob() throws Exception {
        var state = new AsyncIndexJobState("index-job-123e4567-e89b-12d3-a456-426614174000",
                root.toString(), AsyncIndexState.RUNNING, Instant.EPOCH, Instant.EPOCH,
                null,null,null,null,0,List.of(),null);
        var jobs = new AsyncIndexJobStore();
        jobs.save(root, state);
        Path path = AsyncIndexJobStore.statePath(root);
        var bytes = Files.readAllBytes(path);
        var lastWrite = Files.getLastModifiedTime(path);
        var gateway = start();
        assertThat(Files.readAllBytes(path)).isEqualTo(bytes);
        var page = check(gateway);
        assertThat(page.get("freshness")).isEqualTo("FRESH");
        assertThat(Files.readAllBytes(path)).isEqualTo(bytes);
        assertThat(Files.getLastModifiedTime(path)).isEqualTo(lastWrite);
        assertThat(jobs.load(root).orElseThrow().state()).isEqualTo(AsyncIndexState.RUNNING);
        assertThat(check(gateway)).isEqualTo(page);
        assertThat(Files.readAllBytes(path)).isEqualTo(bytes);
    }

    @ParameterizedTest
    @ValueSource(strings={"lucene","lucene/artifacts","index-publication.json","graph-snapshot.json",
            "fact-cache.json.gz","index-manifest.json"})
    void aliasToOriginalFilesIsStillRefused(String relative) throws Exception {
        var gateway = start();
        var first = check(gateway);
        assertThat(first.get("freshness")).isEqualTo("FRESH");
        var target = workspace.resolve(relative);
        var prior = Files.move(target, workspace.resolve("original"));
        Files.createSymbolicLink(target, prior);
        var second = check(gateway);
        assertThat(second.get("freshness")).as(relative).isEqualTo("UNKNOWN");
        assertThat(second.get("generation")).isNull();
        assertThat(second.get("health")).isEqualTo(Map.of("status","unavailable"));
        assertThat(Files.isSymbolicLink(target)).isTrue();
        Files.delete(target);
        Files.move(prior,target);
        assertThat(check(gateway)).isEqualTo(first);
    }

    @Test void evenAReadableLinkedCommitIsNotEvidence() throws Exception {
        Path commit;
        try (var paths = Files.list(workspace.resolve("lucene/artifacts"))) {
            commit = paths.filter(p -> p.getFileName().toString().startsWith("segments_"))
                    .findFirst().orElseThrow();
        }
        var real = Files.move(commit, workspace.resolve("original"));
        Files.createSymbolicLink(commit,real);
        var page = check(start());
        assertThat(page.get("freshness")).isEqualTo("UNKNOWN");
        assertThat(page.get("generation")).isNull();
        assertThat(page.get("health")).isEqualTo(Map.of("status","unavailable"));
    }

    @Test void multipleLinksToTheSameRegularFileAreAlsoRejected() throws Exception {
        Path alias = Files.createLink(root.resolve("copy"), workspace.resolve("index-manifest.json"));
        var page = check(start());
        assertThat(page.get("freshness")).isEqualTo("UNKNOWN");
        assertThat(page.get("generation")).isNull();
        Files.delete(alias);
        assertThat(check(start()).get("freshness")).isEqualTo("FRESH");
    }

    @Test void installedProducerMismatchIsStaleEvenIfManifestStillLoads() throws Exception {
        var mapper = new ObjectMapper();
        Path path = workspace.resolve("index-manifest.json");
        var original = Files.readAllBytes(path);
        var manifest = mapper.readTree(original);
        var records = (com.fasterxml.jackson.databind.node.ArrayNode) manifest.path("pluginStatuses");
        if (records.isEmpty()) {
            records.addObject().put("pluginId","previous").put("version","1").put("runStatus","COMPLETED");
        } else {
            ((com.fasterxml.jackson.databind.node.ObjectNode)records.get(0)).put("version","earlier");
        }
        mapper.writeValue(path.toFile(),manifest);
        var gateway = start();
        var page = check(gateway);
        assertThat(page.get("freshness")).isEqualTo("STALE");
        assertThat(page.get("generation")).isNull();
        assertThat(page.get("health")).isEqualTo(Map.of("status","unavailable"));
        Files.write(path,original);
        assertThat(check(gateway).get("freshness")).isEqualTo("FRESH");
    }
}
