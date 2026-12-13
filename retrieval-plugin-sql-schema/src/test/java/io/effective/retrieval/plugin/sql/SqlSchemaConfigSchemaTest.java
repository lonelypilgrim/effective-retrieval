package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 100 T031 — FR-007 / D-3: sql-schema is DEFERRED and declares NO configSchema.
 *
 * <p>sql-schema uses a bespoke {@code SqlSchemaConfig} extension mechanism; folding it into
 * the 100 descriptor schema is a separate refactor. It therefore declares NO configSchema in 100
 * and is skipped by FR-007 (declared-set == keys-read) and unknown-key validation. It returns
 * an empty knob list from introspection (FR-010).
 */
class SqlSchemaConfigSchemaTest {

    private final PluginDescriptor descriptor = new SqlSchemaRetrievalPlugin().descriptor();

    @Test
    void sqlSchemaDecloresNoConfigSchemaBecauseItIsDeferred() {
        // D-3: sql-schema is deferred from feature 100. It MUST declare NO configSchema.
        assertThat(descriptor.configSchema())
                .as("sql-schema must declare NO configSchema in feature 100 (D-3 deferred)")
                .isEmpty();
    }

    @Test
    void unknownKeyValidationIsSkippedForSqlSchema() {
        // FR-010: empty schema ⇒ validator skips it (no false positives from bespoke SqlSchemaConfig keys).
        assertThat(descriptor.configSchema()).isEmpty();
    }
}
