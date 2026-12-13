package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Discovery + configuration coverage (FR-017/FR-018, the 098/099/100 config substrate): auto-detection
 * across each default root name, a deeply-nested multi-module root, an explicit configured root, the
 * unknown_setting diagnostic, and configurable caps.
 */
class JavadocDiscoveryConfigTest {

    @TempDir
    Path projectRoot;

    private static final String CLASS_PAGE = """
            <!DOCTYPE html>
            <html><head><meta name="generator" content="javadoc/ClassWriter"><title>Doc</title></head>
            <body>
            <ul class="sub-nav-list"><li><a href="package-summary.html">com.example</a></li></ul>
            <section class="class-description" id="class-description">
            <div class="type-signature"><span class="element-name type-name-label">Doc</span></div>
            <div class="block">A documented type.</div>
            </section>
            <section class="detail" id="run(java.lang.String)"><h3>run</h3>
            <div class="block">Runs.</div></section>
            </body></html>
            """;

    private void writePage(String relativePath) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, CLASS_PAGE);
    }

    private JavadocTestSupport.Extraction extractWithProfile(Map<String, Object> javadocSettings) {
        Map<String, Object> pluginSettings = javadocSettings == null
                ? Map.of()
                : Map.of("javadoc", javadocSettings);
        ProjectProfile profile = new ProjectProfile("discovery", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), null);
        ExtractionContext ctx = new ExtractionContext(profile, query -> null);
        JavadocRetrievalPlugin plugin = new JavadocRetrievalPlugin();
        List<Artifact> artifacts = new ArrayList<>();
        for (ArtifactExtractor e : plugin.artifactExtractors()) {
            artifacts.addAll(e.extract(projectRoot, ctx));
        }
        return new JavadocTestSupport.Extraction(artifacts, ctx.diagnostics());
    }

    @Test
    void autoDetectsApidocsRoot() throws Exception {
        writePage("apidocs/com/example/Doc.html");
        JavadocTestSupport.Extraction ex = extractWithProfile(null);
        assertThat(ex.idsOfKind(JavadocArtifactFactory.KIND_CLASS))
                .containsExactly("javadoc.class:com.example.Doc");
    }

    @Test
    void autoDetectsTargetSiteApidocsRoot() throws Exception {
        writePage("target/site/apidocs/com/example/Doc.html");
        JavadocTestSupport.Extraction ex = extractWithProfile(null);
        assertThat(ex.idsOfKind(JavadocArtifactFactory.KIND_CLASS))
                .containsExactly("javadoc.class:com.example.Doc");
    }

    @Test
    void autoDetectsJavadocRoot() throws Exception {
        writePage("javadoc/com/example/Doc.html");
        JavadocTestSupport.Extraction ex = extractWithProfile(null);
        assertThat(ex.idsOfKind(JavadocArtifactFactory.KIND_CLASS))
                .containsExactly("javadoc.class:com.example.Doc");
    }

    @Test
    void autoDetectsMultiModuleNestedApidocsRoot() throws Exception {
        writePage("modules/web/apidocs/com/example/Doc.html");
        JavadocTestSupport.Extraction ex = extractWithProfile(null);
        assertThat(ex.idsOfKind(JavadocArtifactFactory.KIND_CLASS))
                .containsExactly("javadoc.class:com.example.Doc");
    }

    @Test
    void honorsAnExplicitConfiguredRoot() throws Exception {
        writePage("custom-docs/com/example/Doc.html");
        JavadocTestSupport.Extraction ex = extractWithProfile(Map.of("roots", List.of("custom-docs")));
        assertThat(ex.idsOfKind(JavadocArtifactFactory.KIND_CLASS))
                .containsExactly("javadoc.class:com.example.Doc");
    }

    @Test
    void emitsUnknownSettingForAnUnrecognizedKey() throws Exception {
        writePage("apidocs/com/example/Doc.html");
        JavadocTestSupport.Extraction ex = extractWithProfile(Map.of("bogusKey", "x"));
        assertThat(ex.diagnostics()).anyMatch(d -> d.code().equals(JavadocDiagnosticCodes.UNKNOWN_SETTING));
    }

    @Test
    void noRootsMatchWhenNoApidocsPresent() throws Exception {
        Path src = projectRoot.resolve("src/main/java/Foo.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "class Foo {}");
        JavadocTestSupport.Extraction ex = extractWithProfile(null);
        assertThat(ex.artifacts()).isEmpty();
        assertThat(ex.diagnosticCount(JavadocDiagnosticCodes.NO_ROOTS_MATCH)).isEqualTo(1);
    }

    @Test
    void configurableMethodBodyCapTruncatesViaPlugin() throws Exception {
        writePage("apidocs/com/example/Doc.html");
        JavadocTestSupport.Extraction ex = extractWithProfile(Map.of("methodBodyCharCap", 2));
        Artifact run = ex.byId("javadoc.method:com.example.Doc#run(String)");
        assertThat(run.fields().get("contentTruncated")).isEqualTo(true);
        assertThat((String) run.fields().get("docBody")).hasSize(2);
        assertThat(ex.diagnosticCount(JavadocDiagnosticCodes.CONTENT_TRUNCATED)).isEqualTo(1);
    }

    @Test
    void configurableFileByteCapSkipsViaPlugin() throws Exception {
        writePage("apidocs/com/example/Doc.html");
        JavadocTestSupport.Extraction ex = extractWithProfile(Map.of("fileByteCap", 5));
        assertThat(ex.artifacts()).isEmpty();
        assertThat(ex.diagnosticCount(JavadocDiagnosticCodes.FILE_TOO_LARGE)).isEqualTo(1);
    }
}
