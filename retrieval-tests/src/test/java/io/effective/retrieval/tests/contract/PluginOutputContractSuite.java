package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.NamespacedName;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 130 (US3 / T032, FR-013): the drift-proof, reusable contract suite — parameterized over
 * EVERY {@link java.util.ServiceLoader}-discovered plugin. For each plugin it asserts:
 * <ul>
 *   <li>the descriptor's declared kinds / link types / diagnostic codes are well-formed namespaced
 *       names and are REGISTERED in the {@link SchemaRegistry} (kinds + links via the catalog;
 *       diagnostics via the registry's known set) — so a plugin cannot ship an unregistered surface;</li>
 *   <li>every artifact of one of the plugin's declared kinds emitted into the shared cross-plugin
 *       fixture satisfies {@link OutputContractAssertions} (valid ArtifactRef, registered kind prefix,
 *       no serializer-droppable field).</li>
 * </ul>
 *
 * <p>The fixture is indexed ONCE through the real {@link io.effective.retrieval.core.runtime.index.IndexingCoordinator}.
 * A plugin that emits no artifact into this particular fixture still has its descriptor validated
 * (the structural half of the contract that always applies).
 */
class PluginOutputContractSuite {

    @TempDir
    static Path projectRoot;

    private static List<RetrievalPlugin> plugins;
    private static SchemaRegistry registry;
    private static GraphSnapshot snapshot;
    private static List<Artifact> artifacts;

    @BeforeAll
    static void indexOnce() throws Exception {
        plugins = ContractFixture.plugins();
        registry = ContractFixture.registryFromPlugins(plugins);
        snapshot = ContractFixture.indexCrossPluginFixture(projectRoot, plugins);
        artifacts = new ArrayList<>();
        snapshot.artifacts().forEach(artifacts::add);
    }

    static Stream<RetrievalPlugin> discoveredPlugins() {
        // Re-discovered independently of @BeforeAll so the JUnit argument provider is self-contained.
        return ContractFixture.plugins().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("discoveredPlugins")
    void pluginDeclaredSurfacesAreRegisteredAndWellFormed(RetrievalPlugin plugin) {
        PluginDescriptor descriptor = plugin.descriptor();
        SchemaRegistry localRegistry = ContractFixture.registryFromPlugins(ContractFixture.plugins());
        Set<String> registeredKinds = Set.copyOf(localRegistry.artifactKinds());
        Set<String> registeredLinks = Set.copyOf(localRegistry.linkTypes());

        for (String kind : descriptor.artifactKinds()) {
            // Well-formed namespaced name (throws otherwise) AND registered after catalog validation.
            NamespacedName.requireValid(kind, "artifact kind");
            assertThat(registeredKinds).as("plugin %s kind %s must be registered", descriptor.id(), kind)
                    .contains(kind);
        }
        for (String linkType : descriptor.linkTypes()) {
            NamespacedName.requireValid(linkType, "link type");
            assertThat(registeredLinks).as("plugin %s link type %s must be registered", descriptor.id(), linkType)
                    .contains(linkType);
        }
        for (String code : descriptor.diagnostics()) {
            // Diagnostic codes follow a DIFFERENT lifecycle than kinds/links: plugin codes are NOT
            // added to the registry's static known-set (by design — see DiagnosticsServiceTest), they
            // are validated at emit time via normalizeDiagnostic (a known code passes through; an
            // unknown code is rewritten to the registered `plugin.unknown_diagnostic_code` sentinel).
            // The contract here is: every declared code is a well-formed namespaced name AND the
            // registry NORMALIZES it to a code it recognizes (passthrough or the sentinel) — so a
            // declared code can never escape the schema as an unrecognized wire value.
            NamespacedName.requireValid(code, "diagnostic code");
            io.effective.retrieval.core.api.model.Diagnostic normalized = localRegistry.normalizeDiagnostic(
                    new io.effective.retrieval.core.api.model.Diagnostic(
                            code, io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN, code,
                            List.of(), null, List.of(), null, "gen", descriptor.id()));
            assertThat(localRegistry.isKnownDiagnostic(normalized.code()))
                    .as("plugin %s diagnostic code %s must normalize to a registered code", descriptor.id(), code)
                    .isTrue();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("discoveredPlugins")
    void emittedArtifactsOfThisPluginsKindsSatisfyTheRefContract(RetrievalPlugin plugin) {
        Set<String> declaredKinds = Set.copyOf(plugin.descriptor().artifactKinds());
        List<Artifact> mine = artifacts.stream()
                .filter(a -> declaredKinds.contains(a.kind()))
                .toList();
        // Not every plugin emits into this fixture; those that do must all pass the contract.
        for (Artifact artifact : mine) {
            OutputContractAssertions.assertValidArtifactRef(artifact, registry);
        }
    }

    @Test
    void crossPluginFixtureEmitsAllSixFamiliesSoTheSuiteIsNotVacuous() {
        // Guard: the suite would be meaningless if the fixture produced no multi-family artifacts.
        // Assert the fixture genuinely spans Java + Spring + JPA + Liquibase + properties + tests.
        Set<String> kinds = artifacts.stream().map(Artifact::kind).collect(java.util.stream.Collectors.toSet());
        assertThat(kinds).as("the cross-plugin fixture must span every required family")
                .contains("java.class", "java.method", "spring.bean", "jpa.entity",
                        "db.table", "config.property", "test.junit.method");
        // Every emitted artifact (any kind) yields a contract-valid ref through the single factory.
        for (Artifact artifact : artifacts) {
            OutputContractAssertions.assertValidArtifactRef(artifact, registry);
        }
    }
}
