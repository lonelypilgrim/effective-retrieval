package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 348 (RC-006) - a boundary record has to be findable, fetchable and self-describing, or it
 * delivers nothing.
 *
 * <p>A record that is well-formed but unfindable satisfies every other criterion in this feature.
 * That is why the summary string is asserted exactly rather than checked for non-emptiness: it is the
 * sentence that tells an agent the type is declared outside this repository and that only reference
 * evidence is held, and an agent that never reads it will treat an empty structure response as
 * "this type has no members".
 */
class ExternalBoundaryNavigabilityTest {

    @TempDir
    Path projectRoot;

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeFixture() throws Exception {
        write("src/main/java/com/acme/Holder.java",
                "package com.acme;\n"
                        + "import org.vendor.api.AccountUserApi;\n"
                        + "public class Holder {\n"
                        + "  private AccountUserApi held;\n"
                        + "}\n");
        write("src/main/java/com/acme/Impl.java",
                "package com.acme;\n"
                        + "import org.vendor.api.AccountUserApi;\n"
                        + "public class Impl implements AccountUserApi {\n"
                        + "  public String run() { return \"x\"; }\n"
                        + "}\n");
    }

    private RetrievalService index() throws Exception {
        List<RetrievalPlugin> plugins = List.of(new JavaSourceRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        service.loadStoredIndex(projectRoot);
        return service;
    }

    private static final String BOUNDARY = "external.java.type:org.vendor.api.AccountUserApi";

    @Test
    void theRecordIsFetchableByItsIdAndSaysWhatItIs() throws Exception {
        writeFixture();
        RetrievalService service = index();

        assertThat(service.getArtifact(BOUNDARY)).isPresent().get().satisfies(record -> {
            assertThat(record.name()).isEqualTo("AccountUserApi");
            assertThat(record.qualifiedName()).isEqualTo("org.vendor.api.AccountUserApi");
            assertThat(record.summary()).isEqualTo(
                    "Type declared outside this repository. Effective Retrieval holds reference "
                            + "evidence only: no members, no source, and no claim about the external "
                            + "declaration.");
        });
    }

    @Test
    void theRecordIsFoundBySearchingTheSimpleNameAndAgainByTheFullyQualifiedName() throws Exception {
        writeFixture();
        RetrievalService service = index();

        List<RankedResult> bySimple = service.searchArtifacts("AccountUserApi", null, null,
                RetrievalControls.defaults());
        List<RankedResult> byFqn = service.searchArtifacts("org.vendor.api.AccountUserApi", null, null,
                RetrievalControls.defaults());

        assertThat(bySimple).extracting(RankedResult::artifactId).contains(BOUNDARY);
        assertThat(byFqn).extracting(RankedResult::artifactId).contains(BOUNDARY);
    }

    @Test
    void aKindFilteredSearchReturnsOnlyBoundaryRecords() throws Exception {
        writeFixture();
        RetrievalService service = index();

        assertThat(service.searchArtifacts("AccountUserApi", "external.java.type", null,
                RetrievalControls.defaults()))
                .isNotEmpty()
                .extracting(RankedResult::artifactId)
                .containsExactly(BOUNDARY);
    }

    @Test
    void describingTheRecordsStructureReportsItsRelationshipsAndClaimsNoMembers() throws Exception {
        writeFixture();
        RetrievalService service = index();

        var structure = service.describeStructure(new StructureRequest(BOUNDARY,
                StructureRequest.DEFAULT_MAX_SECTIONS, StructureRequest.DEFAULT_MAX_ITEMS_PER_SECTION,
                StructureRequest.DEFAULT_MAX_OUTGOING_LINKS, StructureRequest.DEFAULT_MAX_INCOMING_LINKS,
                StructureRequest.DEFAULT_MAX_RESPONSE_SIZE, true));

        assertThat(structure.artifact().id()).isEqualTo(BOUNDARY);
        assertThat(structure.artifact().kind()).isEqualTo("external.java.type");
        // No member sections: the record asserts a reference, never a declaration. Without an
        // explicit opt-out the generic renderer would project the artifact's field map into a
        // section titled "Fields" and show `architecturalRole` as a declared member of an external
        // interface, which is a structural claim and a false one.
        assertThat(structure.sections()).isEmpty();
        assertThat(structure.relationships()).extracting(StructureRelationship::type)
                .contains("implements", "exits_repository");
    }

    @Test
    void describingAnInTreeTypeWithABoundarySupertypeStillWorks() throws Exception {
        writeFixture();
        RetrievalService service = index();

        var structure = service.describeStructure(new StructureRequest("java.class:com.acme.Impl",
                StructureRequest.DEFAULT_MAX_SECTIONS, StructureRequest.DEFAULT_MAX_ITEMS_PER_SECTION,
                StructureRequest.DEFAULT_MAX_OUTGOING_LINKS, StructureRequest.DEFAULT_MAX_INCOMING_LINKS,
                StructureRequest.DEFAULT_MAX_RESPONSE_SIZE, true));

        assertThat(structure.relationships()).extracting(StructureRelationship::neighborId)
                .contains(BOUNDARY);
    }
}
