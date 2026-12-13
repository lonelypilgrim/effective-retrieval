package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.RangePrecision;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Feature 338 (FR-008, US2, SC-003, SC-004, SC-013) — producer-declared precision across the Lucene
 * boundary.
 *
 * <p>This is the boundary the feature turns on. {@code toArtifact} does not deserialize the
 * producer's {@link Evidence}; it <em>reconstructs</em> one from stored fields, with a hardcoded
 * reason. A precision declared at extraction time is therefore destroyed here unless a stored field
 * carries it — so wiring producers and renderers without this codec would ship a field that is null
 * on the dominant served path, behind a green build.
 *
 * <p>The stored field is deliberately <strong>not</strong> {@code rangePrecision}. That one holds
 * feature 127's <em>derived</em> {@code RangePrecision}, computed from line occupancy; reading it
 * back and calling it producer-declared would make every cell here vacuous — it would pass with no
 * producer having declared anything at all.
 */
class EvidencePrecisionRoundTripTest {

    private static Artifact artifactWith(Evidence evidence) {
        return new Artifact("java.method:com.example.Service#save()", "java.method", "api",
                "save", "com.example.Service#save()", "summary", "searchable",
                "src/main/Service.java", Map.of(), "prod-1", "gen-1", List.of(evidence));
    }

    private static Evidence evidenceWith(EvidencePrecision precision) {
        return new Evidence("prod-1", "src/main/Service.java", 128, 157,
                "snippet", "reason", Confidence.EXACT, precision);
    }

    @ParameterizedTest
    @EnumSource(EvidencePrecision.class)
    @DisplayName("every member survives fromArtifact -> toArtifact (SC-003)")
    void everyMemberSurvivesTheIndexToServeRoundTrip(EvidencePrecision member) {
        Document document = ArtifactSearchDocument.fromArtifact(artifactWith(evidenceWith(member)));

        Artifact served = ArtifactSearchDocument.toArtifact(document);

        assertThat(served.evidence().getFirst().precision())
                .as("member %s must survive the reconstruction at toArtifact", member)
                .isEqualTo(member);
    }

    @ParameterizedTest
    @EnumSource(EvidencePrecision.class)
    @DisplayName("every member survives the save->load copy route too (TQ-008 / SC-013)")
    void everyMemberSurvivesTheSaveLoadCopyRoute(EvidencePrecision member) {
        Document indexed = ArtifactSearchDocument.fromArtifact(artifactWith(evidenceWith(member)));

        // fromStoredFields copies an EXPLICIT field list. A field written only in fromArtifact
        // survives indexing and vanishes on save, which no other cell in this class would notice.
        Document copied = ArtifactSearchDocument.fromStoredFields(indexed);
        Artifact served = ArtifactSearchDocument.toArtifact(copied);

        assertThat(served.evidence().getFirst().precision())
                .as("member %s must survive LuceneArtifactSearch.save's copy path", member)
                .isEqualTo(member);
    }

    @Test
    @DisplayName("an unstated precision round-trips as unstated, not as a default member")
    void unstatedRoundTripsAsUnstated() {
        Evidence unstated = new Evidence("prod-1", "src/main/Service.java", 128, 157,
                "snippet", "reason", Confidence.EXACT);
        Document document = ArtifactSearchDocument.fromArtifact(artifactWith(unstated));

        Artifact served = ArtifactSearchDocument.toArtifact(document);

        assertThat(served.evidence().getFirst().precision())
                .as("absence must survive as absence; a default member here would be a claim "
                        + "no producer made")
                .isNull();
    }

    @Test
    @DisplayName("a document with no stored precision field reconstructs as unstated (SC-004)")
    void documentWrittenBeforeThisFeatureReconstructsAsUnstated() {
        Document document = ArtifactSearchDocument.fromArtifact(artifactWith(evidenceWith(
                EvidencePrecision.EXACT_RANGE)));
        // Exactly what an index written by pre-338 code looks like on disk: every other field
        // present, this one absent.
        document.removeFields(LuceneIndexSchema.EVIDENCE_PRECISION);

        Artifact served = ArtifactSearchDocument.toArtifact(document);

        assertThat(served.evidence().getFirst().precision())
                .as("an older index states nothing; it must not be given a member, and it must not "
                        + "have one derived from the stored line fields")
                .isNull();
    }

    @Test
    @DisplayName("the stored field is distinct from feature 127's derived rangePrecision")
    void theStoredFieldIsNotTheDerivedOne() {
        Document document = ArtifactSearchDocument.fromArtifact(artifactWith(evidenceWith(
                EvidencePrecision.FILE_LEVEL)));

        // The evidence has a full 128..157 range, so 127 derives ARTIFACT_RANGE while the producer
        // declares FILE_LEVEL. The two vocabularies MAY disagree, and this cell is what proves the
        // round-trip is reading the declared one rather than the derived one.
        assertThat(document.get(LuceneIndexSchema.EVIDENCE_PRECISION))
                .isEqualTo(EvidencePrecision.FILE_LEVEL.name());
        assertThat(document.get(LuceneIndexSchema.RANGE_PRECISION))
                .isEqualTo(RangePrecision.ARTIFACT_RANGE.name());
    }

    @Test
    @DisplayName("Artifact forbids empty evidence, which is why the write reads getFirst() unguarded")
    void artifactForbidsEmptyEvidence() {
        // The write path takes the primary item without a null/empty check. That is only safe
        // because of this invariant, so the invariant is asserted rather than assumed — if it were
        // ever relaxed, the unguarded getFirst() becomes a crash on the index path.
        assertThatThrownBy(() -> new Artifact("java.method:com.example.Service#save()", "java.method",
                "api", "save", "com.example.Service#save()", "summary", "searchable",
                "src/main/Service.java", Map.of(), "prod-1", "gen-1", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("evidence");
    }
}
