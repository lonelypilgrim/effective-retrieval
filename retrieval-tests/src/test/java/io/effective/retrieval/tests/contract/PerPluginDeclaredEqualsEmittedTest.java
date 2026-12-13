package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 178 (T018/T024 US3, FR-004b/FR-016): the per-plugin emitted⊆declared golden. Indexing the
 * cross-plugin fixture through the REAL coordinator, every emitted {@link Link} is grouped by its
 * producing plugin id and asserted to be in THAT plugin's declared {@code linkTypes()} — localized so a
 * failure points at the offending plugin (this is the gate that would have caught the sql-schema dead
 * {@code reads}/{@code writes} drift). Plugins the small fixture cannot synthesize are documented
 * exceptions (they emit nothing here → trivially pass; the corpus-wide vocabulary equality is locked by
 * {@link io.effective.retrieval.tests.EdgeTypeRegistryQueryTest}).
 */
class PerPluginDeclaredEqualsEmittedTest {

    @TempDir
    static Path projectRoot;

    private static GraphSnapshot snapshot;
    private static Map<String, Set<String>> declaredByPlugin;
    private static Map<String, String> linkTypeToOwner;

    @BeforeAll
    static void indexOnce() throws Exception {
        var plugins = ContractFixture.plugins();
        snapshot = ContractFixture.indexCrossPluginFixture(projectRoot, plugins);

        declaredByPlugin = new TreeMap<>();
        linkTypeToOwner = new TreeMap<>();
        for (RetrievalPlugin plugin : plugins) {
            PluginDescriptor descriptor = plugin.descriptor();
            Set<String> declared = new TreeSet<>(descriptor.linkTypes());
            declaredByPlugin.put(descriptor.id(), declared);
            for (String type : declared) {
                linkTypeToOwner.put(type, descriptor.id());
            }
        }
    }

    @Test
    void everyEmittedLinkTypeIsDeclaredByItsProducingPlugin() {
        // Group the emitted (producer -> set-of-emitted-types) once.
        Map<String, Set<String>> emittedByProducer = new TreeMap<>();
        snapshot.linksUnboundedScan().forEach(link ->
                emittedByProducer.computeIfAbsent(link.producer(), k -> new TreeSet<>()).add(link.type()));

        Map<String, Set<String>> violations = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> entry : emittedByProducer.entrySet()) {
            String producer = entry.getKey();
            // Manual links are core-produced (retrieval-profile); they use the manual.* / known-engine
            // policy, not a plugin's declared set — skip them here (covered by ManualLinkKnownTypePolicyTest).
            if (!declaredByPlugin.containsKey(producer)) {
                continue;
            }
            Set<String> declared = declaredByPlugin.get(producer);
            for (String type : entry.getValue()) {
                if (!declared.contains(type)) {
                    violations.computeIfAbsent(producer, k -> new TreeSet<>()).add(type);
                }
            }
        }

        assertThat(violations)
                .as("every emitted link type must be declared by its producing plugin (FR-004b); "
                        + "emitted-but-undeclared = %s", violations)
                .isEmpty();
    }

    @Test
    void liquibaseDeclaresChangesetCreatesTableAndNoArtifactKindLeaks() {
        // FR-016 verify-and-assert: changeset.creates_table is declared in linkTypes() and is emitted; no
        // artifact-kind string (db.table / the changeset kind) leaks into the linkTypes() slot.
        Set<String> declared = declaredByPlugin.get("liquibase");
        assertThat(declared).contains("changeset.creates_table");
        assertThat(declared).doesNotContain("db.table", "liquibase.changeset");

        boolean emittedCreatesTable = false;
        for (Link l : snapshot.linksUnboundedScan()) {
            if ("changeset.creates_table".equals(l.type()) && "liquibase".equals(l.producer())) {
                emittedCreatesTable = true;
                break;
            }
        }
        assertThat(emittedCreatesTable).as("liquibase emits changeset.creates_table over the fixture").isTrue();
    }

    @Test
    void sqlSchemaNoLongerDeclaresDeadReadsWrites() {
        // FR-016: after the drop, sql-schema declares only its reverse table.* types. reads/writes are
        // owned by the persistence-sink plugins — mybatis AND, since feature 256, ofbiz-entity, AND since
        // feature 288, properties (config-SQL persistence sink) (permitted by the Constitution II
        // pre-public rider). sql-schema must NOT re-declare them.
        Set<String> sqlSchema = declaredByPlugin.get("sql-schema");
        // Feature 509 (FR-010) added the two SQL script edges; reads/writes stay undeclared.
        assertThat(sqlSchema).containsExactly("script.creates_table", "script.references_table",
                "table.read_by", "table.written_by");

        Set<String> readsOwners = declaredByPlugin.entrySet().stream()
                .filter(e -> e.getValue().contains("reads"))
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
        Set<String> writesOwners = declaredByPlugin.entrySet().stream()
                .filter(e -> e.getValue().contains("writes"))
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
        // Feature 288: properties additively co-declares BOTH reads and writes (config-SQL persistence sink).
        assertThat(readsOwners).containsExactly("mybatis", "ofbiz-entity", "properties");
        // Feature 263: entrypoint-xml additively co-declares `writes` (the entity-auto service entrypoint →
        // db.table persistence terminal).
        assertThat(writesOwners).containsExactly("entrypoint-xml", "mybatis", "ofbiz-entity", "properties");
    }
}
