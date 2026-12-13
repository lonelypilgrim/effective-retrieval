package io.effective.retrieval.mcp.golden;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 498 T020: the fail-closed behaviour of golden discovery and classification. Each test is a control the
 * conformance test relies on: if one of these stopped failing, a golden could leave the census unseen, or a
 * frozen capture could be waved through as "historical" without its oracle.
 */
class GoldenClassificationSelfTest {

    private static final String HIST = "retrieval-core-runtime/src/test/resources/498/pre498-packet-prompt/allowed-kinds.json";
    private static final String HIST_ORACLE =
            "hash retrieval-core-runtime/src/test/java/io/effective/retrieval/core/runtime/service/PacketPromptNoOpTest.java:69";
    private static final String TRAVERSE = "retrieval-mcp/src/test/resources/whynot254/traverse-nonempty-golden.json";

    private static String row(String pattern, String kind, String tool, String reason, String sha, String oracle) {
        return String.join("\t", pattern, kind, tool, "none", reason, "Reader", sha, oracle);
    }

    @Test
    void anUnclassifiedFileFailsAndIsNamed() {
        GoldenClassification gc = GoldenClassification.parse(List.of(row("a/*.json", "current", "impact", "", "", "")));
        assertThatThrownBy(() -> gc.classify(List.of("a/x.json", "b/stray.json")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("b/stray.json")
                .hasMessageNotContaining("a/x.json");
    }

    @Test
    void firstMatchWinsSoAnEarlierExclusionShadowsALaterCurrentRule() {
        GoldenClassification gc = GoldenClassification.parse(List.of(
                row("a/frag-*.json", "excluded", "", "a fragment", "", ""),
                row("a/*.json", "current", "impact", "", "", "")));
        List<GoldenClassification.Classified> c = gc.classify(List.of("a/frag-1.json", "a/full.json"));
        assertThat(c).extracting(x -> x.rule().kind())
                .containsExactly(GoldenClassification.Kind.EXCLUDED, GoldenClassification.Kind.CURRENT);
    }

    @Test
    void aDotJsonDotGoldenFileIsDiscoveredAndOtherExtensionsAreNot(@TempDir Path repo) throws IOException {
        Path root = Files.createDirectories(repo.resolve("r/nested"));
        Files.writeString(root.resolve("a.json.golden"), "{}", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("b.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("c.txt"), "{}", StandardCharsets.UTF_8);
        assertThat(GoldenRoots.discover(repo, List.of("r"), List.of()))
                .containsExactly("r/nested/a.json.golden", "r/nested/b.json");
    }

    @Test
    void aMissingRootOrFileFailsRatherThanShrinkingTheCensus(@TempDir Path repo) {
        assertThatThrownBy(() -> GoldenRoots.discover(repo, List.of("gone"), List.of()))
                .hasMessageContaining("golden root is missing: gone");
        assertThatThrownBy(() -> GoldenRoots.discover(repo, List.of(), List.of("gone.json")))
                .hasMessageContaining("golden file is missing: gone.json");
    }

    @Test
    void aDuplicateRuleFailsAtParse() {
        assertThatThrownBy(() -> GoldenClassification.parse(List.of(
                row("a/*.json", "current", "impact", "", "", ""),
                row("a/*.json", "excluded", "", "dup", "", ""))))
                .hasMessageContaining("duplicate rule `a/*.json`");
    }

    @Test
    void aMalformedRowFailsAtParse() {
        assertThatThrownBy(() -> GoldenClassification.parse(List.of("a/*.json\tcurrent\timpact")))
                .hasMessageContaining("expected 8 columns");
        assertThatThrownBy(() -> GoldenClassification.parse(List.of(row("a/*.json", "current", "", "", "", ""))))
                .hasMessageContaining("needs a tool");
        assertThatThrownBy(() -> GoldenClassification.parse(List.of(row("a/*.json", "historical", "impact", "", "", ""))))
                .hasMessageContaining("needs a reason");
    }

    @Test
    void theShippedTableIsSoundOnTheRealRepository() {
        Path repo = GoldenRoots.repoRoot();
        GoldenClassification gc = GoldenClassification.load(repo.resolve(StoredGoldenConformanceTest.TSV));
        List<GoldenClassification.Classified> c = gc.classify(GoldenRoots.discover(repo, GoldenRoots.ROOTS, GoldenRoots.FILES));
        assertThat(GoldenClassification.historicalProblems(repo, c)).isEmpty();
    }

    @Test
    void aCurrentTraverseGoldenReclassifiedHistoricalIsRejected() {
        Path repo = GoldenRoots.repoRoot();
        GoldenClassification gc = GoldenClassification.parse(List.of(
                row(TRAVERSE, "historical", "traverse", "pretend frozen", GoldenClassification.sha256(repo.resolve(TRAVERSE)),
                        HIST_ORACLE)));
        assertThat(GoldenClassification.historicalProblems(repo, gc.classify(List.of(TRAVERSE))))
                .anySatisfy(p -> assertThat(p).contains(TRAVERSE).contains("not in the closed HISTORICAL_FILES list"));
    }

    @Test
    void aWrongPinnedHashIsRejected() {
        Path repo = GoldenRoots.repoRoot();
        String wrong = "0".repeat(64);
        assertThat(problemsFor(repo, wrong, HIST_ORACLE))
                .anySatisfy(p -> assertThat(p).contains("pinned sha256 " + wrong + " but the file hashes to "));
    }

    @Test
    void aMissingOrMalformedOracleIsRejected() {
        Path repo = GoldenRoots.repoRoot();
        String sha = GoldenClassification.sha256(repo.resolve(HIST));
        assertThat(problemsFor(repo, sha, "")).anySatisfy(p -> assertThat(p).contains("no `hash|delta"));
        assertThat(problemsFor(repo, sha, "checked PacketPromptNoOpTest.java:69"))
                .anySatisfy(p -> assertThat(p).contains("no `hash|delta"));
        assertThat(problemsFor(repo, sha, "hash nowhere/Missing.java:1"))
                .anySatisfy(p -> assertThat(p).contains("oracle cites a missing file nowhere/Missing.java"));
        assertThat(problemsFor(repo, sha, HIST_ORACLE.replace(":69", ":999999")))
                .anySatisfy(p -> assertThat(p).contains("oracle line 999999 is outside"));
        // the positive control: the same row with the real hash and citation has no problem for this file
        assertThat(problemsFor(repo, sha, HIST_ORACLE)).noneSatisfy(p -> assertThat(p).startsWith(HIST + ":"));
    }

    @Test
    void aClosedListMemberLeftUnclassifiedAsHistoricalIsReported() {
        Path repo = GoldenRoots.repoRoot();
        // only one historical file classified: every other closed-list member is reported missing
        assertThat(problemsFor(repo, GoldenClassification.sha256(repo.resolve(HIST)), HIST_ORACLE))
                .anySatisfy(p -> assertThat(p).startsWith("closed-list members not classified historical:")
                        .doesNotContain(HIST + ",").contains("packet396-pre-change-capture.json"));
    }

    private static List<String> problemsFor(Path repo, String sha, String oracle) {
        GoldenClassification gc = GoldenClassification.parse(List.of(
                row(HIST, "historical", "assemble_related_context", "frozen", sha, oracle)));
        return GoldenClassification.historicalProblems(repo, gc.classify(List.of(HIST)));
    }
}
