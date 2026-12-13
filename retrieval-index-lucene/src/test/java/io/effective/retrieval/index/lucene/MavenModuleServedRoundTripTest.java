package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

/**
 * T023 (X, plan § Lucene round-trip; 149/154 gate-3 lesson) — every {@code build.maven.module} field
 * (groupId/artifactId/version/packaging/modulePath/parentGa/reactorRoot/versionLiteral) survives a REAL
 * Lucene save→load through BOTH the index→getById ({@code fromArtifact}→{@code toArtifact}) and the save
 * ({@code fromStoredFields}) paths; a non-maven artifact gains NO extra fields (byte-identical collateral —
 * SC-008).
 */
class MavenModuleServedRoundTripTest {

    private static Artifact mavenModule(String version, String packaging, String parentGa,
            boolean reactorRoot, boolean versionLiteral, String modulePath) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("groupId", "org.example");
        fields.put("artifactId", "example-web");
        fields.put("version", version);
        fields.put("packaging", packaging);
        fields.put("modulePath", modulePath);
        if (parentGa != null) {
            fields.put("parentGa", parentGa);
        }
        fields.put("reactorRoot", reactorRoot);
        fields.put("versionLiteral", versionLiteral);
        Evidence evidence = new Evidence("maven", "web/pom.xml", 3, 3, "<artifactId>example-web</artifactId>",
                "Maven reactor module declaration", Confidence.EXACT);
        return new Artifact("build.maven.module:org.example:example-web", "build.maven.module", modulePath,
                "example-web", "org.example:example-web", "Maven module org.example:example-web",
                "org.example example-web " + packaging, "web/pom.xml", Map.copyOf(fields), "maven",
                "generation-155", List.of(evidence));
    }

    @Test
    void allFieldsRoundTripThroughIndexThenGetById() {
        Document indexed = ArtifactSearchDocument.fromArtifact(
                mavenModule("1.0", "jar", "org.example:example", false, true, "web"), "generation-155");
        Artifact served = ArtifactSearchDocument.toArtifact(indexed);

        assertThat(served.fields().get("groupId")).isEqualTo("org.example");
        assertThat(served.fields().get("artifactId")).isEqualTo("example-web");
        assertThat(served.fields().get("version")).isEqualTo("1.0");
        assertThat(served.fields().get("packaging")).isEqualTo("jar");
        assertThat(served.fields().get("modulePath")).isEqualTo("web");
        assertThat(served.fields().get("parentGa")).isEqualTo("org.example:example");
        assertThat(served.fields().get("reactorRoot")).isEqualTo(false);
        assertThat(served.fields().get("versionLiteral")).isEqualTo(true);
    }

    @Test
    void bothBooleanValuesAndAbsentParentRoundTripThroughTheSavePath() {
        // reactorRoot=true, versionLiteral=false, parentGa absent (root pom).
        Document indexed = ArtifactSearchDocument.fromArtifact(
                mavenModule("${revision}", "pom", null, true, false, "root"), "generation-155");
        Document rewritten = ArtifactSearchDocument.fromStoredFields(indexed);
        Artifact served = ArtifactSearchDocument.toArtifact(rewritten);

        assertThat(served.fields().get("reactorRoot")).isEqualTo(true);
        assertThat(served.fields().get("versionLiteral")).isEqualTo(false);
        assertThat(served.fields().get("version")).isEqualTo("${revision}");
        assertThat(served.fields().get("modulePath")).isEqualTo("root");
        // parentGa null → absent → restored absent (never a fabricated "null" string).
        assertThat(served.fields()).doesNotContainKey("parentGa");
    }

    @Test
    void aNonMavenArtifactGainsNoMavenFieldsOnRoundTrip() {
        Document indexed = ArtifactSearchDocument.fromArtifact(
                artifact("java.class:com.example.Util", "java.class", "util", "Util", "com.example.Util",
                        "Util helper", "module/src/main/java/com/example/Util.java"),
                "generation-155");
        Artifact served = ArtifactSearchDocument.toArtifact(indexed);
        assertThat(served.fields()).doesNotContainKeys("groupId", "artifactId", "version", "packaging",
                "modulePath", "parentGa", "reactorRoot", "versionLiteral");
    }
}
