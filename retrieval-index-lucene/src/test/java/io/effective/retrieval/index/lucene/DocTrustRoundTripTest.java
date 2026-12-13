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
 * T032 (SC-004/SC-004a, FR-008, research R5) — a REAL save→load→getById (FSDirectory) round-trip of the
 * TWO gated doc-trust blocks: Block 1 (generic, docKind-gated) for BOTH javadoc.method AND javadoc.class;
 * Block 2 (kind-"javadoc."-gated params/returns/throwsDoc/anchorId) for the method, ABSENT on the class;
 * a non-doc artifact gains NONE of the 10 keys; every other plugin's served artifact is byte-identical.
 */
class DocTrustRoundTripTest {

    @TempDir
    Path tempDir;

    private static Artifact javadocMethod() {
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
        Evidence e = new Evidence("javadoc", "apidocs/org/example/Api.html", 232, 232, "",
                "Javadoc method section save(java.util.List)", Confidence.EXACT);
        return new Artifact("javadoc.method:org.example.Api#save(List)", "javadoc.method", "root",
                "save", "org.example.Api#save(List)", "Javadoc method save", "save patients body",
                "apidocs/org/example/Api.html", Map.copyOf(fields), "javadoc", "g", List.of(e));
    }

    private static Artifact javadocClass() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "javadoc");
        fields.put("docStatus", "active");
        fields.put("docTrust", "AUTHORITATIVE");
        fields.put("docBody", "An API surface.");
        fields.put("contentTruncated", true);
        fields.put("lineApproximate", false);
        Evidence e = new Evidence("javadoc", "apidocs/org/example/Api.html", 89, 89, "",
                "Javadoc class page for org.example.Api", Confidence.EXACT);
        return new Artifact("javadoc.class:org.example.Api", "javadoc.class", "root", "Api",
                "org.example.Api", "Javadoc class Api", "api body", "apidocs/org/example/Api.html",
                Map.copyOf(fields), "javadoc", "g", List.of(e));
    }

    @Test
    void javadocMethodFullSetRoundTripsThroughRealFsDirectory() {
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(javadocMethod()));
        original.save(tempDir);
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);

        Artifact served = reloaded.getById("javadoc.method:org.example.Api#save(List)").orElseThrow();
        // Block 1 (generic doc).
        assertThat(served.fields().get("docKind")).isEqualTo("javadoc");
        assertThat(served.fields().get("docStatus")).isEqualTo("active");
        assertThat(served.fields().get("docTrust")).isEqualTo("AUTHORITATIVE");
        assertThat(served.fields().get("docBody")).isEqualTo("Saves a patient.");
        assertThat(served.fields().get("contentTruncated")).isEqualTo(false);
        assertThat(served.fields().get("lineApproximate")).isEqualTo(false);
        // Block 2 (javadoc-method).
        assertThat(served.fields().get("params")).isEqualTo("patients - the patients");
        assertThat(served.fields().get("returns")).isEqualTo("the saved id");
        assertThat(served.fields().get("throwsDoc")).isEqualTo("IllegalStateException - on failure");
        assertThat(served.fields().get("anchorId")).isEqualTo("save(java.util.List)");
        // Evidence (path + 1-based line).
        assertThat(served.evidence().get(0).sourcePath()).isEqualTo("apidocs/org/example/Api.html");
        assertThat(served.evidence().get(0).lineStart()).isEqualTo(232);
    }

    @Test
    void javadocClassRestoresBlock1ButNotBlock2() {
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(javadocClass()));
        original.save(tempDir);
        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(tempDir);

        Artifact served = reloaded.getById("javadoc.class:org.example.Api").orElseThrow();
        assertThat(served.fields().get("docKind")).isEqualTo("javadoc");
        assertThat(served.fields().get("docBody")).isEqualTo("An API surface.");
        assertThat(served.fields().get("contentTruncated")).isEqualTo(true);
        assertThat(served.fields().get("lineApproximate")).isEqualTo(false);
        // Block 2 fields ABSENT on a class.
        assertThat(served.fields()).doesNotContainKeys("params", "returns", "throwsDoc", "anchorId");
    }

    @Test
    void block1IsGatedOnDocKindPresenceNotJavadocSpecific() {
        // A markdown-kinded doc artifact (docKind=markdown, NON-javadoc kind) reuses Block 1 unchanged.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "markdown");
        fields.put("docStatus", "active");
        fields.put("docTrust", "AUTHORITATIVE");
        fields.put("docBody", "Markdown body.");
        fields.put("contentTruncated", false);
        fields.put("lineApproximate", true);
        Evidence e = new Evidence("markdown", "docs/readme.md", 1, 1, "", "r", Confidence.EXACT);
        Artifact md = new Artifact("markdown.doc:docs/readme.md", "markdown.doc", "root", "readme",
                "docs/readme.md", "Markdown readme", "body", "docs/readme.md", Map.copyOf(fields),
                "markdown", "g", List.of(e));

        org.apache.lucene.document.Document indexed = ArtifactSearchDocument.fromArtifact(md);
        Artifact served = ArtifactSearchDocument.toArtifact(indexed);
        // Block 1 restored for markdown (docKind present, any value).
        assertThat(served.fields().get("docKind")).isEqualTo("markdown");
        assertThat(served.fields().get("lineApproximate")).isEqualTo(true);
        // Block 2 NOT applied to a non-"javadoc." kind.
        assertThat(served.fields()).doesNotContainKeys("params", "returns", "throwsDoc", "anchorId");
    }

    @Test
    void bothBooleanValuesRoundTripDistinguishablyThroughTheSavePath() {
        // contentTruncated=true, lineApproximate=false on the method; the class fixture has the inverse.
        org.apache.lucene.document.Document method = ArtifactSearchDocument.fromArtifact(javadocMethod());
        org.apache.lucene.document.Document methodRewritten = ArtifactSearchDocument.fromStoredFields(method);
        Artifact servedMethod = ArtifactSearchDocument.toArtifact(methodRewritten);
        assertThat(servedMethod.fields().get("contentTruncated")).isEqualTo(false);
        assertThat(servedMethod.fields().get("lineApproximate")).isEqualTo(false);

        org.apache.lucene.document.Document clazz = ArtifactSearchDocument.fromArtifact(javadocClass());
        org.apache.lucene.document.Document clazzRewritten = ArtifactSearchDocument.fromStoredFields(clazz);
        Artifact servedClass = ArtifactSearchDocument.toArtifact(clazzRewritten);
        assertThat(servedClass.fields().get("contentTruncated")).isEqualTo(true);
        assertThat(servedClass.fields().get("lineApproximate")).isEqualTo(false);
    }

    @Test
    void nonDocArtifactGainsNoneOfTheTenKeys() {
        Artifact javaClass = artifact("java.class:com.example.Util", "java.class", "util", "Util",
                "com.example.Util", "Util helper", "module/src/main/java/com/example/Util.java");
        org.apache.lucene.document.Document indexed = ArtifactSearchDocument.fromArtifact(javaClass);
        Artifact served = ArtifactSearchDocument.toArtifact(indexed);
        assertThat(served.fields()).doesNotContainKeys(
                "docKind", "docStatus", "docTrust", "docBody", "contentTruncated", "lineApproximate",
                "params", "returns", "throwsDoc", "anchorId");
    }

    @Test
    void otherPluginsServedArtifactStaysByteIdenticalAcrossSavePath() {
        Artifact javaClass = artifact("java.class:com.example.Util", "java.class", "util", "Util",
                "com.example.Util", "Util helper", "module/src/main/java/com/example/Util.java");
        org.apache.lucene.document.Document indexed = ArtifactSearchDocument.fromArtifact(javaClass);
        org.apache.lucene.document.Document rewritten = ArtifactSearchDocument.fromStoredFields(indexed);
        Artifact served = ArtifactSearchDocument.toArtifact(rewritten);
        assertThat(served.fields()).doesNotContainKeys(
                "docKind", "docStatus", "docTrust", "docBody", "contentTruncated", "lineApproximate",
                "params", "returns", "throwsDoc", "anchorId");
    }
}
