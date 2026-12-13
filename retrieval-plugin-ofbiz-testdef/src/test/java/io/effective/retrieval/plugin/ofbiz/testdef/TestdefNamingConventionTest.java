package io.effective.retrieval.plugin.ofbiz.testdef;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Feature 259 lane (b) — the plugin-local test-class → production-class naming convention. */
class TestdefNamingConventionTest {

    @Test
    void stripsKnownTestSuffixes() {
        assertThat(TestdefNamingConvention.productionClassSimpleName("DelegatorUnitTests"))
                .isEqualTo("Delegator");
        assertThat(TestdefNamingConvention.productionClassSimpleName("FooTests")).isEqualTo("Foo");
        assertThat(TestdefNamingConvention.productionClassSimpleName("FooTest")).isEqualTo("Foo");
        assertThat(TestdefNamingConvention.productionClassSimpleName("FooTestCase")).isEqualTo("Foo");
        assertThat(TestdefNamingConvention.productionClassSimpleName("FooIntegrationTests"))
                .isEqualTo("Foo");
    }

    @Test
    void stripsTestPrefix() {
        assertThat(TestdefNamingConvention.productionClassSimpleName("TestWidget")).isEqualTo("Widget");
    }

    @Test
    void returnsNullForNonTestNames() {
        assertThat(TestdefNamingConvention.productionClassSimpleName("PlainClass")).isNull();
        assertThat(TestdefNamingConvention.productionClassSimpleName("")).isNull();
        assertThat(TestdefNamingConvention.productionClassSimpleName(null)).isNull();
        // bare suffix-only (length not strictly greater than suffix) → null, no empty production name.
        assertThat(TestdefNamingConvention.productionClassSimpleName("Test")).isNull();
    }

    @Test
    void simpleNameStripsPackageAndNested() {
        assertThat(TestdefNamingConvention.simpleName("a.b.FooTests")).isEqualTo("FooTests");
        assertThat(TestdefNamingConvention.simpleName("a.Outer$Inner")).isEqualTo("Inner");
        assertThat(TestdefNamingConvention.simpleName(null)).isEqualTo("");
    }
}
