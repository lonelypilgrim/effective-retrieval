package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 169 — direct unit tests for {@link MethodFilter} verb-vs-method-name precedence and the
 * all-verbs (empty httpMethods) rule (FR-009/Q3), independent of the full read-model.
 */
class MethodFilterTest {

    private static Artifact endpoint() {
        Evidence e = new Evidence("spring-mvc", "src/E.java", 1, 1, "snip", "reason", Confidence.EXACT);
        return new Artifact("spring.endpoint:E", "spring.endpoint", "root", "E", "com.x.E", "s", "s",
                "src/E.java:L1", Map.of(), "spring-mvc", "gen", List.of(e));
    }

    private static TraceHop handler(String id) {
        return new TraceHop(id, "java.method", "spring.endpoint.handled_by", "spring-mvc", "src/H.java", 1,
                null, "handled", Confidence.EXACT);
    }

    @Test
    void parseReturnsNullForBlankInput() {
        assertThat(MethodFilter.parse(null)).isNull();
        assertThat(MethodFilter.parse("  ")).isNull();
    }

    @Test
    void verbTokenIsInterpretedAsAVerbFilterFirst() {
        MethodFilter filter = MethodFilter.parse("post");
        assertThat(filter.verb()).isTrue();
    }

    @Test
    void nonVerbTokenIsInterpretedAsAMethodNameFilter() {
        MethodFilter filter = MethodFilter.parse("handleOrder");
        assertThat(filter.verb()).isFalse();
    }

    @Test
    void verbFilterMatchesAContainingNonEmptyHttpMethodSetCaseInsensitively() {
        MethodFilter filter = MethodFilter.parse("post");
        MatchVerdict verdict = filter.matches(endpoint(), List.of("GET", "POST"), handler("java.method:E.create"));
        assertThat(verdict.matched()).isTrue();
        assertThat(verdict.allVerbs()).isFalse();
    }

    @Test
    void verbFilterExcludesANonEmptyHttpMethodSetThatDoesNotContainTheVerb() {
        MethodFilter filter = MethodFilter.parse("POST");
        MatchVerdict verdict = filter.matches(endpoint(), List.of("GET"), handler("java.method:E.list"));
        assertThat(verdict.matched()).isFalse();
    }

    @Test
    void verbFilterMatchesAnEmptyHttpMethodSetAsAllVerbs() {
        MethodFilter filter = MethodFilter.parse("DELETE");
        MatchVerdict verdict = filter.matches(endpoint(), List.of(), handler("java.method:E.any"));
        assertThat(verdict.matched()).isTrue();
        assertThat(verdict.allVerbs()).isTrue();
    }

    @Test
    void methodNameFilterMatchesTheResolvedHandlerMethodName() {
        MethodFilter filter = MethodFilter.parse("create");
        MatchVerdict match = filter.matches(endpoint(), List.of(), handler("java.method:E.create"));
        MatchVerdict noMatch = filter.matches(endpoint(), List.of(), handler("java.method:E.list"));
        assertThat(match.matched()).isTrue();
        assertThat(noMatch.matched()).isFalse();
    }

    @Test
    void methodNameFilterDoesNotMatchWhenThereIsNoResolvedHandler() {
        MethodFilter filter = MethodFilter.parse("create");
        assertThat(filter.matches(endpoint(), List.of(), null).matched()).isFalse();
    }
}
