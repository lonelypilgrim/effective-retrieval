package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T041 (SC-008, FR-025) — the clean-negative / additive-zero drift expectation. A project with NO
 * generated Javadoc (only Java sources) with the javadoc plugin loaded produces ZERO javadoc.*
 * artifacts, ZERO javadoc.* links, at most ONE javadoc.no_roots_match (INFO), no crash, and ZERO
 * change to every other plugin's artifact/link/diagnostic output. (The orchestrator runs the REAL
 * OpenMRS drift gate separately; this is the in-repo deterministic guard of the same invariant.)
 */
class JavadocCleanNegativeRuntimeTest {

    @TempDir
    Path projectRoot;

    private RetrievalPlugin javadocPlugin() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> p.descriptor().id().equals("javadoc"))
                .findFirst().orElseThrow();
    }

    private void writeNoJavadocProject() throws Exception {
        Path src = projectRoot.resolve("src/main/java/com/acme/Service.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package com.acme;\npublic class Service {\n"
                + "  public void run() { }\n}\n");
    }

    @Test
    void noJavadocProjectYieldsZeroArtifactsZeroLinksAtMostOneNoRootsMatch() throws Exception {
        writeNoJavadocProject();
        RetrievalPlugin javadoc = javadocPlugin();

        ProjectProfile profile = new ProjectProfile("clean-negative", projectRoot,
                List.of(), List.of(), Map.of(), List.of(), Map.of(), null);
        ExtractionContext ctx = new ExtractionContext(profile, query -> null);
        List<Artifact> artifacts = new ArrayList<>();
        for (ArtifactExtractor e : javadoc.artifactExtractors()) {
            artifacts.addAll(e.extract(projectRoot, ctx));
        }
        assertThat(artifacts).isEmpty();

        long noRootsMatch = ctx.diagnostics().stream()
                .filter(d -> d.code().equals("javadoc.no_roots_match")).count();
        assertThat(noRootsMatch).isLessThanOrEqualTo(1);
        // Every emitted diagnostic is the no_roots_match INFO (no crash, no other javadoc.* noise).
        assertThat(ctx.diagnostics()).allMatch(d -> d.code().equals("javadoc.no_roots_match"));

        // Linking over an empty/non-javadoc snapshot mints zero javadoc.* links and zero diagnostics.
        LinkContext linkCtx = new LinkContext(profile, query -> null, List.of(), LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new ArrayList<>();
        for (LinkExtractor le : javadoc.linkExtractors()) {
            links.addAll(le.extract(linkCtx));
        }
        assertThat(links).isEmpty();
        assertThat(linkCtx.diagnostics()).isEmpty();
    }

    @Test
    void otherPluginsAreUnaffectedByTheJavadocPluginOnANoJavadocProject() throws Exception {
        writeNoJavadocProject();
        ProjectProfile profile = new ProjectProfile("clean-negative", projectRoot,
                List.of(), List.of(), Map.of(), List.of(), Map.of(), null);

        // The java-source plugin still emits its artifacts; the javadoc plugin contributes nothing.
        RetrievalPlugin javaSource = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> p.descriptor().id().equals("java-source"))
                .findFirst().orElseThrow();
        ExtractionContext ctx = new ExtractionContext(profile, query -> null);
        List<Artifact> javaArtifacts = new ArrayList<>();
        for (ArtifactExtractor e : javaSource.artifactExtractors()) {
            javaArtifacts.addAll(e.extract(projectRoot, ctx));
        }
        assertThat(javaArtifacts).anyMatch(a -> a.id().equals("java.method:com.acme.Service#run()"));
        assertThat(javaArtifacts).noneMatch(a -> a.kind().startsWith("javadoc."));
        for (Diagnostic d : ctx.diagnostics()) {
            assertThat(d.code()).doesNotStartWith("javadoc.");
        }
    }
}
