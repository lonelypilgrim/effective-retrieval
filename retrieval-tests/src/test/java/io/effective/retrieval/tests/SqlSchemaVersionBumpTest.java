package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.plugin.sql.SqlSchemaRetrievalPlugin;
import org.junit.jupiter.api.Test;

/**
 * Feature 509 (FR-009): sql-schema's artifacts changed (the {@code sql.script} kind and the
 * {@code CREATE TABLE IF NOT EXISTS} identity), so its descriptor version must exceed the merge base's
 * {@code 0.1.0}. An upgraded install's incremental plan then re-extracts on {@code plugin_version_changed}.
 * "Greater than", as in {@link XmlProducerVersionBumpTest}: a later bump passes, a revert fails.
 */
class SqlSchemaVersionBumpTest {

    @Test
    void versionIsGreaterThanTheMergeBase() {
        String version = new SqlSchemaRetrievalPlugin().descriptor().version();

        assertThat(XmlProducerVersionBumpTest.compare(version, "0.1.0"))
                .as("sql-schema version %s must be greater than the merge base's 0.1.0", version)
                .isPositive();
    }
}
