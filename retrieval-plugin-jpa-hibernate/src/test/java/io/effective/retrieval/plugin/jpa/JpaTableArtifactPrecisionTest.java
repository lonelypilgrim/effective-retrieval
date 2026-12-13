package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 338: the materialized {@code db.table} borrows its line pair from the SOURCE entity. Whether
 * a range exists is therefore a fact about that entity, and the two cases are textually identical once
 * copied — a null pair and a real range both arrive as two {@code Integer}s.
 *
 * <p>Before the split, this site declared {@code EXACT_RANGE} unconditionally, so an entity that never
 * yielded a range still produced a table whose evidence asserted an exact one. These cells pin the
 * member on each provenance branch and, on the unlocated branch, pin the emitted pair as well: the
 * split must not move a served span (SC-010/RC-002), only what the evidence claims about it.
 */
class JpaTableArtifactPrecisionTest {

    @Test
    void entityWithBothEndpointsYieldsAnExactRangeTableEvidence() {
        Artifact table = JpaTableArtifactFactory.tableArtifactFromEntity(entity(10, 14));

        Evidence evidence = table.evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
        assertThat(evidence.lineStart()).isEqualTo(10);
        assertThat(evidence.lineEnd()).isEqualTo(14);
    }

    @Test
    void entityWithNoLocatedRangeYieldsFileLevelAndKeepsTheEmittedNullPair() {
        Artifact table = JpaTableArtifactFactory.tableArtifactFromEntity(entity(null, null));

        Evidence evidence = table.evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        // The pair is passed through untouched: pre-338 this site emitted (null, null) here too, and
        // the only difference the split makes is that the evidence no longer calls it an exact range.
        assertThat(evidence.lineStart()).isNull();
        assertThat(evidence.lineEnd()).isNull();
    }

    @Test
    void entityWithOnlyOneEndpointIsNotARangeAndKeepsTheHalfPairItWasGiven() {
        Artifact table = JpaTableArtifactFactory.tableArtifactFromEntity(entity(10, null));

        Evidence evidence = table.evidence().getFirst();
        // One endpoint bounds nothing: an EXACT_RANGE claim needs both, and a consumer reading
        // (10, null) as a range would be reading a bound the entity never established.
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(evidence.lineStart()).isEqualTo(10);
        assertThat(evidence.lineEnd()).isNull();
    }

    private static Artifact entity(Integer lineStart, Integer lineEnd) {
        DatabaseTableIdentity identity = DatabaseTableIdentity.unqualified("patient", "jpa.table");
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("tableId", ArtifactIds.databaseTable(identity));
        fields.put("qualifierSource", "jpa.table");
        fields.put("table", "patient");
        fields.put("tableConfidence", "EXACT");
        // An Artifact may never carry an empty evidence list, so the reachable "no located range" case
        // is an entity whose evidence exists but carries no line — not a missing evidence list.
        Evidence entityEvidence = new Evidence("jpa-hibernate", "src/main/java/com/acme/Patient.java",
                lineStart, lineEnd, "", "@Entity", Confidence.EXACT);
        return new Artifact("jpa.entity:com.acme.Patient", "jpa.entity", "root", "Patient",
                "com.acme.Patient", "JPA entity Patient", "Patient",
                "src/main/java/com/acme/Patient.java", fields, "jpa-hibernate", "artifacts-1",
                List.of(entityEvidence));
    }
}
