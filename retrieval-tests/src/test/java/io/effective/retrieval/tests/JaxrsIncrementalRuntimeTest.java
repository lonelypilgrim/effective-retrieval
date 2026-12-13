package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.plugin.jaxrs.JaxrsRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 (FR-021, FR-021a, SC-006a, TQ-007.9) — the {@code PER_FILE_SAFE} claim, tested by the
 * case that would break it.
 *
 * <p>Adding an {@code @ApplicationPath} type in file A must re-associate an UNCHANGED resource file
 * B on the next run <b>without B being re-extracted</b>. If the deployment prefix were a field on
 * B's endpoint artifact, B's cached artifact would be stale and this test would fail — which is
 * precisely why the field shape was rejected in favour of a separate artifact plus a link. Link
 * extraction is recomputed project-wide from the artifact set on every run, so it cannot go stale.
 */
class JaxrsIncrementalRuntimeTest {

    @TempDir
    Path projectRoot;

    private final JaxrsRetrievalPlugin plugin = new JaxrsRetrievalPlugin();

    private ProjectProfile profile() {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "gen-1");
    }

    /** Extracts artifacts ONLY from the accepted file set — the incremental fast path's contract. */
    private List<Artifact> extractArtifacts(java.util.function.Predicate<String> accepted)
            throws IOException {
        List<Artifact> artifacts = new ArrayList<>();
        for (var extractor : plugin.artifactExtractors()) {
            ExtractionContext context = new ExtractionContext(profile(), query -> null) {
                @Override
                public boolean accepts(String relativePath) {
                    return accepted.test(relativePath);
                }
            };
            artifacts.addAll(extractor.extract(projectRoot, context));
        }
        return artifacts;
    }

    private List<Link> extractLinks(List<Artifact> artifacts) {
        List<Link> links = new ArrayList<>();
        for (var extractor : plugin.linkExtractors()) {
            links.addAll(extractor.extract(new LinkContext(profile(), query -> null, artifacts,
                    LinkExtractionScope.PROJECT_WIDE)));
        }
        return links;
    }

    private void writeResource() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme/rest"));
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/rest/AccountResource.java"), """
                package com.acme.rest;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                @Path("/accounts")
                public class AccountResource {
                    @GET public String list() { return "[]"; }
                }
                """);
    }

    private void writeApplication() throws IOException {
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/rest/RestApplication.java"), """
                package com.acme.rest;
                import jakarta.ws.rs.ApplicationPath;
                @ApplicationPath("/api")
                public class RestApplication {}
                """);
    }

    @Test
    @DisplayName("SC-006a / TQ-007.9 — adding an application re-associates an UNCHANGED resource file")
    void addingAnApplicationReassociatesAnUnchangedResourceFile() throws IOException {
        writeResource();

        // Run 1: only the resource exists. It mints one endpoint and NO mount link.
        List<Artifact> firstRun = extractArtifacts(path -> true);
        assertThat(firstRun).extracting(Artifact::kind).containsExactly("jaxrs.endpoint");
        assertThat(extractLinks(firstRun)).isEmpty();

        // Run 2: the application file appears. ONLY that file is re-extracted — the resource file is
        // rejected by accepts(), exactly as the incremental fast path rejects an unchanged file. The
        // resource's artifact is supplied from cache, byte-identical to run 1.
        writeApplication();
        List<Artifact> reExtracted =
                extractArtifacts(path -> path.endsWith("RestApplication.java"));
        assertThat(reExtracted).extracting(Artifact::kind).containsExactly("jaxrs.application");

        List<Artifact> secondRun = new ArrayList<>(firstRun);
        secondRun.addAll(reExtracted);
        List<Link> links = extractLinks(secondRun);

        // The mount link appears WITHOUT the resource file being re-read. As a field on the endpoint
        // this would have required re-extracting the resource, and the cached artifact would have
        // silently disagreed with the tree.
        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("jaxrs.endpoint.mounted_under");
            assertThat(link.sourceId())
                    .isEqualTo("jaxrs.endpoint:com.acme.rest.AccountResource#list()");
            assertThat(link.targetId()).isEqualTo("jaxrs.application:com.acme.rest.RestApplication");
        });
        // And the endpoint artifact is untouched by the application's arrival — the property that
        // earns PER_FILE_SAFE.
        assertThat(secondRun.stream().filter(a -> a.kind().equals("jaxrs.endpoint")).toList())
                .isEqualTo(firstRun);
    }

    @Test
    @DisplayName("FR-021a reverse — REMOVING the application drops the link, resource still unchanged")
    void removingTheApplicationDropsTheLink() throws IOException {
        writeResource();
        writeApplication();

        List<Artifact> withApplication = extractArtifacts(path -> true);
        assertThat(extractLinks(withApplication)).hasSize(1);

        // The application artifact disappears from the set; the resource's cached artifact does not
        // change at all, and the link simply stops being produced.
        List<Artifact> withoutApplication = withApplication.stream()
                .filter(a -> !a.kind().equals("jaxrs.application")).toList();
        assertThat(extractLinks(withoutApplication)).isEmpty();
        assertThat(withoutApplication).extracting(Artifact::kind).containsExactly("jaxrs.endpoint");
    }

    @Test
    @DisplayName("FR-021 — an excluded file produces NO artifacts, which is what PER_FILE_SAFE requires")
    void anExcludedFileProducesNoArtifacts() throws IOException {
        writeResource();

        assertThat(extractArtifacts(path -> false)).isEmpty();
    }
}
