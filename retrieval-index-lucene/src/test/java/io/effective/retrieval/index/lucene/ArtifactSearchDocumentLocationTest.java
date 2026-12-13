package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RangePrecision;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

/**
 * Feature 127 (T007): {@link ArtifactSearchDocument#fromArtifact} stores the 5 new coordinate fields
 * ({@code pathRelative}, {@code startLine}, {@code endLine}, {@code rangePrecision},
 * {@code coordinateSource}) for ARTIFACT_RANGE and FILE_ONLY artifacts. Round-trip assertions:
 * {@code fromStoredFields} preserves them.
 */
class ArtifactSearchDocumentLocationTest {

    // ====== ARTIFACT_RANGE artifact ======

    @Test
    void fromArtifactStoresFiveCoordinateFieldsForRangeEvidence() {
        // arrange: artifact with range evidence (lineEnd > lineStart)
        Evidence ev = new Evidence("prod-1", "src/main/ServiceImpl.java", 128, 157,
                "snippet", "reason", Confidence.EXACT);
        Artifact artifact = new Artifact("java.method:com.example.ServiceImpl#save()", "java.method", "api",
                "save", "com.example.ServiceImpl#save()", "summary", "searchable",
                "src/main/ServiceImpl.java", Map.of(), "prod-1", "gen-1", List.of(ev));

        // act
        Document doc = ArtifactSearchDocument.fromArtifact(artifact);

        // assert: all 5 coordinate fields present with exact values
        assertThat(doc.get(LuceneIndexSchema.PATH_RELATIVE)).isEqualTo("src/main/ServiceImpl.java");
        assertThat(doc.get(LuceneIndexSchema.START_LINE)).isEqualTo("128");
        assertThat(doc.get(LuceneIndexSchema.END_LINE)).isEqualTo("157");
        assertThat(doc.get(LuceneIndexSchema.RANGE_PRECISION)).isEqualTo(RangePrecision.ARTIFACT_RANGE.name());
        assertThat(doc.get(LuceneIndexSchema.COORDINATE_SOURCE)).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE.name());
    }

    @Test
    void fromStoredFieldsRoundTripPreservesCoordinatesForRange() {
        // arrange: build a document, save it, reconstruct via fromStoredFields
        Evidence ev = new Evidence("prod-1", "src/main/ServiceImpl.java", 128, 157,
                "snippet", "reason", Confidence.EXACT);
        Artifact artifact = new Artifact("java.method:com.example.ServiceImpl#save()", "java.method", "api",
                "save", "com.example.ServiceImpl#save()", "summary", "searchable",
                "src/main/ServiceImpl.java", Map.of(), "prod-1", "gen-1", List.of(ev));
        Document original = ArtifactSearchDocument.fromArtifact(artifact);

        // act: round-trip via fromStoredFields
        Document roundTrip = ArtifactSearchDocument.fromStoredFields(original);

        // assert: all 5 coordinate fields preserved after round-trip
        assertThat(roundTrip.get(LuceneIndexSchema.PATH_RELATIVE)).isEqualTo("src/main/ServiceImpl.java");
        assertThat(roundTrip.get(LuceneIndexSchema.START_LINE)).isEqualTo("128");
        assertThat(roundTrip.get(LuceneIndexSchema.END_LINE)).isEqualTo("157");
        assertThat(roundTrip.get(LuceneIndexSchema.RANGE_PRECISION)).isEqualTo(RangePrecision.ARTIFACT_RANGE.name());
        assertThat(roundTrip.get(LuceneIndexSchema.COORDINATE_SOURCE))
                .isEqualTo(CoordinateSource.PRIMARY_EVIDENCE.name());
    }

    // ====== FILE_ONLY artifact ======

    @Test
    void fromArtifactStoresFileOnlyCoordinatesWithNullLines() {
        // arrange: artifact with evidence path but no lines (FILE_ONLY)
        Evidence ev = new Evidence("prod-2", "config/application.properties", null, null,
                "snippet", "reason", Confidence.HEURISTIC);
        Artifact artifact = new Artifact("config.property:app.server.port", "config.property", "root",
                "app.server.port", "app.server.port", "summary", "searchable",
                "config/application.properties", Map.of(), "prod-2", "gen-1", List.of(ev));

        // act
        Document doc = ArtifactSearchDocument.fromArtifact(artifact);

        // assert: path present; line fields absent (stored as empty string → null on get)
        assertThat(doc.get(LuceneIndexSchema.PATH_RELATIVE)).isEqualTo("config/application.properties");
        assertThat(doc.get(LuceneIndexSchema.RANGE_PRECISION)).isEqualTo(RangePrecision.FILE_ONLY.name());
        assertThat(doc.get(LuceneIndexSchema.COORDINATE_SOURCE))
                .isEqualTo(CoordinateSource.PRIMARY_EVIDENCE.name());
        // Line fields: stored as "" when null; doc.get returns null for missing and "" for empty stored field
        // The key is that startLine/endLine are absent-or-empty — they must not contain a number
        String startLine = doc.get(LuceneIndexSchema.START_LINE);
        String endLine = doc.get(LuceneIndexSchema.END_LINE);
        assertThat(startLine == null || startLine.isEmpty())
                .as("START_LINE should be empty/absent for FILE_ONLY")
                .isTrue();
        assertThat(endLine == null || endLine.isEmpty())
                .as("END_LINE should be empty/absent for FILE_ONLY")
                .isTrue();
    }

    @Test
    void fromStoredFieldsRoundTripPreservesFileOnly() {
        // arrange
        Evidence ev = new Evidence("prod-2", "config/application.properties", null, null,
                "snippet", "reason", Confidence.HEURISTIC);
        Artifact artifact = new Artifact("config.property:app.server.port", "config.property", "root",
                "app.server.port", "app.server.port", "summary", "searchable",
                "config/application.properties", Map.of(), "prod-2", "gen-1", List.of(ev));
        Document original = ArtifactSearchDocument.fromArtifact(artifact);

        // act
        Document roundTrip = ArtifactSearchDocument.fromStoredFields(original);

        // assert
        assertThat(roundTrip.get(LuceneIndexSchema.PATH_RELATIVE)).isEqualTo("config/application.properties");
        assertThat(roundTrip.get(LuceneIndexSchema.RANGE_PRECISION)).isEqualTo(RangePrecision.FILE_ONLY.name());
        assertThat(roundTrip.get(LuceneIndexSchema.COORDINATE_SOURCE))
                .isEqualTo(CoordinateSource.PRIMARY_EVIDENCE.name());
    }

    // ====== toArtifact() round-trip: START_LINE / END_LINE → Evidence.lineStart / lineEnd ======

    /**
     * Feature 149 C-2 (toArtifact contract): when a Lucene document carries numeric START_LINE and
     * END_LINE (stored by fromArtifact via Feature 127), toArtifact() MUST populate the reconstructed
     * Evidence with matching lineStart and lineEnd — NOT null.  This is the critical fix for the
     * real-data whole-file fallback: real plugins store a bare path in SOURCE_LOCATION and lines in
     * separate START_LINE/END_LINE fields; the :L-suffix workaround was WRONG.
     *
     * <p>This test FAILS before the toArtifact fix and PASSES after.
     */
    @Test
    void toArtifactRoundTripsLineStartAndLineEndFromStoredFields() {
        // arrange: a line-anchored artifact (as any real java-source plugin would emit)
        Evidence ev = new Evidence("java-source", "src/main/java/com/example/OrderService.java",
                42, 95, "OrderService", "extracted from source", Confidence.EXACT);
        Artifact original = new Artifact(
                "java.class:com.example.OrderService", "java.class", "core",
                "OrderService", "com.example.OrderService", "summary", "OrderService searchable",
                // Real plugins store a BARE path in sourceLocation — NOT ":L42-L95"
                "src/main/java/com/example/OrderService.java",
                Map.of(), "java-source", "gen-toartifact-1", List.of(ev));

        // act: full index → getById round-trip through real LuceneArtifactSearch
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(original), "gen-toartifact-1");
        Optional<Artifact> retrieved = search.getById("java.class:com.example.OrderService");

        // assert: artifact is present and evidence carries the preserved line range
        assertThat(retrieved).isPresent();
        Evidence reconstructed = retrieved.get().evidence().getFirst();

        assertThat(reconstructed.lineStart())
                .as("toArtifact() MUST populate lineStart from START_LINE stored field (was always null)")
                .isEqualTo(42);
        assertThat(reconstructed.lineEnd())
                .as("toArtifact() MUST populate lineEnd from END_LINE stored field (was always null)")
                .isEqualTo(95);
        // sourcePath must come from PATH_RELATIVE (the bare, usable path) not SOURCE_LOCATION
        assertThat(reconstructed.sourcePath())
                .as("sourcePath must be the bare relative path, not the raw SOURCE_LOCATION")
                .isEqualTo("src/main/java/com/example/OrderService.java");
    }

    /**
     * Feature 149 C-2 (toArtifact contract — path-only case): when START_LINE/END_LINE are absent
     * (empty string stored by fromArtifact for a FILE_ONLY artifact), toArtifact() MUST yield
     * null lineStart and null lineEnd in the reconstructed Evidence — NOT an exception or zero.
     */
    @Test
    void toArtifactYieldsNullLinesForPathOnlyArtifact() {
        // arrange: file-only evidence (no lines)
        Evidence ev = new Evidence("config-source", "config/application.properties",
                null, null, "app config", "extracted", Confidence.HEURISTIC);
        Artifact original = new Artifact(
                "config.property:server.port", "config.property", "root",
                "server.port", "server.port", "summary", "server port",
                "config/application.properties",
                Map.of(), "config-source", "gen-toartifact-2", List.of(ev));

        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(original), "gen-toartifact-2");
        Optional<Artifact> retrieved = search.getById("config.property:server.port");

        assertThat(retrieved).isPresent();
        Evidence reconstructed = retrieved.get().evidence().getFirst();

        assertThat(reconstructed.lineStart())
                .as("lineStart must be null for a path-only (FILE_ONLY) artifact")
                .isNull();
        assertThat(reconstructed.lineEnd())
                .as("lineEnd must be null for a path-only (FILE_ONLY) artifact")
                .isNull();
        assertThat(reconstructed.sourcePath())
                .as("sourcePath must be the bare path")
                .isEqualTo("config/application.properties");
    }

    // ====== DECLARATION_LINE artifact ======

    @Test
    void fromArtifactStoresDeclarationLineCoordinates() {
        // arrange: evidence has single line (lineEnd == lineStart)
        Evidence ev = new Evidence("prod-3", "api/PatientService.java", 42, 42,
                "snippet", "reason", Confidence.EXACT);
        Artifact artifact = new Artifact("java.class:com.example.PatientService", "java.class", "api",
                "PatientService", "com.example.PatientService", "summary", "searchable",
                "api/PatientService.java", Map.of(), "prod-3", "gen-1", List.of(ev));

        // act
        Document doc = ArtifactSearchDocument.fromArtifact(artifact);

        // assert: exact line values
        assertThat(doc.get(LuceneIndexSchema.PATH_RELATIVE)).isEqualTo("api/PatientService.java");
        assertThat(doc.get(LuceneIndexSchema.START_LINE)).isEqualTo("42");
        assertThat(doc.get(LuceneIndexSchema.END_LINE)).isEqualTo("42");
        assertThat(doc.get(LuceneIndexSchema.RANGE_PRECISION)).isEqualTo(RangePrecision.DECLARATION_LINE.name());
        assertThat(doc.get(LuceneIndexSchema.COORDINATE_SOURCE))
                .isEqualTo(CoordinateSource.PRIMARY_EVIDENCE.name());
    }
}
