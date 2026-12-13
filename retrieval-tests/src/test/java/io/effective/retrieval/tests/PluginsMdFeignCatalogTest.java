package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 522 (FR-008, TQ-005 plant 13) — PLUGINS.md, the canonical plugin catalog, names the link types the
 * spring-beans plugin emits and states the Feign match rule's limits.
 *
 * <p>The catalog row had drifted before 522: {@code spring.http.invokes} (344) was never added. This class pins
 * both client-to-endpoint types against the descriptor, so the next new type cannot drift the same way.
 */
class PluginsMdFeignCatalogTest {

    private static String pluginsMd() throws Exception {
        String configured = System.getProperty("er.reactor.root");
        Path root = (configured == null || configured.isBlank() ? Path.of("..") : Path.of(configured)).toRealPath();
        Path doc = root.resolve("PLUGINS.md");
        assertThat(doc).as("PLUGINS.md at the reactor root").isRegularFile();
        return Files.readString(doc, StandardCharsets.UTF_8);
    }

    // Kills TQ-005 plant 13 (catalog row dropped); evidence/sabotage.txt.
    @Test
    void theSpringBeansCatalogRowNamesEveryLinkTypeItsDescriptorDeclares() throws Exception {
        String row = pluginsMd().lines().filter(line -> line.startsWith("| `spring-beans` |")).findFirst()
                .orElseThrow(() -> new AssertionError("no spring-beans catalog row"));
        List<String> declared = new io.effective.retrieval.plugin.spring.SpringBeansRetrievalPlugin()
                .descriptor().linkTypes();

        assertThat(declared).contains("feign.http.invokes", "spring.http.invokes");
        for (String type : declared) {
            assertThat(row).as("catalog row names `" + type + "`").contains("`" + type + "`");
        }
    }

    @Test
    void theFeignParagraphStatesTheMatchRuleAndItsLimits() throws Exception {
        String doc = pluginsMd();
        int at = doc.indexOf("**Native Feign request lines");
        assertThat(at).as("the native Feign paragraph").isPositive();
        String paragraph = doc.substring(at, Math.min(doc.length(), at + 2500));

        assertThat(paragraph).contains("@RequestLine", "jaxrs.endpoint", "spring.endpoint", "derivedHttpMethods",
                "INFERRED", "feign.http.invokes_ambiguous", "feign.request_line_not_literal");
        assertThat(paragraph).as("the limits are stated").contains("base URL", "constant", "template");
    }
}
