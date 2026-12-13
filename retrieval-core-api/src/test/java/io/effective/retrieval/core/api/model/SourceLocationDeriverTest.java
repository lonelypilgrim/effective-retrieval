package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 127 (T005): {@link SourceLocationDeriver#derive(Artifact)} — the full precision-tier matrix
 * (D2). One assertion per tier with EXACT lines, EXACT enum values, exact path, and exact key-absence
 * for null-line cases. MUST fail before T006 implements the deriver.
 */
class SourceLocationDeriverTest {

    // ====== Tier 1: evidence path + lineStart + lineEnd, lineEnd > lineStart → ARTIFACT_RANGE / PRIMARY_EVIDENCE ======

    @Test
    void tier1_evidencePathWithRange_yieldsArtifactRange() {
        // arrange: evidence with real range
        Artifact artifact = artifactWithEvidence("test-producer",
                "src/main/PatientServiceImpl.java", 128, 157, "summary-1");

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: exact values
        assertThat(loc.path()).isEqualTo("src/main/PatientServiceImpl.java");
        assertThat(loc.startLine()).isEqualTo(128);
        assertThat(loc.endLine()).isEqualTo(157);
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.ARTIFACT_RANGE);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
    }

    // ====== Tier 2a: evidence path + single line (lineEnd == lineStart) → DECLARATION_LINE / PRIMARY_EVIDENCE ======

    @Test
    void tier2a_evidencePathSingleLineEndEqualsStart_yieldsDeclarationLine() {
        // arrange: lineStart==lineEnd (e.g., 42==42)
        Artifact artifact = artifactWithEvidence("test-producer", "api/PatientService.java", 42, 42, "s");

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: DECLARATION_LINE, start==end==42
        assertThat(loc.startLine()).isEqualTo(42);
        assertThat(loc.endLine()).isEqualTo(42);
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.DECLARATION_LINE);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
        assertThat(loc.path()).isEqualTo("api/PatientService.java");
    }

    @Test
    void tier2b_evidencePathLineStart1LineEnd1_yieldsDeclarationLineNotArtifactRange() {
        // b2 guard: lineStart=1, lineEnd=1 must yield DECLARATION_LINE, NOT ARTIFACT_RANGE
        // This guards against the bug of using >= instead of >
        Artifact artifact = artifactWithEvidence("test-producer", "Foo.java", 1, 1, "s");

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: must be DECLARATION_LINE — this would be ARTIFACT_RANGE if deriver uses >=
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.DECLARATION_LINE);
        assertThat(loc.startLine()).isEqualTo(1);
        assertThat(loc.endLine()).isEqualTo(1);
    }

    @Test
    void tier2c_evidencePathLineEndNull_yieldsDeclarationLine() {
        // b3: lineEnd==null → DECLARATION_LINE (startLine is the single line)
        Artifact artifact = artifactWithEvidence("test-producer", "Bar.java", 15, null, "s");

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: DECLARATION_LINE, start==end==15
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.DECLARATION_LINE);
        assertThat(loc.startLine()).isEqualTo(15);
        assertThat(loc.endLine()).isEqualTo(15);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
    }

    // ====== Tier 3: evidence path, no usable line → FILE_ONLY / PRIMARY_EVIDENCE ======

    @Test
    void tier3_evidencePathNoLines_yieldsFileOnlyPrimaryEvidence() {
        // arrange: evidence with path but null lineStart and null lineEnd
        Artifact artifact = artifactWithEvidence("test-producer", "config/app.properties", null, null, "s");

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: FILE_ONLY, PRIMARY_EVIDENCE, no lines
        assertThat(loc.path()).isEqualTo("config/app.properties");
        assertThat(loc.startLine()).isNull();
        assertThat(loc.endLine()).isNull();
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.FILE_ONLY);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
    }

    // ====== Tier 4: no usable evidence path, sourceLocation "path:L<s>-L<e>" → DERIVED_FROM_SOURCE_LOCATION / SOURCE_LOCATION_STRING ======

    @Test
    void tier4_noUsableEvidencePath_sourceLocationWithRange_yieldsDerivedRange() {
        // arrange: evidence path is "unknown" sentinel (treated as absent); sourceLocation has :Ls-Le suffix
        Artifact artifact = artifactWithNoEvidencePathAndSourceLocation("p:L18-L58");

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: DERIVED_FROM_SOURCE_LOCATION / SOURCE_LOCATION_STRING, exact lines
        assertThat(loc.path()).isEqualTo("p");
        assertThat(loc.startLine()).isEqualTo(18);
        assertThat(loc.endLine()).isEqualTo(58);
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.DERIVED_FROM_SOURCE_LOCATION);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.SOURCE_LOCATION_STRING);
    }

    @Test
    void tier4e_noUsableEvidencePath_sourceLocationSingleLine_yieldsDerivedSingleNotRelabelled() {
        // e: "p:L42" single → DERIVED_FROM_SOURCE_LOCATION, start==end==42, NOT relabelled DECLARATION_LINE
        Artifact artifact = artifactWithNoEvidencePathAndSourceLocation("module/Foo.java:L42");

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: NOT DECLARATION_LINE — provenance is SOURCE_LOCATION_STRING
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.DERIVED_FROM_SOURCE_LOCATION);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.SOURCE_LOCATION_STRING);
        assertThat(loc.startLine()).isEqualTo(42);
        assertThat(loc.endLine()).isEqualTo(42);
        assertThat(loc.path()).isEqualTo("module/Foo.java");
    }

    // ====== Tier 5: no usable evidence path, sourceLocation is a BARE path (no :L suffix) → FILE_ONLY / SOURCE_LOCATION_STRING ======

    @Test
    void tier5_barePathSourceLocation_yieldsFileOnlySourceLocationString() {
        // f: bare path string (no :L) → FILE_ONLY / SOURCE_LOCATION_STRING
        Artifact artifact = artifactWithNoEvidencePathAndSourceLocation("src/main/resources/config.xml");

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: FILE_ONLY / SOURCE_LOCATION_STRING (NOT PRIMARY_EVIDENCE)
        assertThat(loc.path()).isEqualTo("src/main/resources/config.xml");
        assertThat(loc.startLine()).isNull();
        assertThat(loc.endLine()).isNull();
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.FILE_ONLY);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.SOURCE_LOCATION_STRING);
    }

    // ====== Tier 6: nothing usable → UNKNOWN / NONE ======

    @Test
    void tier6_nothingUsable_yieldsUnknownNone() {
        // g: no usable evidence path, no sourceLocation → UNKNOWN / NONE
        Artifact artifact = artifactWithNoEvidencePathAndSourceLocation("");

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: UNKNOWN / NONE, no path, no lines
        assertThat(loc.path()).isNull();
        assertThat(loc.startLine()).isNull();
        assertThat(loc.endLine()).isNull();
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.UNKNOWN);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.NONE);
    }

    // ====== h: multiple evidence records → primary (first) wins ======

    @Test
    void multipleEvidenceRecords_primaryFirstWins() {
        // arrange: first evidence has range 10-20; second evidence has range 30-40; first wins
        Evidence primary = new Evidence("prod-1", "primary/Foo.java", 10, 20, "snippet", "reason", Confidence.EXACT);
        Evidence secondary = new Evidence("prod-2", "secondary/Bar.java", 30, 40, "snippet2", "reason2",
                Confidence.HEURISTIC);
        Artifact artifact = new Artifact("java.method:com.example.Foo#bar()", "java.method", "api",
                "bar", "com.example.Foo#bar()", "summary", "searchable", "primary/Foo.java",
                Map.of(), "prod-1", "gen-1", List.of(primary, secondary));

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: primary (first) wins — path, lines, and precision from first evidence
        assertThat(loc.path()).isEqualTo("primary/Foo.java");
        assertThat(loc.startLine()).isEqualTo(10);
        assertThat(loc.endLine()).isEqualTo(20);
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.ARTIFACT_RANGE);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.PRIMARY_EVIDENCE);
    }

    // ====== i: path is project-root-relative (relative, not absolute) ======

    @Test
    void pathIsProjectRootRelative() {
        // arrange: relative path in evidence (the extractor contract)
        Artifact artifact = artifactWithEvidence("prod", "api/service/OrderService.java", 5, 15, "s");

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: path is returned as-is (project-root-relative)
        assertThat(loc.path()).isEqualTo("api/service/OrderService.java");
        assertThat(loc.path()).doesNotStartWith("/");
    }

    // ====== j: blank/""/null/"unknown" sentinel → treated as absent ======

    @Test
    void blankEvidencePath_treatedAsAbsent_fallsToSourceLocation() {
        // arrange: evidence path is null → treated absent → falls to sourceLocation
        Evidence nullPathEv = evidenceWithPath(null);
        Artifact artifact = new Artifact("java.class:com.example.Foo", "java.class", "root",
                "Foo", "com.example.Foo", "summary", "searchable", "src/Foo.java",
                Map.of(), "prod", "gen-1", List.of(nullPathEv));

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: falls through to sourceLocation "src/Foo.java" — bare path → FILE_ONLY / SOURCE_LOCATION_STRING
        assertThat(loc.rangePrecision()).isEqualTo(RangePrecision.FILE_ONLY);
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.SOURCE_LOCATION_STRING);
        assertThat(loc.path()).isEqualTo("src/Foo.java");
    }

    @Test
    void unknownSentinelPath_treatedAsAbsent() {
        // arrange: evidence path is "unknown" sentinel
        Evidence ev = evidenceWithPath("unknown");
        Artifact artifact = new Artifact("java.class:com.example.Bar", "java.class", "root",
                "Bar", "com.example.Bar", "summary", "searchable", "src/Bar.java",
                Map.of(), "prod", "gen-1", List.of(ev));

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: "unknown" is treated as absent → falls through to sourceLocation "src/Bar.java"
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.SOURCE_LOCATION_STRING);
        assertThat(loc.path()).isEqualTo("src/Bar.java");
    }

    @Test
    void emptyStringEvidencePath_treatedAsAbsent() {
        // arrange: evidence path is ""
        Evidence ev = evidenceWithPath("");
        Artifact artifact = new Artifact("java.class:com.example.Baz", "java.class", "root",
                "Baz", "com.example.Baz", "summary", "searchable", "src/Baz.java",
                Map.of(), "prod", "gen-1", List.of(ev));

        // act
        SourceLocation loc = SourceLocationDeriver.derive(artifact);

        // assert: "" is treated as absent (blank) → SOURCE_LOCATION_STRING
        assertThat(loc.coordinateSource()).isEqualTo(CoordinateSource.SOURCE_LOCATION_STRING);
    }

    // ====== helpers ======

    private static Artifact artifactWithEvidence(String producer, String sourcePath,
            Integer lineStart, Integer lineEnd, String snippet) {
        Evidence ev = new Evidence(producer, sourcePath, lineStart, lineEnd, snippet, "reason", Confidence.EXACT);
        return new Artifact("java.method:com.example.Foo#bar()", "java.method", "api",
                "bar", "com.example.Foo#bar()", "summary", "searchable", sourcePath == null ? "" : sourcePath,
                Map.of(), producer, "gen-1", List.of(ev));
    }

    /**
     * Artifact whose primary evidence has no usable path (uses the "unknown" sentinel that
     * ArtifactSearchDocument.toArtifact inserts) and whose flat sourceLocation is the given string.
     */
    private static Artifact artifactWithNoEvidencePathAndSourceLocation(String sourceLocation) {
        // evidence path = "unknown" (the Lucene-reconstruction sentinel, treated as absent)
        Evidence ev = evidenceWithPath("unknown");
        return new Artifact("java.class:com.example.Foo", "java.class", "root",
                "Foo", "com.example.Foo", "summary", "searchable",
                sourceLocation,
                Map.of(), "test-producer", "gen-1", List.of(ev));
    }

    private static Evidence evidenceWithPath(String sourcePath) {
        // Evidence requires non-blank producer and reason; sourcePath can be null/blank/unknown
        String safeSource = sourcePath;
        if (safeSource == null || safeSource.isBlank()) {
            // Evidence doesn't validate sourcePath — it's just a String field
            return new Evidence("test-producer", safeSource, null, null, "snippet", "reason",
                    Confidence.HEURISTIC);
        }
        return new Evidence("test-producer", safeSource, null, null, "snippet", "reason",
                Confidence.HEURISTIC);
    }
}
