package io.effective.retrieval.tests.eval.agenttask;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.FollowUpHint;
import io.effective.retrieval.core.runtime.context.RankedResource;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 180 (T038 / SC-010) — the ARC scorecard rows for assemble_related_context, measured END-TO-END
 * through the shipped {@link io.effective.retrieval.core.runtime.service.RetrievalService} read path the
 * MCP/CLI surfaces share. Category-scoped (NOT exact-ID): ARC-001 (understand seed ranks #1 + whyRelated),
 * ARC-002 (registry-typed relationship paths), ARC-003 (table present), ARC-005 (modify schema-valid hints
 * + changeSurface), ARC-007 (small budget: seed + primary path survive + omitted non-zero).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RelatedContextArcScorecardTest {

    private ScorecardFixtureLoader.Loaded loaded;

    @BeforeAll
    void indexOnce(@TempDir Path tmp) {
        loaded = ScorecardFixtureLoader.loadInto(tmp);
    }

    @Test
    void arc001_understandSeedRanksFirstWithWhyRelated() {
        RelatedContextResponse r = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("understand how loadFoo works").build());
        assertThat(r.interpretedIntent()).isEqualTo("understand");
        assertThat(r.rankedResources()).isNotEmpty();
        assertThat(r.rankedResources().get(0).rank()).isEqualTo(1);
        r.rankedResources().forEach(res ->
                assertThat(res.whyRelated()).as("whyRelated for %s", res.artifactId()).isNotEmpty());
    }

    @Test
    void arc002_relationshipPathsCarryRegistryLinkTypeAndEvidence() {
        RelatedContextResponse r = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("understand FooService loadFoo").build());
        // a relationship path (when present) carries a registry linkType + confidence; never fabricated.
        r.relationshipPaths().forEach(p -> p.path().forEach(hop -> {
            assertThat(hop.linkType()).isNotBlank();
            assertThat(hop.confidence()).isIn("EXACT", "INFERRED", "HEURISTIC", "MANUAL");
        }));
    }

    @Test
    void arc003_tablePromptSurfacesTheTable() {
        String tableId = loaded.constants().invoiceTable();
        RelatedContextResponse r = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("understand the invoice table")
                        .seedArtifactIds(List.of(tableId)).build());
        assertThat(r.rankedResources().stream().anyMatch(res -> res.kind().equals("db.table"))).isTrue();
    }

    @Test
    void arc005_modifyEmitsSchemaValidHintsAndChangeSurface() {
        String methodId = loaded.constants().fooLoadFoo();
        RelatedContextResponse r = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("safely change loadFoo")
                        .intent(RelatedIntent.MODIFY)
                        .seedArtifactIds(List.of(methodId))
                        .maxResponseSize(131072).build());
        List<FollowUpHint> hints = r.followUpHints();
        FollowUpHint validate = hints.stream().filter(h -> h.tool().equals("validate_refactoring"))
                .findFirst().orElseThrow();
        assertThat(validate.arguments()).containsKey("artifactId").containsEntry("changeType", "rename");
        FollowUpHint recommend = hints.stream().filter(h -> h.tool().equals("recommend_tests"))
                .findFirst().orElseThrow();
        assertThat(recommend.arguments().get("artifactIds")).isInstanceOf(List.class);
        RankedResource method = r.rankedResources().stream()
                .filter(res -> res.artifactId().equals(methodId)).findFirst().orElseThrow();
        assertThat(method.changeSurface()).isNotNull();
    }

    @Test
    void arc007_smallBudgetKeepsSeedAndAccountsOmitted() {
        RelatedContextResponse full = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("understand loadFoo and all related").maxResponseSize(131072).build());
        String topId = full.rankedResources().get(0).artifactId();
        RelatedContextResponse small = loaded.service().assembleRelatedContext(
                RelatedContextRequest.builder("understand loadFoo and all related").maxResponseSize(4096).build());
        assertThat(small.rankedResources().get(0).artifactId()).isEqualTo(topId);
        if (full.rankedResources().size() > small.rankedResources().size()) {
            assertThat(small.omitted().isEmpty()).isFalse();
        }
    }
}
