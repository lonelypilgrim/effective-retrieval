package io.effective.retrieval.plugin.junit;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 259 lane (a) — the conservative test-base name predicate: default suffix set, configurable
 * override (longest-first), exact-suffix and proper-suffix matching, and the simple-name helper.
 */
class TestBaseClassPredicateTest {

    @Test
    void defaultSuffixesRecognizeCommonTestBaseNames() {
        TestBaseClassPredicate predicate = TestBaseClassPredicate.fromProfile(null);

        assertThat(predicate.nameMatchesTestBase("FooTest")).isTrue();
        assertThat(predicate.nameMatchesTestBase("FooTests")).isTrue();
        assertThat(predicate.nameMatchesTestBase("FooTestCase")).isTrue();
        assertThat(predicate.nameMatchesTestBase("FooUnitTests")).isTrue();
        assertThat(predicate.nameMatchesTestBase("FooIntegrationTests")).isTrue();
        // exact suffix name (a bare base named exactly "TestCase").
        assertThat(predicate.nameMatchesTestBase("TestCase")).isTrue();
    }

    @Test
    void nonTestNamesAreRejected() {
        TestBaseClassPredicate predicate = TestBaseClassPredicate.fromProfile(null);

        assertThat(predicate.nameMatchesTestBase("PaymentService")).isFalse();
        assertThat(predicate.nameMatchesTestBase("Helper")).isFalse();
        assertThat(predicate.nameMatchesTestBase("")).isFalse();
        assertThat(predicate.nameMatchesTestBase(null)).isFalse();
        // "Tester" ends with neither Test nor Tests as a proper suffix boundary check ("Tester" != suffix).
        assertThat(predicate.nameMatchesTestBase("Tester")).isFalse();
    }

    @Test
    void configuredSuffixesOverrideDefaultsAndAreMatchedLongestFirst() {
        ProjectProfile profile = new ProjectProfile("p", Path.of("."), List.of(), List.of(),
                Map.of("tests-junit", Map.of("testBaseSuffixes", List.of("Spec", "AcceptanceSpec"))),
                List.of(), Map.of(), "h");
        TestBaseClassPredicate predicate = TestBaseClassPredicate.fromProfile(profile);

        assertThat(predicate.nameMatchesTestBase("FooSpec")).isTrue();
        assertThat(predicate.nameMatchesTestBase("FooAcceptanceSpec")).isTrue();
        // the defaults no longer apply when overridden.
        assertThat(predicate.nameMatchesTestBase("FooTest")).isFalse();
        // longest-first ordering: AcceptanceSpec is checked before Spec.
        assertThat(predicate.suffixes().get(0)).isEqualTo("AcceptanceSpec");
    }

    @Test
    void malformedConfigFallsBackToDefaults() {
        ProjectProfile profile = new ProjectProfile("p", Path.of("."), List.of(), List.of(),
                Map.of("tests-junit", Map.of("testBaseSuffixes", List.of())), List.of(), Map.of(), "h");

        assertThat(TestBaseClassPredicate.fromProfile(profile).nameMatchesTestBase("FooTest")).isTrue();
    }

    @Test
    void simpleNameStripsPackageAndNestedBoundaries() {
        assertThat(TestBaseClassPredicate.simpleName("com.x.FooTest")).isEqualTo("FooTest");
        assertThat(TestBaseClassPredicate.simpleName("com.x.Outer$Inner")).isEqualTo("Inner");
        assertThat(TestBaseClassPredicate.simpleName("Bare")).isEqualTo("Bare");
        assertThat(TestBaseClassPredicate.simpleName(null)).isEqualTo("");
    }
}
