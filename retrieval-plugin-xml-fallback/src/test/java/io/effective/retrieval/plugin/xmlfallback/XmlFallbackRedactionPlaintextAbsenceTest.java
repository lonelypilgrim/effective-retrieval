package io.effective.retrieval.plugin.xmlfallback;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class XmlFallbackRedactionPlaintextAbsenceTest {
    @Test
    void secretNamedAttributeAndElementTextAreRedacted(@TempDir Path projectRoot) throws Exception {
        XmlFallbackTestSupport.copyResource(projectRoot, "secret-bearing.xml", "config/secret-bearing.xml");
        var result = XmlFallbackTestSupport.extractAll(projectRoot,
                XmlFallbackTestSupport.profile(List.of("**/secret-bearing.xml")));
        var db = result.artifacts().stream().filter(a -> "db".equals(a.fields().get("tag"))).findFirst().orElseThrow();
        assertThat(db.fields().get("attributes")).isEqualTo(Map.of("password", "[REDACTED]"));
        assertThat(db.searchableText()).contains("[REDACTED]");
        assertPlaintextAbsent(db, "s3cr3t");
        var secret = result.artifacts().stream().filter(a -> "secret".equals(a.fields().get("tag"))).findFirst().orElseThrow();
        assertThat(secret.fields()).containsEntry("text", "[REDACTED]");
        assertThat(secret.searchableText()).contains("[REDACTED]");
        assertPlaintextAbsent(secret, "plaintext");
    }
    private static void assertPlaintextAbsent(io.effective.retrieval.core.api.model.Artifact artifact, String secret) {
        assertThat(artifact.id()).doesNotContain(secret);
        assertThat(artifact.name()).doesNotContain(secret);
        assertThat(artifact.qualifiedName()).doesNotContain(secret);
        assertThat(artifact.summary()).doesNotContain(secret);
        assertThat(artifact.searchableText()).doesNotContain(secret);
        assertThat(artifact.sourceLocation()).doesNotContain(secret);
        assertThat(artifact.fields().values()).allSatisfy(v -> assertThat(String.valueOf(v)).doesNotContain(secret));
    }
}
