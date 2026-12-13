package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 350 — TQ-007 cases 1-5. Every case here is an input on which a plausible-but-wrong
 * composition rule produces a different answer, so a test that passes under the wrong rule is no
 * test at all.
 */
class JaxrsPathCompositionTest {

    @Test
    @DisplayName("TQ-007.1 — a designator method with no @Path is routed at the class template")
    void aDesignatorMethodWithNoPathIsRoutedAtTheClassTemplate() {
        List<String> composed = JaxrsPathComposition.compose(List.of("/accounts"), List.of());

        // FR-006c: neither skipped nor given a trailing slash. This is the commonest
        // collection-endpoint shape in every corpus measured.
        assertThat(composed).containsExactly("/accounts");
    }

    @Test
    @DisplayName("TQ-007.2 — class and method arrays compose as the FULL cross-product")
    void classAndMethodArraysComposeAsTheFullCrossProduct() {
        List<String> composed =
                JaxrsPathComposition.compose(List.of("/a", "/b"), List.of("/x", "/y"));

        // FR-007. The shipped AnnotationEntrypointArtifactExtractor.firstStringValue keeps only the
        // FIRST array element, so @Path({"/a","/b"}) silently becomes "/a"; four of these would be
        // lost by that rule and the assertion below would read containsExactly("/a/x").
        assertThat(composed).containsExactly("/a/x", "/a/y", "/b/x", "/b/y");
    }

    @Test
    @DisplayName("TQ-007.3 — a trailing wildcard survives composition (JAX-RS, not PathPattern.combine)")
    void aTrailingWildcardSurvivesComposition() {
        List<String> composed =
                JaxrsPathComposition.compose(List.of("/projects/*"), List.of("/spring-framework"));

        // Spring's PathPattern.combine MERGES the wildcard into the following segment and yields
        // "/projects/spring-framework". JAX-RS keeps the segment. This single input is why FR-006
        // forbids sharing the composition rule between the two frameworks.
        assertThat(composed).containsExactly("/projects/*/spring-framework");
    }

    @Test
    @DisplayName("TQ-007.4 — a trailing slash is not stripped into the next segment (no 'userslist')")
    void aTrailingSlashIsNotStrippedIntoTheNextSegment() {
        List<String> composed = JaxrsPathComposition.compose(List.of("/users/"), List.of("list"));

        // strip-trailing-then-concat — the swagger-jaxrs 1.5 anti-pattern — yields "userslist" here,
        // welding two segments into one and producing a route that looks plausible and resolves
        // nowhere.
        assertThat(composed).containsExactly("/users/list");
    }

    @Test
    @DisplayName("TQ-007.5 — a $-leading template DOES get its slash, where Spring's normaliser suppresses it")
    void aDollarLeadingTemplateGetsItsSlashUnlikeSpring() {
        // FR-006b in both directions. SpringEndpointArtifactExtractor.normalizeLeading is:
        //
        //     if (path.startsWith("/") || path.startsWith("$")) return path;
        //     return "/" + path;
        //
        // so on "${base}/x" Spring returns it UNCHANGED — a Spring template may open with a ${...}
        // property placeholder, and prefixing a slash would corrupt it. JAX-RS has no such construct:
        // "$" opens an ordinary path segment, so the slash is required. The Spring half is asserted
        // as its literal expected value rather than by calling it, because it is package-private in
        // another module — and promoting it to the SDK to "share" three lines would export a rule
        // that is wrong for one of its two callers, which is exactly what FR-006b forbids.
        String springBehaviour = "${base}/x";              // Spring: returned unchanged
        String jaxrsBehaviour = "/${base}/x";              // JAX-RS: leading slash added
        assertThat(springBehaviour).isNotEqualTo(jaxrsBehaviour);
        assertThat(JaxrsPathComposition.normalize("${base}/x")).isEqualTo(jaxrsBehaviour);
        assertThat(JaxrsPathComposition.normalize("/already")).isEqualTo("/already");
        assertThat(JaxrsPathComposition.normalize("bare")).isEqualTo("/bare");
    }

    @Test
    @DisplayName("FR-006a — regex and whitespace inside {...} survive verbatim")
    void regexAndWhitespaceInsideBracesSurviveVerbatim() {
        List<String> composed = JaxrsPathComposition.compose(
                List.of("/payments"), List.of("/{paymentId: [0-9a-f-]+}/"));

        assertThat(composed).containsExactly("/payments/{paymentId: [0-9a-f-]+}/");
    }

    @Test
    @DisplayName("FR-006c — a root template of \"/\" does not produce a doubled slash")
    void aRootTemplateOfSlashDoesNotProduceADoubledSlash() {
        assertThat(JaxrsPathComposition.compose(List.of("/"), List.of("/users")))
                .containsExactly("/users");
    }

    @Test
    @DisplayName("FR-014 — a non-derivable component withholds the WHOLE template, not a prefix")
    void aNonDerivableComponentWithholdsTheWholeTemplate() {
        JaxrsPathValue derivableClass = new JaxrsPathValue.Literal(List.of("/accounts"));
        JaxrsPathValue nonDerivableMethod = new JaxrsPathValue.NotDerivable("PAGINATION");

        // US3 AS3. Publishing "/accounts" here would be a WRONG absolute path, not a partial one:
        // an agent would route to a real endpoint that is not this one.
        assertThat(JaxrsPathComposition.compose(derivableClass, nonDerivableMethod)).isEmpty();
        assertThat(JaxrsPathComposition.compose(nonDerivableMethod, derivableClass)).isEmpty();
    }

    @Test
    @DisplayName("both components derivable composes normally through the value-typed overload")
    void bothComponentsDerivableComposesNormally() {
        assertThat(JaxrsPathComposition.compose(
                new JaxrsPathValue.Literal(List.of("/accounts")),
                new JaxrsPathValue.Literal(List.of("/{id}"))))
                .containsExactly("/accounts/{id}");
    }
}
