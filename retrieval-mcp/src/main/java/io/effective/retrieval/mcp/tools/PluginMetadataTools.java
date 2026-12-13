package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginLifecycleRecord;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.plugin.PluginLifecycleService;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.ServiceConfigurationError;
import java.util.TreeSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.regex.Matcher;
import java.util.Set;

public class PluginMetadataTools {

    /**
     * Feature 100 FR-017 (D-4): plugins that use a legacy resolver (not PluginRootResolver SDK)
     * return {@code resolution: "legacy"} with no fabricated origin metadata.
     * mybatis uses ProjectProfileRootResolver; spring-beans has a bespoke resolveRoots implementation.
     */
    private static final Set<String> LEGACY_RESOLVER_PLUGINS = Set.of("mybatis", "spring-beans");

    /**
     * Feature 100 T041 (US2): returns the declared {@link PluginConfigKey} schema for the given
     * plugin id. Discovers plugins via ServiceLoader on the current classloader.
     * Returns an empty list for unknown plugin ids and for plugins that declare no schema (D-3).
     * MUST NOT run validation (C-4) — purely declarative.
     */
    public List<PluginConfigKey> pluginConfigSchema(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            return List.of();
        }
        return ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> pluginId.equals(p.descriptor().id()))
                .findFirst()
                .map(p -> p.descriptor().configSchema())
                .orElse(List.of());
    }

    /**
     * Feature 100 T042 (US4/FR-017): returns the root-scope resolution type for the given plugin.
     *
     * <p>For plugins in the legacy-resolver set, returns {@code {resolution: "legacy"}} with no
     * fabricated origin/configuredKey metadata (D-4). For PluginRootResolver-based plugins, returns
     * {@code {resolution: "plugin-root-resolver"}}. Unknown plugin ids return an empty map.
     *
     * <p>This is a cold-state introspection (no live project or profile). Full per-root scope details
     * are available only during an active indexing run via PluginRootResolver.resolveScope().
     */
    public Map<String, Object> pluginResolvedRootScope(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            return Map.of();
        }
        // Check if the plugin is registered at all (via ServiceLoader)
        boolean known = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .anyMatch(p -> pluginId.equals(p.descriptor().id()));
        if (!known) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        if (LEGACY_RESOLVER_PLUGINS.contains(pluginId)) {
            // D-4: legacy resolver — return marker only, no fabricated metadata
            result.put("resolution", "legacy");
            result.put("note", "This plugin uses a legacy root resolver; origin metadata is not available" +
                    " from cold-state introspection.");
        } else {
            // PluginRootResolver-based plugin — cold-state: no live roots to resolve
            result.put("resolution", "plugin-root-resolver");
            result.put("note", "This plugin uses the PluginRootResolver SDK. Full origin/configuredKey" +
                    " metadata is available during an active indexing run.");
        }
        return result;
    }
    /**
     * Feature 372 (FR-001/FR-002/FR-009) — the roster comes from runtime discovery, through the
     * lifecycle service that already computes state and dependency diagnostics.
     *
     * <p>This replaced a hardcoded two-element literal that was on the live path: {@code
     * get_plugin_info} answered "two plugins" against 25, and two of its values were fabricated —
     * {@code spring-beans.get_plugin_docs} named a tool feature 176 removed, and {@code
     * java-source.search_artifacts} attributed a core tool to a plugin. {@code listPlugins()} and
     * {@code listPluginTools()} were deleted with it: both were hardcoded, both had zero production
     * callers.
     *
     * <p><b>Feature 377 / ROADMAP #264 deleted {@code lifecycleRecords()} for the same reason.</b> It
     * survived 372's sweep while having zero production callers and doing a SECOND {@code discover()}
     * pass for data {@link #roster()} already derives; its one caller was a contract test, now rewired.
     * 372's own FR-009 rule — "no production caller → delete rather than correct" — applied to it as
     * squarely as to the two methods that rule did delete.
     *
     * <p><b>{@link PluginLifecycleService} is wired, not reimplemented.</b> It already derives
     * {@code state} and the {@code plugin.required_missing:*} diagnostics from the descriptor and had
     * zero production callers; re-deriving that logic here would duplicate it and let the copy inside
     * the MCP tool drift untested.
     */
    /**
     * FR-007 — the roster and its discovery diagnostics from ONE pass, so the two can never disagree
     * and neither depends on call order.
     */
    public RosterResponse roster() {
        Discovery discovery = discover();
        return new RosterResponse(summariesFrom(LIFECYCLE.evaluate(discovery.descriptors())),
                discovery.diagnostics());
    }

    /** The served list-mode payload: the roster plus the diagnostics from the same discovery pass. */
    public record RosterResponse(List<PluginSummary> plugins, List<String> diagnostics) {
    }

    /**
     * FR-007 — the tools-mode counterpart, also from ONE discovery pass.
     *
     * <p>Public so {@code McpServerMain} can call it without {@code toolSummariesFrom} being widened
     * to {@code public} for a caller's convenience. Feature 371 deleted two such visibility
     * concessions rather than accumulate more, and a seam made public for one caller is a seam every
     * caller may then use.
     */
    public ToolsResponse toolsResponse(String pluginId) {
        Discovery discovery = discover();
        List<PluginSummary> summaries = summariesFrom(LIFECYCLE.evaluate(discovery.descriptors()));
        return new ToolsResponse(toolSummariesFrom(summaries, pluginId), discovery.diagnostics());
    }

    /** The served tools-mode payload. */
    public record ToolsResponse(List<PluginToolSummary> tools, List<String> diagnostics) {
    }

    private static final PluginLifecycleService LIFECYCLE = new PluginLifecycleService();

    /**
     * The outcome of one discovery pass: the descriptors that loaded, and a named diagnostic for
     * every provider that did not.
     *
     * <p>Returned rather than accumulated in a field. The first version of this feature appended
     * failures to instance state that {@code pluginSummaries()} populated and
     * {@code discoveryDiagnostics()} then read — which worked only because Java evaluates method
     * arguments left to right, so {@code Map.of("plugins", pluginSummaries(), "diagnostics",
     * discoveryDiagnostics())} happened to run the roster call first. Swapping those two pairs, which
     * a later reader would have every reason to do, would have made diagnostics permanently empty
     * with nothing failing. The list also grew without bound on a server-lifetime instance.
     */
    record Discovery(List<PluginDescriptor> descriptors, List<String> diagnostics) {
    }

    /**
     * Discovery is classpath-relative by design: 25 plugins on the distribution the server runs, 10 on
     * {@code retrieval-mcp}'s own test classpath. Nothing here may assume a count.
     *
     * <p><b>The ENTIRE iteration is guarded, lookup included, and that is the point.</b> The first
     * version wrapped only {@code provider.get()}. {@code ServiceLoader}'s lazy iterator resolves the
     * provider <i>class</i> during {@code hasNext()}/{@code next()} and throws
     * {@link ServiceConfigurationError} there for a stale {@code META-INF/services} entry, a class
     * that fails to load, or a class not assignable to {@link RetrievalPlugin}. Nothing on the MCP
     * path catches {@code Error} — {@code McpToolGateway} and {@code handleFrame} both catch
     * {@code RuntimeException} — so that escaped {@code serve()} and terminated the server process
     * mid-session, taking all 30 tools with it. Before this feature {@code get_plugin_info} never
     * touched {@code ServiceLoader}, so it would have been a new availability regression introduced by
     * the requirement written to make discovery failure <i>visible</i>.
     */
    Discovery discover() {
        List<PluginDescriptor> descriptors = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        int lookupFailures = 0;
        Iterator<ServiceLoader.Provider<RetrievalPlugin>> it =
                ServiceLoader.load(RetrievalPlugin.class).stream().iterator();
        while (true) {
            ServiceLoader.Provider<RetrievalPlugin> provider;
            try {
                if (!it.hasNext()) {
                    break;
                }
                provider = it.next();
            } catch (RuntimeException | ServiceConfigurationError lookupFailure) {
                // FR-007 requires the PROVIDER to be named whenever that information exists. It does
                // here: ServiceLoader puts the offending class name into the message of the
                // ServiceConfigurationError it throws for a stale META-INF/services line.
                failures.add("plugin.discovery_failed:lookup:" + lookupProviderName(lookupFailure));
                // CONTINUE, not break. An earlier version stopped here, justified by "the iterator's
                // position is undefined after it throws, so continuing risks a non-terminating loop".
                // The final review REFUTED that empirically for this iterator: ServiceLoader's
                // LazyClassPathLookupIterator consumes the failing entry BEFORE attempting to load the
                // class, so it has already advanced when it throws and a continue-on-error loop
                // terminates normally. Breaking cost every plugin listed after a stale services line --
                // 22 of 25 missing behind one diagnostic -- which is FR-017's "MUST NOT silently
                // truncate; every discovered plugin appears" violated by the surface built to remove
                // exactly that. The guard below bounds the loop instead, so a genuinely pathological
                // third-party iterator cannot spin.
                if (++lookupFailures > MAX_LOOKUP_FAILURES) {
                    failures.add("plugin.discovery_incomplete:too_many_lookup_failures");
                    break;
                }
                continue;
            }
            try {
                descriptors.add(provider.get().descriptor());
            } catch (RuntimeException | ServiceConfigurationError constructionFailure) {
                // Construction failed, so the plugin id is unknowable; the declared type is the only
                // identification available at this point.
                failures.add("plugin.discovery_failed:" + providerName(provider));
            }
        }
        descriptors.sort(Comparator.comparing(PluginDescriptor::id));
        return new Discovery(descriptors, List.copyOf(new TreeSet<>(failures)));
    }

    /**
     * Recovers the offending provider's class name from a lookup failure.
     *
     * <p>{@code ServiceLoader} formats its {@code ServiceConfigurationError} message as
     * {@code "<service>: Provider <class> not found"} (and similar shapes for the other lookup
     * failures), so the class name is present even though no provider object exists. Falls back to the
     * exception type only when no candidate token can be recovered — an unbranchable code is better
     * than a fabricated class name.
     */
    /**
     * A belt-and-braces bound on continue-on-error. The measured iterator advances past a failing
     * entry, so this is unreachable on the JDK's implementation; it exists so a hypothetical iterator
     * that does NOT advance degrades to a bounded roster with a named marker rather than a hang.
     */
    private static final int MAX_LOOKUP_FAILURES = 64;

    private static String lookupProviderName(Throwable failure) {
        String message = failure.getMessage() == null ? "" : failure.getMessage();

        // Prefer the explicit "Provider <class> ..." form ServiceLoader emits. Falling back to "the
        // last class-shaped token" is only safe because every real lookup message puts the provider
        // last; on a message from some other source it can name an unrelated class (measured:
        // "com.foo.Bar cannot be cast to java.util.List" yields java.util.List). Anchoring on the
        // keyword first removes that whole class of mis-attribution.
        Matcher explicit = EXPLICIT_PROVIDER.matcher(message);
        if (explicit.find()) {
            return explicit.group(1);
        }

        Matcher matcher = LOOKUP_PROVIDER.matcher(message);
        String best = null;
        while (matcher.find()) {
            String candidate = matcher.group(1);
            if (!candidate.equals(RetrievalPlugin.class.getName())) {
                best = candidate;
            }
        }
        if (best != null) {
            return best;
        }
        Throwable cause = failure.getCause() == null ? failure : failure.getCause();
        return "unattributed:" + cause.getClass().getSimpleName();
    }

    /** ServiceLoader's own "Provider &lt;class&gt; not found" phrasing — the reliable anchor. */
    private static final java.util.regex.Pattern EXPLICIT_PROVIDER = java.util.regex.Pattern.compile(
            "Provider\\s+([a-zA-Z_$][\\w$]*(?:\\.[a-zA-Z_$][\\w$]*)*)");

    /** A dotted, class-shaped token: at least one dot and an upper-case simple name. */
    private static final java.util.regex.Pattern LOOKUP_PROVIDER =
            java.util.regex.Pattern.compile("([a-zA-Z_$][\\w$]*(?:\\.[a-zA-Z_$][\\w$]*)*\\.[A-Z][\\w$]*)");

    private static String providerName(ServiceLoader.Provider<RetrievalPlugin> provider) {
        try {
            return provider.type().getName();
        } catch (RuntimeException | ServiceConfigurationError e) {
            return "unknown-provider";
        }
    }

    public List<PluginSummary> pluginSummaries() {
        return roster().plugins();
    }

    /**
     * Feature 372 — the projection seam. Package-private so the ordering (FR-004), duplicate-id
     * (FR-008) and diagnostics (FR-006) contracts can be exercised against SYNTHETIC records.
     *
     * <p>Without this seam those three rules could only be tested against whatever the classpath
     * happens to contain — which today declares no tools, no duplicate ids and no unmet dependencies,
     * so every one of them would pass vacuously. The pre-impl gate caught exactly that shape in the
     * nested-order test: a control that cannot fail because its input can never carry the defect.
     */
    List<PluginSummary> summariesFrom(List<PluginLifecycleRecord> records) {
        Map<String, Long> idCounts = records.stream()
                .collect(java.util.stream.Collectors.groupingBy(PluginLifecycleRecord::pluginId,
                        java.util.stream.Collectors.counting()));

        // FR-017: NO silent cap. The previous `.limit(100)` was inherited from the hardcoded literal
        // this replaced, and it is exactly the defect class this feature removes -- a roster quietly
        // shorter than reality, indistinguishable from a project with fewer plugins. The response stays
        // bounded by construction: the roster is the classpath's plugin set (25 on the distribution),
        // each summary is a handful of short strings, and Principle VI's bound is satisfied by the
        // input being finite rather than by dropping rows without saying so.
        return records.stream()
                .sorted(Comparator.comparing(PluginLifecycleRecord::pluginId))
                .map(record -> {
                    List<String> diagnostics = new ArrayList<>(record.diagnostics());
                    if (idCounts.getOrDefault(record.pluginId(), 0L) > 1) {
                        // FR-008: both entries survive with their own version and state. A map keyed by
                        // pluginId would silently drop one, which is why the roster is a list.
                        diagnostics.add("plugin.duplicate_id:" + record.pluginId());
                    }
                    return new PluginSummary(
                            record.pluginId(),
                            record.version(),
                            record.state().name(),
                            record.tools().stream().sorted().distinct().toList(),
                            // FR-015: the field PluginLifecycleService ALREADY populates from
                            // descriptor().documentation() and which this method ignored in
                            // favour of a resource lookup. Sorted ascending here (FR-018a); the
                            // record keeps declaration order, and SC-008 reconciles the two as
                            // SETS, never as lists.
                            record.docs().stream().sorted().distinct().toList(),
                            diagnostics.stream().sorted().distinct().toList());
                })
                .toList();
    }

    public List<PluginToolSummary> pluginToolSummaries(String pluginId) {
        return toolSummariesFrom(pluginSummaries(), pluginId);
    }

    /**
     * Feature 372 — the tools-mode seam.
     *
     * <p>It exists because <b>no plugin declares a tool today</b>, so the live path constructs zero
     * {@link PluginToolSummary} and the qualified-name logic below is unreachable in practice. The
     * class-coverage floor caught exactly that. Testing it through a synthetic summary exercises the
     * real logic for the case that will matter the first time a plugin does declare one — which is
     * better than excluding the class and better than an accessor test that asserts nothing.
     */
    List<PluginToolSummary> toolSummariesFrom(List<PluginSummary> summaries, String pluginId) {
        return summaries.stream()
                .filter(plugin -> pluginId == null || pluginId.isBlank() || plugin.pluginId().equals(pluginId))
                .flatMap(plugin -> plugin.toolNames().stream()
                        .map(toolName -> new PluginToolSummary(
                                plugin.pluginId(),
                                toolName,
                                plugin.pluginId() + "." + toolName)))
                .sorted(Comparator.comparing(PluginToolSummary::qualifiedName))
                // FR-017: no silent cap here either. The fold that removed this from summariesFrom
                // left the sibling method serving the same tool untouched -- the same defect one level
                // down, which is the pattern this feature keeps hitting.
                .toList();
    }

    /**
     * Feature 377 / ROADMAP #262 (FR-012..FR-015) — the ONE source for both the advertised section ids
     * and the served content is now the <b>plugin's own descriptor</b>.
     *
     * <p>Feature 372 parked the 8 authored bodies in {@code mcp/plugin-docs/sections.json} with a
     * named removal condition — "delete this file when plugins declare their own
     * {@code PluginDocumentation} in their descriptor" — because 0 of 25 plugins declared any. Five
     * now do, so the staging post is deleted and this is a <b>source switch</b>, not an additive move:
     * {@code PluginLifecycleService} has always populated
     * {@code PluginLifecycleRecord.docs()} from {@code descriptor().documentation()},
     * and {@code summariesFrom} ignored it in favour of the resource. The moment a descriptor declared
     * documentation, two populated sources of the served list would have existed. There is now one.
     *
     * <p><b>The fail-fast startup the resource had is gone, and nothing replaces it.</b> That is
     * correct: with no resource there is no absent-source case to distinguish from "these plugins
     * author none". What must NOT happen is a replacement throw on the served path — feature 372's
     * round-1 Critical was an {@code Error} escaping during SPI lookup and terminating the server with
     * all 30 tools. A duplicate section id therefore fails the BUILD (a repository contract over the
     * live {@code ServiceLoader} population), never the session.
     */
    private static Map<String, String> sectionsOf(List<PluginDescriptor> descriptors, String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            return Map.of();
        }
        Map<String, String> byId = new LinkedHashMap<>();
        descriptors.stream()
                .filter(descriptor -> pluginId.equals(descriptor.id()))
                .flatMap(descriptor -> descriptor.documentation().stream())
                .flatMap(documentation -> documentation.sections().stream())
                // Flattened in DECLARATION order, exactly as PluginLifecycleService already does.
                // putIfAbsent, not put: a duplicate id is a build failure (see the contract test), and
                // last-wins here would make the served body depend on declaration order silently.
                .forEach(section -> byId.putIfAbsent(section.id(), section.markdown()));
        return byId;
    }

    /**
     * The section ids this server will actually serve for a plugin — the advertised set (FR-005a),
     * <b>sorted ascending</b> (FR-018a), which is what this method produced from the resource too.
     * Declaration order is explicitly NOT the advertised contract.
     */
    public List<String> documentationSections(String pluginId) {
        return sectionsOf(discover().descriptors(), pluginId).keySet().stream().sorted().toList();
    }

    /**
     * Feature 377 (FR-020) — the served docs-mode payload: the summary plus the diagnostics from the
     * SAME pass that produced it, mirroring {@link RosterResponse} and {@link ToolsResponse}.
     */
    public record DocsResponse(PluginDocSummary summary, List<String> diagnostics) {
    }

    /**
     * The live docs-mode path: ONE discovery pass produces the section and the diagnostics, so the two
     * cannot disagree and neither depends on call order.
     */
    public DocsResponse docsResponse(String pluginId, String sectionId) {
        return docsFrom(discover(), pluginId, sectionId);
    }

    /**
     * FR-020c — the seam that carries a <b>discovery</b> failure, as distinct from a lifecycle one.
     *
     * <p><b>Diff gate r1, Important 3.</b> This union used to live inline in {@link #docsResponse},
     * where nothing could reach it: every SC-010 leg drives the record-list overload, which by
     * construction cannot see {@code Discovery.diagnostics()}, so deleting the concat would have left
     * every test green. A provider that fails to load has NO descriptor and NO record — the record
     * list is the wrong instrument for it, and "the requested plugin itself failed discovery" is
     * exactly that case. Package-private, and {@code PluginDocsDiscoveryFailureTest} in this package
     * drives it with a synthetic {@link Discovery}.
     */
    DocsResponse docsFrom(Discovery discovery, String pluginId, String sectionId) {
        DocsResponse fromRecords = docsFrom(LIFECYCLE.evaluate(discovery.descriptors()),
                discovery.descriptors(), pluginId, sectionId);
        return new DocsResponse(fromRecords.summary(),
                java.util.stream.Stream.concat(fromRecords.diagnostics().stream(),
                                discovery.diagnostics().stream())
                        .sorted().distinct().toList());
    }

    /**
     * Feature 377 (FR-020a/b/c) — the docs-mode injection seam, mirroring
     * {@link #summariesFrom(List)} exactly: a {@code List<PluginLifecycleRecord>}, not a
     * {@code List<PluginDescriptor>}.
     *
     * <p>The type choice is the whole point. A descriptor list cannot carry a lifecycle
     * <i>failure</i>, so the "another plugin failed" and "this plugin itself failed" legs could never
     * go red on a healthy classpath and the {@code diagnostics} field's only tested state would be
     * "empty" — the inert mechanism features 371 and 372 each shipped once. A record carries its own
     * {@code state} and {@code diagnostics}, so all three legs are driven off one synthetic list
     * rather than off an unreproducible live SPI failure (which was 372's round-1 Critical).
     *
     * <p>Public, not package-private: {@code McpServerMain} lives in {@code io.effective.retrieval.mcp}
     * while this class lives in {@code …mcp.tools}, so a package-private seam would be unreachable from
     * the envelope and the only way to wire docs mode would be a SECOND diagnostics derivation inside
     * {@code McpServerMain}. Feature 372 made {@code toolsResponse} public for exactly this reason.
     *
     * <p><b>Premise correction.</b> {@code spec.md} calls the record component
     * {@code documentationSections}; it is actually {@code PluginLifecycleRecord.docs()}. It carries
     * the section <b>ids</b> and no body, so ids and diagnostics come from the injected records while
     * bodies come from the descriptors. This overload resolves the descriptors itself; the live path
     * uses the four-argument form below so ONE discovery pass serves both (372 FR-007).
     */
    public DocsResponse docsFrom(List<PluginLifecycleRecord> records, String pluginId, String sectionId) {
        return docsFrom(records, discover().descriptors(), pluginId, sectionId);
    }

    DocsResponse docsFrom(List<PluginLifecycleRecord> records, List<PluginDescriptor> descriptors,
            String pluginId, String sectionId) {
        Map<String, Long> idCounts = records.stream()
                .collect(java.util.stream.Collectors.groupingBy(PluginLifecycleRecord::pluginId,
                        java.util.stream.Collectors.counting()));
        List<String> diagnostics = java.util.stream.Stream.concat(
                        records.stream().flatMap(record -> record.diagnostics().stream()),
                        idCounts.entrySet().stream()
                                .filter(entry -> entry.getValue() > 1)
                                .map(entry -> "plugin.duplicate_id:" + entry.getKey()))
                // FR-020a: the SAME sorted, de-duplicated coded vocabulary the roster already emits.
                // No new codes are minted here and no free-form prose string is added.
                .sorted().distinct().toList();

        List<String> advertised = pluginId == null || pluginId.isBlank() ? List.of()
                : records.stream()
                        .filter(record -> pluginId.equals(record.pluginId()))
                        .flatMap(record -> record.docs().stream())
                        .sorted().distinct().toList();
        String body = advertised.contains(sectionId)
                ? sectionsOf(descriptors, pluginId).getOrDefault(sectionId, "")
                : "";
        return new DocsResponse(summaryFor(pluginId, sectionId, body, advertised), diagnostics);
    }

    /** Reads the section body from the owning descriptor — the same source the ids come from. */
    public String getPluginDocs(String pluginId, String sectionId) {
        if (pluginId == null || sectionId == null) {
            return "";
        }
        return sectionsOf(discover().descriptors(), pluginId).getOrDefault(sectionId, "");
    }

    /**
     * Feature 372 (FR-005a), carried across the source switch unchanged — an unknown
     * {@code pluginId:sectionId} is an EXPLICIT not-found whose reason travels in {@code content}. It
     * was once a blank success ({@code found=false}, {@code content=""}), which an agent cannot tell
     * apart from a section that exists and happens to be empty.
     *
     * <p>The reason deliberately does NOT go in a new field: an undeclared field is invisible to a
     * validating client, which is the defect class 372 exists to remove.
     */
    private static PluginDocSummary summaryFor(String pluginId, String sectionId, String content,
            List<String> available) {
        if (content == null || content.isBlank()) {
            String reason = available.isEmpty()
                    ? "No documentation section '" + sectionId + "' for plugin '" + pluginId
                            + "': this plugin declares no documentation sections."
                    : "No documentation section '" + sectionId + "' for plugin '" + pluginId
                            + "'. Available sections: " + String.join(", ", available) + ".";
            return new PluginDocSummary(pluginId, sectionId, false, reason);
        }
        return new PluginDocSummary(pluginId, sectionId, true, truncate(content, 4096));
    }

    private static String truncate(String content, int maxLength) {
        if (content == null || content.length() <= maxLength) {
            return content == null ? "" : content;
        }
        return content.substring(0, maxLength);
    }

    /**
     * Feature 372 (FR-016a/FR-016b) — {@code diagnostics} is a deliberate envelope addition, declared
     * in {@code get_plugin_info.schema.json}.
     *
     * <p>It is the line A-1 was struck on: a plugin that failed to load, or whose dependency is unmet,
     * is <b>wrong data on the wire</b> unless the failure travels with it, whereas
     * {@code artifactKinds}/{@code linkTypes} are merely <i>absent</i> data — a narrower surface, not a
     * false one. Any future field must be argued across that line, not by precedent from this one.
     */
    public record PluginSummary(
            String pluginId,
            String version,
            String state,
            List<String> toolNames,
            List<String> documentationSections,
            List<String> diagnostics
    ) {
    }

    public record PluginToolSummary(String pluginId, String toolName, String qualifiedName) {
    }

    public record PluginDocSummary(String pluginId, String sectionId, boolean found, String content) {
    }
}
