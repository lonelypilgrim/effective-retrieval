package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Feature 455 (FR-004): every link type the shipped plugins declare is accepted by the allocation-free
 * {@code Link} scan, and by the pre-455 pattern kept here as the oracle. {@code LinkTypeValidationTest} covers
 * the language exhaustively up to length five; this covers the real, longer types, with the shipped set.
 */
class ShippedLinkTypeValidationTest {

    private static final Pattern ORACLE = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

    @Test
    void everyShippedLinkTypeIsAcceptedByTheScanAndTheOracle() throws Exception {
        List<RetrievalPlugin> plugins = IndexingPassHarness.plugins();
        assertThat(plugins).hasSize(IndexingPassHarness.distributionPluginModules(IndexingPassHarness.reactorRoot())
                .size());
        TreeSet<String> types = new TreeSet<>();
        plugins.forEach(plugin -> types.addAll(plugin.descriptor().linkTypes()));
        assertThat(types).as("the shipped plugins declare link types").hasSizeGreaterThan(20);
        Evidence evidence = new Evidence("p", "A.java", 1, 1, "s", "r", Confidence.EXACT);
        for (String type : types) {
            assertThat(ORACLE.matcher(type).matches()).as("oracle accepts %s", type).isTrue();
            assertThat(new Link("id", "a:A", "a:B", type, Confidence.EXACT, "r", Map.of(), "p", "g", List.of(evidence))
                    .type()).as("scan accepts %s", type).isEqualTo(type);
        }
    }
}
