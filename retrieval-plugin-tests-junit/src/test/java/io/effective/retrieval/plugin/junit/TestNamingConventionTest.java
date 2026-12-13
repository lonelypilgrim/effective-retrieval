package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 067 — the configurable test→production naming convention. */
class TestNamingConventionTest {

    private final TestNamingConvention defaults = TestNamingConvention.fromProfile(null);

    @Test
    void mapsTestClassVariantsToProductionSimpleName() {
        assertThat(defaults.productionClassSimpleName("FooTest")).isEqualTo("Foo");
        assertThat(defaults.productionClassSimpleName("FooTests")).isEqualTo("Foo");
        assertThat(defaults.productionClassSimpleName("FooIT")).isEqualTo("Foo");
        assertThat(defaults.productionClassSimpleName("FooTestCase")).isEqualTo("Foo");
        assertThat(defaults.productionClassSimpleName("TestFoo")).isEqualTo("Foo");
        assertThat(defaults.productionClassSimpleName("Foo")).isNull(); // no test-naming variant
    }

    @Test
    void mapsTestMethodToProductionMethod() {
        assertThat(defaults.productionMethodName("testLoadOrder")).isEqualTo("loadOrder");
        assertThat(defaults.productionMethodName("loadOrder")).isEqualTo("loadOrder");
        assertThat(defaults.productionMethodName("test")).isEqualTo("test"); // too short to strip
    }

    @Test
    void customSuffixesReplaceDefaults() {
        ProjectProfile profile = new ProjectProfile("p", Path.of("."), List.of(), List.of(),
                Map.of("tests-junit", Map.of("testClassSuffixes", List.of("Spec"))),
                List.of(), Map.of(), "t");
        TestNamingConvention custom = TestNamingConvention.fromProfile(profile);

        assertThat(custom.productionClassSimpleName("FooSpec")).isEqualTo("Foo");
        assertThat(custom.productionClassSimpleName("FooTest")).isNull(); // default Test no longer applies
    }

    @Test
    void malformedSettingsFallBackToDefaults() {
        ProjectProfile profile = new ProjectProfile("p", Path.of("."), List.of(), List.of(),
                Map.of("tests-junit", Map.of("testClassSuffixes", "not-a-list")),
                List.of(), Map.of(), "t");
        TestNamingConvention convention = TestNamingConvention.fromProfile(profile);

        assertThat(convention.productionClassSimpleName("FooTest")).isEqualTo("Foo");
    }
}
