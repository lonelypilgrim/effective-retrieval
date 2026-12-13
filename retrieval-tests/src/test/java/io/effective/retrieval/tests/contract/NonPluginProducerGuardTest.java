package io.effective.retrieval.tests.contract;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 355 (FR-009). {@code Artifact.producer()} and plugin ids are two namespaces that coincide
 * almost everywhere, and the incremental reload used to assume they coincide everywhere. They do not,
 * and the cost of the assumption was every config-SQL {@code db.table} and every link into it,
 * destroyed silently on every incremental re-index (ROADMAP #217).
 *
 * <p>The reload no longer makes that assumption. This test exists so the NEXT producer string that
 * leaves the plugin-id namespace is a decision somebody takes deliberately, rather than a discovery
 * someone makes two features later from an OOM stack. It enumerates every {@code PRODUCER} constant
 * declared in a plugin module and requires each to be either a declared plugin id or an explicitly
 * acknowledged exception.
 *
 * <p><b>This is a source sweep on purpose.</b> A behavioural test can only exercise the plugins that
 * exist; the failure mode is a plugin added later, and the only thing that sees a plugin added later
 * is a scan. It cannot be a RUNTIME check either: a runtime rule would have to ban {@code sqlconfig},
 * which FR-007 requires the product to keep because the string is public contract — it appears in
 * evidence, in {@code byProducer} manifest counts, and the {@code tableProvenance} distinction
 * depends on it.
 */
class NonPluginProducerGuardTest {

    private static final Path REPOSITORY_ROOT = Path.of("..");

    private static final Pattern PRODUCER_CONSTANT =
            Pattern.compile("String\\s+(?:XML_)?PRODUCER\\s*=\\s*\"([^\"]+)\"");

    /**
     * A plugin's id is its module name minus the {@code retrieval-plugin-} prefix — the convention
     * every module in the tree follows. Read from the directory rather than from the descriptor
     * because descriptors are built several different ways (literal, constant, helper) and a regex
     * over them silently under-reports, which would make honest producers look like violations.
     */
    private static String pluginIdOf(Path moduleSourceRoot) {
        return moduleSourceRoot.getParent().getParent().getParent().getFileName().toString()
                .substring("retrieval-plugin-".length());
    }

    /**
     * Producer strings that are deliberately NOT plugin ids. Each one is a graph-visible contract that
     * would cost a migration to change, and each is safe only because the reload rule keys on the
     * FILE's recorded producers rather than the artifact's.
     *
     * <p>Adding a row here is the decision this test exists to force, and the question that decision
     * has to answer is: <b>is the plugin that mints this producer per-file-safe?</b>
     * {@code IndexingCoordinator.reloadsEveryCachedArtifact} treats an unrecognised producer as
     * ignorable because the owning plugin's own safety is recorded beside it on the same file — which
     * holds only while the owning plugin also stamps artifacts under its own id, or mints no artifacts
     * at all. A NON-per-file-safe plugin minting artifacts under a synthetic producer alone would be
     * invisible to that veto; the residual is pinned in
     * {@code IncrementalReloadProducerRuleTest.anUnsafePluginsSyntheticProducerWouldNotBeSeen}.
     */
    private static final Set<String> ACKNOWLEDGED_NON_PLUGIN_PRODUCERS = Set.of(
            // feature 288: config-SQL-derived db.table, minted by the `properties` plugin. Kept
            // distinct because feature 247's cross-producer merge rule and the tableProvenance field
            // both depend on telling it apart from the plugin's own config.property output.
            "sqlconfig",
            // feature 1xx: Spring XML injection links, emitted by the `spring-beans` plugin. Links are
            // never reloaded from the cache, so this one has never been able to cause the #217 loss —
            // but it is the same shape and would if it ever minted artifacts.
            "spring.xml");

    private static List<Path> pluginSources() throws IOException {
        try (Stream<Path> modules = Files.list(REPOSITORY_ROOT)) {
            return modules
                    .filter(module -> module.getFileName().toString().startsWith("retrieval-plugin-"))
                    .map(module -> module.resolve("src/main/java"))
                    .filter(Files::isDirectory)
                    .sorted()
                    .toList();
        }
    }

    @Test
    void everyPluginProducerIsAPluginIdOrAnAcknowledgedException() throws IOException {
        Set<String> declaredPluginIds = new TreeSet<>();
        Set<String> declaredProducers = new TreeSet<>();
        List<String> roots = new ArrayList<>();

        for (Path root : pluginSources()) {
            roots.add(root.toString());
            declaredPluginIds.add(pluginIdOf(root));
            try (Stream<Path> sources = Files.walk(root)) {
                for (Path source : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                    Matcher producers = PRODUCER_CONSTANT.matcher(Files.readString(source));
                    while (producers.find()) {
                        declaredProducers.add(producers.group(1));
                    }
                }
            }
        }

        assertThat(roots)
                .as("a shrinking module list would narrow this guard silently rather than fail it")
                .hasSizeGreaterThanOrEqualTo(20);
        assertThat(declaredPluginIds)
                .as("the scan must actually find plugin descriptors, or every producer looks unknown")
                .hasSizeGreaterThanOrEqualTo(10);

        Set<String> unexplained = new TreeSet<>(declaredProducers);
        unexplained.removeAll(declaredPluginIds);
        unexplained.removeAll(ACKNOWLEDGED_NON_PLUGIN_PRODUCERS);

        assertThat(unexplained)
                .as("a producer string that is neither a plugin id nor an acknowledged exception. "
                        + "Before adding it to ACKNOWLEDGED_NON_PLUGIN_PRODUCERS, check that "
                        + "IndexingCoordinator.reloadsEveryCachedArtifact still covers it — the rule "
                        + "tolerates an unrecognised producer only because the owning plugin's safety "
                        + "is recorded beside it on the same file")
                .isEmpty();
    }

    /** The exceptions must stay real: an acknowledged string nobody declares any more is stale. */
    @Test
    void everyAcknowledgedExceptionIsStillDeclaredSomewhere() throws IOException {
        Set<String> declaredProducers = new TreeSet<>();
        for (Path root : pluginSources()) {
            try (Stream<Path> sources = Files.walk(root)) {
                for (Path source : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                    Matcher producers = PRODUCER_CONSTANT.matcher(Files.readString(source));
                    while (producers.find()) {
                        declaredProducers.add(producers.group(1));
                    }
                }
            }
        }
        assertThat(declaredProducers).containsAll(ACKNOWLEDGED_NON_PLUGIN_PRODUCERS);
    }
}
