package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArtifactLinkEvidenceRecordTest {
    @Test
    void formatsRelativeOneBasedLineRanges() {
        ArtifactLinkEvidenceRecord evidence = new ArtifactLinkEvidenceRecord("spring-beans:0.1.0",
                "src/main/resources/applicationContext.xml", 42, 47, EvidencePrecision.EXACT_RANGE,
                Confidence.EXACT, "bean declaration", List.of());

        assertThat(evidence.sourcePath()).isEqualTo("src/main/resources/applicationContext.xml");
        assertThat(evidence.lineRange()).isEqualTo("L42-L47");
        assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void rejectsAbsolutePathsAndMissingReducedPrecisionDiagnostics() {
        assertThatThrownBy(() -> new ArtifactLinkEvidenceRecord("java-source", "/tmp/Foo.java", 1, null,
                EvidencePrecision.EXACT_LINE, Confidence.EXACT, "class", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("project-root-relative");

        assertThatThrownBy(() -> new ArtifactLinkEvidenceRecord("template", "src/main/webapp/order.jsp", 12, null,
                EvidencePrecision.PARTIAL_LINE, Confidence.HEURISTIC, "template block", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("diagnostics");
    }
}
