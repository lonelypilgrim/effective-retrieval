package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 290 (T006/AC-002/AC-009/AC-010b) — end-to-end proof that the {@code role} structural
 * attribute (declared in {@code PropertiesRetrievalPlugin}, T011) resolves through the real
 * index→validate→compile→rank pipeline (mirrors {@link PropertyValueStructuralSearchTest}), pinning
 * all THREE buckets AND the SQL-under-{@code GUI_*} rescue (the A/B {@code sql-query-properties} fix)
 * end-to-end. Also proves {@code role} is a structural-index-ONLY dimension: {@code get_artifact}
 * (index → {@code toArtifact}) must NOT surface it (FR-010) — an accidental restore-allowlist
 * addition would false-green this without the explicit assertion below.
 */
class RoleStructuralSearchTest {

    @TempDir
    Path projectRoot;

    @Test
    void roleFilterPartitionsSqlMessageBundleAndRuntimeConfigBucketsIncludingTheGuiRescue()
            throws IOException {
        StructuralSearchFixture.write(projectRoot, "src/main/resources/workplace.properties",
                "C_READ_RESOURCES=SELECT id FROM CMS_RESOURCES\n"
                        + "GUI_SQLCONSOLE_TITLE_0=SQL Console\n"
                        + "GUI_SQLCONSOLE_QUERY_0=SELECT id FROM CMS_RESOURCES\n");
        StructuralSearchFixture.write(projectRoot, "src/main/resources/app.properties",
                "db.url=jdbc:mariadb://h/db\n");
        RetrievalService service = StructuralSearchFixture.indexAndServe(projectRoot);

        AgentNavigationResponse<RankedResult> sqlBucket = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("role", "sql-statement")))));
        assertThat(sqlBucket.data()).extracting(RankedResult::artifactId)
                .as("both C_READ_RESOURCES and the SQL-under-GUI_* rescue must resolve via role=sql-statement")
                .contains("config.property:C_READ_RESOURCES", "config.property:GUI_SQLCONSOLE_QUERY_0")
                .doesNotContain("config.property:GUI_SQLCONSOLE_TITLE_0", "config.property:db.url");

        AgentNavigationResponse<RankedResult> messageBucket = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("role", "message-bundle")))));
        assertThat(messageBucket.data()).extracting(RankedResult::artifactId)
                .as("the GUI_* title message property resolves via role=message-bundle, excluding the SQL ones")
                .contains("config.property:GUI_SQLCONSOLE_TITLE_0")
                .doesNotContain("config.property:C_READ_RESOURCES", "config.property:GUI_SQLCONSOLE_QUERY_0");

        AgentNavigationResponse<RankedResult> runtimeBucket = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("role", "runtime-config")))));
        assertThat(runtimeBucket.data()).extracting(RankedResult::artifactId)
                .as("the dotted runtime key resolves via role=runtime-config")
                .contains("config.property:db.url");
    }

    @Test
    void getArtifactRoundTripDoesNotSurfaceTheRoleField() throws IOException {
        // AC-010(b): role is a structural-index-only dimension (FR-010) — the get_artifact restore
        // path (index -> toArtifact) must NOT include it, even though the value classifies non-default.
        StructuralSearchFixture.write(projectRoot, "src/main/resources/app.properties",
                "db.query=SELECT id FROM CMS_RESOURCES\n");
        RetrievalService service = StructuralSearchFixture.indexAndServe(projectRoot);

        Optional<Artifact> restored = service.getArtifact("config.property:db.query");

        assertThat(restored).isPresent();
        assertThat(restored.get().fields())
                .as("role must not be restored by get_artifact — it is structural-index-only")
                .doesNotContainKey("role");
    }
}
