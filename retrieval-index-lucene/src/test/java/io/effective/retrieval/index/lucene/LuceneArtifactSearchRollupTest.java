package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Feature 297: type-rollup / member collapse in {@link LuceneArtifactSearch#rank}. */
class LuceneArtifactSearchRollupTest {

    private static final String TYPE_QN = "com.example.CmsSqlManager";
    private static final String TYPE_ID = "java.class:" + TYPE_QN;

    private static List<Artifact> typePlusMembers(int memberCount) {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact(TYPE_ID, "java.class", "api", "CmsSqlManager", TYPE_QN,
                "CmsSqlManager CmsSqlManager sql manager", "/src/CmsSqlManager.java"));
        IntStream.rangeClosed(1, memberCount).forEach(i -> {
            String methodQn = TYPE_QN + "#method" + i + "()";
            artifacts.add(artifact("java.method:" + methodQn, "java.method", "api", "method" + i, methodQn,
                    "CmsSqlManager method" + i + " sql", "/src/CmsSqlManager.java"));
        });
        return artifacts;
    }

    private static RetrievalControls rollupControls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 32768, 8, 8, 200, true, Set.of(), Set.of())
                .withCollapseMembers(true);
    }

    private static RetrievalControls flatControls(int maxResults) {
        return new RetrievalControls(0.0, maxResults, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    @Test
    void membersCollapseUnderContainingType() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(typePlusMembers(21), "generation-297");

        List<RankedResult> flat = search.search("CmsSqlManager", null, null, flatControls(50));
        assertThat(flat).hasSize(22);
        assertThat(flat.stream().map(RankedResult::artifactId).toList())
                .contains(TYPE_ID)
                .anyMatch(id -> id.startsWith("java.method:"));

        List<RankedResult> collapsed = search.search("CmsSqlManager", null, null, rollupControls(20));
        assertThat(collapsed).hasSize(1);
        RankedResult parent = collapsed.get(0);
        assertThat(parent.artifactId()).isEqualTo(TYPE_ID);
        assertThat(parent.rank()).isEqualTo(1);
        assertThat(parent.members()).hasSize(10);
        assertThat(parent.omittedMemberCount()).isEqualTo(11);
        List<String> expectedChildOrder = flat.stream()
                .map(RankedResult::artifactId)
                .filter(id -> id.startsWith("java.method:"))
                .limit(10)
                .toList();
        assertThat(parent.members().stream().map(RankedResult::artifactId).toList())
                .containsExactlyElementsOf(expectedChildOrder);
        assertThat(collapsed.stream().map(RankedResult::artifactId))
                .noneMatch(id -> id.startsWith("java.method:"));
    }

    @Test
    void collapseMembersFalseIsByteIdentical() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(typePlusMembers(5), "generation-297");

        List<RankedResult> baseline = search.search("CmsSqlManager", null, null, flatControls(50));
        List<RankedResult> explicitOff = search.search("CmsSqlManager", null, null,
                flatControls(50).withCollapseMembers(false));

        assertThat(explicitOff).containsExactlyElementsOf(baseline);
        assertThat(baseline).hasSize(6);
        assertThat(baseline.stream().allMatch(r -> r.members().isEmpty())).isTrue();
        assertThat(baseline.stream().allMatch(r -> r.omittedMemberCount() == 0)).isTrue();
    }

    @Test
    void orphanMemberStaysTopLevel() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.method:com.example.OrphanService#discontinueOrder", "java.method", "api",
                        "discontinueOrder", "com.example.OrphanService#discontinueOrder",
                        "discontinueOrder OrphanService", "/src/OrphanService.java")), "generation-297");

        List<RankedResult> results = search.search("discontinueOrder", null, null, rollupControls(20));
        assertThat(results).hasSize(1);
        assertThat(results.get(0).artifactId())
                .isEqualTo("java.method:com.example.OrphanService#discontinueOrder");
        assertThat(results.get(0).members()).isEmpty();
    }

    @Test
    void childCapTruncatesWithMarkerAndFollowup() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(typePlusMembers(15), "generation-297");

        List<RankedResult> collapsed = search.search("CmsSqlManager", null, null, rollupControls(20));
        RankedResult parent = collapsed.get(0);
        assertThat(parent.members()).hasSize(10);
        assertThat(parent.omittedMemberCount()).isEqualTo(5);
    }

    @Test
    void membersAttachToCorrectParent() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.Alpha", "java.class", "api", "Alpha", "com.example.Alpha",
                        "Alpha shared", "/src/Alpha.java"),
                artifact("java.class:com.example.Beta", "java.class", "api", "Beta", "com.example.Beta",
                        "Beta shared", "/src/Beta.java"),
                artifact("java.method:com.example.Alpha#one", "java.method", "api", "one",
                        "com.example.Alpha#one", "Alpha one shared", "/src/Alpha.java"),
                artifact("java.method:com.example.Beta#two", "java.method", "api", "two",
                        "com.example.Beta#two", "Beta two shared", "/src/Beta.java")), "generation-297");

        List<RankedResult> collapsed = search.search("shared", null, null, rollupControls(20));
        assertThat(collapsed).hasSize(2);
        RankedResult alpha = collapsed.stream().filter(r -> r.artifactId().equals("java.class:com.example.Alpha"))
                .findFirst().orElseThrow();
        RankedResult beta = collapsed.stream().filter(r -> r.artifactId().equals("java.class:com.example.Beta"))
                .findFirst().orElseThrow();
        assertThat(alpha.members()).extracting(RankedResult::artifactId)
                .containsExactly("java.method:com.example.Alpha#one");
        assertThat(beta.members()).extracting(RankedResult::artifactId)
                .containsExactly("java.method:com.example.Beta#two");
    }

    @Test
    void collapseUnderInterfaceAndEnumParents() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.interface:com.example.Foo", "java.interface", "api", "Foo", "com.example.Foo",
                        "Foo iface", "/src/Foo.java"),
                artifact("java.method:com.example.Foo#bar", "java.method", "api", "bar",
                        "com.example.Foo#bar", "Foo bar iface", "/src/Foo.java"),
                artifact("java.enum:com.example.Color", "java.enum", "api", "Color", "com.example.Color",
                        "Color enum", "/src/Color.java"),
                artifact("java.method:com.example.Color#RED", "java.method", "api", "RED",
                        "com.example.Color#RED", "Color RED enum", "/src/Color.java")), "generation-297");

        List<RankedResult> collapsed = search.search("iface enum", null, null, rollupControls(20));
        assertThat(collapsed).hasSize(2);
        RankedResult iface = collapsed.stream()
                .filter(r -> r.artifactId().equals("java.interface:com.example.Foo")).findFirst().orElseThrow();
        RankedResult en = collapsed.stream()
                .filter(r -> r.artifactId().equals("java.enum:com.example.Color")).findFirst().orElseThrow();
        assertThat(iface.members()).extracting(RankedResult::artifactId)
                .containsExactly("java.method:com.example.Foo#bar");
        assertThat(en.members()).extracting(RankedResult::artifactId)
                .containsExactly("java.method:com.example.Color#RED");
    }

    @Test
    void maxResultsBackfillSurfacesCompetingMatch() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        List<Artifact> artifacts = new ArrayList<>(typePlusMembers(4));
        artifacts.add(artifact("java.class:com.example.OtherService", "java.class", "api", "OtherService",
                "com.example.OtherService", "OtherService CmsSqlManager tail", "/src/OtherService.java"));
        search.index(artifacts, "generation-297");

        RetrievalControls floodControls = new RetrievalControls(0.0, 3, 32768, 8, 8, 200, true, Set.of(), Set.of());
        List<RankedResult> flat = search.search("CmsSqlManager", null, null, floodControls);
        assertThat(flat).hasSize(3);
        assertThat(flat.stream().map(RankedResult::artifactId))
                .doesNotContain("java.class:com.example.OtherService");

        List<RankedResult> collapsed = search.search("CmsSqlManager", null, null,
                floodControls.withCollapseMembers(true));
        assertThat(collapsed).hasSize(2);
        assertThat(collapsed.stream().map(RankedResult::artifactId).toList())
                .containsExactly(TYPE_ID, "java.class:com.example.OtherService");
        assertThat(collapsed.get(0).members()).hasSize(4);
    }
}
