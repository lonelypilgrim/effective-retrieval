package contract;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.PluginLifecycleRecord;
import io.effective.retrieval.core.api.model.PluginLifecycleState;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.plugin.PluginLifecycleService;
import io.effective.retrieval.mcp.tools.PluginMetadataTools;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 372 (US1 / TQ-007) — this contract previously pinned the HARDCODED roster as expected
 * behaviour:
 *
 * <pre>
 *   containsExactly("java-source:DOCUMENTATION_REGISTERED:...",
 *                   "spring-beans:DOCUMENTATION_REGISTERED:...")
 * </pre>
 *
 * <p>Two entries, against 24 plugins resolvable in this module and 25 on the distribution. It was
 * rewritten against discovery in the same commit as the fix, visibly, rather than deleted.
 *
 * <p><b>Feature 377 / ROADMAP {@code #264} — rewired off the deleted method.</b>
 * {@code PluginMetadataTools.lifecycleRecords()} had ZERO production callers and did a second
 * {@code discover()} pass for data {@code roster()} already derives; 372's own FR-009 rule — "no
 * production caller → delete rather than correct" — deleted {@code listPlugins()} and
 * {@code listPluginTools()} on exactly that basis and left this one behind. This class is its only
 * caller and moves to the live path.
 *
 * <p><b>A narrowing is a deletion, so the assertion set is stated rather than assumed.</b> The old
 * class asserted three properties: (1) the record set equals in-process discovery; (2) every record's
 * {@code state} is a computed {@code PluginLifecycleState}; (3) every record's
 * {@code classloaderIsolationMode} is the fixed string. {@code roster()} serves
 * {@link PluginMetadataTools.PluginSummary}, which carries {@code pluginId}, {@code version},
 * {@code state} and {@code diagnostics} but <b>not</b> {@code classloaderIsolationMode} — that field
 * is not on the served surface at all. Property (3) is therefore re-asserted against
 * {@link PluginLifecycleService} directly, which is where it is computed and where the deleted method
 * read it from: <b>same computation, same population, nothing dropped</b>. Rewiring (3) to the roster
 * and quietly losing it would have been the fold that silently removes the only cover for a
 * behaviour — 372's most instructive defect.
 */
class PluginLifecycleMetadataContractTest {

    private static Set<String> discoveredIds() {
        return discoveredDescriptors().stream()
                .map(PluginDescriptor::id)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static List<PluginDescriptor> discoveredDescriptors() {
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .map(RetrievalPlugin::descriptor)
                .toList();
    }

    /** Property (1), unchanged in substance: the roster equals in-process discovery. */
    @Test
    @DisplayName("the served roster covers every discovered plugin — never a literal set")
    void mcpPluginMetadataExposesEveryDiscoveredPlugin() {
        Set<String> discovered = discoveredIds();

        assertThat(discovered)
                .as("discovery must find plugins, or the comparison below proves nothing")
                .isNotEmpty();

        assertThat(new PluginMetadataTools().roster().plugins())
                .extracting(PluginMetadataTools.PluginSummary::pluginId)
                .as("the served roster must equal discovery in this process — never a literal set, "
                        + "which would be correct in one module and wrong in the other two")
                .containsExactlyInAnyOrderElementsOf(discovered);
    }

    /** Property (2), plus {@code version} and {@code diagnostics}, on the surface that is served. */
    @Test
    @DisplayName("every served summary carries a computed state, a version and a diagnostics list")
    void everySummaryCarriesAComputedState() {
        List<PluginMetadataTools.PluginSummary> plugins = new PluginMetadataTools().roster().plugins();

        assertThat(plugins).isNotEmpty();
        assertThat(plugins).allSatisfy(plugin -> {
            assertThat(plugin.state())
                    .as("%s: state is computed by PluginLifecycleService, not asserted here",
                            plugin.pluginId())
                    .isIn(PluginLifecycleState.DOCUMENTATION_REGISTERED.name(),
                            PluginLifecycleState.FAILED.name());
            assertThat(plugin.version()).as("%s: version", plugin.pluginId()).isNotBlank();
            assertThat(plugin.diagnostics())
                    .as("%s: diagnostics. Diff gate r1, Optional 4 — asserted EMPTY, not merely "
                            + "non-null: every plugin resolvable here has its required dependencies "
                            + "satisfied, so a non-empty list means a real dependency regression or a "
                            + "duplicated plugin id, and `isNotNull` could never have said so",
                            plugin.pluginId())
                    .isEmpty();
        });
    }

    /**
     * Property (3), re-asserted at its source. {@code classloaderIsolationMode} is not on the served
     * surface, so it is checked against {@link PluginLifecycleService} over the same discovered
     * population the roster uses — the same computation the deleted method exposed.
     */
    @Test
    @DisplayName("every lifecycle record still carries the fixed isolation mode — the property roster() cannot show")
    void everyRecordCarriesTheIsolationMode() {
        List<PluginLifecycleRecord> records =
                new PluginLifecycleService().evaluate(discoveredDescriptors());

        assertThat(records)
                .as("an empty population would make the assertion below vacuous")
                .isNotEmpty();
        assertThat(records).allSatisfy(record -> assertThat(record.classloaderIsolationMode())
                .as("%s: isolation mode", record.pluginId())
                .isEqualTo("isolated-plugin-classloader-parent-first-core"));
        assertThat(records)
                .extracting(PluginLifecycleRecord::pluginId)
                .as("...over the SAME population the roster covers, so this is not a narrower check")
                .containsExactlyInAnyOrderElementsOf(discoveredIds());
    }

    /**
     * FR-019 / SC-009 — the absence check, <b>qualified to {@code PluginMetadataTools}</b>.
     *
     * <p>{@code retrieval-core-api/…/PluginLifecycleDiagnosticsProvider} declares the identical
     * {@code lifecycleRecords()} signature, has zero implementers and zero callers, and is
     * deliberately KEPT (FR-022): it is a published core-api SPI and removing it is a contract
     * decision, filed as successor {@code #274}. An unqualified repo-wide grep would make this
     * criterion unsatisfiable, so the scan skips that one declaring file by name and reports any other
     * mention.
     */
    @Test
    @DisplayName("SC-009: PluginMetadataTools.lifecycleRecords has no declaration and no callers")
    void pluginMetadataToolsNoLongerDeclaresLifecycleRecords() throws Exception {
        Path root = ContractSnapshotSupport.projectRoot();
        Path keptSpi = root.resolve(
                "retrieval-core-api/src/main/java/io/effective/retrieval/core/api/plugin/"
                        + "PluginLifecycleDiagnosticsProvider.java");

        assertThat(keptSpi)
                .as("FR-022 keeps this SPI, so the exclusion below names a file that must EXIST — an "
                        + "exclusion for a missing file would silently widen the scan to nothing")
                .exists();

        List<String> mentions;
        try (Stream<Path> tree = Files.walk(root)) {
            mentions = tree
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !path.toString().contains("/target/"))
                    .filter(path -> !path.toString().contains("/.claude/"))
                    .filter(path -> !path.equals(keptSpi))
                    .filter(path -> !path.endsWith("PluginLifecycleMetadataContractTest.java"))
                    .filter(path -> !codeMentions(path).isEmpty())
                    .map(path -> root.relativize(path).toString())
                    .sorted()
                    .toList();
        }

        assertThat(mentions)
                .as("PluginMetadataTools.lifecycleRecords() is deleted; nothing may declare or call it. "
                        + "PluginLifecycleDiagnosticsProvider is excluded BY NAME because FR-022 keeps "
                        + "it, and this class is excluded because this sentence names the method")
                .isEmpty();
        Path tools = root.resolve(
                "retrieval-mcp/src/main/java/io/effective/retrieval/mcp/tools/PluginMetadataTools.java");
        assertThat(codeMentions(tools))
                .as("and no CODE line of the class the criterion names mentions it; the javadoc that "
                        + "explains WHY it was deleted is documentation, not a declaration, and must "
                        + "not be scanned as one")
                .isEmpty();
        assertThat(Files.readString(tools))
                .as("...while the explanation itself is required to survive, so this scan can never be "
                        + "satisfied by deleting the record of the decision")
                .contains("deleted {@code lifecycleRecords()}");
    }

    /**
     * Lines of {@code file} that mention the symbol in CODE — javadoc, block-comment continuations and
     * {@code //} comments are excluded. Scanning raw file text instead would make this criterion
     * unsatisfiable the moment anyone documents the deletion, which is the opposite of what it wants.
     */
    private static List<String> codeMentions(Path file) {
        try {
            return Files.readString(file).lines()
                    .filter(line -> line.contains("lifecycleRecords"))
                    .filter(line -> {
                        String trimmed = line.strip();
                        return !trimmed.startsWith("*") && !trimmed.startsWith("//")
                                && !trimmed.startsWith("/*");
                    })
                    .toList();
        } catch (Exception e) {
            throw new IllegalStateException("cannot read " + file, e);
        }
    }
}
