package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 388 (T002/T003): the base-tree capture of the filter-combination grid, and the pin that
 * says the capture is the pre-feature one.
 *
 * <p>The capture is written only when TWO system properties agree — {@code grid.capture=true} and
 * {@code grid.capture.confirm=<the base sha>} — and the sha is stamped into the file. A single flag
 * that re-blesses an oracle is one stray profile away from making every failure disappear; 385's
 * identity test made the same choice for the same reason. Run it on a scratch worktree of the base,
 * copy the file onto the branch, and never regenerate it there: a capture taken after the change
 * compares the new code with itself.
 */
class FilteredClauseGridCaptureTest {

    static final String BASE = "51367cd20";
    static final String RESOURCE = "/388-captures/grid-head.json";
    static final int CELLS = 50;

    @Test
    void captureHeadGrid() throws IOException {
        if (!"true".equals(System.getProperty("grid.capture"))
                || !BASE.equals(System.getProperty("grid.capture.confirm"))) {
            return; // not a capture run; the pin below is the assertion on an ordinary run
        }
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("base", BASE);
        doc.put("ceiling", QueryShapeBounds.clauseCeiling());
        Map<String, Object> cells = new LinkedHashMap<>();
        for (FilteredClauseGrid.Cell cell : FilteredClauseGrid.cells()) {
            cells.put(cell.key(), FilteredClauseGrid.toMap(FilteredClauseGrid.run(cell)));
        }
        doc.put("cells", cells);
        Path out = Path.of(System.getProperty("grid.capture.out", "target/grid-head.json"));
        Files.createDirectories(out.getParent());
        Files.writeString(out, new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
                .writeValueAsString(doc), StandardCharsets.UTF_8);
        assertThat(cells).hasSize(CELLS);
    }

    @Test
    void theCaptureOnTheBranchIsThePreFeatureOne() throws IOException {
        if ("true".equals(System.getProperty("grid.capture"))) {
            return; // on the base worktree the resource does not exist yet
        }
        try (InputStream in = getClass().getResourceAsStream(RESOURCE)) {
            assertThat(in).as("the base-tree capture must be present on the branch").isNotNull();
            @SuppressWarnings("unchecked")
            Map<String, Object> doc = new ObjectMapper().readValue(in, Map.class);
            assertThat(doc.get("base")).as("captured on the base tree, never regenerated").isEqualTo(BASE);
            assertThat(doc.get("ceiling")).isEqualTo(QueryShapeBounds.clauseCeiling());
            @SuppressWarnings("unchecked")
            Map<String, Object> cells = (Map<String, Object>) doc.get("cells");
            assertThat(cells).hasSize(CELLS);
            // The capture must contain the defect, or it captured nothing: the 20 refusing cells the
            // manual probe measured (measurement/premise-291-cells.txt) all refuse here too.
            long refused = cells.values().stream()
                    .filter(c -> Boolean.TRUE.equals(((Map<?, ?>) c).get("refused"))).count();
            assertThat(refused).as("refusing cells at HEAD").isGreaterThanOrEqualTo(20);
        }
    }
}
