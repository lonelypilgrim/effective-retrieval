package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.T;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.TYPE;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.U;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.V;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T036, contracts/impact-control.md "counts and statistics"): the count surfaces do not call the
 * default-walk predicate. {@code get_architecture} counts every {@code references_type} link, import-only ones
 * included, and {@code describe_artifact_structure} lists an import-only dependent among the incoming relations.
 */
class ArchitectureCountsReferencesTypeTest {

    @TempDir
    Path projectRoot;

    @Test
    void getArchitectureCountsImportOnlyLinks() {
        var overview = ImportOnlyWalkFixture.service(projectRoot).getArchitecture();

        assertThat(overview.linkTypes().entries()).extracting(KindCount::kind, KindCount::count).contains(tuple(TYPE, 3));
    }

    @Test
    void describeArtifactStructureListsTheImportOnlyDependent() {
        var structure = ImportOnlyWalkFixture.service(projectRoot)
                .describeStructure(new StructureRequest(T, 0, 0, 0, 0, 0, true));

        assertThat(structure.relationships()).filteredOn(r -> r.type().equals(TYPE))
                .extracting(StructureRelationship::neighborId).containsExactlyInAnyOrder(U, V);
    }
}
