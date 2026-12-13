package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Feature 455 (FR-001 step 2, plan D3), opt-in with {@code -Der.measure.graph.snapshots=<dir>} holding step 1's
 * snapshot copies. It runs feature 342's {@link SnapshotColumnHeapWalker} once per snapshot: the retained bytes
 * of the SERVING snapshot, per column, with N/D/C cardinality. The walker's exact LEFT == RIGHT identity is
 * asserted, so an omitted or double-charged column fails rather than skewing a share. Output: {@code census.json}.
 */
@EnabledIfSystemProperty(named = "er.measure.graph.snapshots", matches = ".+")
class SnapshotHeapCensusMeasurement {

    @Test
    void census() throws Exception {
        Path dir = Path.of(System.getProperty("er.measure.graph.snapshots"));
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("feature", "455-graph-cluster-allocation");
        report.put("step", "2-census");
        report.put("head", System.getProperty("er.measure.head", "unknown"));
        Map<String, Object> corpora = new LinkedHashMap<>();
        for (String corpus : List.of("synthetic-2000", "repo-6")) {
            Path path = dir.resolve(corpus + ".json");
            InMemoryGraphSnapshot snapshot = (InMemoryGraphSnapshot) new GraphSnapshotStore().load(path);
            SnapshotColumnHeapWalker.CensusRun run = SnapshotColumnHeapWalker.run(snapshot);
            assertThat(run.identityHolds()).as(corpus + " LEFT == RIGHT").isTrue();
            Map<String, Object> columns = new LinkedHashMap<>();
            for (SnapshotColumnHeapWalker.ColumnRow column : run.census().columns()) {
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("bytes", column.exclusiveBytes());
                if (column.cardinality() != null) {
                    c.put("n", column.cardinality().n());
                    c.put("d", column.cardinality().d());
                    c.put("c", column.cardinality().c());
                }
                columns.put(column.name(), c);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("artifacts", snapshot.artifactCount());
            row.put("links", snapshot.linkCount());
            row.put("onDiskBytes", Files.size(path));
            row.put("left", run.leftTotal());
            row.put("right", run.rightTotal());
            row.put("reachedObjects", run.reachedObjectCount());
            row.put("columns", columns);
            corpora.put(corpus, row);
            System.out.println("CENSUS455-MEASURE " + corpus + "\n" + SnapshotColumnHeapWalker.renderTable(run));
        }
        report.put("corpora", corpora);
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(dir.resolve("census.json").toFile(),
                report);
    }
}
