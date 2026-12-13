package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T033 / FR-018) — the END-TO-END half: the java-source plugin's posture declarations as
 * the {@code ClaimEvaluator} actually reads them, through a real {@link EdgeTypeRegistry} built from
 * the real {@link PluginDescriptor}.
 *
 * <p>This lives in the contract module because the plugin itself depends only on
 * {@code retrieval-core-api} (Principle I) and must not grow a core-runtime dependency to be tested.
 * The plugin-side half ({@code ClosedPostureDeclarationTest}) pins what is declared; this one pins
 * that the declaration survives registry construction — including the aggregation and merge steps,
 * which are exactly where a posture could silently become something else.
 *
 * <p>Feature 321's T016 asserted posture read-through over a hand-built FIXTURE descriptor. A fixture
 * proves the plumbing and nothing about production: the two would still agree if the real plugin
 * declared nothing at all.
 */
class JavaSourcePostureRegistryTest {

    private static final PluginDescriptor JAVA_SOURCE = new JavaSourceRetrievalPlugin().descriptor();

    @Test
    void everyJavaSourceRelationRegistersOpenThroughTheRealRegistry() {
        // No relation this producer owns enumerates its domain completely -- the measured answer after
        // all three planned CLOSED types were refuted by the shipped extractors.
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(List.of(JAVA_SOURCE), null);
        for (String type : List.of("declares", "calls", MigrationRiskFields.HAS_RISK, "extends",
                "implements", "overrides")) {
            assertThat(registry.lookup(type).orElseThrow().negativeClaimPosture())
                    .describedAs("%s: absence licenses nothing about the program", type)
                    .isEqualTo(NegativeClaimPosture.OPEN);
        }
    }

    @Test
    void declaringPosturesDidNotDropAnyLinkTypeOutOfTheVocabulary() {
        // The hazard: PluginDescriptor.edgeTypeDeclarations() derives bare-name declarations from
        // linkTypes() ONLY while the explicit list is empty. Declaring ONE type switches derivation off
        // for ALL of them, so an incomplete list deletes the rest from the registry — and every posture
        // assertion above would still pass, because lookup() of a deleted type is simply absent.
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(List.of(JAVA_SOURCE), null);
        for (String type : JAVA_SOURCE.linkTypes()) {
            assertThat(registry.lookup(type))
                    .describedAs("%s is in linkTypes() and must survive into the registry", type)
                    .isPresent();
        }
    }

    /**
     * Feature 321 (T039a) — <strong>the test that was missing, written because its absence shipped a
     * runtime-breaking bug past two green suites.</strong>
     *
     * <p>Declaring java-source's edge types explicitly (T034) specialized {@code has_risk}'s
     * description and confidence class. {@code has_risk} is CO-DECLARED by {@code properties},
     * {@code spring-security} and {@code struts-xml}, all of which derive the bare
     * {@code {description:"", confidenceClass:"varies", version:1}} shape — and those three fields are
     * CONFLICT-CHECKED in {@code EdgeTypeRegistry.Accumulator.merge}. The result was an
     * {@link IllegalStateException} out of {@code RetrievalRuntimeFactory}'s constructor, which is the
     * real production boot path for both MCP and CLI: not a failing assertion, a dead runtime.
     *
     * <p>Both US3 suites passed throughout, because both build a registry from the java-source
     * descriptor ALONE. A single-plugin registry cannot exhibit a co-declaration conflict by
     * construction. Only the full reactor caught it, in an unrelated MCP test whose failure message
     * happened to name the cause.
     *
     * <p>So this asserts the property directly, on the real boot path, with every plugin on the
     * classpath — and the lesson generalizes past {@code has_risk}: on a co-owned edge type, POSTURE is
     * the only field a plugin may add unilaterally, because posture is merged and the rest is
     * conflict-checked.
     */
    @Test
    void theProductionBootPathBuildsWithEveryPluginOnTheClasspath() {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.localDefault();
        EdgeTypeRegistry registry = factory.edgeTypeRegistry();

        assertThat(registry.lookup("declares").orElseThrow().negativeClaimPosture())
                .describedAs("the posture must survive the real multi-plugin build, not just a "
                        + "single-descriptor one")
                .isEqualTo(NegativeClaimPosture.OPEN);
        assertThat(registry.lookup(MigrationRiskFields.HAS_RISK).orElseThrow().owningPlugins())
                .describedAs("has_risk is genuinely co-owned; that is why its shared metadata is not "
                        + "java-source's to specialize")
                .hasSizeGreaterThan(1);
        assertThat(registry.lookup(MigrationRiskFields.HAS_RISK).orElseThrow().negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void aCoDeclarerThatDeclinesCompletenessTakesDeclaresBackToOpen() {
        // FR-019's merge rule, exercised against the PRODUCTION declaration rather than two fixtures.
        // If another plugin ever emits `declares` without asserting completeness, java-source's CLOSED
        // must not speak for that plugin's extractor.
        PluginDescriptor coDeclarer = new PluginDescriptor("fixture-co-declarer", "1", List.of(),
                List.of(), List.of(), List.of("declares"), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(),
                // The co-declarer must carry the SAME frozen v1 metadata — description /
                // confidenceClass / version are conflict-checked, and only the posture may differ.
                // That asymmetry IS the mechanism under test: posture is the one field a second
                // plugin can disagree about, and disagreement resolves to OPEN.
                List.of(new io.effective.retrieval.core.api.model.EdgeTypeDeclaration("declares",
                        "", "varies", 1, false, NegativeClaimPosture.CLOSED)));

        EdgeTypeRegistry merged = EdgeTypeRegistry.build(List.of(JAVA_SOURCE, coDeclarer), null);
        assertThat(merged.lookup("declares").orElseThrow().negativeClaimPosture())
                .describedAs("CLOSED is the stronger claim, so a co-declarer declining it wins — here "
                        + "java-source itself is OPEN, so the merge is OPEN either way")
                .isEqualTo(NegativeClaimPosture.OPEN);
    }
}
