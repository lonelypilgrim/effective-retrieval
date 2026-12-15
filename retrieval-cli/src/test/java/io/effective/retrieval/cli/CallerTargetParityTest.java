package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.tools.ExplainRelatedTool;
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CallerTargetParityTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SAVE = "java.method:p.Store#save()";
    private static final String CALLER = "java.method:p.Store#write()";
    private static final String OTHER = "java.method:q.Store#save()";
    private RetrievalService service;
    private RetrievalCliFacade cli;
    private McpRetrievalFacade mcp;

    @BeforeEach
    void index(@TempDir Path project) throws Exception {
        var root = project.resolve("src/main/java");
        Files.writeString(Files.createDirectories(root.resolve("p")).resolve("Store.java"), """
                package p;
                public class Store {
                    public void save() { helper(); }
                    public void save(int n) {}
                    private void helper() {}
                    public void write() { save(); }
                    public void number() { save(42); }
                    public void Run() {}
                    public void spare() {}
                    public void callback() {}
                    public Runnable ref() { return this::callback; }
                }
                """);
        Files.writeString(Files.createDirectories(root.resolve("q")).resolve("Store.java"), """
                package q;
                public class Store {
                    public void save() {}
                    public void other() { save(); }
                }
                """);
        service = RetrievalRuntimeFactory.localDefault().create(project);
        cli = new RetrievalCliFacade(service);
        mcp = new McpRetrievalFacade(service);
        assertThat(run("index", project.toString(), "--format", "json").path("freshness").asText())
                .isEqualTo("FRESH");
    }

    @AfterEach
    void release() {
        if (service != null) service.release();
    }

    private JsonNode run(String... args) throws Exception {
        var invocation = CliTestFixture.run(cli, args);
        assertThat(invocation.exitCode()).as("stderr %s", invocation.stderr()).isZero();
        return JSON.readTree(invocation.stdout());
    }

    private JsonNode resolve(String name, int limit) throws Exception {
        var invocation = CliTestFixture.run(cli, "resolve", "--name", name,
                "--limit", String.valueOf(limit), "--caller-targets", "--format", "json");
        assertThat(invocation.exitCode()).as("stderr %s", invocation.stderr()).isZero();
        var payload = new ResolveSymbolTool(mcp).handle(Map.of("name", name, "limit", limit, "callerTargets", true));
        assertThat(invocation.stdout().stripTrailing()).isEqualTo(ResponseJson.toJson(payload));
        var page = JSON.readTree(invocation.stdout());
        assertThat(page.path("freshness").asText()).isEqualTo("CURRENT");
        assertThat(page.path("generationId").asText()).isNotBlank();
        return page;
    }

    @Test
    void offersDistinctChoicesAndNoImplicitWinnerEvenWhenClipped() throws Exception {
        JsonNode all = resolve("save", 10);
        assertThat(all.path("candidates").size()).isEqualTo(3);
        assertThat(all.findValuesAsText("fromArtifactId")).containsExactlyInAnyOrder(SAVE, OTHER,
                "java.method:p.Store#save(int)");
        for (var choice : all.path("candidates")) {
            var target = choice.path("callerTarget");
            assertThat(target.at("/traverse/fromArtifactId")).isEqualTo(choice.path("artifactId"));
            assertThat(choice.path("qualifiedName").asText()).isEqualTo(
                    target.path("owner").asText() + "#" + target.path("signature").asText());
            assertThat(choice.at("/location/startLine").asInt()).isGreaterThan(0);
            assertThat(choice.at("/location/path").asText()).endsWith("/Store.java");
        }
        var page = resolve("save", 1);
        assertThat(page.has("unique")).isFalse();
        assertThat(page.path("truncated").asBoolean()).isTrue();
        assertThat(page.path("omittedCount").asInt()).isEqualTo(2);
        assertThat(page.at("/candidates/0")).isEqualTo(all.at("/candidates/0"));
        assertThat(resolve("save", 51).findValuesAsText("code")).contains("resolve.limit_clamped");
        assertThat(resolve("p.Store#save", 10).findValuesAsText("fromArtifactId"))
                .containsExactlyInAnyOrder(SAVE, "java.method:p.Store#save(int)");
        assertThat(resolve("p.Store#save(int)", 10).at("/unique/callerTarget/signature").asText())
                .isEqualTo("save(int)");
    }

    @Test
    void preservesOrdinaryResolutionAndRefusesIncompatibleKind() throws Exception {
        var plain = CliTestFixture.run(cli, "resolve", "--name", "save", "--format", "json");
        assertThat(plain.exitCode()).isZero();
        assertThat(plain.stdout()).doesNotContain("callerTarget");
        var ordinary = new ResolveSymbolTool(mcp).handle(Map.of("name", "save", "callerTargets", false));
        assertThat(plain.stdout().stripTrailing()).isEqualTo(ResponseJson.toJson(ordinary));
        var wrong = CliTestFixture.run(cli, "resolve", "--name", "save", "--kind", "java.field",
                "--caller-targets");
        assertThat(wrong.exitCode()).isEqualTo(2);
        assertThat(JSON.readTree(wrong.stdout()).path("code").asText()).isEqualTo("caller.invalid_kind");
    }

    @Test
    void missingTargetsNeverAuthorizeTheNearestChoice() throws Exception {
        for (String name : List.of("p.Store#save(String)", "z.Store#save", "Run", "missingMethod")) {
            var miss = resolve(name, 10);
            assertThat(miss.path("noExactMatch").asBoolean()).as(name).isTrue();
            assertThat(miss.findValues("callerTarget")).isEmpty();
        }
        assertThat(resolve("p.Store#Run", 10).at("/unique/callerTarget/signature").asText()).isEqualTo("Run()");
        var spare = resolve("p.Store#spare()", 10).at("/unique/callerTarget/traverse");
        assertThat(discover(spare).path("data").size()).isZero();
    }

    private JsonNode discover(JsonNode recipe) throws Exception {
        return run("traverse", recipe.path("fromArtifactId").asText(), "--direction", recipe.path("direction").asText(),
                "--max-depth", recipe.path("maxDepth").asText(), "--max-paths", recipe.path("maxPaths").asText(),
                "--link-types", recipe.at("/linkTypeFilter/0").asText(), "--format", "json");
    }

    private JsonNode proof(String caller, String target) throws Exception {
        var command = run("explain", caller, target, "--direction", "forward", "--max-depth", "1",
                "--link-types", "calls", "--style", "proof", "--format", "json");
        var result = new ExplainRelatedTool(mcp).handle(Map.of("from", caller, "to", target,
                "style", "proof", "direction", "forward", "maxDepth", 1, "allowedLinkTypes", List.of("calls")));
        var trace = (io.effective.retrieval.core.runtime.explain.ProofTrace) result;
        var served = JSON.readTree(ResponseJson.toJson(ExplainRelatedTool.toPayload(trace, cli.edgeTypeRegistry())));
        assertThat(command).isEqualTo(served);
        return command;
    }

    @Test
    void selectedIdentityFindsOnlyItsActualIncomingSourceAndSharesTheProof() throws Exception {
        var selection = resolve("p.Store#save()", 10);
        var recipe = selection.at("/unique/callerTarget/traverse");
        assertThat(recipe.path("fromArtifactId").asText()).isEqualTo(SAVE);
        var discovery = discover(recipe);
        assertThat(discovery.path("data").size()).isOne();
        assertThat(discovery.at("/data/0/artifactIds/1").asText()).isEqualTo(CALLER);
        assertThat(discovery.at("/data/0/linkTypes/0").asText()).isEqualTo("calls");
        var proof = proof(CALLER, SAVE);
        assertThat(proof.path("generationId")).isEqualTo(selection.path("generationId"));
        var hop = proof.at("/paths/0/hops/0");
        assertThat(hop.path("sourceId").asText()).isEqualTo(CALLER);
        assertThat(hop.path("targetId").asText()).isEqualTo(SAVE);
        assertThat(hop.path("linkType").asText()).isEqualTo("calls");
        assertThat(hop.path("invocationForm").asText()).isEqualTo("direct");
        assertThat(hop.path("targetResolution").asText()).isEqualTo("must");
        assertThat(hop.path("evidenceRefs").size()).isPositive();
        assertThat(proof.path("evidencePacket").findValuesAsText("sourcePath")).contains("src/main/java/p/Store.java");
        assertThat(proof(CALLER, OTHER).path("paths").size()).isZero();
        assertThat(proof(SAVE, CALLER).path("paths").size()).isZero();
        assertThat(resolve("p.Store#save()", 10)).isEqualTo(selection);
    }

    @Test
    void sourceOnlyReferenceCannotEstablishADirectCall() throws Exception {
        var proof = proof("java.method:p.Store#ref()", "java.method:p.Store#callback()");
        // The method-reference lane requires bytecode. This source-only fixture cannot prove a call.
        assertThat(proof.path("paths").size()).isZero();
        assertThat(McpServerMain.gatewayForTier(false).descriptors()).extracting(d -> d.name())
                .contains("resolve_symbol", "traverse").doesNotContain("explain_related");
        assertThat(McpServerMain.gatewayForTier(true).descriptors()).extracting(d -> d.name())
                .contains("resolve_symbol", "traverse", "explain_related");
    }

    @Test
    void walksOneDeclarationPerPageAcrossBothSurfaces() throws Exception {
        var tool = new ResolveSymbolTool(mcp);
        var all = resolve("save", 50);
        String token = "first";
        for (int i = 0; i < 3; i++) {
            var page = run("resolve", "--name", "save", "--limit", "1", "--caller-targets",
                    "--caller-page", token, "--format", "json");
            var payload = tool.handle(Map.of("name","save","limit",1,"callerTargets",true,"callerPage",token));
            assertThat(page).isEqualTo(JSON.readTree(ResponseJson.toJson(payload)));
            assertThat(page.path("candidates").size()).isOne();
            assertThat(page.at("/candidates/0")).isEqualTo(all.path("candidates").get(i));
            assertThat(page.at("/candidates/0/rank").asInt()).isEqualTo(i + 1);
            assertThat(page.path("omittedCount").asInt(-1)).isEqualTo(2 - i);
            assertThat(page.path("truncated").booleanValue()).isEqualTo(i < 2);
            assertThat(page.has("nextCallerPage")).isEqualTo(i < 2);
            assertThat(page.has("unique")).isFalse();
            assertThat(page.has("paths")).isFalse();
            token = page.path("nextCallerPage").asText();
        }
        assertThat(run("resolve", "--name", "save", "--limit", "50", "--caller-targets",
                "--caller-page", "first", "--format", "json")).isEqualTo(all);
    }

    @Test
    void rejectsRepeatedOrInvalidPagingOptionsBeforeMerging() {
        for (var flags : List.of(List.of("--caller-page","bad","--caller-page","first"),
                List.of("--limit","0","--limit","10","--caller-page","first"),
                List.of("--limit","51","--caller-page","first"),
                List.of("--limit","0","--caller-page","first"),
                List.of("--limit","1.5","--caller-page","first"),
                List.of("--limit","999999999999","--caller-page","first"),
                List.of("--caller-page","bad"),
                List.of("--caller-page","first","--caller-targets"))) {
            var args = new java.util.ArrayList<>(List.of("resolve","--name","save","--caller-targets"));
            args.addAll(flags);
            var invocation = CliTestFixture.run(cli, args.toArray(String[]::new));
            assertThat(invocation.exitCode()).as("%s", args).isNotZero();
            assertThat(invocation.stdout()).doesNotContain("candidates", "unique", "noExactMatch");
        }
        var ordinary = CliTestFixture.run(cli, "resolve", "--name", "save", "--caller-page", "first");
        assertThat(ordinary.exitCode()).isNotZero();
        assertThat(ordinary.stdout()).doesNotContain("candidates", "unique");
        var legacy = CliTestFixture.run(cli, "resolve", "--name", "save", "--limit", "0", "--limit", "2");
        assertThat(legacy.exitCode()).isZero();
    }

    @Test
    void replacingTheIndexInvalidatesEvenANowUniqueAnswer(@TempDir Path project) throws Exception {
        var page = run("resolve", "--name", "save", "--limit", "1", "--caller-targets",
                "--caller-page", "first", "--format", "json");
        var token = page.path("nextCallerPage").asText();
        assertThat(token).isNotBlank();
        Path file = Files.createDirectories(project.resolve("src/main/java/p")).resolve("One.java");
        Files.writeString(file, "package p; public class One { public void save() {} }");
        service.release();
        service = RetrievalRuntimeFactory.localDefault().create(project);
        cli = new RetrievalCliFacade(service);
        mcp = new McpRetrievalFacade(service);
        run("index", project.toString(), "--format", "json");
        assertThat(resolve("save", 1).has("unique")).isTrue();
        for (int n = 0; n < 2; n++) {
            if (n == 1) {
                Files.writeString(file, "package p; public class One { public void other() {} }");
                run("index", project.toString(), "--format", "json");
                assertThat(resolve("save", 1).has("noExactMatch")).isTrue();
            }
            var failure = CliTestFixture.run(cli, "resolve", "--name", "save", "--limit", "1",
                    "--caller-targets", "--caller-page", token, "--format", "json");
            assertThat(failure.exitCode()).isNotZero();
            var rejected = JSON.readTree(failure.stdout());
            assertThat(rejected.path("error").asText()).isEqualTo("caller_targets_unavailable");
            assertThat(rejected.path("code").asText()).isEqualTo("caller.page_mismatch");
            assertThat(rejected.has("noExactMatch")).isFalse();
            assertThat(rejected.has("unique")).isFalse();
            var served = new ResolveSymbolTool(mcp).handle(Map.of("name", "save", "limit", 1,
                    "callerTargets", true, "callerPage", token));
            assertThat(rejected).isEqualTo(JSON.readTree(ResponseJson.toJson(served)));
        }
    }
}
