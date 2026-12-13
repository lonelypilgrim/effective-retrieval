package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T033 (US3) — a cross-plugin reactor fixture (a {@code java.method} in module {@code web} calling a method
 * in module {@code api}) surfaces the exact {@code crossModule} field through the REAL served path; the
 * {@code moduleDependencyKnown} key is ABSENT (G2); MCP/CLI parity (FR-021).
 */
class MavenCrossModuleFixContextRuntimeTest {

    @TempDir
    Path projectRoot;

    private List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
    }

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins()).index(projectRoot);
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void writeReactor() throws Exception {
        write("pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example</artifactId>
                  <version>1.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>api</module>
                    <module>web</module>
                  </modules>
                </project>""");
        write("api/pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example-api</artifactId>
                  <version>1.0</version>
                </project>""");
        write("web/pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>org.example</groupId>
                  <artifactId>example-web</artifactId>
                  <version>1.0</version>
                </project>""");
        write("api/src/main/java/com/example/api/ApiService.java", """
                package com.example.api;
                public class ApiService {
                    public String fetch() { return "x"; }
                }""");
        // web.WebHandler#handle() calls api.ApiService#fetch() → a cross-module callee.
        write("web/src/main/java/com/example/web/WebHandler.java", """
                package com.example.web;
                import com.example.api.ApiService;
                public class WebHandler {
                    private final ApiService api = new ApiService();
                    public String handle() { return api.fetch(); }
                }""");
    }

    @Test
    void crossModuleSurfacesThroughTheServedPathWithoutModuleDependencyKnown() throws Exception {
        writeReactor();
        index();

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);

        String subject = "java.method:com.example.web.WebHandler#handle()";
        FixContextPacket packet = service.assembleFixContext(subject);
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);

        FixContextPacket.CrossModule cm = packet.crossModule();
        assertThat(cm.subjectModule()).isEqualTo("web");
        // handle() calls api.fetch() → one cross-module callee in module "api".
        assertThat(cm.crossModuleCalleeCount()).isEqualTo(1);
        assertThat(cm.modules()).containsExactly("api");

        // MCP payload parity + moduleDependencyKnown ABSENT (G2).
        Map<String, Object> payload = AssembleFixContextTool.toPayload(packet);
        @SuppressWarnings("unchecked")
        Map<String, Object> cmPayload = (Map<String, Object>) payload.get("crossModule");
        assertThat(cmPayload.get("subjectModule")).isEqualTo("web");
        assertThat(cmPayload.get("crossModuleCalleeCount")).isEqualTo(1);
        assertThat(cmPayload).doesNotContainKey("moduleDependencyKnown");
    }
}
