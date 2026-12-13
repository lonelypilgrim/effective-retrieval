package io.effective.retrieval.tests.structure;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 115 — end-to-end proof that indexing a real Java source through the ServiceLoader plugin set
 * makes {@code describe_artifact_structure} produce the first-class typed packet for a
 * {@code java.method} (and {@code java.constructor}) artifact, with NO
 * {@code artifact_structure.generic_fallback} diagnostic, and that the result is deterministic and
 * leaks no raw body.
 */
class JavaMethodStructureEndToEndTest {

    @TempDir
    Path projectRoot;

    private static final String METHOD_ID = "java.method:com.acme.Repo#save(Entity)";
    private static final String CTOR_ID = "java.constructor:com.acme.Repo#<init>(DataSource)";

    private GraphSnapshot index() throws IOException {
        write("src/main/java/com/acme/Repo.java",
                "package com.acme;\n"
                        + "import java.io.IOException;\n"
                        + "public class Repo {\n"
                        + "    public Repo(DataSource ds) throws SQLException { }\n"
                        + "    @Transactional\n"
                        + "    public <T> long save(Entity entity) throws IOException { return 0L; }\n"
                        + "}\n");
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        new IndexingCoordinator(new LuceneArtifactSearch(), graphStore, new IndexingManifestStore(), plugins)
                .index(projectRoot);
        return graphStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    @Test
    void methodGetsTypedPacketAndNoGenericFallback() throws IOException {
        GraphSnapshot snapshot = index();
        ArtifactStructureService structure =
                new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

        ArtifactStructure result = structure.describe(snapshot, StructureRequest.of(METHOD_ID), List.of());

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("artifact_structure.generic_fallback");
        assertThat(result.sections()).extracting(StructureSection::name)
                .containsExactly("declaration", "parameters", "modifiers", "annotations", "throws",
                        "typeParameters");
        assertThat(section(result, "modifiers").items()).extracting(StructureSectionItem::label)
                .containsExactly("public");

        StructureSection declaration = section(result, "declaration");
        assertThat(facts(declaration)).containsEntry("containingType", "com.acme.Repo")
                .containsEntry("visibility", "public")
                .containsEntry("returnType", "long")
                .containsEntry("signature", "com.acme.Repo#save(Entity)");
        assertThat(section(result, "parameters").items())
                .extracting(StructureSectionItem::label, StructureSectionItem::value)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("entity", "Entity"));
        assertThat(section(result, "annotations").items()).extracting(StructureSectionItem::label)
                .containsExactly("Transactional");
        assertThat(section(result, "throws").items()).extracting(StructureSectionItem::label)
                .containsExactly("IOException");
        assertThat(section(result, "typeParameters").items()).extracting(StructureSectionItem::label)
                .containsExactly("T");

        // No raw body leakage anywhere.
        assertThat(result.sections()).allSatisfy(s -> s.items().forEach(item -> {
            if (item.value() != null) {
                assertThat(item.value()).doesNotContain("return ").doesNotContain("{");
            }
        }));
    }

    @Test
    void constructorGetsTypedPacketWithoutReturnType() throws IOException {
        GraphSnapshot snapshot = index();
        ArtifactStructureService structure =
                new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

        ArtifactStructure result = structure.describe(snapshot, StructureRequest.of(CTOR_ID), List.of());

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("artifact_structure.generic_fallback");
        assertThat(facts(section(result, "declaration"))).doesNotContainKey("returnType");
        assertThat(facts(section(result, "declaration")))
                .containsEntry("signature", "com.acme.Repo#<init>(DataSource)");
        assertThat(section(result, "parameters").items())
                .extracting(StructureSectionItem::label, StructureSectionItem::value)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("ds", "DataSource"));
    }

    @Test
    void coreEmitsTruncationWhenParameterSectionExceedsCap() throws IOException {
        // RC-004: the provider does NOT pre-truncate; the core enforceSectionLimits caps the
        // parameters section (3 params, cap 2) and emits the bounded-response truncation + follow-up.
        ArtifactStructureService structure =
                new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

        // Index a 3-param method alongside the base fixture, then cap to 2 items per section.
        write("src/main/java/com/acme/Many.java",
                "package com.acme;\n"
                        + "public class Many {\n"
                        + "    public void m(int a, int b, int c) { }\n"
                        + "}\n");
        GraphSnapshot snapshot = index();
        String manyId = "java.method:com.acme.Many#m(int,int,int)";

        ArtifactStructure result = structure.describe(snapshot,
                StructureRequest.of(manyId).withMaxItemsPerSection(2), List.of());

        assertThat(section(result, "parameters").items()).hasSize(2);
        assertThat(result.truncation()).extracting(StructureTruncation::scope)
                .contains("section:parameters");
    }

    @Test
    void describeIsDeterministic() throws IOException {
        GraphSnapshot snapshot = index();
        ArtifactStructureService structure =
                new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

        ArtifactStructure a = structure.describe(snapshot, StructureRequest.of(METHOD_ID), List.of());
        ArtifactStructure b = structure.describe(snapshot, StructureRequest.of(METHOD_ID), List.of());

        assertThat(render(a)).isEqualTo(render(b));
    }

    private static StructureSection section(ArtifactStructure result, String name) {
        return result.sections().stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    private static java.util.Map<String, String> facts(StructureSection section) {
        java.util.Map<String, String> map = new java.util.LinkedHashMap<>();
        section.items().forEach(i -> map.put(i.label(), i.value()));
        return map;
    }

    private static String render(ArtifactStructure result) {
        StringBuilder sb = new StringBuilder();
        for (StructureSection section : result.sections()) {
            sb.append(section.name()).append('\n');
            for (StructureSectionItem item : section.items()) {
                sb.append("  ").append(item.label()).append('=').append(item.value())
                        .append('#').append(item.kind()).append('\n');
            }
        }
        return sb.toString();
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
