package io.effective.retrieval.cli;

import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.A;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.B;
import static io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture.C1;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.impact.diff.CountingLauncher;
import io.effective.retrieval.core.runtime.impact.diff.TempGitRepo;
import io.effective.retrieval.core.runtime.service.DiffIndexFixture;
import io.effective.retrieval.core.runtime.service.ImpactOriginsGraphFixture;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 531 (T012, FR-018, D7, D9): {@code er impact --ids} and {@code --from-diff}. */
class ImpactCommandOriginsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PATH = "src/p/T.java";
    private static final String V1 = "package p;\nclass T {\n  void a() {\n    one();\n  }\n  void b() {\n    bee();\n"
            + "  }\n}\n";

    @TempDir
    Path root;

    @Test
    void idsMergesTheListedOrigins() throws Exception {
        RetrievalCliFacade cli = new RetrievalCliFacade(ImpactOriginsGraphFixture.indexed(root));

        JsonNode reply = json(cli, "impact", "--ids", B + "," + A, "--format", "json");

        assertThat(reply.path("originCap").asInt()).isEqualTo(50);
        assertThat(reply.path("origins")).extracting(o -> o.path("requestedId").asText()).containsExactly(A, B);
        // The declaring class first (distance 1, class tier), then the callers.
        assertThat(reply.path("impacted").get(0).path("id").asText()).isEqualTo(ImpactOriginsGraphFixture.T);
        assertThat(reply.path("impacted").get(1).path("id").asText()).isEqualTo(C1);
    }

    @Test
    void fromDiffSeedsTheWorkingTreeEditAndHonoursBaseHeadAndDiffPaths() throws Exception {
        TempGitRepo repo = TempGitRepo.init(root).write(PATH, V1).write("other/O.java", "class O {}\n");
        String first = repo.commit("v1");
        RetrievalService service = indexed();
        repo.write(PATH, V1.replace("one();", "two();")).write("other/O.java", "class O { }\n");
        String second = repo.commit("v2");
        repo.write(PATH, V1.replace("bee();", "buzz();"));
        RetrievalCliFacade cli = new RetrievalCliFacade(service);

        JsonNode worktree = json(cli, "impact", "--from-diff", "--format", "json");
        JsonNode commits = json(cli, "impact", "--from-diff", "--base", first, "--head", second, "--diff-path",
                "src", "--format", "json");
        JsonNode repeated = json(cli, "impact", "--from-diff", "--base", first, "--head", second, "--diff-path",
                "src", "--diff-path", "other", "--format", "json");
        JsonNode comma = json(cli, "impact", "--from-diff", "--base", first, "--head", second, "--diff-path",
                "src,other", "--format", "json"); // one path that names nothing, as MCP's ["src,other"] does

        assertThat(worktree.path("diff").path("headCommit").asText()).isEqualTo("WORKTREE");
        assertThat(commits.path("diff").path("baseCommit").asText()).isEqualTo(first);
        assertThat(commits.path("diff").path("changedFiles").asInt()).isEqualTo(1);
        assertThat(repeated.path("diff").path("changedFiles").asInt()).isEqualTo(2);
        assertThat(comma.path("diff").path("changedFiles").asInt()).isZero();
    }

    @Test
    void everyOriginModeConflictIsCodedAndStartsNoGitProcess() throws Exception {
        TempGitRepo.init(root).write(PATH, V1).commit("v1");
        CountingLauncher launcher = CountingLauncher.system();
        RetrievalCliFacade cli = new RetrievalCliFacade(indexed().withImpactProcessLauncher(launcher));
        List<String[]> conflicts = List.of(
                new String[] {"impact", A, "--ids", B},
                new String[] {"impact", A, "--from-diff"},
                new String[] {"impact", "--ids", A, "--from-diff"},
                new String[] {"impact", "--ids", A, "--base", "HEAD"},
                new String[] {"impact", A, "--diff-path", "src"},
                new String[] {"impact", "--max-depth", "3"});

        for (String[] argv : conflicts) {
            List<String> withFormat = new ArrayList<>(List.of(argv));
            withFormat.addAll(List.of("--format", "json"));
            JsonNode reply = json(cli, withFormat.toArray(String[]::new));
            assertThat(codes(reply)).as(String.join(" ", argv)).containsExactly("impact.origin_mode_conflict");
            assertThat(reply.path("origins")).isEmpty();
        }
        assertThat(launcher.calls()).isEmpty();
    }

    @Test
    void aBareImpactKeepsItsUsageError() {
        CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(ImpactOriginsGraphFixture.indexed(root)),
                "impact");

        assertThat(inv.stderr()).contains("Missing required argument: artifact-id");
    }

    @Test
    void theFollowUpCommandCarriesTheOriginModeAndNeverAFakeHead() throws Exception {
        RetrievalCliFacade ids = new RetrievalCliFacade(ImpactOriginsGraphFixture.indexed(root.resolve("ids")));
        TempGitRepo repo = TempGitRepo.init(root.resolve("repo")).write(PATH, V1);
        repo.commit("v1");
        RetrievalService service = new DiffIndexFixture(repo.root()).file(PATH, V1)
                .artifact("java.method:p.T#a()", "java.method", PATH, 3, 5)
                .artifact("java.method:q.X#x()", "java.method", "src/q/X.java", 1, 2)
                .artifact("java.method:q.Y#y()", "java.method", "src/q/Y.java", 1, 2)
                .link("java.method:q.X#x()", "java.method:p.T#a()", "calls")
                .link("java.method:q.Y#y()", "java.method:p.T#a()", "calls").build();
        repo.write(PATH, V1.replace("one();", "two();"));

        String idsFollowup = json(ids, "impact", "--ids", A + "," + B, "--max-results", "1", "--format", "json")
                .path("continuation").path("followupQuery").asText();
        String diffFollowup = json(new RetrievalCliFacade(service), "impact", "--from-diff", "--diff-path", "src",
                "--max-results", "1", "--format", "json").path("continuation").path("followupQuery").asText();

        assertThat(idsFollowup).startsWith("impact --ids '" + A + "," + B + "' --max-results 1 --cursor ");
        assertThat(diffFollowup).startsWith("impact --from-diff --diff-path 'src' --max-results 1 --cursor ")
                .doesNotContain("--head").doesNotContain("--base");
    }

    private RetrievalService indexed() {
        return new DiffIndexFixture(root).file(PATH, V1)
                .artifact("java.class:p.T", "java.class", PATH, 2, 9)
                .artifact("java.method:p.T#a()", "java.method", PATH, 3, 5)
                .artifact("java.method:p.T#b()", "java.method", PATH, 6, 8)
                .artifact("java.method:q.X#x()", "java.method", "src/q/X.java", 1, 2)
                .link("java.class:p.T", "java.method:p.T#a()", "declares")
                .link("java.class:p.T", "java.method:p.T#b()", "declares")
                .link("java.method:q.X#x()", "java.method:p.T#a()", "calls").build();
    }

    private static JsonNode json(RetrievalCliFacade cli, String... args) throws Exception {
        CliTestFixture.Invocation inv = CliTestFixture.run(cli, args);
        assertThat(inv.exitCode()).as(inv.stderr()).isZero();
        return JSON.readTree(inv.stdout());
    }

    private static List<String> codes(JsonNode reply) {
        List<String> codes = new ArrayList<>();
        reply.path("diagnostics").forEach(d -> codes.add(d.path("code").asText()));
        return codes;
    }
}
