package io.effective.retrieval.mcp.trace;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-002a): which parameter names a tool DECLARES.
 *
 * <p>This resolver draws the line SC-007 depends on. A declared name may be written to the record;
 * anything else is caller-controlled text and may only be counted. Every failure mode therefore has
 * to fail toward "declares nothing" -- an exception that resolved to "declares everything" would
 * write caller text into the record while every other test still passed.
 */
class DeclaredParametersTest {

    @Test
    void aRealToolResolvesItsDeclaredParametersFromItsCommittedSchema() {
        DeclaredParameters declared = DeclaredParameters.forTools(List.of("search_source"));

        Set<String> parameters = declared.of("search_source");
        assertThat(parameters).contains("query", "maxResults", "pathPrefix", "pathGlob");
        assertThat(parameters).doesNotContain("definitelyNotAParameter");
    }

    @Test
    void declaresAnswersBothWays() {
        DeclaredParameters declared = DeclaredParameters.forTools(List.of("search_source"));

        assertThat(declared.declares("search_source", "query")).isTrue();
        assertThat(declared.declares("search_source", "notAParameter")).isFalse();
    }

    @Test
    void severalToolsResolveIndependently() {
        DeclaredParameters declared =
                DeclaredParameters.forTools(List.of("search_source", "get_code_fragment"));

        assertThat(declared.tools()).containsExactlyInAnyOrder("search_source", "get_code_fragment");
        assertThat(declared.declares("search_source", "query")).isTrue();
        assertThat(declared.declares("get_code_fragment", "query"))
                .as("a parameter of one tool is not a parameter of another")
                .isFalse();
    }

    @Test
    void aToolWithNoCommittedSchemaDeclaresNothing() {
        // Fail-safe: no schema means every key is undeclared, so every key is counted rather than
        // named. The opposite default would leak caller text into the record.
        DeclaredParameters declared = DeclaredParameters.forTools(List.of("no_such_tool_at_all"));

        assertThat(declared.of("no_such_tool_at_all")).isEmpty();
        assertThat(declared.declares("no_such_tool_at_all", "anything")).isFalse();
    }

    @Test
    void aToolThatWasNeverLoadedDeclaresNothing() {
        DeclaredParameters declared = DeclaredParameters.forTools(List.of("search_source"));

        assertThat(declared.of("get_code_fragment"))
                .as("not loaded is as safe as not found")
                .isEmpty();
    }

    @Test
    void anEmptyToolListResolvesToAnEmptyView() {
        DeclaredParameters declared = DeclaredParameters.forTools(List.of());

        assertThat(declared.tools()).isEmpty();
        assertThat(declared.of("search_source")).isEmpty();
    }

    @Test
    void aResourceNameThatCannotBeASchemaResolvesEmptyRatherThanThrowing() {
        // Path-shaped and null-ish tool names reach this resolver only if something upstream is
        // already wrong; it must still not throw on the tool-call path (FR-010).
        DeclaredParameters declared = DeclaredParameters.forTools(
                java.util.Arrays.asList("../../etc/passwd", "", "catalog"));

        assertThat(declared.of("../../etc/passwd")).isEmpty();
        assertThat(declared.of("")).isEmpty();
        assertThat(declared.of("catalog"))
                .as("catalog.json exists but has no inputSchema.properties")
                .isEmpty();
    }

    @Test
    void theResolvedViewIsUnmodifiable() {
        DeclaredParameters declared = DeclaredParameters.forTools(List.of("search_source"));

        assertThat(declared.tools()).isUnmodifiable();
        assertThat(declared.of("search_source")).isUnmodifiable();
    }
}
