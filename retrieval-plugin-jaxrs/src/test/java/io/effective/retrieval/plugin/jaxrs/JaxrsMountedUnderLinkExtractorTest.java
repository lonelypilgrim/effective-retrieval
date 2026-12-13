package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Feature 350 (FR-011b, FR-011a) — the mount association and its two observable degenerate cases. */
class JaxrsMountedUnderLinkExtractorTest {

    private final JaxrsMountedUnderLinkExtractor extractor = new JaxrsMountedUnderLinkExtractor();
    private final List<JaxrsMountedUnderLinkExtractor.AmbiguousMount> ambiguous = new ArrayList<>();

    @Test
    @DisplayName("FR-011b — the endpoint mounts under the LONGEST matching package prefix")
    void theEndpointMountsUnderTheLongestMatchingPackagePrefix() {
        List<Link> links = extractor.extract(List.of(
                JaxrsFixtures.endpoint("acme.rest.v2.AccountResource", "list()", "/accounts"),
                JaxrsFixtures.application("acme.Api", "/root"),
                JaxrsFixtures.application("acme.rest.v2.Api", "/v2")), ambiguous);

        // Longest wins, not first-found: `acme` also matches, and picking it would publish a real
        // but WRONG deployment prefix.
        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("jaxrs.endpoint.mounted_under");
            assertThat(link.targetId()).isEqualTo("jaxrs.application:acme.rest.v2.Api");
            // INFERRED always: package-prefix association is a convention the JAX-RS specification
            // does not define, so publishing it EXACT would overstate a heuristic.
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        });
        assertThat(ambiguous).isEmpty();
    }

    @Test
    @DisplayName("TQ-007.6 / FR-011a — a TIE publishes NO link and names every tied declaration")
    void aTiePublishesNoLinkAndNamesEveryTiedDeclaration() {
        List<Link> links = extractor.extract(List.of(
                JaxrsFixtures.endpoint("acme.rest.AccountResource", "list()", "/accounts"),
                JaxrsFixtures.application("acme.rest.ApiOne", "/one"),
                JaxrsFixtures.application("acme.rest.ApiTwo", "/two")), ambiguous);

        // A wrong deployment prefix is a published FALSE FACT, so a tie is refused exactly as an
        // underivable template is. Choosing "the first" would be a coin flip presented as evidence.
        assertThat(links).isEmpty();
        assertThat(ambiguous).singleElement().satisfies(mount -> {
            assertThat(mount.endpointId())
                    .isEqualTo("jaxrs.endpoint:acme.rest.AccountResource#list()");
            assertThat(mount.applicationTypes())
                    .containsExactly("acme.rest.ApiOne", "acme.rest.ApiTwo");
        });
    }

    @Test
    @DisplayName("FR-011a — NO match publishes no link and, deliberately, NO diagnostic")
    void noMatchPublishesNoLinkAndNoDiagnostic() {
        List<Link> links = extractor.extract(List.of(
                JaxrsFixtures.endpoint("com.other.AccountResource", "list()", "/accounts"),
                JaxrsFixtures.application("acme.rest.Api", "/api")), ambiguous);

        // This is the Killbill and Syncope case — both declare ZERO @ApplicationPath types. Absence
        // is the normal state, and a diagnostic per endpoint would bury the channel on every corpus
        // that simply does not use the annotation.
        assertThat(links).isEmpty();
        assertThat(ambiguous).isEmpty();
    }

    @Test
    @DisplayName("with NO application artifacts at all, no link and no work")
    void withNoApplicationArtifactsAtAllNoLink() {
        assertThat(extractor.extract(List.of(
                JaxrsFixtures.endpoint("acme.AccountResource", "list()", "/accounts")), ambiguous))
                .isEmpty();
    }

    @Test
    @DisplayName("a prefix match must align to a package boundary, not a bare string prefix")
    void aPrefixMatchMustAlignToAPackageBoundary() {
        List<Link> links = extractor.extract(List.of(
                JaxrsFixtures.endpoint("acme.restaurant.AccountResource", "list()", "/accounts"),
                JaxrsFixtures.application("acme.rest.Api", "/api")), ambiguous);

        // "acme.restaurant" starts with the string "acme.rest" but is not inside that package.
        // A bare startsWith would mount an unrelated resource under the wrong application.
        assertThat(links).isEmpty();
    }
}
