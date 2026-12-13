package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T020 / FR-013/FR-015, TQ items 8/10) — the {@code risk} block is byte-deterministic across
 * shuffled link insertion order, and the NEW dataRisk/entrypoint reads NEVER touch
 * {@code linksUnboundedScan()} (the throwing-double bounded-path audit extended to the risk reads).
 */
class FixContextReadModelRiskBoundedDeterminismTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final FixContextReadModel model = new FixContextReadModel();

    private static final String SUBJECT = "java.method:com.example.Obs#setPerson(Person)";
    private static final String TYPE = "java.class:com.example.Obs";
    private static final String TYPE_FQN = "com.example.Obs";

    /** A full entity + has_risk + entrypoint + neighbors graph that exercises EVERY new bounded read. */
    private static GraphSnapshot richGraph(boolean reversed) {
        FixContextFixtures.Builder b = FixContextFixtures.builder();
        // Adding in two orders proves the SORT/derivation drives the deterministic risk output.
        if (!reversed) {
            b.add(SUBJECT, "java.method", "setPerson", "a/Obs.java")
                    .add(TYPE, "java.class", TYPE_FQN, "a/Obs.java")
                    .add("jpa.entity:" + TYPE_FQN, "jpa.entity", TYPE_FQN, "a/Obs.java")
                    .add("db.table:obs", "db.table", "obs", "db/obs.sql")
                    .add("migration.risk:x", "migration.risk", "DEPRECATED", "a/Obs.java")
                    .add("web.servlet:s", "web.servlet", "S", "web.xml")
                    .add("java.method:dao#save", "java.method", "save", "Dao.java")
                    .add("java.method:c#x", "java.method", "x", "C.java");
        } else {
            b.add("java.method:c#x", "java.method", "x", "C.java")
                    .add("java.method:dao#save", "java.method", "save", "Dao.java")
                    .add("web.servlet:s", "web.servlet", "S", "web.xml")
                    .add("migration.risk:x", "migration.risk", "DEPRECATED", "a/Obs.java")
                    .add("db.table:obs", "db.table", "obs", "db/obs.sql")
                    .add("jpa.entity:" + TYPE_FQN, "jpa.entity", TYPE_FQN, "a/Obs.java")
                    .add(TYPE, "java.class", TYPE_FQN, "a/Obs.java")
                    .add(SUBJECT, "java.method", "setPerson", "a/Obs.java");
        }
        b.declares(TYPE, SUBJECT)
                .mapsTo("jpa.entity:" + TYPE_FQN, "db.table:obs")
                .hasRisk(SUBJECT, "migration.risk:x")
                .webHandledBy("web.servlet:s", TYPE)
                .calls("java.method:c#x", SUBJECT, Confidence.INFERRED, "exact-member", 1)
                .calls(SUBJECT, "java.method:dao#save", Confidence.HEURISTIC, "declaring-class-fallback", 1);
        return b.build();
    }

    @Test
    void riskBlockIsByteEqualRegardlessOfInsertionOrder() throws Exception {
        String forward = JSON.writeValueAsString(model.assemble(richGraph(false), SUBJECT).risk());
        String reversed = JSON.writeValueAsString(model.assemble(richGraph(true), SUBJECT).risk());
        assertThat(forward).isEqualTo(reversed);
    }

    @Test
    void newRiskReadsNeverTriggerUnboundedScan() {
        GraphSnapshot guarded = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "setPerson", "a/Obs.java")
                .add(TYPE, "java.class", TYPE_FQN, "a/Obs.java")
                .add("jpa.entity:" + TYPE_FQN, "jpa.entity", TYPE_FQN, "a/Obs.java")
                .add("db.table:obs", "db.table", "obs", "db/obs.sql")
                .add("migration.risk:x", "migration.risk", "DEPRECATED", "a/Obs.java")
                .add("web.servlet:s", "web.servlet", "S", "web.xml")
                .declares(TYPE, SUBJECT)
                .mapsTo("jpa.entity:" + TYPE_FQN, "db.table:obs")
                .hasRisk(SUBJECT, "migration.risk:x")
                .webHandledBy("web.servlet:s", TYPE)
                .buildNoUnboundedScan();
        // Throws AssertionError if any risk read used linksUnboundedScan().
        assertThat(model.assemble(guarded, SUBJECT).risk()).isNotNull();
    }
}
