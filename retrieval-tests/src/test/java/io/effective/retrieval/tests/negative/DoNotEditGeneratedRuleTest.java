package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T024/T025, US3, FR-009/C2) — DO_NOT_EDIT_GENERATED trailing-segment annotation firing for each
 * origin, the near-miss boundary, and the configured-glob ADVISORY.
 */
class DoNotEditGeneratedRuleTest {

    private static final String CLASS = "java.class:com.acme.Gen";

    private static GraphSnapshot withAnnotation(String... annotations) {
        return NegativeRuleFixtures.builder()
                .artifact(CLASS, "java.class", "Gen", "build/gen/Gen.java", 1,
                        NegativeRuleFixtures.annotations(annotations), Confidence.EXACT)
                .build();
    }

    private static List<NegativeConstraint> generated(NegativeConstraintsBlock block) {
        return block.constraints().stream()
                .filter(c -> c.code().equals(NegativeConstraintCodes.DO_NOT_EDIT_GENERATED)).toList();
    }

    private static void assertFiresExact(String annotation) {
        GraphSnapshot snapshot = withAnnotation(annotation);
        List<NegativeConstraint> generated = generated(NegativeRuleFixtures.compose(snapshot, CLASS));
        assertThat(generated).as("annotation=" + annotation).hasSize(1);
        NegativeConstraint c = generated.get(0);
        assertThat(c.severity()).isEqualTo(Severity.DO_NOT);
        assertThat(c.confidence()).isEqualTo(Confidence.EXACT);
        ConstraintEvidence primary = c.primaryEvidence();
        assertThat(primary.id()).isEqualTo(CLASS);
        assertThat(primary.detail()).isEqualTo("annotation=@Generated");
    }

    @Test
    void firesForBareGenerated() {
        assertFiresExact("Generated");
    }

    @Test
    void firesForFullyQualifiedJavaxGenerated() {
        assertFiresExact("javax.annotation.processing.Generated");
    }

    @Test
    void firesForJakartaGenerated() {
        assertFiresExact("jakarta.annotation.Generated");
    }

    @Test
    void firesForLombokGenerated() {
        assertFiresExact("lombok.Generated");
    }

    @Test
    void noGeneratedAnnotationEmitsNoConstraint() {
        GraphSnapshot snapshot = withAnnotation("Override", "Deprecated");
        assertThat(generated(NegativeRuleFixtures.compose(snapshot, CLASS))).isEmpty();
    }

    @Test
    void nearMissTokensThatContainButDoNotTrailOnGeneratedDoNotFire() {
        GraphSnapshot snapshot = withAnnotation("GeneratedValue", "MyGeneratedThing");
        assertThat(generated(NegativeRuleFixtures.compose(snapshot, CLASS))).isEmpty();
    }

    @Test
    void configuredGlobYieldsAdvisoryNeverDoNot() {
        // no annotation; the path matches a configured glob → ADVISORY only.
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(CLASS, "java.class", "Gen", "build/generated/Gen.java", 1, Map.of(), Confidence.EXACT)
                .build();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("generatedPathGlobs",
                        List.of("**/generated/**"))), null);
        List<NegativeConstraint> generated = generated(
                NegativeRuleFixtures.compose(snapshot, CLASS, config, new ArrayList<>()));
        assertThat(generated).hasSize(1);
        NegativeConstraint c = generated.get(0);
        assertThat(c.severity()).isEqualTo(Severity.ADVISORY);
        assertThat(c.confidence()).isNotIn(Confidence.EXACT, Confidence.MANUAL);
        assertThat(c.primaryEvidence().detail()).isEqualTo("generatedPathGlob");
    }

    @Test
    void annotationAndGlobBothFireAsTwoDistinctConstraints() {
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(CLASS, "java.class", "Gen", "build/generated/Gen.java", 1,
                        NegativeRuleFixtures.annotations("Generated"), Confidence.EXACT)
                .build();
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                Map.of("negativeConstraints", Map.of("generatedPathGlobs",
                        List.of("**/generated/**"))), null);
        List<NegativeConstraint> generated = generated(
                NegativeRuleFixtures.compose(snapshot, CLASS, config, new ArrayList<>()));
        assertThat(generated).hasSize(2);
        // DO_NOT (annotation) sorts before ADVISORY (glob).
        assertThat(generated.get(0).severity()).isEqualTo(Severity.DO_NOT);
        assertThat(generated.get(1).severity()).isEqualTo(Severity.ADVISORY);
    }
}
