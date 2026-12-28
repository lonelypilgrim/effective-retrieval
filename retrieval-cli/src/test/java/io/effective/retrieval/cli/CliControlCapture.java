package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.cli.commands.LinkCensusCommand;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 401 (FR-014, FR-014a) — the CLI observation, L4.
 *
 * <p>Commands are driven through {@link JavaRetrievalCli#execute} with **no flags**, and what is
 * observed is the {@link RetrievalControls} that reaches the facade. Not a re-derivation of the flag
 * parse: {@code LexicalControlsParityTest} in {@code retrieval-tests} builds its CLI arm with a
 * comment saying it *"mirrors JavaRetrievalCli.impact()"*, and a guard written that way agrees with
 * a copy of the parse rather than with the parse.
 *
 * <p><b>The candidate set is the CLI's own inventory</b>, {@link JavaRetrievalCli#commandNames()},
 * already contract-tested as a partition over the dispatch. A frozen list was the first design and
 * is wrong for the same reason ROADMAP #314 exists: it cannot redden for a command that was never
 * invoked, so a new command building {@code RetrievalControls} would be invisible — the
 * {@code link-census} shape, on the surface {@code link-census} was found on.
 */
public final class CliControlCapture {

    private static final String ID = "java.class:com.example.OrderService";

    /**
     * Minimal arguments per command name. ARGUMENTS, never membership — whether a command is in
     * P-CMD is decided by whether the capture fires, so this table cannot hide a divergent command,
     * only fail to try one. A name in {@code commandNames()} with no entry here FAILS (FR-014a).
     *
     * <p>No entry may set a control flag: "omitted" must mean absent.
     */
    private static final Map<String, String[]> DRIVERS = new LinkedHashMap<>();

    static {
        DRIVERS.put("architecture", new String[] {});
        DRIVERS.put("assemble-review-context", new String[] {ID});
        DRIVERS.put("check-facts", new String[] {"--json"});
        DRIVERS.put("cluster-for-artifact", new String[] {ID});
        DRIVERS.put("cluster-info", new String[] {});
        DRIVERS.put("describe-cluster", new String[] {"c1"});
        DRIVERS.put("describe-structure", new String[] {ID});
        DRIVERS.put("diagnostics", new String[] {});
        DRIVERS.put("explain", new String[] {ID});
        DRIVERS.put("explain-stack-trace", new String[] {});
        DRIVERS.put("find-unreferenced", new String[] {});
        DRIVERS.put("fix-context", new String[] {ID});
        DRIVERS.put("get", new String[] {ID});
        DRIVERS.put("get-fragment", new String[] {ID});
        DRIVERS.put("impact", new String[] {ID});
        DRIVERS.put("index", new String[] {"status"});
        DRIVERS.put("link-census", new String[] {});
        DRIVERS.put("list-clusters", new String[] {});
        DRIVERS.put("loc", new String[] {});
        DRIVERS.put("mcp-trace", new String[] {});
        DRIVERS.put("plugins", new String[] {});
        DRIVERS.put("q", new String[] {"(search \"order\")"});
        DRIVERS.put("recommend-tests", new String[] {ID});
        DRIVERS.put("related-context", new String[] {"how does OrderService work"});
        DRIVERS.put("resolve", new String[] {"OrderService"});
        DRIVERS.put("review-context", new String[] {ID});
        DRIVERS.put("risk", new String[] {ID});
        DRIVERS.put("search", new String[] {"OrderService"});
        DRIVERS.put("smells", new String[] {});
        DRIVERS.put("snapshot", new String[] {"status"});
        DRIVERS.put("source-search", new String[] {"greet"});
        DRIVERS.put("status", new String[] {});
        DRIVERS.put("agent-lookup", new String[] {"{}"});
        DRIVERS.put("agent-project", new String[] {});
        DRIVERS.put("agent-route", new String[] {"{}"});
        DRIVERS.put("structural-search", new String[] {"--kind", "java.class"});
        DRIVERS.put("switch-project", new String[] {"/tmp/er-401-no-such-root"});
        DRIVERS.put("test-coverage", new String[] {ID});
        DRIVERS.put("tool-docs", new String[] {"search_artifacts"});
        DRIVERS.put("trace", new String[] {ID, ID});
        DRIVERS.put("trace-boundary-flow", new String[] {"--entrypoint", ID});
        DRIVERS.put("trace-from-entrypoint", new String[] {ID});
        DRIVERS.put("trace-from-table", new String[] {"orders"});
        DRIVERS.put("traverse", new String[] {ID});
        DRIVERS.put("validate-refactoring", new String[] {ID, "rename"});
    }

    private CliControlCapture() {
    }

    /** P-CMD-CANDIDATE — the CLI's own command inventory. */
    public static List<String> candidates() {
        return List.copyOf(new JavaRetrievalCli().commandNames());
    }

    public static Map<String, String[]> drivers() {
        return Map.copyOf(DRIVERS);
    }

    /** FR-014a: candidate command names with no driver entry. The caller fails on a non-empty list. */
    public static List<String> candidatesWithoutADriver() {
        return candidates().stream().filter(name -> !DRIVERS.containsKey(name)).toList();
    }

    /**
     * Command names this table drives that {@link JavaRetrievalCli#commandNames()} does not list.
     *
     * <p>Feature 401 found two: {@code review-context} and {@code assemble-review-context} are
     * dispatched at {@code JavaRetrievalCli:197} and are absent from the inventory, so the
     * "Supported commands" usage line does not name them and every {@code commandNames()}-driven
     * contract test skips them. Neither builds a {@link RetrievalControls}, so neither affects this
     * feature's registry — but the gap is the same shape as the one ROADMAP #314 is about, and it is
     * asserted here rather than dropped from the table, so a THIRD unlisted name would be loud.
     * Filed as a successor.
     */
    public static final Set<String> KNOWN_UNLISTED_ALIASES =
            Set.of("review-context", "assemble-review-context");

    /** Driver entries naming something that is not a command — a stale row. */
    public static List<String> driversForNonCandidates() {
        Set<String> candidates = Set.copyOf(candidates());
        return DRIVERS.keySet().stream().filter(name -> !candidates.contains(name)).toList();
    }

    public record Observation(Map<String, RetrievalControls> captured, List<String> noControls) {
    }

    /** Drive every command once with no flags and report what each landed. */
    public static Observation observe(Path scratch) {
        Capturing facade = new Capturing();
        Map<String, RetrievalControls> captured = new LinkedHashMap<>();
        List<String> noControls = new ArrayList<>();
        ByteArrayOutputStream sink = new ByteArrayOutputStream();

        DRIVERS.forEach((command, args) -> {
            facade.seen = null;
            RetrievalControls fromPort = "link-census".equals(command)
                    ? linkCensusControls(scratch, sink) : null;
            if (fromPort == null) {
                String[] argv = new String[args.length + 1];
                argv[0] = command;
                System.arraycopy(args, 0, argv, 1, args.length);
                try (PrintStream out = new PrintStream(sink, true, StandardCharsets.UTF_8);
                     PrintStream err = new PrintStream(sink, true, StandardCharsets.UTF_8)) {
                    JavaRetrievalCli.execute(argv, facade, out, err);
                } catch (RuntimeException ignored) {
                    // A command that throws still counts: the capture fires if the controls reached
                    // the facade first and does not if they did not. Either answer is the
                    // observation; swallowing only stops one command ending the sweep.
                }
            }
            RetrievalControls seen = fromPort != null ? fromPort : facade.seen;
            if (seen == null) {
                noControls.add(command);
            } else {
                captured.put(command, seen);
            }
        });
        return new Observation(Map.copyOf(captured), List.copyOf(noControls));
    }

    /**
     * {@code link-census} does not pass its controls through {@link RetrievalCliFacade} — it hands
     * them to the census — so the facade capture cannot see it. That is precisely why its hard-wired
     * {@code withGraphExpand(true)} had never been observed by anything.
     *
     * <p>It also returns before building them when there is no index manifest, so this writes a
     * minimal one. The capture is still of the object the census receives, through
     * {@link LinkCensusCommand.CensusPort}.
     */
    private static RetrievalControls linkCensusControls(Path scratch, ByteArrayOutputStream sink) {
        RetrievalControls[] seen = new RetrievalControls[1];
        try {
            Path workspace = scratch.resolve(".effective-retrieval");
            Files.createDirectories(workspace);
            Files.writeString(workspace.resolve("index-manifest.json"),
                    "{\"generationId\":\"g1\",\"artifactCount\":1,\"kindCounts\":{},"
                            + "\"pluginStatuses\":[],\"diagnostics\":[],\"diagnosticSummaries\":[],"
                            + "\"completedAt\":\"2026-09-10T00:00:00Z\",\"rootOriginCounts\":{},"
                            + "\"profileRoots\":{},\"linkCount\":1,\"linkTypeCounts\":{\"calls\":1},"
                            + "\"activePlugins\":[],\"elapsedMillis\":1}",
                    StandardCharsets.UTF_8);
            try (PrintStream out = new PrintStream(sink, true, StandardCharsets.UTF_8);
                 PrintStream err = new PrintStream(sink, true, StandardCharsets.UTF_8)) {
                LinkCensusCommand.run(new String[] {"--project-root", scratch.toString()}, null,
                        out, err, 0, 2, 1,
                        (groups, registryTypes, manifestCounts, inactiveTypes, snapshotCounts,
                                snapshotTruncated, generationId, controls) -> {
                            seen[0] = controls;
                            throw new CaptureDone();
                        });
            }
        } catch (CaptureDone done) {
            return seen[0];
        } catch (Exception ex) {
            return seen[0];
        }
        return seen[0];
    }

    /** Thrown by the census port once it has the controls; nothing beyond that point is observed. */
    private static final class CaptureDone extends RuntimeException {
        CaptureDone() {
            super(null, null, false, false);
        }
    }

    /** Captures the controls reaching the facade, on every method that carries one. */
    private static final class Capturing extends CliTestFixture.StubFacade {
        private RetrievalControls seen;

        // All four overloads, because which one a command calls is not this guard's business and a
        // missed one would silently classify a control-bearing command as out of population.
        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
            seen = controls;
            return super.searchForAgent(query, kindFilter, moduleFilter, controls);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls,
                String cursor) {
            seen = controls;
            return super.searchForAgent(query, kindFilter, moduleFilter, controls, cursor);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls,
                String cursor, boolean invalidTestScope) {
            seen = controls;
            return super.searchForAgent(query, kindFilter, moduleFilter, controls, cursor,
                    invalidTestScope);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls,
                String cursor, boolean invalidTestScope, boolean invalidMinConfidence,
                boolean invalidPhase) {
            seen = controls;
            return super.searchForAgent(query, kindFilter, moduleFilter, controls, cursor,
                    invalidTestScope, invalidMinConfidence, invalidPhase);
        }

        @Override
        public io.effective.retrieval.core.runtime.trace.EntrypointTraceResult traceFromEntrypoint(
                String entrypoint, String method, RetrievalControls controls, String cursor) {
            seen = controls;
            return super.traceFromEntrypoint(entrypoint, method, controls, cursor);
        }

        @Override
        public io.effective.retrieval.core.runtime.trace.TableTraceResult traceFromTable(
                String tableName, RetrievalControls controls, String cursor) {
            seen = controls;
            return super.traceFromTable(tableName, controls, cursor);
        }

        @Override
        public ImpactResult impact(ImpactQuery query) {
            seen = query.controls();
            return super.impact(query);
        }

        @Override
        public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
            seen = query.controls();
            return super.explainFlow(query);
        }
    }
}
