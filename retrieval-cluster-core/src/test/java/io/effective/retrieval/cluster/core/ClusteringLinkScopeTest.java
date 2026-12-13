package io.effective.retrieval.cluster.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.LinkTypeTier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 371 — clustering's frozen scope, and the empty-scope failure it must refuse.
 *
 * <p>An empty scope is the dangerous state, not a missing file: {@code GraphProjection} skips every edge
 * whose type it cannot weight, so an empty scope produces an <b>empty projection</b> — zero clusters, no
 * exception, and nothing downstream that distinguishes it from a corpus that genuinely has no clusters.
 * That is the shape of failure this feature exists to oppose, so it is asserted rather than assumed.
 */
class ClusteringLinkScopeTest {

    @Test
    @DisplayName("the frozen scope carries the 13 pre-371 declarations with their exact tiers")
    void frozenScopeIsThePreFeatureThirteen() {
        Map<String, LinkTypeTier> tiers = ClusteringLinkScope.frozen().linkTypeTiers();

        assertThat(tiers).hasSize(13);
        assertThat(tiers)
                .containsEntry("calls", LinkTypeTier.STRUCTURAL_MEDIUM)
                .containsEntry("injects", LinkTypeTier.STRUCTURAL_STRONG)
                .containsEntry("configured_as", LinkTypeTier.STRUCTURAL_MEDIUM)
                .containsEntry("reads", LinkTypeTier.DATA_ACCESS)
                .containsEntry("writes", LinkTypeTier.DATA_ACCESS)
                .containsEntry("renders_template", LinkTypeTier.CROSS_STACK)
                .containsEntry("security.protects", LinkTypeTier.CONFIG)
                .containsEntry("template.referenced_by", LinkTypeTier.CROSS_STACK)
                .containsEntry("template.loads_js", LinkTypeTier.CROSS_STACK)
                .containsEntry("js.calls_endpoint", LinkTypeTier.CROSS_STACK)
                .containsEntry("js.imports", LinkTypeTier.STRUCTURAL_MEDIUM)
                .containsEntry("bean.backs_action", LinkTypeTier.STRUCTURAL_MEDIUM)
                .containsEntry("class.implements_statement", LinkTypeTier.STRUCTURAL_MEDIUM);
    }

    @Test
    @DisplayName("bean.backs_action is present — it was declared via a CONSTANT and a regex missed it")
    void beanBacksActionIsPresent() {
        // This feature's third and fourth counting errors, both here. struts-xml declares
        // bean.backs_action through BeanBacksActionLinkExtractor.LINK_TYPE rather than a string
        // literal, so the source scan that built the first version of this baseline saw 11 where there
        // were 12 — and the omission would have silently stopped clustering weighting those edges.
        // Worse, a critique gate then flagged the 11-vs-12 inconsistency and I "corrected" the number
        // DOWNWARD to match the broken derivation. The count is pinned to a loaded resource here
        // precisely so it can never again be settled by reading source.
        assertThat(ClusteringLinkScope.frozen().linkWeightFor("bean.backs_action"))
                .contains(LinkTypeTier.STRUCTURAL_MEDIUM);
    }

    @Test
    @DisplayName("the frozen node filter is the 17 pre-371 artifact kinds")
    void frozenNodeFilterIsSeventeenKinds() {
        // db.table is deliberately ABSENT: sql-schema and liquibase both own it and neither contributed
        // before feature 371, so taking owned kinds from the live registry would have widened
        // clustering's node set as a side effect of a vocabulary move.
        assertThat(ClusteringLinkScope.frozen().ownedArtifactKinds())
                .hasSize(17)
                .contains("java.class", "java.method", "spring.bean", "mybatis.statement",
                        "ftl.template", "js.file", "security.rule", "struts.action")
                .doesNotContain("db.table", "jaxrs.endpoint", "web.servlet");
    }

    @Test
    @DisplayName("artifactKindToPlugin resolves the cross-stack bonus deterministically")
    void artifactKindToPluginIsPopulated() {
        assertThat(ClusteringLinkScope.frozen().artifactKindToPlugin())
                .containsEntry("java.class", "java-source")
                .containsEntry("spring.bean", "spring-beans")
                .containsEntry("ftl.template", "freemarker");
    }

    @Test
    @DisplayName("an unfollowed type returns empty rather than a default weight")
    void unfollowedTypeIsEmpty() {
        assertThat(ClusteringLinkScope.frozen().linkWeightFor("jaxrs.endpoint.handled_by"))
                .as("newly declared types must NOT enter clustering — that is the whole point of the "
                        + "frozen scope")
                .isEmpty();
        assertThat(ClusteringLinkScope.frozen().linkWeightFor("no.such.type")).isEmpty();
    }

    @Test
    @DisplayName("an explicitly constructed scope is honoured — fixtures need one that is not frozen")
    void explicitScopeIsUsable() {
        ClusteringLinkScope scope = new ClusteringLinkScope(
                Map.of("handles", LinkTypeTier.CROSS_STACK),
                Map.of("struts.action", "struts"));

        assertThat(scope.linkWeightFor("handles")).contains(LinkTypeTier.CROSS_STACK);
        assertThat(scope.linkWeightFor("calls"))
                .as("an explicit scope must not silently inherit the frozen one")
                .isEmpty();
        assertThat(scope.ownedArtifactKinds()).containsExactly("struts.action");
    }

    // ─── the refusal, which is the whole point of loading eagerly ───

    private static com.fasterxml.jackson.databind.JsonNode json(String text) {
        try {
            return new ObjectMapper().readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @org.junit.jupiter.api.Test
    @DisplayName("an EMPTY tier map is refused, not accepted as 'follow nothing'")
    void emptyTierMapIsRefused() {
        // The dangerous state. GraphProjection skips every edge it cannot weight, so an empty scope
        // yields an empty projection — zero clusters, no exception, and nothing downstream that
        // distinguishes it from a corpus with genuinely no clusters.
        assertThatThrownBy(() -> ClusteringLinkScope.fromJson(
                json("{\"linkTypeTiers\": {}, \"artifactKindToPlugin\": {\"java.class\": \"p\"}}"),
                "test-resource"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("test-resource")
                .hasMessageContaining("empty linkTypeTiers or artifactKindToPlugin")
                .hasMessageContaining("indistinguishable from a corpus with no clusters");
    }

    @org.junit.jupiter.api.Test
    @DisplayName("an EMPTY artifact-kind map is refused too — it empties the NODE set")
    void emptyArtifactKindMapIsRefused() {
        // Asserted separately from the tier map: they empty different halves of the projection, and a
        // single test of one would leave the other's guard unexercised.
        assertThatThrownBy(() -> ClusteringLinkScope.fromJson(
                json("{\"linkTypeTiers\": {\"calls\": \"STRUCTURAL_MEDIUM\"}, \"artifactKindToPlugin\": {}}"),
                "test-resource"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("empty linkTypeTiers or artifactKindToPlugin");
    }

    @org.junit.jupiter.api.Test
    @DisplayName("a document missing both blocks entirely is refused, not silently defaulted")
    void missingBlocksAreRefused() {
        assertThatThrownBy(() -> ClusteringLinkScope.fromJson(json("{}"), "test-resource"))
                .isInstanceOf(IllegalStateException.class);
    }

    @org.junit.jupiter.api.Test
    @DisplayName("a well-formed document parses to exactly what it declares")
    void wellFormedDocumentParses() {
        ClusteringLinkScope scope = ClusteringLinkScope.fromJson(
                json("{\"linkTypeTiers\": {\"calls\": \"STRUCTURAL_MEDIUM\", \"reads\": \"DATA_ACCESS\"},"
                        + " \"artifactKindToPlugin\": {\"java.class\": \"java-source\"}}"),
                "test-resource");

        // containsOnly, NOT containsExactly: linkTypeTiers() is a Map.copyOf, whose iteration order is
        // UNSPECIFIED and varies with the JVM's hash seed. The first draft of this cell asserted order
        // and passed under `test` while failing under `verify` in the same tree — the 173 hash-seed
        // lesson this repository already records, reproduced in a test written to guard against it.
        // Order genuinely does not matter here: clustering only ever looks types up by key.
        assertThat(scope.linkTypeTiers())
                .containsOnly(Map.entry("calls", LinkTypeTier.STRUCTURAL_MEDIUM),
                        Map.entry("reads", LinkTypeTier.DATA_ACCESS));
        assertThat(scope.artifactKindToPlugin()).containsOnly(Map.entry("java.class", "java-source"));
    }
}
