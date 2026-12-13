package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T047 (FR-024/FR-025/FR-026, SC-008) — a REAL save→load→get round-trip of the doc.* Block-2 fields,
 * each case exercised through BOTH the {@code fromArtifact→toArtifact} path AND the
 * {@code fromArtifact→fromStoredFields→toArtifact} SAVE-PATH (the storedFields trap). Plus: a non-doc
 * control restores byte-identically; cross-gate isolation BOTH directions.
 */
class DocSectionRoundTripTest {

    @TempDir
    Path tempDir;

    private static Artifact docSection() {
        Map<String, Object> fields = new LinkedHashMap<>();
        // Block 1 (generic doc).
        fields.put("docKind", "guide");
        fields.put("docStatus", "active");
        fields.put("docTrust", "VERIFIED");
        fields.put("docBody", "Use a version column.");
        fields.put("contentTruncated", false);
        fields.put("lineApproximate", false);
        // Block 2 (doc.section).
        fields.put("heading", "Optimistic Locking");
        fields.put("headingPath", "Persistence > Optimistic Locking");
        fields.put("sectionId", "#optimistic-locking");
        fields.put("codeRefs", List.of("org.example.Foo", "save()"));
        fields.put("supersededBy", "");
        fields.put("docDate", "2026-06-08");
        fields.put("docTags", List.of("jpa", "locking"));
        fields.put("trustAdvisory", "");
        Evidence e = new Evidence("markdown", "docs/guides/persistence.md", 5, 5, "", "r",
                Confidence.EXACT);
        return new Artifact("doc.section:docs/guides/persistence.md#optimistic-locking", "doc.section",
                "root", "Optimistic Locking", "docs/guides/persistence.md#optimistic-locking",
                "Doc section", "Persistence > Optimistic Locking version column",
                "docs/guides/persistence.md", Map.copyOf(fields), "markdown", "g", List.of(e));
    }

    private static Artifact docFile() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "adr");
        fields.put("docStatus", "superseded");
        fields.put("docTrust", "SUPERSEDED");
        fields.put("docBody", "Old decision.");
        fields.put("contentTruncated", false);
        fields.put("lineApproximate", true);
        // Block 2: a doc.file has EMPTY heading/headingPath/sectionId but populated supersededBy/date/
        // tags/advisory.
        fields.put("heading", "");
        fields.put("headingPath", "");
        fields.put("sectionId", "");
        fields.put("codeRefs", List.of());
        fields.put("supersededBy", "doc.file:docs/adr/0042.md");
        fields.put("docDate", "2024-01-01");
        fields.put("docTags", List.of("decision"));
        fields.put("trustAdvisory", "This document is superseded; consult doc.file:docs/adr/0042.md.");
        Evidence e = new Evidence("markdown", "docs/adr/0035.md", 1, 1, "", "r", Confidence.EXACT);
        return new Artifact("doc.file:docs/adr/0035.md", "doc.file", "root", "0035.md",
                "docs/adr/0035.md", "Doc file", "body", "docs/adr/0035.md", Map.copyOf(fields),
                "markdown", "g", List.of(e));
    }

    @Test
    void docSectionAllFieldsSurviveRealFsDirectoryRoundTrip() {
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(docSection()));
        original.save(tempDir);
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);

        Artifact served = reloaded.getById(
                "doc.section:docs/guides/persistence.md#optimistic-locking").orElseThrow();
        assertBlock1(served, "guide", "active", "VERIFIED", "Use a version column.", false, false);
        assertThat(served.fields().get("heading")).isEqualTo("Optimistic Locking");
        assertThat(served.fields().get("headingPath")).isEqualTo("Persistence > Optimistic Locking");
        assertThat(served.fields().get("sectionId")).isEqualTo("#optimistic-locking");
        assertThat(served.fields().get("codeRefs")).isEqualTo(List.of("org.example.Foo", "save()"));
        assertThat(served.fields().get("supersededBy")).isEqualTo("");
        assertThat(served.fields().get("docDate")).isEqualTo("2026-06-08");
        assertThat(served.fields().get("docTags")).isEqualTo(List.of("jpa", "locking"));
        assertThat(served.fields().get("trustAdvisory")).isEqualTo("");
    }

    @Test
    void docSectionSurvivesTheStoredFieldsSavePath() {
        org.apache.lucene.document.Document indexed = ArtifactSearchDocument.fromArtifact(docSection());
        org.apache.lucene.document.Document rewritten = ArtifactSearchDocument.fromStoredFields(indexed);
        Artifact served = ArtifactSearchDocument.toArtifact(rewritten);
        assertThat(served.fields().get("heading")).isEqualTo("Optimistic Locking");
        assertThat(served.fields().get("codeRefs")).isEqualTo(List.of("org.example.Foo", "save()"));
        assertThat(served.fields().get("docTags")).isEqualTo(List.of("jpa", "locking"));
    }

    @Test
    void docFileEmptyHeadingTripletRoundTripsDistinguishablyAndPopulatedFieldsSurvive() {
        // Through BOTH the direct path and the save-path.
        for (boolean savePath : new boolean[] {false, true}) {
            org.apache.lucene.document.Document indexed = ArtifactSearchDocument.fromArtifact(docFile());
            org.apache.lucene.document.Document doc = savePath
                    ? ArtifactSearchDocument.fromStoredFields(indexed) : indexed;
            Artifact served = ArtifactSearchDocument.toArtifact(doc);
            // Empty heading triplet present as "" (round-trips distinguishably from absent).
            assertThat(served.fields()).containsKeys("heading", "headingPath", "sectionId");
            assertThat(served.fields().get("heading")).isEqualTo("");
            assertThat(served.fields().get("headingPath")).isEqualTo("");
            assertThat(served.fields().get("sectionId")).isEqualTo("");
            assertThat(served.fields().get("codeRefs")).isEqualTo(List.of());
            // Populated file-level Block-2 fields survive.
            assertThat(served.fields().get("supersededBy")).isEqualTo("doc.file:docs/adr/0042.md");
            assertThat(served.fields().get("docDate")).isEqualTo("2024-01-01");
            assertThat(served.fields().get("docTags")).isEqualTo(List.of("decision"));
            assertThat(served.fields().get("trustAdvisory"))
                    .isEqualTo("This document is superseded; consult doc.file:docs/adr/0042.md.");
        }
    }

    @Test
    void nonDocControlRestoresWithoutAnyDocSectionField() {
        Artifact javaClass = artifact("java.class:com.example.Util", "java.class", "util", "Util",
                "com.example.Util", "Util helper", "module/src/main/java/com/example/Util.java");
        org.apache.lucene.document.Document indexed = ArtifactSearchDocument.fromArtifact(javaClass);
        org.apache.lucene.document.Document rewritten = ArtifactSearchDocument.fromStoredFields(indexed);
        Artifact served = ArtifactSearchDocument.toArtifact(rewritten);
        assertThat(served.fields()).doesNotContainKeys("heading", "headingPath", "sectionId",
                "codeRefs", "supersededBy", "docDate", "docTags", "trustAdvisory",
                "docKind", "docStatus", "docTrust");
    }

    @Test
    void restoredJavadocMethodCarriesNoneOfTheDocSectionBlock2Fields() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "javadoc");
        fields.put("docStatus", "active");
        fields.put("docTrust", "AUTHORITATIVE");
        fields.put("docBody", "Saves a patient.");
        fields.put("contentTruncated", false);
        fields.put("lineApproximate", false);
        fields.put("params", "patients - the patients");
        fields.put("returns", "the saved id");
        fields.put("throwsDoc", "IllegalStateException - on failure");
        fields.put("anchorId", "save(java.util.List)");
        Evidence e = new Evidence("javadoc", "apidocs/org/example/Api.html", 232, 232, "", "r",
                Confidence.EXACT);
        Artifact javadocMethod = new Artifact("javadoc.method:org.example.Api#save(List)",
                "javadoc.method", "root", "save", "org.example.Api#save(List)", "Javadoc method",
                "body", "apidocs/org/example/Api.html", Map.copyOf(fields), "javadoc", "g", List.of(e));

        org.apache.lucene.document.Document rewritten =
                ArtifactSearchDocument.fromStoredFields(ArtifactSearchDocument.fromArtifact(javadocMethod));
        Artifact served = ArtifactSearchDocument.toArtifact(rewritten);
        // Cross-gate: a javadoc.* artifact (NOT doc.*) gains none of the 8 doc.section Block-2 fields.
        assertThat(served.fields()).doesNotContainKeys("heading", "headingPath", "sectionId",
                "codeRefs", "supersededBy", "docDate", "docTags", "trustAdvisory");
        // But it keeps its OWN javadoc Block-2 fields + Block 1.
        assertThat(served.fields().get("params")).isEqualTo("patients - the patients");
        assertThat(served.fields().get("docTrust")).isEqualTo("AUTHORITATIVE");
    }

    @Test
    void restoredDocSectionCarriesNoneOfTheFourJavadocBlock2Keys() {
        org.apache.lucene.document.Document rewritten =
                ArtifactSearchDocument.fromStoredFields(ArtifactSearchDocument.fromArtifact(docSection()));
        Artifact served = ArtifactSearchDocument.toArtifact(rewritten);
        // Cross-gate the OTHER direction: a doc.section gains none of the javadoc-method keys.
        assertThat(served.fields()).doesNotContainKeys("params", "returns", "throwsDoc", "anchorId");
    }

    @Test
    void singleCodeRefAndSingleTagRoundTripWithoutDelimiterArtifacts() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "guide");
        fields.put("docStatus", "active");
        fields.put("docTrust", "VERIFIED");
        fields.put("docBody", "body");
        fields.put("contentTruncated", false);
        fields.put("lineApproximate", false);
        fields.put("heading", "H");
        fields.put("headingPath", "H");
        fields.put("sectionId", "#h");
        fields.put("codeRefs", List.of("org.example.Single"));
        fields.put("supersededBy", "");
        fields.put("docDate", "");
        fields.put("docTags", List.of("only"));
        fields.put("trustAdvisory", "");
        Evidence e = new Evidence("markdown", "docs/g.md", 1, 1, "", "r", Confidence.EXACT);
        Artifact a = new Artifact("doc.section:docs/g.md#h", "doc.section", "root", "H", "docs/g.md#h",
                "s", "t", "docs/g.md", Map.copyOf(fields), "markdown", "g", List.of(e));
        Artifact served = ArtifactSearchDocument.toArtifact(
                ArtifactSearchDocument.fromStoredFields(ArtifactSearchDocument.fromArtifact(a)));
        assertThat(served.fields().get("codeRefs")).isEqualTo(List.of("org.example.Single"));
        assertThat(served.fields().get("docTags")).isEqualTo(List.of("only"));
    }

    @Test
    void multipleDocArtifactsInOneIndexEachRestoreTheirOwnFields() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(docSection(), docFile()));
        search.save(tempDir);
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);
        Artifact section = reloaded.getById(
                "doc.section:docs/guides/persistence.md#optimistic-locking").orElseThrow();
        Artifact file = reloaded.getById("doc.file:docs/adr/0035.md").orElseThrow();
        assertThat(section.fields().get("heading")).isEqualTo("Optimistic Locking");
        assertThat(file.fields().get("heading")).isEqualTo("");
        assertThat(file.fields().get("supersededBy")).isEqualTo("doc.file:docs/adr/0042.md");
    }

    @Test
    void headingWithSpecialCharactersRoundTripsVerbatim() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "guide");
        fields.put("docStatus", "active");
        fields.put("docTrust", "VERIFIED");
        fields.put("docBody", "body");
        fields.put("contentTruncated", false);
        fields.put("lineApproximate", false);
        fields.put("heading", "C++ & Rust: A > B comparison");
        fields.put("headingPath", "Top > C++ & Rust: A > B comparison");
        fields.put("sectionId", "#c-rust-a-b-comparison");
        fields.put("codeRefs", List.of());
        fields.put("supersededBy", "");
        fields.put("docDate", "");
        fields.put("docTags", List.of());
        fields.put("trustAdvisory", "");
        Evidence e = new Evidence("markdown", "docs/g.md", 1, 1, "", "r", Confidence.EXACT);
        Artifact a = new Artifact("doc.section:docs/g.md#c-rust-a-b-comparison", "doc.section", "root",
                "h", "docs/g.md#c-rust-a-b-comparison", "s", "t", "docs/g.md", Map.copyOf(fields),
                "markdown", "g", List.of(e));
        Artifact served = ArtifactSearchDocument.toArtifact(
                ArtifactSearchDocument.fromStoredFields(ArtifactSearchDocument.fromArtifact(a)));
        assertThat(served.fields().get("heading")).isEqualTo("C++ & Rust: A > B comparison");
        assertThat(served.fields().get("headingPath")).isEqualTo("Top > C++ & Rust: A > B comparison");
        assertThat(served.fields().get("codeRefs")).isEqualTo(List.of());
        assertThat(served.fields().get("docTags")).isEqualTo(List.of());
    }

    @Test
    void block1IsAlsoRestoredForDocArtifacts() {
        // A doc.section reuses 160's Block-1 (docKind-gated) unchanged for the trust/body trio.
        Artifact served = ArtifactSearchDocument.toArtifact(
                ArtifactSearchDocument.fromStoredFields(ArtifactSearchDocument.fromArtifact(docSection())));
        assertBlock1(served, "guide", "active", "VERIFIED", "Use a version column.", false, false);
    }

    private static void assertBlock1(Artifact served, String kind, String status, String trust,
            String body, boolean truncated, boolean approximate) {
        assertThat(served.fields().get("docKind")).isEqualTo(kind);
        assertThat(served.fields().get("docStatus")).isEqualTo(status);
        assertThat(served.fields().get("docTrust")).isEqualTo(trust);
        assertThat(served.fields().get("docBody")).isEqualTo(body);
        assertThat(served.fields().get("contentTruncated")).isEqualTo(truncated);
        assertThat(served.fields().get("lineApproximate")).isEqualTo(approximate);
    }
}
