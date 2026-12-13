package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 282 (G1/T006e, FR-010) — proves the new {@code config.property.value} structural attribute
 * resolves end-to-end (not just declared), mirroring the existing {@code key}-leaf pattern at
 * {@link StructuralSearchEnvelopeTest#orderingFallsBackToNameThenIdForConfigPropertyLackingQualifiedName()}.
 * Also proves redaction reaches the structural index: a {@code value} search for the raw secret
 * substring of a redacted property must return nothing.
 */
class PropertyValueStructuralSearchTest {

    @TempDir
    Path projectRoot;

    @Test
    void valueLeafResolvesToTheScrubbedPropertyAndRedactedValuesAreUnsearchable() throws IOException {
        StructuralSearchFixture.write(projectRoot, "src/main/resources/app.properties",
                "db.url=jdbc:mariadb://h/ocjutest\ndb.password=hunter2\n");
        RetrievalService service = StructuralSearchFixture.indexAndServe(projectRoot);

        // The scrubbed (non-redacted) value resolves via the "value" structural attribute.
        AgentNavigationResponse<RankedResult> jdbcSearch = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("value", "*jdbc*")))));
        assertThat(jdbcSearch.data()).extracting(RankedResult::artifactId)
                .contains("config.property:db.url");

        // A redacted value never resolves to its raw secret — redaction reaches the structural index.
        AgentNavigationResponse<RankedResult> secretSearch = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("value", "*hunter2*")))));
        assertThat(secretSearch.data()).extracting(RankedResult::artifactId)
                .doesNotContain("config.property:db.password");
        assertThat(secretSearch.data()).isEmpty();
    }
}
