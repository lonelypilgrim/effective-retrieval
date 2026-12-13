package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.schema.EdgeTypeDescriptor;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/**
 * Feature 178 (T020/US3, FR-016): after dropping the dead {@code reads}/{@code writes} from sql-schema's
 * declaration, sql-schema declares ONLY its reverse {@code table.read_by}/{@code table.written_by} types,
 * while {@code reads}/{@code writes} remain KNOWN to the registry via the mybatis declaration (so manual
 * links keyed on them are unaffected). The reverse-link EMISSION itself is covered byte-for-byte by
 * {@code SqlSchemaReverseLinkExtractorTest} in the sql-schema module; this asserts the registry view.
 */
class SqlSchemaEmissionParityTest {

    private static EdgeTypeRegistry buildRegistry() {
        List<PluginDescriptor> descriptors = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .map(RetrievalPlugin::descriptor)
                .toList();
        return EdgeTypeRegistry.build(descriptors, new SchemaRegistry());
    }

    @Test
    void sqlSchemaOwnsOnlyTheReverseTableTypes() {
        EdgeTypeRegistry registry = buildRegistry();
        assertThat(registry.lookup("table.read_by").orElseThrow().owningPlugins()).containsExactly("sql-schema");
        assertThat(registry.lookup("table.written_by").orElseThrow().owningPlugins()).containsExactly("sql-schema");
    }

    @Test
    void readsAndWritesRemainKnownAndAreOwnedByMybatisAndOfbizEntity() {
        EdgeTypeRegistry registry = buildRegistry();

        assertThat(registry.isKnownType("reads")).isTrue();
        assertThat(registry.isKnownType("writes")).isTrue();

        // Feature 256: the ofbiz-entity plugin joins mybatis as a producer of reads/writes (OFBiz
        // delegator-call edges). Permitted by the Constitution II pre-public rider (no version bump).
        // Feature 263: entrypoint-xml joins as an ADDITIVE co-producer of `writes` (the entity-auto service
        // entrypoint → db.table persistence terminal). Feature 288: properties ADDITIONALLY co-produces
        // BOTH reads and writes (config-SQL persistence sink). Owner lists stay sorted.
        EdgeTypeDescriptor reads = registry.lookup("reads").orElseThrow();
        EdgeTypeDescriptor writes = registry.lookup("writes").orElseThrow();
        assertThat(reads.owningPlugins()).containsExactly("mybatis", "ofbiz-entity", "properties");
        assertThat(writes.owningPlugins())
                .containsExactly("entrypoint-xml", "mybatis", "ofbiz-entity", "properties");
    }
}
