package io.effective.retrieval.core.runtime.fixcontext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 086 — plugin-first guard (AC-011, FR-015). The pure read model, its value record, and the shared
 * service reference ONLY registered namespaced kind/link STRINGS; they MUST NOT import any
 * {@code io.effective.retrieval.plugin.*} package. A static source scan catches an accidental plugin coupling.
 */
class FixContextReadModelImportGuardTest {

    private static final List<String> GUARDED = List.of(
            "FixContextReadModel.java",
            "FixContextPacket.java",
            "FixContextService.java",
            // Feature 153/181 — the risk sub-package references kinds/links as namespaced STRINGS only.
            // (ChangeRiskScorer moved to TEST scope as the 181 parity oracle; it is no longer a main source.)
            "risk/RiskBlock.java",
            "risk/SubScore.java",
            "risk/ChangeRiskCodes.java",
            "risk/ChangeRiskWeights.java",
            "risk/RiskRule.java",
            "risk/RiskRuleCodes.java",
            "risk/RiskFacts.java",
            "risk/RiskFactProvider.java",
            "risk/RiskRuleEngine.java",
            "risk/RiskRuleSet.java",
            "risk/DefaultRiskRules.java",
            "risk/RiskRulesConfigLoader.java");

    @Test
    void coreFixContextSourcesDoNotImportAnyPluginPackage() throws IOException {
        Path dir = sourceDir();
        for (String fileName : GUARDED) {
            Path file = dir.resolve(fileName);
            assertThat(Files.exists(file)).as("guarded source present: " + fileName).isTrue();
            List<String> importLines = Files.readAllLines(file).stream()
                    .map(String::strip)
                    .filter(line -> line.startsWith("import "))
                    .toList();
            assertThat(importLines)
                    .as(fileName + " must not import io.effective.retrieval.plugin.*")
                    .noneMatch(line -> line.contains("io.effective.retrieval.plugin"));
        }
    }

    private static Path sourceDir() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.exists(current.resolve("retrieval-core-runtime/pom.xml"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Unable to locate retrieval-core-runtime module root");
        }
        return current.resolve("retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/"
                + "fixcontext");
    }
}
