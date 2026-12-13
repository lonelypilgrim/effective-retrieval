package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CamelCaseTokenExpanderTest {

    @Test
    void splitsBasicCamelCase() {
        assertThat(CamelCaseTokenExpander.split("ContainerSearch"))
                .containsExactly("containersearch", "container", "search");
    }

    @Test
    void splitsPascalCaseWithThreeWords() {
        assertThat(CamelCaseTokenExpander.split("ContainerSearchService"))
                .containsExactly("containersearchservice", "container", "search", "service");
    }

    @Test
    void handlesLowerCamelCase() {
        assertThat(CamelCaseTokenExpander.split("containerSearch"))
                .containsExactly("containersearch", "container", "search");
    }

    @Test
    void splitsSnakeCase() {
        assertThat(CamelCaseTokenExpander.split("container_search_service"))
                .containsExactly("container_search_service", "container", "search", "service");
    }

    @Test
    void splitsKebabCase() {
        assertThat(CamelCaseTokenExpander.split("container-search"))
                .containsExactly("container-search", "container", "search");
    }

    @Test
    void splitsAcronymBoundary() {
        assertThat(CamelCaseTokenExpander.split("XMLParser"))
                .containsExactly("xmlparser", "xml", "parser");
    }

    @Test
    void splitsAcronymTrailing() {
        assertThat(CamelCaseTokenExpander.split("parseXML"))
                .containsExactly("parsexml", "parse", "xml");
    }

    @Test
    void splitsAlphaDigitBoundary() {
        assertThat(CamelCaseTokenExpander.split("Apg42Result"))
                .containsExactly("apg42result", "apg", "42", "result");
    }

    @Test
    void singleLowerCaseIdentifierReturnsItselfOnly() {
        assertThat(CamelCaseTokenExpander.split("workspace"))
                .containsExactly("workspace");
    }

    @Test
    void deduplicatesIdenticalConstituentTokens() {
        // CamelCase "Foo_foo" → original "foo_foo" + pieces "foo" + "foo" → dedup to 2 entries
        assertThat(CamelCaseTokenExpander.split("Foo_foo"))
                .containsExactly("foo_foo", "foo");
    }

    @Test
    void nullAndBlankReturnEmpty() {
        assertThat(CamelCaseTokenExpander.split(null)).isEmpty();
        assertThat(CamelCaseTokenExpander.split("")).isEmpty();
        assertThat(CamelCaseTokenExpander.split("   ")).isEmpty();
    }

    @Test
    void expandQueryHandlesWhitespaceSeparatedWords() {
        assertThat(CamelCaseTokenExpander.expandQuery("ContainerSearch Service"))
                .containsExactly("containersearch", "container", "search", "service");
    }

    @Test
    void expandQuerySingleCamelIdentifier() {
        assertThat(CamelCaseTokenExpander.expandQuery("WorkspaceAction"))
                .containsExactly("workspaceaction", "workspace", "action");
    }

    @Test
    void expandQueryAlreadySplitReturnsLowerCaseUnchanged() {
        assertThat(CamelCaseTokenExpander.expandQuery("container search service"))
                .containsExactly("container", "search", "service");
    }
}
