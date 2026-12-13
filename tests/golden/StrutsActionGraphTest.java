package golden;

import io.effective.retrieval.plugin.java.struts.StrutsActionArtifactExtractor;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class StrutsActionGraphTest {
    @TempDir
    Path tempDir;

    @Test
    void extractsStrutsActionWithXmlEvidence() throws Exception {
        Path file = tempDir.resolve("src/main/resources/struts-config.xml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<action path=\"/orders\" type=\"com.acme.OrderAction\"/>");

        assertThat(new StrutsActionArtifactExtractor().extract(tempDir))
                .extracting(artifact -> artifact.id() + ":" + artifact.fields().get("type"))
                .containsExactly("struts.action:/orders:com.acme.OrderAction");
    }
}
