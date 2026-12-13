package io.effective.retrieval.tests.web;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Feature 150 (T039/gate-3 I3, SC-001/SC-002/SC-003) — assume-gated corpus probe over a REAL openmrs-core
 * index (mirrors {@code OpenMrsCompactionRegressionTest}). SKIPPED unless {@code er.openmrs.root} (default
 * {@code /home/maks/projects/openmrs-core}) exists AND has been indexed with a build that includes the
 * web-xml plugin (else the index carries no {@code web.*} and the probe self-skips — re-index with the new
 * build first). Aggregate-only evidence: exact counts + the DispatcherServlet EXACT link + the named-external
 * unresolved family; no corpus source is copied.
 */
class OpenMrsWebXmlProbeTest {

    @Test
    void openMrsWebXmlExactCountsHeadlineLinkAndNamedExternals() throws Exception {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(root), "OpenMRS source not present — skipping (manual corpus probe)");
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                "OpenMRS not indexed — run `index` with a web-xml build first; skipping");

        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        List<Artifact> artifacts = new ArrayList<>();
        snapshot.artifacts().forEach(artifacts::add);

        // SC-001 (gate-4 fix #5): exact counts on the openmrs-core web.xml are HARD assertions — only the two
        // ENVIRONMENT gates above (root present, snapshot present) may skip. A plugin-dropped regression that
        // produces ZERO web.* MUST fail loudly here, not silently self-skip (the prior `servlets > 0` assume
        // masked exactly that drift-to-zero failure mode).
        long servlets = count(artifacts, "web.servlet");
        assertThat(servlets).isEqualTo(6);
        assertThat(count(artifacts, "web.filter")).isEqualTo(12);
        assertThat(count(artifacts, "web.listener")).isEqualTo(2);
        assertThat(count(artifacts, "web.mapping")).isEqualTo(33);

        // SC-002: the DispatcherServlet headline EXACT web.handled_by → java.class link.
        Artifact dispatcher = artifacts.stream()
                .filter(a -> "web.servlet".equals(a.kind()) && "openmrs".equals(a.name()))
                .findFirst().orElseThrow();
        List<Link> handledBy = new ArrayList<>();
        snapshot.linksFrom(dispatcher.id()).forEach(l -> {
            if ("web.handled_by".equals(l.type())) {
                handledBy.add(l);
            }
        });
        assertThat(handledBy).hasSize(1);
        assertThat(handledBy.get(0).targetId()).isEqualTo("java.class:org.openmrs.web.DispatcherServlet");
        assertThat(handledBy.get(0).confidence().name()).isEqualTo("EXACT");

        // SC-003: each named-external servlet/filter/listener has NO web.handled_by link (unresolved honesty).
        for (String externalClass : List.of(
                "org.owasp.csrfguard.CsrfGuardFilter",
                "org.owasp.csrfguard.servlet.JavaScriptServlet",
                "org.springframework.web.filter.CharacterEncodingFilter",
                "org.springframework.web.multipart.support.MultipartFilter",
                "org.springframework.web.util.IntrospectorCleanupListener")) {
            List<Artifact> declaring = artifacts.stream()
                    .filter(a -> externalClass.equals(a.fields().get("servletClass"))
                            || externalClass.equals(a.fields().get("filterClass"))
                            || externalClass.equals(a.fields().get("listenerClass")))
                    .toList();
            for (Artifact a : declaring) {
                List<Link> links = new ArrayList<>();
                snapshot.linksFrom(a.id()).forEach(l -> {
                    if ("web.handled_by".equals(l.type())) {
                        links.add(l);
                    }
                });
                assertThat(links).as("no handled_by link for external %s", externalClass).isEmpty();
            }
        }
    }

    private static long count(List<Artifact> artifacts, String kind) {
        return artifacts.stream().filter(a -> kind.equals(a.kind())).count();
    }
}
