package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ServiceLoader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 350 — the plugin is reachable through {@link ServiceLoader} and actually publishes its
 * extractors.
 *
 * <p><b>Every assertion here is BY EXACT TYPE, never "non-empty".</b> A non-empty check is a partial
 * false-green: one registered extractor satisfies it while the other three never leave the plugin,
 * and every unit test in this module would still pass because they construct extractors directly.
 * That gap is invisible until a real index produces nothing.
 */
class JaxrsPluginRegistrationTest {

    private static RetrievalPlugin loadThroughServiceLoader() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> p instanceof JaxrsRetrievalPlugin)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "JaxrsRetrievalPlugin is not reachable through ServiceLoader — the "
                                + "META-INF/services entry is missing or misspelled, which no other "
                                + "test in this module would notice."));
    }

    @Test
    @DisplayName("the plugin is discovered through ServiceLoader")
    void thePluginIsDiscoveredThroughServiceLoader() {
        assertThat(loadThroughServiceLoader().descriptor().id()).isEqualTo("jaxrs");
    }

    @Test
    @DisplayName("BOTH artifact extractors are registered — checked by the KINDS they actually produce")
    void bothArtifactExtractorsAreRegistered(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("src/main/java/acme"));
        Files.writeString(dir.resolve("src/main/java/acme/AccountResource.java"), """
                package acme;
                @Path("/accounts")
                class AccountResource { @GET String list() { return null; } }
                """);
        Files.writeString(dir.resolve("src/main/java/acme/Api.java"), """
                package acme;
                @ApplicationPath("/api") class Api {}
                """);

        // Counting the extractors would pass with the WRONG two registered twice. Running them and
        // collecting the kinds is what actually distinguishes "both wired" from "one wired twice"
        // or "one wired and the other forgotten" — and the unit tests elsewhere in this module
        // cannot tell the difference, because they construct the extractors directly.
        List<String> kinds = new ArrayList<>();
        for (ArtifactExtractor extractor : loadThroughServiceLoader().artifactExtractors()) {
            ExtractionContext context = new ExtractionContext(profile(dir), query -> null);
            extractor.extract(dir, context).forEach(a -> kinds.add(a.kind()));
        }
        assertThat(kinds).containsExactlyInAnyOrder("jaxrs.endpoint", "jaxrs.application");
    }

    @Test
    @DisplayName("BOTH link extractors are registered — checked by the LINK TYPES they actually produce")
    void bothLinkExtractorsAreRegistered() {
        List<Artifact> artifacts = List.of(
                JaxrsFixtures.endpoint("acme.AccountResource", "list()", "/accounts"),
                JaxrsFixtures.javaMethod("acme.AccountResource", "list()"),
                JaxrsFixtures.application("acme.Api", "/api"));

        List<String> linkTypes = new ArrayList<>();
        for (LinkExtractor extractor : loadThroughServiceLoader().linkExtractors()) {
            LinkContext context = new LinkContext(JaxrsFixtures.profile(Path.of(".")),
                    query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
            extractor.extract(context).forEach(link -> linkTypes.add(link.type()));
        }
        assertThat(linkTypes)
                .containsExactlyInAnyOrder("jaxrs.endpoint.handled_by", "jaxrs.endpoint.mounted_under");
    }

    private static ProjectProfile profile(Path dir) {
        return JaxrsFixtures.profile(dir);
    }

    @Test
    @DisplayName("the role classifier is registered — without it the coordinator resets role.entry")
    void theRoleClassifierIsRegistered() {
        // Stamping architecturalRole at mint time is NOT sufficient: the coordinator's
        // role-assignment pass resets a kind with no classifier to role.unknown, and the endpoints
        // would silently vanish from get_architecture while every field still looked correct.
        assertThat(loadThroughServiceLoader().roleClassifiers())
                .singleElement()
                .isInstanceOf(JaxrsRoleClassifier.class);
    }

    @Test
    @DisplayName("the descriptor declares both kinds and both link types")
    void theDescriptorDeclaresBothKindsAndBothLinkTypes() {
        PluginDescriptor descriptor = loadThroughServiceLoader().descriptor();

        assertThat(descriptor.artifactKinds())
                .containsExactlyInAnyOrder("jaxrs.endpoint", "jaxrs.application");
        assertThat(descriptor.linkTypes())
                .containsExactlyInAnyOrder("jaxrs.endpoint.handled_by", "jaxrs.endpoint.mounted_under");
    }

    @Test
    @DisplayName("the descriptor declares exactly SEVEN diagnostic codes")
    void theDescriptorDeclaresExactlySevenDiagnosticCodes() {
        // The count is exact, not approximate. A non-derivable @ApplicationPath reuses
        // jaxrs.path.unresolved rather than getting a code of its own, because only that code counts
        // toward SC-006 — the published value of ROADMAP #189 — and any other refusal folded into it
        // would inflate what constant folding appears to be worth.
        //
        // jaxrs.file.too_large was SIX until the corpus measurement found the hole it names: four
        // NiFi files over the 128 KiB parse cap carry 194 of that corpus's 481 endpoints — 40.3% —
        // and were dropped with no artifact, no link and no diagnostic. It is a distinct refusal with
        // a distinct cause, so it gets a distinct code rather than being folded into an existing one.
        assertThat(loadThroughServiceLoader().descriptor().diagnostics())
                .containsExactlyInAnyOrder(
                        "jaxrs.root.interface_declared",
                        "jaxrs.method.ambiguous_inheritance",
                        "jaxrs.application_path.ambiguous",
                        "jaxrs.method.multiple_designators",
                        "jaxrs.path.unresolved",
                        "jaxrs.subresource.locator",
                        "jaxrs.file.too_large");
    }

    @Test
    @DisplayName("the descriptor declares PER_FILE_SAFE")
    void theDescriptorDeclaresPerFileSafe() {
        assertThat(loadThroughServiceLoader().descriptor().capabilities())
                .contains(IncrementalCapabilities.PER_FILE_SAFE);
    }

    @Test
    @DisplayName("edgeTypeDeclarations is left EMPTY so the bare-name derivation stays whole")
    void edgeTypeDeclarationsIsLeftEmptySoTheDerivationStaysWhole() {
        PluginDescriptor descriptor = loadThroughServiceLoader().descriptor();

        // PluginDescriptor derives declarations from linkTypes() ONLY when the explicit list is
        // empty; a partially-populated explicit list silently deletes every other type from the
        // registry. Not opting in avoids the hazard rather than navigating it — so the derivation
        // must yield exactly the two link types, with nothing hand-written behind it.
        assertThat(descriptor.edgeTypeDeclarations())
                .extracting(EdgeTypeDeclaration::name)
                .containsExactlyInAnyOrder("jaxrs.endpoint.handled_by", "jaxrs.endpoint.mounted_under");
    }

    @Test
    @DisplayName("entrypointKinds registers jaxrs.endpoint with the single-hop handler chain")
    void entrypointKindsRegistersTheHandlerChain() {
        assertThat(loadThroughServiceLoader().entrypointKinds())
                .singleElement()
                .satisfies(declaration -> {
                    assertThat(declaration.entrypointKind()).isEqualTo("jaxrs.endpoint");
                    // The chain must reach java.method, where the `calls` edges live, so
                    // trace_boundary_flow runs its forward walk from THERE and not from the endpoint.
                    assertThat(declaration.handlerLinkChain())
                            .containsExactly("jaxrs.endpoint.handled_by");
                });
    }
}
