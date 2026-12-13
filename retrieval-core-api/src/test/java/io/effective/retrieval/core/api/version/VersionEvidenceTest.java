package io.effective.retrieval.core.api.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.effective.retrieval.core.api.model.Confidence;
import org.junit.jupiter.api.Test;

class VersionEvidenceTest {

    private VersionScope projectScope() {
        return new VersionScope(VersionScope.ScopeType.PROJECT, ".");
    }

    @Test
    void axisDefaultsToRuntimeWhenNull() {
        VersionEvidence evidence = new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE,
                null, null, null, null, null, "jakarta.persistence.Entity",
                "src/main/java/A.java", projectScope(), Confidence.INFERRED);
        assertEquals("runtime", evidence.axis());
    }

    @Test
    void axisRetainedWhenProvided() {
        VersionEvidence evidence = new VersionEvidence(VersionEvidence.EvidenceSource.BUILD,
                null, "persistence-api", "g:a", "1.0", null, "g:a",
                "pom.xml", projectScope(), Confidence.EXACT);
        assertEquals("persistence-api", evidence.axis());
    }

    @Test
    void optionalFieldsTolerateNull() {
        VersionEvidence evidence = new VersionEvidence(VersionEvidence.EvidenceSource.BUILD,
                null, "runtime", null, null, null, "marker",
                "pom.xml", projectScope(), Confidence.INFERRED);
        assertNull(evidence.frameworkHint());
        assertNull(evidence.coordinate());
        assertNull(evidence.exactVersion());
        assertNull(evidence.inferredRange());
    }

    @Test
    void requiredFieldsRetained() {
        VersionEvidence evidence = new VersionEvidence(VersionEvidence.EvidenceSource.XML,
                "hint", "runtime", "g:a", "2.0", "[2.0,)", "marker-str",
                "src/main/resources/persistence.xml", projectScope(), Confidence.EXACT);
        assertEquals(VersionEvidence.EvidenceSource.XML, evidence.sourceType());
        assertEquals("marker-str", evidence.marker());
        assertEquals("src/main/resources/persistence.xml", evidence.sourcePath());
        assertEquals(projectScope(), evidence.scope());
        assertEquals(Confidence.EXACT, evidence.confidence());
        assertEquals("g:a", evidence.coordinate());
        assertEquals("2.0", evidence.exactVersion());
        assertEquals("[2.0,)", evidence.inferredRange());
        assertEquals("hint", evidence.frameworkHint());
    }

    @Test
    void rejectsNullSourceType() {
        assertThrows(IllegalArgumentException.class,
                () -> new VersionEvidence(null, null, null, null, null, null, "m", "p",
                        projectScope(), Confidence.INFERRED));
    }

    @Test
    void rejectsBlankMarker() {
        assertThrows(IllegalArgumentException.class,
                () -> new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, null, null, null, null,
                        "  ", "p", projectScope(), Confidence.INFERRED));
    }

    @Test
    void rejectsBlankSourcePath() {
        assertThrows(IllegalArgumentException.class,
                () -> new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, null, null, null, null,
                        "m", "", projectScope(), Confidence.INFERRED));
    }

    @Test
    void rejectsNullScope() {
        assertThrows(IllegalArgumentException.class,
                () -> new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, null, null, null, null,
                        "m", "p", null, Confidence.INFERRED));
    }

    @Test
    void rejectsNullConfidence() {
        assertThrows(IllegalArgumentException.class,
                () -> new VersionEvidence(VersionEvidence.EvidenceSource.SOURCE, null, null, null, null, null,
                        "m", "p", projectScope(), null));
    }
}
