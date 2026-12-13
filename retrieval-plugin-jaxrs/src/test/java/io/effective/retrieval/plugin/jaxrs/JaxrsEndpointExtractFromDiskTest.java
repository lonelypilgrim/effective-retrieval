package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 — the file-walking {@code extract(projectRoot, context)} entry point.
 *
 * <p>Every other unit test in this module drives {@code extractUnit} with an already-parsed
 * {@code CompilationUnit}. That skips the generation id, the sort, the per-file failure containment
 * and the {@code accepts} filter — all of which only exist on this path.
 */
class JaxrsEndpointExtractFromDiskTest {

    @TempDir
    Path projectRoot;

    private final JaxrsEndpointArtifactExtractor extractor = new JaxrsEndpointArtifactExtractor();

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private ProjectProfile profile(String hash) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), hash);
    }

    private List<Artifact> extract(ProjectProfile profile) {
        return extractor.extract(projectRoot, new ExtractionContext(profile, query -> null));
    }

    @Test
    @DisplayName("artifacts are returned sorted by id, so the inventory is stable across runs")
    void artifactsAreReturnedSortedById() throws IOException {
        write("src/main/java/com/acme/Zebra.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/z") class Zebra { @GET String list() { return null; } }
                """);
        write("src/main/java/com/acme/Apple.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/a") class Apple { @GET String list() { return null; } }
                """);

        // An unstable order turns every byte-identity comparison — including SC-005's control check —
        // into a coin flip, while every count still matches.
        assertThat(extract(profile("gen-1"))).extracting(Artifact::id).isSorted();
    }

    @Test
    @DisplayName("the generation id comes from the profile hash, and falls back when it is blank")
    void theGenerationIdComesFromTheProfileHash() throws IOException {
        write("src/main/java/com/acme/R.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/r") class R { @GET String list() { return null; } }
                """);

        assertThat(extract(profile("hash-abc")).getFirst().generationId()).isEqualTo("hash-abc");
        assertThat(extract(profile("  ")).getFirst().generationId()).isEqualTo("artifacts-1");
        assertThat(extract(profile(null)).getFirst().generationId()).isEqualTo("artifacts-1");
    }

    @Test
    @DisplayName("FR-023 — an unparseable file does not lose the OTHER files' endpoints")
    void anUnparseableFileDoesNotLoseTheOtherFilesEndpoints() throws IOException {
        write("src/main/java/com/acme/Broken.java", "package com.acme; class Broken { @Path(( }");
        write("src/main/java/com/acme/Good.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/good") class Good { @GET String list() { return null; } }
                """);

        // Per-file containment is not decoration: one malformed file in a 12,000-file corpus must not
        // silently zero the plugin's whole output.
        assertThat(extract(profile("gen-1"))).extracting(a -> a.fields().get("urlPatterns"))
                .containsExactly(List.of("/good"));
    }

    @Test
    @DisplayName("the searchable text carries the template, verb, type and method")
    void theSearchableTextCarriesTemplateVerbTypeAndMethod() throws IOException {
        write("src/main/java/com/acme/AccountResource.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/accounts") class AccountResource {
                    @GET @Path("/{id}") String getAccount(String id) { return null; }
                }
                """);

        // This string is what makes a route query out-rank a lexical decoy. If the template were
        // missing from it, the artifact would exist and still be unfindable by URL — which is the
        // exact defect ROADMAP #187 describes.
        Artifact endpoint = extract(profile("gen-1")).getFirst();
        assertThat(endpoint.searchableText())
                .contains("/accounts/{id}").contains("GET")
                .contains("com.acme.AccountResource").contains("getAccount");
        assertThat(endpoint.name()).isEqualTo("/accounts/{id}");
        assertThat(endpoint.sourceLocation())
                .isEqualTo("src/main/java/com/acme/AccountResource.java");
    }

    @Test
    @DisplayName("a project with no Java at all yields no artifacts and does not throw")
    void aProjectWithNoJavaYieldsNoArtifacts() {
        assertThat(extract(profile("gen-1"))).isEmpty();
    }

    @Test
    @DisplayName("FR-014 — a withheld template still yields a NAME, so the artifact is not anonymous")
    void aWithheldTemplateStillYieldsAName() throws IOException {
        write("src/main/java/com/acme/R.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path(Constants.BASE) class R { @GET String list() { return null; } }
                """);

        Artifact endpoint = extract(profile("gen-1")).getFirst();
        assertThat(endpoint.fields().get("urlPatterns")).isEqualTo(List.of());
        // 281 of Killbill's 285 endpoints take this branch. An empty name would make every one of
        // them indistinguishable in a listing.
        assertThat(endpoint.name()).isEqualTo("com.acme.R#list");
    }
}
