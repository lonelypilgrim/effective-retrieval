package contract;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contract test: verifies that retrieval-mcp/pom.xml permanently configures the
 * maven-surefire-plugin to exclude the "stress" JUnit 5 tag from the default build.
 *
 * <p>This test exists to prevent configuration drift: if someone removes the
 * {@code <excludedGroups>stress</excludedGroups>} entry, the default {@code mvn verify}
 * would start running the 300 MB synthetic-graph stress fixture, blowing up CI iteration time.
 */
class StressTagExclusionContractTest {

    @Test
    void retrievalMcpPomExcludesStressGroupFromSurefireDefaultRun() throws Exception {
        // Given: the retrieval-mcp/pom.xml exists
        Path repoRoot = repoRoot();
        Path pomPath = repoRoot.resolve("retrieval-mcp/pom.xml");
        assertThat(pomPath).as("retrieval-mcp/pom.xml must exist").exists();

        // When: the pom is parsed as XML
        Document doc = DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(pomPath.toFile());
        doc.getDocumentElement().normalize();

        // Then: there is a maven-surefire-plugin <configuration><excludedGroups>stress</excludedGroups>
        String excludedGroups = findSurefireExcludedGroups(doc);
        assertThat(excludedGroups)
                .as("retrieval-mcp/pom.xml must configure maven-surefire-plugin with <excludedGroups>stress</excludedGroups>")
                .isEqualTo("stress");
    }

    private static String findSurefireExcludedGroups(Document doc) {
        // Walk all <plugin> elements, find the one with artifactId == maven-surefire-plugin,
        // then find its <configuration><excludedGroups> text content.
        NodeList plugins = doc.getElementsByTagName("plugin");
        for (int i = 0; i < plugins.getLength(); i++) {
            org.w3c.dom.Element plugin = (org.w3c.dom.Element) plugins.item(i);
            String artifactId = textContent(plugin, "artifactId");
            if ("maven-surefire-plugin".equals(artifactId)) {
                NodeList configs = plugin.getElementsByTagName("excludedGroups");
                if (configs.getLength() > 0) {
                    return configs.item(0).getTextContent().trim();
                }
            }
        }
        return null;
    }

    private static String textContent(org.w3c.dom.Element parent, String tagName) {
        NodeList nodes = parent.getElementsByTagName(tagName);
        if (nodes.getLength() == 0) {
            return null;
        }
        return nodes.item(0).getTextContent().trim();
    }

    private static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        // retrieval-tests module runs from its own directory or the repo root
        return current.endsWith("retrieval-tests") ? current.getParent() : current;
    }
}
