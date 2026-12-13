package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 349 (T001–T003) — the ONE shared candidate-qualification predicate (FR-001a, FR-003,
 * FR-013..FR-018).
 *
 * <p>The expected rows below are <b>hand-written</b>, not derived from the implementation. Plan
 * A1's exit criterion says so explicitly: comparing the census against {@code
 * ConventionalSourceLayout} is a tautology, because FR-001a requires the census to <i>call</i> that
 * predicate. A table that both sides compute cannot fail.
 */
class ConventionalSourceLayoutTest {

    // ---- T001: the four accepting tails, hand-written --------------------------------------

    @Test
    void mapsExactlyTheFourConventionalTailsToTheirKinds() {
        assertThat(ConventionalSourceLayout.kindOf("a/src/main/java"))
                .contains(ProjectProfileRootKinds.JAVA_SOURCE);
        assertThat(ConventionalSourceLayout.kindOf("a/src/test/java"))
                .contains(ProjectProfileRootKinds.JAVA_TEST);
        assertThat(ConventionalSourceLayout.kindOf("a/src/main/resources"))
                .contains(ProjectProfileRootKinds.RESOURCE_MAIN);
        assertThat(ConventionalSourceLayout.kindOf("a/src/test/resources"))
                .contains(ProjectProfileRootKinds.RESOURCE_TEST);
    }

    @Test
    void mapsTheFourTailsAtTheProjectRootItself() {
        assertThat(ConventionalSourceLayout.kindOf("src/main/java"))
                .contains(ProjectProfileRootKinds.JAVA_SOURCE);
        assertThat(ConventionalSourceLayout.kindOf("src/test/resources"))
                .contains(ProjectProfileRootKinds.RESOURCE_TEST);
    }

    @Test
    void refusesEveryNonConventionalShapeIncludingTheBareLegacyLayout() {
        // FR-016: liferay-portal/portal-impl is bare `src/` + `test/` with 2,233 + 175 Java files.
        // Inferring from it is refused, so Liferay's core module stays at zero — stated, not hidden.
        assertThat(ConventionalSourceLayout.kindOf("portal-impl/src")).isEmpty();
        assertThat(ConventionalSourceLayout.kindOf("portal-impl/test")).isEmpty();
        // opencms-core's real layout: 4,362 Java files, zero conventional directories.
        assertThat(ConventionalSourceLayout.kindOf("src-gwt")).isEmpty();
        assertThat(ConventionalSourceLayout.kindOf("src-modules")).isEmpty();
        // gerrit's Bazel layout.
        assertThat(ConventionalSourceLayout.kindOf("java")).isEmpty();
        assertThat(ConventionalSourceLayout.kindOf("javatests")).isEmpty();
        // Near misses that must not match.
        assertThat(ConventionalSourceLayout.kindOf("a/src/main/kotlin")).isEmpty();
        assertThat(ConventionalSourceLayout.kindOf("a/src/main/javax")).isEmpty();
        assertThat(ConventionalSourceLayout.kindOf("a/src/java")).isEmpty();
        assertThat(ConventionalSourceLayout.kindOf("a/main/java")).isEmpty();
        assertThat(ConventionalSourceLayout.kindOf("a/src/main/java/pkg")).isEmpty();
        // The tail must match on a SEGMENT boundary, not as a raw string suffix. Found by sabotage:
        // making endsWithSegments return true unconditionally left every other case in this class
        // green, so the boundary was asserted by nothing.
        assertThat(ConventionalSourceLayout.kindOf("mysrc/main/java")).isEmpty();
        assertThat(ConventionalSourceLayout.kindOf("a/xsrc/test/resources")).isEmpty();
    }

    // ---- T001: the refusal vocabulary, hand-written -----------------------------------------

    @Test
    void refusesBuildOutputSegmentsWithTheSharedReason() {
        assertThat(ConventionalSourceLayout.refusalReason("a/build/src/main/java"))
                .contains("generated_or_build_output");
        assertThat(ConventionalSourceLayout.refusalReason("a/target/src/main/java"))
                .contains("generated_or_build_output");
        assertThat(ConventionalSourceLayout.refusalReason("a/out/src/main/java"))
                .contains("generated_or_build_output");
        assertThat(ConventionalSourceLayout.refusalReason("a/generated-sources/src/main/java"))
                .contains("generated_or_build_output");
    }

    @Test
    void refusesHiddenSegmentsAndTheToolsOwnWorkspace() {
        assertThat(ConventionalSourceLayout.refusalReason("a/.git/src/main/java"))
                .contains("hidden_component");
        assertThat(ConventionalSourceLayout.refusalReason(".idea/src/main/java"))
                .contains("hidden_component");
        assertThat(ConventionalSourceLayout.refusalReason("a/.effective-retrieval/src/main/java"))
                .contains("workspace_metadata");
    }

    @Test
    void acceptsAPlainConventionalPathWithNoReason() {
        assertThat(ConventionalSourceLayout.refusalReason("a/src/main/java")).isEmpty();
        assertThat(ConventionalSourceLayout.refusalReason("modules/apps/users-admin/src/main/java"))
                .isEmpty();
    }

    // ---- T002: segment-wise nesting, both directions ----------------------------------------

    @Test
    void treatsNestingAsSegmentWiseNotStringPrefix() {
        // The trap: a raw String.startsWith would call javax nested under java.
        assertThat(ConventionalSourceLayout.isNestedUnder("a/src/main/javax", "a/src/main/java"))
                .isFalse();
        assertThat(ConventionalSourceLayout.isNestedUnder("a/src/main/java-extra", "a/src/main/java"))
                .isFalse();
        assertThat(ConventionalSourceLayout.isNestedUnder("a/src/main/java/b/src/main/java",
                "a/src/main/java")).isTrue();
        // The discriminating case, found by sabotage: the two paths above are the SAME length, so
        // the size guard rejects them before the comparison is reached and a raw string-prefix
        // implementation passes. Only a LONGER near-miss separates the two implementations —
        // "a/src/main/javax/pkg".startsWith("a/src/main/java") is true, segment-wise is false.
        assertThat(ConventionalSourceLayout.isNestedUnder("a/src/main/javax/pkg", "a/src/main/java"))
                .isFalse();
    }

    @Test
    void nestingHoldsAcrossEveryPairOfKindsNotOnlyJavaUnderJava() {
        // camel has 6 such directories, cxf/nifi/karaf 3 each: archetype resources and test fixtures.
        assertThat(ConventionalSourceLayout.isNestedUnder(
                "a/src/test/resources/projects/p/src/main/java", "a/src/test/resources")).isTrue();
        assertThat(ConventionalSourceLayout.isNestedUnder(
                "a/src/main/resources/tpl/src/test/java", "a/src/main/resources")).isTrue();
    }

    @Test
    void aDirectoryIsNotNestedUnderItself() {
        assertThat(ConventionalSourceLayout.isNestedUnder("a/src/main/java", "a/src/main/java"))
                .isFalse();
    }

    @Test
    void aSiblingIsNotNested() {
        assertThat(ConventionalSourceLayout.isNestedUnder("b/src/main/java", "a/src/main/java"))
                .isFalse();
    }

    // ---- T003: both vocabularies are CLOSED sets --------------------------------------------

    @Test
    void theConventionalTailSetIsClosedAtExactlyFour() {
        assertThat(ConventionalSourceLayout.conventionalTails()).containsExactlyInAnyOrder(
                "src/main/java", "src/test/java", "src/main/resources", "src/test/resources");
    }

    @Test
    void theRefusalReasonVocabularyIsClosed() {
        assertThat(ConventionalSourceLayout.refusalReasons()).containsExactlyInAnyOrder(
                "workspace_metadata",
                "hidden_component",
                "generated_or_build_output",
                "symlink_escapes_project_root",
                "nested_under_source_root");
    }

    @Test
    void everyConventionalTailMapsToADistinctKindAndAllFourAreShipped() {
        List<String> tails = List.copyOf(ConventionalSourceLayout.conventionalTails());
        Set<String> kinds = tails.stream()
                .map(ConventionalSourceLayout::kindOf)
                .map(Optional::orElseThrow)
                .map(kind -> kind.name())
                .collect(java.util.stream.Collectors.toSet());
        assertThat(kinds).containsExactlyInAnyOrder(
                "java.source", "java.test", "resource.main", "resource.test");
    }

    // ---- T014's pruning contract, decided here because the predicate owns it -----------------

    @Test
    void prunesAtARefusedSubtreeAndAtAnAcceptedConventionalDirectory() {
        assertThat(ConventionalSourceLayout.prunable("a/build")).isTrue();
        assertThat(ConventionalSourceLayout.prunable("a/.git")).isTrue();
        assertThat(ConventionalSourceLayout.prunable("a/src/main/java")).isTrue();
        assertThat(ConventionalSourceLayout.prunable("a/src/main")).isFalse();
        assertThat(ConventionalSourceLayout.prunable("modules/apps")).isFalse();
    }
}
