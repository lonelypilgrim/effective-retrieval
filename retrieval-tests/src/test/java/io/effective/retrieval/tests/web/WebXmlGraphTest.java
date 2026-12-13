package io.effective.retrieval.tests.web;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T033, US1/SC-004) — end-to-end web.xml graph through the REAL indexer: a
 * {@code web.routes_to} mapping→servlet chain + a {@code web.handled_by} servlet→{@code java.class} chain,
 * plus determinism of the {@code web.*} artifact/link ids across two independent indexes.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WebXmlGraphTest {

    private GraphSnapshot snapshot;

    @BeforeAll
    void index(@TempDir Path projectRoot) throws IOException {
        snapshot = WebXmlFixtureHarness.loadInto(projectRoot).snapshot();
    }

    @Test
    void mappingRoutesToServletWhichIsHandledByIndexedClass() {
        String servletId = "web.servlet:src/main/webapp/WEB-INF/web.xml#dispatcher";
        // mapping → servlet via web.routes_to
        List<Link> routesToServlet = linksTo(servletId, "web.routes_to");
        assertThat(routesToServlet).hasSize(1);
        assertThat(routesToServlet.get(0).sourceId()).contains("web.mapping:")
                .contains("servlet:dispatcher:/app/*");

        // servlet → java.class via web.handled_by (EXACT; DispatcherServlet source IS indexed)
        List<Link> handledBy = linksFrom(servletId, "web.handled_by");
        assertThat(handledBy).hasSize(1);
        assertThat(handledBy.get(0).targetId()).isEqualTo("java.class:com.acme.web.DispatcherServlet");
        assertThat(handledBy.get(0).confidence().name()).isEqualTo("EXACT");
    }

    @Test
    void webArtifactAndLinkIdsAreDeterministicAcrossTwoIndexes(@TempDir Path rootA, @TempDir Path rootB)
            throws IOException {
        GraphSnapshot a = WebXmlFixtureHarness.loadInto(rootA).snapshot();
        GraphSnapshot b = WebXmlFixtureHarness.loadInto(rootB).snapshot();

        assertThat(webIds(b)).isEqualTo(webIds(a));
        assertThat(webLinkIds(b)).isEqualTo(webLinkIds(a));
    }

    private List<Link> linksTo(String id, String type) {
        List<Link> out = new ArrayList<>();
        snapshot.linksTo(id).forEach(l -> {
            if (type.equals(l.type())) {
                out.add(l);
            }
        });
        return out;
    }

    private List<Link> linksFrom(String id, String type) {
        List<Link> out = new ArrayList<>();
        snapshot.linksFrom(id).forEach(l -> {
            if (type.equals(l.type())) {
                out.add(l);
            }
        });
        return out;
    }

    private static List<String> webIds(GraphSnapshot snapshot) {
        List<String> ids = new ArrayList<>();
        snapshot.artifacts().forEach(a -> {
            if (a.kind().startsWith("web.")) {
                ids.add(a.id());
            }
        });
        return ids.stream().sorted().toList();
    }

    private static List<String> webLinkIds(GraphSnapshot snapshot) {
        List<String> ids = new ArrayList<>();
        for (Artifact a : snapshot.artifacts()) {
            snapshot.linksFrom(a.id()).forEach(l -> {
                if (l.type().startsWith("web.")) {
                    ids.add(l.id());
                }
            });
        }
        return ids.stream().distinct().sorted().toList();
    }
}
