package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.plugin.java.struts.StrutsActionArtifactExtractor;
import io.effective.retrieval.plugin.java.template.TemplateArtifactExtractor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 338: the two producers in this module that hardcode a line they never located.
 *
 * <p>{@code StrutsActionArtifactExtractor} regex-scans the whole XML text and writes {@code (1, 1)};
 * {@code TemplateArtifactExtractor} writes {@code (1, null)} for "this file is a template". Neither
 * number came from a parser, a scanner offset, or any located position — before 338 they were
 * textually indistinguishable from a genuine one-line span, and a consumer reading the pair would
 * navigate to line 1 believing the fact lived there.
 *
 * <p>These cells pin the emitted member to exactly {@code FILE_LEVEL} and, separately, deny the two
 * members that would encode a located claim. The denials are not redundant with the equality: they
 * are what fails loudly if a later refactor "tidies" the declaration back toward the line shape.
 */
class FabricatedLineEvidencePrecisionTest {
    @TempDir
    Path tempDir;

    @Test
    void strutsActionEvidenceDeclaresFileLevelDespiteItsHardcodedOneOnePair() throws Exception {
        Path file = tempDir.resolve("src/main/resources/struts-config.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                <struts-config>
                  <action-mappings>
                    <action path="/orders" type="com.acme.OrderAction"/>
                  </action-mappings>
                </struts-config>
                """);

        List<Artifact> artifacts = new StrutsActionArtifactExtractor().extract(tempDir);

        assertThat(artifacts).hasSize(1);
        Evidence evidence = artifacts.getFirst().evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(evidence.precision()).isNotEqualTo(EvidencePrecision.EXACT_RANGE);
        assertThat(evidence.precision()).isNotEqualTo(EvidencePrecision.EXACT_LINE);
        // The fabrication this member exists to disclose: the action is declared on line 3, and the
        // evidence still says (1, 1). The pair is the placeholder; the member is what tells the truth.
        assertThat(evidence.lineStart()).isEqualTo(1);
        assertThat(evidence.lineEnd()).isEqualTo(1);
    }

    @Test
    void templateEvidenceDeclaresFileLevelDespiteItsHardcodedStartLine() throws Exception {
        Path jsp = tempDir.resolve("src/main/webapp/WEB-INF/views/order.jsp");
        Files.createDirectories(jsp.getParent());
        Files.writeString(jsp, "<h1>${order.id}</h1>\n<p>second line</p>\n");

        List<Artifact> artifacts = new TemplateArtifactExtractor().extract(tempDir);

        assertThat(artifacts).hasSize(1);
        Evidence evidence = artifacts.getFirst().evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(evidence.precision()).isNotEqualTo(EvidencePrecision.EXACT_RANGE);
        assertThat(evidence.precision()).isNotEqualTo(EvidencePrecision.EXACT_LINE);
        // The fact is "this file is a template" — a whole-file property. Line 1 localises nothing,
        // and the template genuinely spans more than the one line the start value points at.
        assertThat(evidence.lineStart()).isEqualTo(1);
        assertThat(evidence.lineEnd()).isNull();
    }
}
