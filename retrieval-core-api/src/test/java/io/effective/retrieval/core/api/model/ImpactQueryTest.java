package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ImpactQueryTest {
    @Test
    void defaultsNullControlsAndPreservesCursor() {
        ImpactQuery query = new ImpactQuery("db.table:orders", null, "Mw==");

        assertThat(query.artifactId()).isEqualTo("db.table:orders");
        assertThat(query.controls()).isEqualTo(RetrievalControls.defaults());
        assertThat(query.cursor()).isEqualTo("Mw==");
    }

    @Test
    void preservesExplicitControlsForImpactBounds() {
        RetrievalControls controls = new RetrievalControls(0.25, 7, 4096, 4, 3, 50,
                true, Set.of("reads"), Set.of("java.class"));

        ImpactQuery query = new ImpactQuery("db.table:orders", controls, null);

        assertThat(query.controls()).isEqualTo(controls);
        assertThat(query.controls().maxResults()).isEqualTo(7);
        assertThat(query.controls().maxDepth()).isEqualTo(3);
        assertThat(query.cursor()).isNull();
    }

    @Test
    void allowsMissingArtifactIdSoServiceCanReturnStructuredDiagnostic() {
        ImpactQuery nullArtifact = new ImpactQuery(null, null, null);
        ImpactQuery blankArtifact = new ImpactQuery("   ", null, null);

        assertThat(nullArtifact.artifactId()).isNull();
        assertThat(blankArtifact.artifactId()).isEqualTo("");
        assertThat(nullArtifact.controls()).isEqualTo(RetrievalControls.defaults());
        assertThat(blankArtifact.controls()).isEqualTo(RetrievalControls.defaults());
    }
}
