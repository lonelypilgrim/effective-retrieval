package io.effective.retrieval.core.runtime.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.version.VersionEvidence;
import io.effective.retrieval.core.api.version.VersionScope;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class PomVersionEvidenceCollectorTest {

    private Path fixture(String name) {
        return Path.of("src/test/resources/fixtures/pom-evidence", name).toAbsolutePath().normalize();
    }

    // The collector parses NO poms itself: it maps the tuples the Maven detector already surfaced off its
    // single DOM pass. Tests drive it through that same detect() pass to mirror the production wiring.
    private List<VersionEvidence> collect(String fixture) {
        List<MavenProjectRootDetector.PomVersionTuple> tuples =
                new MavenProjectRootDetector().detect(fixture(fixture)).pomEvidence();
        return new PomVersionEvidenceCollector().collect(tuples);
    }

    private VersionEvidence evidenceFor(String fixture, String coordinate) {
        return collect(fixture).stream()
                .filter(e -> coordinate.equals(e.coordinate()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no evidence for coordinate " + coordinate));
    }

    @Test
    void literalLocalVersionYieldsExactBuildEvidence() {
        VersionEvidence ev = evidenceFor("literal", "jakarta.persistence:jakarta.persistence-api");
        assertEquals(VersionEvidence.EvidenceSource.BUILD, ev.sourceType());
        assertEquals(Confidence.EXACT, ev.confidence());
        assertEquals("3.1.0", ev.exactVersion());
        assertNull(ev.inferredRange());
        // project scope, project-relative pom path.
        assertEquals(VersionScope.ScopeType.PROJECT, ev.scope().type());
        assertEquals(".", ev.scope().scopeKey());
        assertEquals("pom.xml", ev.sourcePath());
        assertEquals("jakarta.persistence:jakarta.persistence-api", ev.coordinate());
        assertEquals("jakarta.persistence:jakarta.persistence-api", ev.marker());
    }

    @Test
    void unresolvedPropertyYieldsInferredRangeEvidence() {
        VersionEvidence ev = evidenceFor("unresolved", "jakarta.persistence:jakarta.persistence-api");
        assertEquals(VersionEvidence.EvidenceSource.BUILD, ev.sourceType());
        assertEquals(Confidence.INFERRED, ev.confidence());
        assertNull(ev.exactVersion());
        assertEquals("${jakarta.persistence.version}", ev.inferredRange());
    }

    @Test
    void propertyResolvableFromLocalPropertiesYieldsExactVersion() {
        VersionEvidence ev = evidenceFor("resolved-property", "jakarta.persistence:jakarta.persistence-api");
        assertEquals(VersionEvidence.EvidenceSource.BUILD, ev.sourceType());
        assertEquals(Confidence.EXACT, ev.confidence());
        assertEquals("3.1.0", ev.exactVersion());
        assertNull(ev.inferredRange());
    }

    @Test
    void collectorClassifiesNothingNoBandAssigned() {
        // Core is framework-agnostic: the evidence carries NO band/frameworkHint, only generic coordinates.
        List<VersionEvidence> evidence = collect("literal");
        assertTrue(evidence.stream().allMatch(e -> e.frameworkHint() == null),
                "POM pre-pass must not classify a framework hint");
        assertTrue(evidence.stream().noneMatch(e -> e.axis().contains("jakarta")
                || e.axis().contains("javax")), "POM pre-pass must not name a framework axis");
    }

    @Test
    void noPomYieldsEmptyEvidence() {
        Path root = Path.of("src/test/resources/fixtures/pom-evidence/__missing__").toAbsolutePath();
        List<MavenProjectRootDetector.PomVersionTuple> tuples =
                new MavenProjectRootDetector().detect(root).pomEvidence();
        assertTrue(new PomVersionEvidenceCollector().collect(tuples).isEmpty());
    }

    @Test
    void collectorOperatesOnSuppliedTuplesAndParsesNoPoms() {
        // Proof the collector does NOT itself parse poms: hand it tuples for a coordinate that exists in NO
        // pom on disk. It still surfaces evidence for exactly those tuples — so it never consulted the
        // filesystem. (Production threads these from the single Maven detect() DOM pass.)
        List<MavenProjectRootDetector.PomVersionTuple> tuples = List.of(
                new MavenProjectRootDetector.PomVersionTuple("pom.xml", "com.example:synthetic", "9.9.9", null));
        List<VersionEvidence> evidence = new PomVersionEvidenceCollector().collect(tuples);
        assertEquals(1, evidence.size());
        VersionEvidence ev = evidence.get(0);
        assertEquals("com.example:synthetic", ev.coordinate());
        assertEquals("9.9.9", ev.exactVersion());
        assertEquals(Confidence.EXACT, ev.confidence());
    }
}
