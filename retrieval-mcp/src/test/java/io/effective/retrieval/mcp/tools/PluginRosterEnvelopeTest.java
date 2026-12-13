package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.PluginLifecycleRecord;
import io.effective.retrieval.core.api.model.PluginLifecycleState;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 372 — FR-004 (ordering), FR-006 (unmet dependencies), FR-008 (duplicate ids) exercised
 * against <b>synthetic lifecycle records</b> through the {@code summariesFrom} seam.
 *
 * <p><b>Co-located in the {@code tools} package on purpose.</b> {@code summariesFrom} is
 * package-private, and the alternative was widening it to {@code public} so a test in another package
 * could reach it. Feature 371 recorded the cost of that habit and deleted two such concessions rather
 * than accumulate more: a seam made public for a test is a seam any caller may then use.
 *
 * <p><b>Why synthetic input is mandatory here, and not a convenience.</b> The live classpath declares
 * no tools, no duplicate ids and no unmet dependencies, so every rule below would pass <i>vacuously</i>
 * against real discovery — a control that cannot fail because its input can never carry the defect.
 * The pre-impl gate caught precisely that shape in the first ordering test, which permuted
 * {@code ServiceLoader} order (reshuffling <i>plugins</i>, never the nested lists it claimed to check)
 * and could not have failed if the nested sort were deleted outright.
 */
class PluginRosterEnvelopeTest {

    private final PluginMetadataTools tools = new PluginMetadataTools();

    private static PluginLifecycleRecord record(String id, String version, List<String> tools,
                                                List<String> diagnostics, PluginLifecycleState state) {
        return new PluginLifecycleRecord(id, version, "[0.1,1.0)",
                List.of("java.class"), List.of("calls"), tools, List.of(),
                "isolated-plugin-classloader-parent-first-core", state, diagnostics);
    }

    // ------------------------------------------------------------------ FR-004 ordering

    @Test
    @DisplayName("FR-004: nested lists are sorted, from an input whose nested lists are UNSORTED")
    void nestedListsAreSorted() {
        List<PluginMetadataTools.PluginSummary> served = tools.summariesFrom(List.of(
                record("alpha", "1.0", List.of("zeta", "alpha_tool", "mid"),
                        List.of("z.diag", "a.diag"), PluginLifecycleState.DOCUMENTATION_REGISTERED)));

        assertThat(served).hasSize(1);
        assertThat(served.get(0).toolNames())
                .as("toolNames must be sorted — plugin-id order alone does not order nested lists, and "
                        + "unordered here means HASH-ordered, the 173 hash-seed lesson")
                .containsExactly("alpha_tool", "mid", "zeta");
        assertThat(served.get(0).diagnostics())
                .as("diagnostics must be sorted for byte-identity")
                .containsExactly("a.diag", "z.diag");
    }

    @Test
    @DisplayName("FR-004: the roster is sorted by pluginId, from records supplied in REVERSE order")
    void rosterIsSortedByPluginId() {
        // The control that narrowing the previous test deleted: set EQUALITY cannot fail on an
        // unsorted roster, and nothing else goes red if the sort is skipped and CI's discovery order
        // happens to be stable — the byte-identity flake FR-004 exists to prevent.
        List<PluginLifecycleRecord> reversed = List.of(
                record("zulu", "1.0", List.of(), List.of(), PluginLifecycleState.DOCUMENTATION_REGISTERED),
                record("mike", "1.0", List.of(), List.of(), PluginLifecycleState.DOCUMENTATION_REGISTERED),
                record("alpha", "1.0", List.of(), List.of(), PluginLifecycleState.DOCUMENTATION_REGISTERED));

        assertThat(tools.summariesFrom(reversed).stream()
                .map(PluginMetadataTools.PluginSummary::pluginId).toList())
                .containsExactly("alpha", "mike", "zulu");
    }

    @Test
    @DisplayName("FR-004: two input permutations of the same records yield identical output")
    void permutationsYieldIdenticalOutput() {
        PluginLifecycleRecord a = record("alpha", "1.0", List.of("t2", "t1"),
                List.of("d2", "d1"), PluginLifecycleState.DOCUMENTATION_REGISTERED);
        // PluginLifecycleRecord enforces that a FAILED record carries diagnostics -- a real domain
        // invariant, discovered by violating it here. The fixture respects it rather than working
        // around it.
        PluginLifecycleRecord b = record("bravo", "2.0", List.of("t3"),
                List.of("plugin.required_missing:x"), PluginLifecycleState.FAILED);

        assertThat(tools.summariesFrom(List.of(a, b)))
                .as("byte-identity is not a contract while any served list depends on input order")
                .isEqualTo(tools.summariesFrom(List.of(b, a)));
    }

    // ------------------------------------------------------------------ FR-006 unmet dependency

    @Test
    @DisplayName("FR-006 / US1 AS4: an unmet required dependency is visible ON THE WIRE with its state")
    void unmetRequiredDependencyIsVisible() {
        List<PluginMetadataTools.PluginSummary> served = tools.summariesFrom(List.of(
                record("needy", "1.0", List.of(), List.of("plugin.required_missing:absent-plugin"),
                        PluginLifecycleState.FAILED)));

        assertThat(served.get(0).state())
                .as("a plugin whose dependency is unmet must not be reported as registered")
                .isEqualTo("FAILED");
        assertThat(served.get(0).diagnostics())
                .as("the diagnostic must reach the served summary, not stop at the lifecycle record — "
                        + "a failure that does not travel with the roster makes the roster false")
                .containsExactly("plugin.required_missing:absent-plugin");
    }

    // ------------------------------------------------------------------ FR-008 duplicate ids

    @Test
    @DisplayName("FR-008: duplicate ids BOTH appear, each keeping its own version and state")
    void duplicateIdsAreBothServedAndFlagged() {
        List<PluginMetadataTools.PluginSummary> served = tools.summariesFrom(List.of(
                record("twin", "1.0", List.of(), List.of(), PluginLifecycleState.DOCUMENTATION_REGISTERED),
                record("twin", "2.0", List.of(), List.of("plugin.required_missing:x"),
                        PluginLifecycleState.FAILED)));

        assertThat(served)
                .as("neither entry may be collapsed nor dropped — a pluginId-keyed map would lose one, "
                        + "which is why the roster is a list")
                .hasSize(2);
        assertThat(served.stream().map(PluginMetadataTools.PluginSummary::version).toList())
                .containsExactlyInAnyOrder("1.0", "2.0");
        assertThat(served.stream().map(PluginMetadataTools.PluginSummary::state).toList())
                .containsExactlyInAnyOrder("DOCUMENTATION_REGISTERED", "FAILED");
        assertThat(served.stream().map(PluginMetadataTools.PluginSummary::pluginId).toList())
                .as("both entries keep the shared id; the duplicate is flagged, not renamed")
                .containsExactly("twin", "twin");
        assertThat(served).allSatisfy(s ->
                assertThat(s.diagnostics()).contains("plugin.duplicate_id:twin"));
    }

    @Test
    @DisplayName("NEGATIVE CONTROL: a unique id carries no duplicate diagnostic")
    void uniqueIdsCarryNoDuplicateDiagnostic() {
        // A rule that flags every roster is as broken as one that flags none.
        List<PluginMetadataTools.PluginSummary> served = tools.summariesFrom(List.of(
                record("solo", "1.0", List.of(), List.of(), PluginLifecycleState.DOCUMENTATION_REGISTERED)));

        assertThat(served.get(0).diagnostics()).isEmpty();
    }

    // ------------------------------------------------------------------ tools mode

    @Test
    @DisplayName("tools mode builds qualified names for a plugin that DOES declare tools")
    void toolsModeQualifiesDeclaredTools() {
        // Unreachable on the live classpath -- no plugin declares a tool -- which is why this goes
        // through the seam. It exercises the real qualified-name logic for the first plugin that does,
        // rather than excluding the class from the coverage floor or asserting a bare accessor.
        List<PluginMetadataTools.PluginSummary> summaries = tools.summariesFrom(List.of(
                record("owner", "1.0", List.of("beta_tool", "alpha_tool"), List.of(),
                        PluginLifecycleState.DOCUMENTATION_REGISTERED),
                record("other", "1.0", List.of("gamma_tool"), List.of(),
                        PluginLifecycleState.DOCUMENTATION_REGISTERED)));

        assertThat(tools.toolSummariesFrom(summaries, "owner"))
                .extracting(PluginMetadataTools.PluginToolSummary::qualifiedName)
                .as("qualified names are <pluginId>.<toolName>, sorted, and filtered to the requested "
                        + "plugin — another plugin's tools must never leak through the filter")
                .containsExactly("owner.alpha_tool", "owner.beta_tool");

        assertThat(tools.toolSummariesFrom(summaries, null))
                .as("a blank/absent pluginId returns every plugin's tools, sorted by qualified name")
                .extracting(PluginMetadataTools.PluginToolSummary::qualifiedName)
                .containsExactly("other.gamma_tool", "owner.alpha_tool", "owner.beta_tool");
    }

    // ------------------------------------------------------------------ FR-007 discovery failure

    /** A plugin whose constructor throws — ServiceLoader surfaces this from {@code provider.get()}. */
    public static final class ExplodingPlugin
            implements io.effective.retrieval.core.api.plugin.RetrievalPlugin {
        public ExplodingPlugin() {
            throw new IllegalStateException("plugin constructor exploded");
        }

        @Override
        public io.effective.retrieval.core.api.model.PluginDescriptor descriptor() {
            throw new UnsupportedOperationException();
        }
    }

    /** A loadable plugin used to prove enumeration CONTINUES past a broken entry. */
    public static final class SentinelPlugin
            implements io.effective.retrieval.core.api.plugin.RetrievalPlugin {
        static final String ID = "er372-sentinel";

        @Override
        public io.effective.retrieval.core.api.model.PluginDescriptor descriptor() {
            return new io.effective.retrieval.core.api.model.PluginDescriptor(
                    ID, "1.0", List.of(), List.of(), List.of("java.class"), List.of("calls"),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of());
        }
    }

    /** A classloader whose services file names {@code entry}, layered over the real test classpath. */
    private static ClassLoader loaderNaming(String entry) throws Exception {
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("er372-spi");
        java.nio.file.Path services = root.resolve("META-INF/services");
        java.nio.file.Files.createDirectories(services);
        java.nio.file.Files.writeString(
                services.resolve("io.effective.retrieval.core.api.plugin.RetrievalPlugin"), entry + "\n");
        return new java.net.URLClassLoader(new java.net.URL[]{root.toUri().toURL()},
                PluginRosterEnvelopeTest.class.getClassLoader());
    }

    private PluginMetadataTools.Discovery discoverUnder(ClassLoader loader) {
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try {
            Thread.currentThread().setContextClassLoader(loader);
            return tools.discover();
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
            // O4: close the loader rather than leaking a file handle per call. Safe here because
            // discover() has already materialised every descriptor it needs.
            if (loader instanceof java.net.URLClassLoader closeable) {
                try {
                    closeable.close();
                } catch (java.io.IOException ignored) {
                    // a leaked handle in a test is not worth failing the test over
                }
            }
        }
    }

    /**
     * <b>Replaces a VACUOUS guard the final review caught (I6).</b> The previous version asserted
     * {@code discoveryDiagnostics()} was empty on an instance where discovery had <b>never run</b> —
     * the backing list started empty, so it passed for any implementation, including one whose
     * recording was deleted outright. Its stated rationale described a check it did not perform.
     */
    @Test
    @DisplayName("FR-007: a REAL discovery pass on a clean classpath reports no failures")
    void cleanDiscoveryReportsNoFailures() {
        PluginMetadataTools.Discovery discovery = tools.discover();

        assertThat(discovery.descriptors())
                .as("the pass must actually find plugins, or 'no failures' is trivially true")
                .isNotEmpty();
        assertThat(discovery.diagnostics())
                .as("every provider on this classpath loads, so the pass reports nothing")
                .isEmpty();
    }

    /**
     * TQ-008 control 4 — <b>this control did not exist when T050 was ticked.</b> The task was marked
     * complete and no throwing provider was ever planted; the Cursor gate and the final Opus review
     * each found the gap independently. Recorded rather than quietly added: a ticked box for work not
     * done is worse than an untick.
     */
    @Test
    @DisplayName("FR-007: a provider whose CONSTRUCTOR throws is named, and the roster survives")
    void constructionFailureBecomesANamedDiagnostic() throws Exception {
        PluginMetadataTools.Discovery discovery =
                discoverUnder(loaderNaming(ExplodingPlugin.class.getName()));

        assertThat(discovery.descriptors())
                .as("plugins that DO load are still returned — a roster that lost one is not empty")
                .isNotEmpty();
        assertThat(discovery.diagnostics())
                .as("identified by declaring type: a plugin that failed to construct has no known id")
                .contains("plugin.discovery_failed:" + ExplodingPlugin.class.getName());
    }

    /**
     * <b>C1 from the final Opus review — an availability regression.</b> {@code ServiceLoader}'s lazy
     * iterator resolves the provider CLASS during {@code hasNext()}/{@code next()} and throws
     * {@link java.util.ServiceConfigurationError} there for a stale {@code META-INF/services} entry.
     * The first implementation guarded only {@code provider.get()}, and nothing on the MCP path
     * catches {@code Error} — {@code McpToolGateway} and {@code handleFrame} both catch
     * {@code RuntimeException} — so one unloadable plugin class terminated the server process
     * mid-session, taking all 30 tools with it. Before this feature {@code get_plugin_info} never
     * touched {@code ServiceLoader} at all.
     */
    @Test
    @DisplayName("C1: a services entry naming a MISSING class must not escape as an Error")
    void lookupFailureDoesNotEscapeAsAnError() throws Exception {
        PluginMetadataTools.Discovery discovery =
                discoverUnder(loaderNaming("com.example.ThisClassDoesNotExist"));

        assertThat(discovery.diagnostics())
                .as("a broken services entry must surface as a named lookup diagnostic, not as an "
                        + "Error that kills the server -- and it must NAME THE PROVIDER. The first "
                        + "fold recorded only the exception type, which the diff gate rejected: "
                        + "ServiceLoader puts the offending class into its message, so attribution is "
                        + "possible and FR-007 requires it wherever it is")
                .contains("plugin.discovery_failed:lookup:com.example.ThisClassDoesNotExist");

    }

    /**
     * <b>C1 from the SECOND final Opus review, and the reason the first fold was not enough.</b>
     *
     * <p>The original code {@code break}s on lookup failure, justified by "the iterator's position is
     * undefined after it throws". The reviewer refuted that empirically — {@code ServiceLoader}'s
     * {@code LazyClassPathLookupIterator} consumes the failing entry <i>before</i> attempting to load
     * the class, so it has already advanced and a continue-on-error loop terminates normally. Breaking
     * silently dropped every plugin listed after a stale services line, violating this feature's own
     * FR-017 on the surface built to enforce it.
     *
     * <p><b>And the earlier test could not see it.</b> {@link #loaderNaming} layers over the real test
     * classpath, and parent-first delegation enumerates the planted entry <i>last</i> — so every real
     * plugin had already loaded before the failure, and "the roster survives" was satisfied by the
     * parent's plugins no matter what the loop did. This test puts the broken entry <b>first, in the
     * same services file</b>, ahead of a loadable sentinel: the only arrangement where {@code break}
     * and {@code continue} differ.
     */
    @Test
    @DisplayName("C1: a broken entry must not swallow the plugins listed AFTER it")
    void enumerationContinuesPastABrokenEntry() throws Exception {
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("er372-order");
        java.nio.file.Path services = root.resolve("META-INF/services");
        java.nio.file.Files.createDirectories(services);
        java.nio.file.Files.writeString(
                services.resolve("io.effective.retrieval.core.api.plugin.RetrievalPlugin"),
                "com.example.MissingFirst\n" + SentinelPlugin.class.getName() + "\n");

        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(
                new java.net.URL[]{root.toUri().toURL()},
                PluginRosterEnvelopeTest.class.getClassLoader())) {
            PluginMetadataTools.Discovery discovery = discoverUnder(loader);

            assertThat(discovery.descriptors())
                    .extracting(io.effective.retrieval.core.api.model.PluginDescriptor::id)
                    .as("the sentinel is listed AFTER the broken entry in the same services file. If "
                            + "enumeration stops on failure it is lost, and a real distribution would "
                            + "lose every plugin after one stale line -- FR-017's silent truncation")
                    .contains(SentinelPlugin.ID);
            assertThat(discovery.diagnostics())
                    .as("the failure is still reported, per provider")
                    .contains("plugin.discovery_failed:lookup:com.example.MissingFirst");
        }
    }

    @Test
    @DisplayName("I4 negative control: an unattributable lookup failure must not fabricate a class name")
    void unattributableLookupFailureIsMarkedUnattributed() throws Exception {
        // lookupProviderName recovers the provider from a MESSAGE STRING, so it needs a control
        // proving it does not invent one when the message carries no class-shaped token.
        java.lang.reflect.Method m = PluginMetadataTools.class
                .getDeclaredMethod("lookupProviderName", Throwable.class);
        m.setAccessible(true);

        assertThat((String) m.invoke(null, new java.util.ServiceConfigurationError("no class here")))
                .as("no class-shaped token in the message: say so rather than guess")
                .startsWith("unattributed:");
        assertThat((String) m.invoke(null, new java.util.ServiceConfigurationError(
                "io.effective.retrieval.core.api.plugin.RetrievalPlugin: "
                        + "Provider com.example.Broken not found")))
                .as("the SERVICE interface name must not be mistaken for the failing provider")
                .isEqualTo("com.example.Broken");

        // O1: "last class-shaped token" mis-attributes when the message is not ServiceLoader's own.
        // Anchoring on the `Provider <class>` keyword removes the whole class of error.
        assertThat((String) m.invoke(null,
                new java.util.ServiceConfigurationError("Provider com.foo.Bar failed: java.lang.NoClassDefFoundError")))
                .as("a trailing exception class must not be reported as the provider")
                .isEqualTo("com.foo.Bar");
    }

    /**
     * O2 — the bounded-failure path had no test. Nothing would have noticed a refactor moving the
     * {@code break} above the marker, turning an ANNOUNCED truncation into a silent one, which is the
     * defect FR-017 forbids and the reason this bound was added rather than an unbounded loop.
     */
    @Test
    @DisplayName("O2: exceeding MAX_LOOKUP_FAILURES stops the walk and ANNOUNCES the truncation")
    void tooManyLookupFailuresAnnouncesTruncation() throws Exception {
        StringBuilder entries = new StringBuilder();
        for (int i = 0; i < 70; i++) {
            entries.append("com.example.Missing").append(i).append('\n');
        }
        entries.append(SentinelPlugin.class.getName()).append('\n');

        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("er372-bound");
        java.nio.file.Path services = root.resolve("META-INF/services");
        java.nio.file.Files.createDirectories(services);
        java.nio.file.Files.writeString(
                services.resolve("io.effective.retrieval.core.api.plugin.RetrievalPlugin"), entries.toString());

        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(
                new java.net.URL[]{root.toUri().toURL()},
                PluginRosterEnvelopeTest.class.getClassLoader())) {
            PluginMetadataTools.Discovery discovery = discoverUnder(loader);

            assertThat(discovery.diagnostics())
                    .as("the walk stops after the bound, and says so — a bounded roster with no marker "
                            + "is the silent truncation FR-017 forbids")
                    .contains("plugin.discovery_incomplete:too_many_lookup_failures");
        }
    }

    @Test
    @DisplayName("a clean pass carries NO incompleteness marker — the marker is not constant")
    void cleanDiscoveryCarriesNoIncompletenessMarker() {
        assertThat(tools.discover().diagnostics())
                .as("a marker present on every response would be noise rather than a signal")
                .doesNotContain("plugin.discovery_incomplete:too_many_lookup_failures");
    }
}
