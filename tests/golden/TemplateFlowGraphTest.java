package golden;

import io.effective.retrieval.plugin.java.template.TemplateArtifactExtractor;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class TemplateFlowGraphTest {
    @TempDir
    Path tempDir;

    @Test
    void extractsJspAndFtlTemplatesWithRelativePathEvidence() throws Exception {
        Path jsp = tempDir.resolve("src/main/webapp/WEB-INF/views/order.jsp");
        Path ftl = tempDir.resolve("src/main/resources/templates/order.ftl");
        Files.createDirectories(jsp.getParent());
        Files.createDirectories(ftl.getParent());
        Files.writeString(jsp, "<h1>${order.id}</h1>");
        Files.writeString(ftl, "<h1>${order.id}</h1>");

        assertThat(new TemplateArtifactExtractor().extract(tempDir))
                .extracting(artifact -> artifact.kind() + ":" + artifact.evidence().getFirst().sourcePath())
                .containsExactlyInAnyOrder(
                        "template.view:src/main/webapp/WEB-INF/views/order.jsp",
                        "template.view:src/main/resources/templates/order.ftl");
    }
}
