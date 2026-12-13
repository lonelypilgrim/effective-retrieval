package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Feature 350 (TQ-007.10, FR-017, FR-017a, FR-024) — the endpoint→handler bridge. */
class JaxrsHandlerLinkExtractorTest {

    private final JaxrsHandlerLinkExtractor extractor = new JaxrsHandlerLinkExtractor();

    @Test
    @DisplayName("TQ-007.10 — a CLASS root's bridge carries producer, path, 1-based range and EXACT")
    void aClassRootsBridgeCarriesFullEvidenceAndExactConfidence() {
        List<Link> links = extractor.extract(List.of(
                JaxrsFixtures.endpoint("acme.AccountResource", "list()", "/accounts"),
                JaxrsFixtures.javaMethod("acme.AccountResource", "list()")));

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("jaxrs.endpoint.handled_by");
            assertThat(link.sourceId()).isEqualTo("jaxrs.endpoint:acme.AccountResource#list()");
            assertThat(link.targetId()).isEqualTo("java.method:acme.AccountResource#list()");
            assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
            var evidence = link.evidence().getFirst();
            assertThat(evidence.producer()).isEqualTo("jaxrs");
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/R.java");
            assertThat(evidence.lineStart()).isEqualTo(3);
            assertThat(evidence.lineEnd()).isEqualTo(5);
            assertThat(evidence.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
        });
    }

    @Test
    @DisplayName("TQ-007.10 — an INTERFACE root's bridge is INFERRED, matching its artifact")
    void anInterfaceRootsBridgeIsInferred() {
        List<Link> links = extractor.extract(List.of(
                JaxrsFixtures.endpoint("acme.UserService", "read()", "/users", "interface"),
                JaxrsFixtures.javaMethod("acme.UserService", "read()")));

        // The binding that makes an interface a resource is the same runtime binding that makes the
        // implementing method its handler, so the bridge cannot be more certain than the artifact.
        assertThat(links).singleElement()
                .satisfies(link -> assertThat(link.confidence()).isEqualTo(Confidence.INFERRED));
    }

    @Test
    @DisplayName("FR-017a — NO link is minted when no matching java.method exists")
    void noLinkIsMintedWhenNoMatchingJavaMethodExists() {
        List<Link> links = extractor.extract(List.of(
                JaxrsFixtures.endpoint("acme.AccountResource", "list()", "/accounts")));

        // A dangling bridge is worse than a missing one: trace_boundary_flow would report a handler
        // chain terminating in nothing, which reads as a broken graph rather than an absent plugin.
        assertThat(links).isEmpty();
    }

    @Test
    @DisplayName("FR-024 — with the Java plugin absent, endpoints stand and simply have no bridge")
    void withTheJavaPluginAbsentEndpointsStandWithNoBridge() {
        var endpoints = List.of(
                JaxrsFixtures.endpoint("acme.A", "one()", "/a"),
                JaxrsFixtures.endpoint("acme.B", "two()", "/b"));

        assertThat(extractor.extract(endpoints)).isEmpty();
        // The endpoints themselves are untouched — the plugin does not REQUIRE java-source.
        assertThat(endpoints).hasSize(2);
    }

    @Test
    @DisplayName("only the matching java.method is bridged, never a same-named method on another type")
    void onlyTheMatchingJavaMethodIsBridged() {
        List<Link> links = extractor.extract(List.of(
                JaxrsFixtures.endpoint("acme.AccountResource", "list()", "/accounts"),
                JaxrsFixtures.javaMethod("acme.OtherResource", "list()")));

        assertThat(links).isEmpty();
    }
}
