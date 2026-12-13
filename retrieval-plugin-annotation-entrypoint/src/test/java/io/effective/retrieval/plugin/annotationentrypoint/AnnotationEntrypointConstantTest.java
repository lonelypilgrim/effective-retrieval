package io.effective.retrieval.plugin.annotationentrypoint;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.constant.JavaConstantTable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 517 plan Tests #8: a mapped attribute of a profile-configured entrypoint annotation, written as a
 * constant, folds to the value a literal would give (FR-006). For an array every element must fold
 * (FR-002) before today's first-element rule applies (FR-009). An unfoldable mapped attribute stays
 * absent, as before, and one {@code annotation-entrypoint.attribute_unresolved} diagnostic names the
 * operand (FR-005).
 */
class AnnotationEntrypointConstantTest {

    @TempDir
    Path project;

    private ExtractionContext lastContext;

    private void write(String relativePath, String content) throws IOException {
        Path file = project.resolve("src/main/java").resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private ProjectProfile profile() {
        Map<String, Object> block = Map.of("annotations", List.of("org.fixture.EntityResource", "FixtureEntry"),
                "attributeMapping", Map.of("name", "entityName", "path", "urlPatterns"));
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of("annotation-entrypoint", block),
                List.of(), Map.of(), "test-gen");
    }

    /** The plugin's own extractor, wired exactly as the indexer runs it. */
    private Map<String, Artifact> extract() {
        lastContext = new ExtractionContext(profile(), query -> null);
        Map<String, Artifact> byId = new TreeMap<>();
        new AnnotationEntrypointRetrievalPlugin().artifactExtractors().getFirst().extract(project, lastContext)
                .forEach(artifact -> byId.put(artifact.id(), artifact));
        return byId;
    }

    private static Artifact entrypoint(Map<String, Artifact> artifacts, String handler) {
        Artifact artifact = artifacts.get(AnnotationEntrypointArtifactExtractor.KIND + ":" + handler);
        assertThat(artifact).as(handler).isNotNull();
        return artifact;
    }

    private List<Diagnostic> unresolved() {
        return lastContext.diagnostics().stream()
                .filter(d -> d.code().equals(AnnotationEntrypointArtifactExtractor.ATTRIBUTE_UNRESOLVED)).toList();
    }

    private void writeNames() throws IOException {
        write("com/acme/api/Names.java", """
                package com.acme.api;
                public interface Names {
                    String ENTITY_NAME_TRANSFER = "transfers";
                    String ROOT = "/api";
                }
                """);
        write("com/acme/api/Base.java", """
                package com.acme.api;
                public abstract class Base implements Names {}
                """);
    }

    @Test
    void sameFileCrossFileStaticImportInheritedAndConcatenatedValuesFold() throws IOException {
        writeNames();
        write("com/acme/web/TransferResource.java", """
                package com.acme.web;
                import static com.acme.api.Names.ENTITY_NAME_TRANSFER;
                import com.acme.api.Base;
                import com.acme.api.Names;
                @org.fixture.EntityResource(name = ENTITY_NAME_TRANSFER)
                public class TransferResource extends Base {
                    static final String ITEM = "/{id}";
                    public String list() { return ""; }
                    @FixtureEntry(path = ITEM) public String sameFile() { return ""; }
                    @FixtureEntry(path = Names.ROOT + ITEM + "/lines") public String concatenated() { return ""; }
                    @FixtureEntry(path = ROOT) public String inherited() { return ""; }
                    @FixtureEntry(path = {Names.ROOT, "/legacy"}) public String array() { return ""; }
                }
                """);
        Map<String, Artifact> artifacts = extract();
        assertThat(entrypoint(artifacts, "com.acme.web.TransferResource#list()").fields())
                .containsEntry("entityName", List.of("transfers"));
        assertThat(entrypoint(artifacts, "com.acme.web.TransferResource#sameFile()").fields())
                .containsEntry("urlPatterns", List.of("/{id}"));
        assertThat(entrypoint(artifacts, "com.acme.web.TransferResource#concatenated()").fields())
                .containsEntry("urlPatterns", List.of("/api/{id}/lines"));
        assertThat(entrypoint(artifacts, "com.acme.web.TransferResource#inherited()").fields())
                .containsEntry("urlPatterns", List.of("/api"));
        assertThat(entrypoint(artifacts, "com.acme.web.TransferResource#array()").fields())
                .as("every element folds, then the first is kept").containsEntry("urlPatterns", List.of("/api"));
        assertThat(entrypoint(artifacts, "com.acme.web.TransferResource#concatenated()").name())
                .isEqualTo("/api/{id}/lines");
        assertThat(unresolved()).isEmpty();
        assertThat(lastContext.projectInputDependenceRecorded()).as("Names.java is read").isTrue();
    }

    @Test
    void aFoldedValueIsTheArtifactALiteralWouldGive() throws IOException {
        writeNames();
        write("com/acme/web/Folded.java", """
                package com.acme.web;
                import com.acme.api.Names;
                public class Folded { @FixtureEntry(path = Names.ROOT) public String get() { return ""; } }
                """);
        write("com/acme/web/Literal.java", """
                package com.acme.web;
                // the literal twin: its site sits on the same line as the folded one
                public class Literal { @FixtureEntry(path = "/api") public String get() { return ""; } }
                """);
        Map<String, Artifact> artifacts = extract();
        Artifact folded = entrypoint(artifacts, "com.acme.web.Folded#get()");
        Artifact literal = entrypoint(artifacts, "com.acme.web.Literal#get()");
        Map<String, Object> foldedFields = new TreeMap<>(folded.fields());
        Map<String, Object> literalFields = new TreeMap<>(literal.fields());
        foldedFields.remove("handlerType");
        literalFields.remove("handlerType");
        assertThat(foldedFields).isEqualTo(literalFields);
        assertThat(folded.name()).isEqualTo(literal.name());
        assertThat(folded.evidence()).singleElement().satisfies(evidence -> assertThat(evidence.sourcePath())
                .isEqualTo("src/main/java/com/acme/web/Folded.java"));
        assertThat(folded.evidence()).as("the same evidence, lines and confidence included, but for its path")
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields("sourcePath")
                .isEqualTo(literal.evidence());
    }

    /** FR-009 control: an all-literal array keeps the name-free path (D3), its first element, no table. */
    @Test
    void anAllLiteralArrayKeepsItsFirstElementWithoutATable() throws IOException {
        write("com/acme/web/Many.java", """
                package com.acme.web;
                public class Many { @FixtureEntry(path = {"/a", "/b"}) public String get() { return ""; } }
                """);
        assertThat(entrypoint(extract(), "com.acme.web.Many#get()").fields())
                .containsEntry("urlPatterns", List.of("/a"));
        assertThat(unresolved()).isEmpty();
        assertThat(JavaConstantTable.built(lastContext)).isFalse();
        assertThat(lastContext.projectInputDependenceRecorded()).isFalse();
    }

    @Test
    void anUnfoldableMappedAttributeIsAbsentAndNamedByADiagnostic() throws IOException {
        write("com/acme/web/Lost.java", """
                package com.acme.web;
                import org.lib.Paths;
                public class Lost {
                    @FixtureEntry(path = Paths.ROOT + "/x")
                    public String get() { return ""; }
                }
                """);
        Artifact lost = entrypoint(extract(), "com.acme.web.Lost#get()");
        assertThat(lost.fields()).doesNotContainKey("urlPatterns");
        assertThat(lost.name()).isEqualTo("com.acme.web.Lost#get");
        assertThat(unresolved()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.INFO);
            assertThat(diagnostic.producer()).isEqualTo("annotation-entrypoint");
            assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/java/com/acme/web/Lost.java");
            assertThat(diagnostic.affectedArtifactIds()).containsExactly(lost.id());
            assertThat(diagnostic.details()).containsEntry("artifactId", lost.id())
                    .containsEntry("annotation", "FixtureEntry").containsEntry("attribute", "path")
                    .containsEntry("expression", "Paths.ROOT + \"/x\"").containsEntry("operand", "Paths.ROOT")
                    .containsEntry("reason", "external").containsEntry("line", 4);
        });
    }

    @Test
    void aMixedArrayIsRefusedNotReadAsItsLiteralElement() throws IOException {
        write("com/acme/web/Mixed.java", """
                package com.acme.web;
                public class Mixed {
                    @FixtureEntry(path = {Missing.A, "/b"}) public String get() { return ""; }
                }
                """);
        Artifact mixed = entrypoint(extract(), "com.acme.web.Mixed#get()");
        assertThat(mixed.fields()).doesNotContainKey("urlPatterns");
        assertThat(unresolved()).singleElement().satisfies(diagnostic -> assertThat(diagnostic.details())
                .containsEntry("expression", "{ Missing.A, \"/b\" }").containsEntry("operand", "Missing.A")
                .containsEntry("reason", "unbound"));
    }

    @Test
    void anUnmappedAttributeIsNeverFoldedOrReported() throws IOException {
        write("com/acme/web/Plain.java", """
                package com.acme.web;
                public class Plain {
                    @FixtureEntry(path = "/plain", title = Missing.TITLE) public String get() { return ""; }
                }
                """);
        Artifact plain = entrypoint(extract(), "com.acme.web.Plain#get()");
        assertThat(plain.fields()).containsEntry("urlPatterns", List.of("/plain"));
        assertThat(unresolved()).isEmpty();
        assertThat(JavaConstantTable.built(lastContext)).as("a literal-only mapped value needs no table").isFalse();
        assertThat(lastContext.projectInputDependenceRecorded()).isFalse();
    }
}
