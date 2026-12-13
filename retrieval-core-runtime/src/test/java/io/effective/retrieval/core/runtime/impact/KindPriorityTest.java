package io.effective.retrieval.core.runtime.impact;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 229 (T003) — exact-tier unit coverage for {@link KindPriority#tier}: tier 0 for each of the
 * eleven distinct {@code java.*} declaration kinds, tier 2 for declared non-code kinds, tier 1 for
 * unknown/unmapped kinds and the null/empty vocabulary cases. Total + null-safe.
 */
class KindPriorityTest {

    private static final Set<String> DECLARED = Set.of(
            "java.class", "java.method", "config.property", "db.table", "spring.bean",
            "liquibase.changeset", "migration.risk");

    @ParameterizedTest
    @ValueSource(strings = {
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation",
            "java.method", "java.constructor", "java.field", "java.enum_constant",
            "java.record_component", "java.annotation_member"})
    void eachCodeKindIsTierZeroRegardlessOfDeclaredVocabulary(String codeKind) {
        assertThat(KindPriority.tier(codeKind, DECLARED)).isEqualTo(0);
        assertThat(KindPriority.tier(codeKind, null)).isEqualTo(0);
        assertThat(KindPriority.tier(codeKind, Set.of())).isEqualTo(0);
    }

    @Test
    void codeKindSetHasExactlyTheElevenJavaDeclarationKinds() {
        assertThat(KindPriority.CODE_KINDS).containsExactlyInAnyOrder(
                "java.class", "java.interface", "java.enum", "java.record", "java.annotation",
                "java.method", "java.constructor", "java.field", "java.enum_constant",
                "java.record_component", "java.annotation_member");
    }

    @ParameterizedTest
    @ValueSource(strings = {"config.property", "db.table", "spring.bean", "liquibase.changeset"})
    void declaredNonCodeKindsAreTierTwoWhenInVocabulary(String declaredNonCode) {
        assertThat(KindPriority.tier(declaredNonCode, DECLARED)).isEqualTo(2);
    }

    @Test
    void migrationRiskIsTierTwoWhenDeclaredAndTierOneOtherwise() {
        // migration.risk is declared but NON-structural — it must NOT be tier 0.
        assertThat(KindPriority.tier("migration.risk", DECLARED)).isEqualTo(2);
        assertThat(KindPriority.tier("migration.risk", Set.of())).isEqualTo(1);
        assertThat(KindPriority.tier("migration.risk", null)).isEqualTo(1);
    }

    @Test
    void javadocPrefixedKindIsNotTierZero() {
        // NOT a `java.` prefix match — javadoc.* is documentation, not a declaration kind.
        assertThat(KindPriority.tier("javadoc.comment", null)).isEqualTo(1);
        assertThat(KindPriority.tier("javadoc.comment", Set.of("javadoc.comment"))).isEqualTo(2);
    }

    @Test
    void unknownKindAbsentFromVocabularyIsTierOne() {
        assertThat(KindPriority.tier("synthetic.unknown", DECLARED)).isEqualTo(1);
    }

    @Test
    void unknownSentinelKindIsTierOne() {
        // The enrichImpactHop sentinel for unresolved hops (O-1).
        assertThat(KindPriority.tier("unknown", DECLARED)).isEqualTo(1);
        assertThat(KindPriority.tier("unknown", null)).isEqualTo(1);
    }

    @Test
    void nullVocabularyMakesEveryNonCodeKindTierOne() {
        assertThat(KindPriority.tier("config.property", null)).isEqualTo(1);
    }

    @Test
    void emptyVocabularyMakesEveryNonCodeKindTierOne() {
        assertThat(KindPriority.tier("config.property", Set.of())).isEqualTo(1);
    }

    @Test
    void nullArtifactKindIsTierOne() {
        assertThat(KindPriority.tier(null, DECLARED)).isEqualTo(1);
        assertThat(KindPriority.tier(null, null)).isEqualTo(1);
    }
}
