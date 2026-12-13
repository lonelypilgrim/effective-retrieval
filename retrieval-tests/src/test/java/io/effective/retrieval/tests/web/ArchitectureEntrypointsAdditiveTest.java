package io.effective.retrieval.tests.web;

import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T035, US4/SC-009) — {@code get_architecture} entrypoints surface {@code web.mapping} +
 * {@code spring.endpoint} (+ the resolved servlet {@code java.class}) ADDITIVELY alongside the pre-existing
 * {@code struts.action} (fixture-only, openmrs has no struts.xml); {@code web.servlet}/{@code web.filter}/
 * {@code web.listener} do NOT appear as entrypoints (no double anchor).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ArchitectureEntrypointsAdditiveTest {

    private ArchitectureOverview overview;

    @BeforeAll
    void index(@TempDir Path projectRoot) throws IOException {
        RetrievalService service = WebXmlFixtureHarness.loadInto(projectRoot).service();
        overview = service.getArchitecture();
    }

    @Test
    void entrypointsIncludeWebMappingSpringEndpointAndStrutsActionAdditively() {
        Set<String> entryKinds = entryKinds();
        assertThat(entryKinds).contains("web.mapping", "spring.endpoint", "struts.action");
        // The resolved servlet java.class is an entrypoint via the java-source classifier.
        assertThat(entryIds()).anyMatch(id -> id.equals("java.class:com.acme.web.DispatcherServlet"));
    }

    @Test
    void servletFilterListenerDoNotAppearAsEntrypoints() {
        Set<String> entryKinds = entryKinds();
        assertThat(entryKinds).doesNotContain("web.servlet", "web.filter", "web.listener");
    }

    private Set<String> entryKinds() {
        return anchors().stream().map(ArchitectureAnchor::kind).collect(java.util.stream.Collectors.toSet());
    }

    private List<String> entryIds() {
        return anchors().stream().map(ArchitectureAnchor::id).toList();
    }

    private List<ArchitectureAnchor> anchors() {
        return overview.entrypoints().anchors();
    }
}
