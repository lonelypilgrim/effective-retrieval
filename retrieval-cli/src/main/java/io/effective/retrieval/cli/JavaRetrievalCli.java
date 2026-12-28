package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.DiagnosticsCommand;
import io.effective.retrieval.cli.commands.ExplainCommand;
import io.effective.retrieval.cli.commands.FixContextCommand;
import io.effective.retrieval.cli.commands.ReviewContextCommand;
import io.effective.retrieval.cli.commands.GetCommand;
import io.effective.retrieval.cli.commands.ImpactCommand;
import io.effective.retrieval.cli.commands.LocCommand;
import io.effective.retrieval.cli.commands.SearchCommand;
import io.effective.retrieval.cli.commands.ArchitectureCommand;
import io.effective.retrieval.cli.commands.TestCoverageCommand;
import io.effective.retrieval.cli.commands.SourceSearchCommand;
import io.effective.retrieval.cli.commands.SwitchProjectCommand;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.DegradationCauses;
import io.effective.retrieval.core.runtime.quality.FeatureLocCounter;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.SourceContentSearchService;
import io.effective.retrieval.core.runtime.source.SourceSearchRequest;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import io.effective.retrieval.mcp.tools.PluginMetadataTools;
import io.effective.retrieval.mcp.tools.GetArchitectureTool;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import io.effective.retrieval.mcp.tools.SearchSourceTool;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public class JavaRetrievalCli {
    private static final int OK = 0;
    private static final int USAGE = 2;
    private static final int FAILURE = 1;
    /**
     * Feature 533 (FR-001): a producing command ({@code index}, {@code index reindex}, {@code snapshot import})
     * published a {@code PARTIAL} or {@code INVALID} generation without {@code --degraded-ok}.
     */
    static final int DEGRADED = 3;

    /** Feature 533 (FR-005): the one help line for the degraded exit, shared by the usage and snapshot help. */
    static final String DEGRADED_EXIT_HELP = "index <project-root> | index reindex <project-root> | snapshot import "
            + "[--degraded-ok] — exit 3 when the published index is PARTIAL or INVALID (degraded; the generation is "
            + "still published and stderr names the causes); --degraded-ok accepts it with exit 0. Exit 1 is "
            + "FAILED, 2 a usage error.";

    /**
     * Feature 194 (FR-014, adjudicated C1 option (a)): the workspace-read commands that previously
     * parsed-and-silently-ignored {@code --project-root} (the false-171/159 investigation class). They
     * now reject the flag with the pinned workspace message naming the working alternatives. The
     * partition over {@link #commandNames()} is enforced by the FR-016 contract test (keyset equality
     * both directions + behavior probes through the real dispatch).
     */
    private static final Set<String> PROJECT_ROOT_REJECTS_WORKSPACE = Set.of(
            "search", "get", "describe-structure", "cluster-info", "cluster-for-artifact",
            "describe-cluster", "list-clusters", "trace", "traverse", "impact", "explain",
            "trace-boundary-flow", "trace-from-entrypoint", "trace-from-table", "find-unreferenced",
            "smells", "check-facts", "explain-stack-trace", "status", "agent-lookup", "agent-project",
            "structural-search",
            "resolve"); // Feature 292: name→id resolver (mirrors resolve_symbol).

    /**
     * Feature 194 (FR-015): index-independent commands — they read NO indexed workspace, so the
     * rejection message is generic (no false workspace claim — adjudication I1). {@code loc} is
     * deliberately absent: its {@code LocOptions} already rejects with
     * {@code Unknown option: --project-root} (that existing shape is pinned as its rejection).
     */
    private static final Set<String> PROJECT_ROOT_REJECTS_GENERIC = Set.of(
            "q", "diagnostics", "plugins", "tool-docs",
            // Feature 370: mcp-trace reads trace files and never opens an index.
            "mcp-trace", "agent-route");

    /**
     * Feature 194 (FR-014/FR-015, adjudicated D7 — CENTRALIZED rollout): scans the RAW args for the
     * exact token {@code --project-root} or any {@code --project-root=} prefix and, when the command
     * belongs to a reject class, prints the pinned rejection and returns USAGE. Evaluated at two
     * seams: {@link #execute} pre-dispatch (all top-level spellings, including {@code q} BEFORE any
     * S-expression parsing) and {@link #indexFamily} for the {@code index status|diagnose}
     * sub-spellings (which route without re-entering {@code execute}). Returns {@code null} when the
     * command is not rejected (unclassified commands fall through to their handlers unchanged —
     * honored/positional classes are never scanned here).
     */
    private static Integer rejectProjectRootFlag(String command, String[] args, PrintStream err) {
        boolean workspaceRead = PROJECT_ROOT_REJECTS_WORKSPACE.contains(command);
        if (!workspaceRead && !PROJECT_ROOT_REJECTS_GENERIC.contains(command)) {
            return null;
        }
        for (String arg : args) {
            if ("--project-root".equals(arg) || arg.startsWith("--project-root=")) {
                if (workspaceRead) {
                    err.println(command + " does not accept --project-root. It reads the workspace "
                            + "bound to the current directory (or EFFECTIVE_RETRIEVAL_ROOT, or the last "
                            + "switch-project). Bind first: er switch-project <path> — then re-run, or "
                            + "use a command that accepts --project-root (e.g. fix-context, "
                            + "architecture).");
                } else {
                    err.println(command + " does not accept --project-root (it does not read an "
                            + "indexed workspace). Remove the flag.");
                }
                return USAGE;
            }
        }
        return null;
    }

    /**
     * Feature 194 (FR-012): the flag-like-positional hint for the POSITIONAL-root commands
     * ({@code index} bare/{@code reindex}/{@code bind}, {@code switch-project}) — fired BEFORE any
     * facade work, ahead of the {@code --force} parse (plan-critique PQ-1).
     */
    private static boolean flagLikePositionalHint(String token, PrintStream err) {
        if (token == null || !token.startsWith("-")) {
            return false;
        }
        err.println("Invalid project root '" + token + "': looks like a flag. The project root is "
                + "positional — usage: er index <project-root> [--force] | er switch-project "
                + "<project-root>. Did you mean: er index <path>? (These commands do not accept "
                + "--project-root.)");
        return true;
    }

    public Set<String> commandNames() {
        // The CLI exposes consolidated commands including cluster-info, boundary flows and the index
        // family alongside the existing standalone commands, which remain as thin convenience aliases
        // (the shared service path is identical). traverse <from> <to> already covers the old trace.
        return new TreeSet<>(Set.of("index", "search", "source-search", "architecture", "test-coverage",
                "fix-context",
                "q", // Feature 184: compact S-expression encoding compiling to the 176-frozen Layer-1 grammar.
                "risk", // Feature 181: standalone risk-block operator (CLI-only; same wire as the fix-context embed).
                "related-context", // Feature 180 (roster gap fixed by 194 F2): flagship one-call context packet.
                "get",
                "get-fragment", // Feature 149: exact source-code fragment for an artifact.
                "validate-refactoring", // Feature 151: pre-flight contract-safety check.
                "recommend-tests", // Feature 152: change-set test recommender.
                "find-unreferenced", // Feature 191: negative search (no_test/no_incoming/orphan).
                "smells", // Feature 236: bounded structural-smell scan (dependency.cycle/hub/unstable).
                "check-facts", // Feature 321: deterministic claim verification (batched).
                "explain-stack-trace", // Feature 193: stack-trace frame resolution + recommendation.
                "describe-structure",
                "cluster-info", // Feature 176: merged clustering surface (mirrors get_cluster_info).
                "cluster-for-artifact", "describe-cluster", "list-clusters",
                "trace", "traverse", "impact",
                "explain",
                "trace-boundary-flow", // Feature 176: merged boundary-anchored navigation.
                "trace-from-entrypoint", "trace-from-table",
                "loc", "status", "agent-lookup", "agent-project", "agent-route",
                "structural-search", // Feature 272: predicate-tree structural attribute search (mirrors structural_search).
                "resolve", // Feature 292: name→id resolver (mirrors resolve_symbol).
                "switch-project", "diagnostics", "plugins",
                "tool-docs", // Feature 177: CLI parity for MCP get_tool_docs (docs expansion).
                "snapshot", // Feature 094 (D-4): committable snapshot export/import.
                "mcp-trace", // Feature 370: operator summary of the MCP call trace. NOT "trace" --
                             // that name is the graph path-trace above and must not be shadowed.
                // Feature 371: the edge-utilization census. HONORS --project-root (it reads the bound
                // project's index-manifest.json), so it belongs to neither reject class above.
                "link-census"));
    }

    public static void main(String[] args) {
        int exitCode = OwnedCliInvocation.execute(args, RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault()),
                System.out, System.err);
        if (exitCode != OK) {
            System.exit(exitCode);
        }
    }

    public static int execute(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args == null || args.length == 0) {
            usage(err);
            return USAGE;
        }
        String command = args[0];
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        // Feature 194 (FR-014/FR-015, D7 seam 1): the uniform --project-root contract — reject-class
        // commands fail HERE, on the raw args, before any handler parsing (and before any
        // S-expression parsing for q). Honored/positional commands pass through untouched.
        Integer rejection = rejectProjectRootFlag(command, rest, err);
        if (rejection != null) {
            return rejection;
        }
        // 126: parse format early so the global catch can emit a JSON failure object in JSON mode.
        io.effective.retrieval.mcp.render.ResponseFormat globalFormat = parseFormatEarly(rest);
        try {
            return switch (command) {
                case "index" -> indexFamily(rest, facade, out, err);
                case "search" -> search(rest, facade, out, err);
                case "source-search" -> sourceSearch(rest, out, err);
                case "architecture" -> architecture(rest, facade, out, err);
                case "test-coverage" -> testCoverage(rest, facade, out, err);
                case "fix-context" -> fixContext(rest, facade, out, err);
                case "review-context", "assemble-review-context" ->
                        reviewContext(rest, facade, out, err); // Feature 212 (RC1a)
                case "q" -> q(rest, facade, out, err); // Feature 184
                case "risk" -> risk(rest, facade, out, err); // Feature 181
                case "related-context" -> relatedContext(rest, facade, out, err); // Feature 180
                case "get" -> get(rest, facade, out, err);
                case "get-fragment" -> getFragment(rest, facade, out, err); // Feature 149
                case "validate-refactoring" -> validateRefactoring(rest, facade, out, err); // Feature 151
                case "recommend-tests" -> recommendTests(rest, facade, out, err); // Feature 152
                case "find-unreferenced" -> findUnreferenced(rest, facade, out, err); // Feature 191
                case "smells" -> smells(rest, facade, out, err); // Feature 236
                case "check-facts" -> checkFacts(rest, facade, out, err); // Feature 321
                case "explain-stack-trace" -> explainStackTrace(rest, facade, out, err); // Feature 193
                case "describe-structure" -> describeStructure(rest, facade, out, err);
                case "cluster-info" -> clusterInfo(rest, facade, out, err); // Feature 176
                case "cluster-for-artifact" -> clusterForArtifact(rest, facade, out, err);
                case "describe-cluster" -> describeCluster(rest, facade, out, err);
                case "list-clusters" -> listClusters(rest, facade, out, err);
                case "trace" -> trace(rest, facade, out, err);
                case "traverse" -> traverse(rest, facade, out, err);
                case "impact" -> impact(rest, facade, out, err);
                case "explain" -> explain(rest, facade, out, err);
                case "trace-boundary-flow" -> traceBoundaryFlow(rest, facade, out, err); // Feature 176
                case "trace-from-entrypoint" -> traceFromEntrypoint(rest, facade, out, err);
                case "trace-from-table" -> traceFromTable(rest, facade, out, err);
                case "loc" -> loc(rest, out, err);
                case "mcp-trace" -> mcpTrace(rest, out, err); // Feature 370
                case "link-census" -> linkCensus(rest, facade, out, err); // Feature 371
                case "structural-search" -> structuralSearch(rest, facade, out, err); // Feature 272
                case "resolve" -> resolve(rest, facade, out, err); // Feature 292
                case "agent-lookup", "agent-project", "agent-route" -> AgentCommand.execute(command, rest, facade, out);
                case "status" -> status(rest, facade, out, err);
                case "switch-project" -> switchProject(rest, facade, out, err);
                case "diagnostics" -> diagnostics(rest, out, err);
                case "plugins" -> plugins(rest, out, err);
                case "tool-docs" -> toolDocs(rest, out, err); // Feature 177: MCP get_tool_docs parity.
                case "snapshot" -> snapshot(rest, facade, out, err); // Feature 094 (D-4)
                default -> {
                    err.println("Unknown command: " + command);
                    usage(err);
                    yield USAGE;
                }
            };
        } catch (IllegalArgumentException ex) {
            err.println(ex.getMessage());
            return USAGE;
        } catch (RuntimeException ex) {
            err.println("Command failed: " + ex.getMessage());
            // 126 D7: in JSON mode emit the minimal failure object to stdout (C6).
            // 126 I-3: a secondary serialization failure here must NOT escape as an uncaught
            // stack trace — the error already went to stderr; fall through to a clean exit 1.
            if (globalFormat == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
                try {
                    Map<String, Object> failure = new LinkedHashMap<>();
                    failure.put("ok", false);
                    failure.put("command", command);
                    failure.put("message", ex.getMessage());
                    if (ex instanceof io.effective.retrieval.core.runtime.index.IndexAttemptFailure attempt) {
                        failure.put("diagnostics", attempt.diagnostics());
                    }
                    CliJson.writeStrict(out, failure);
                } catch (RuntimeException serializationFailure) {
                    err.println("Failed to serialize error payload: " + serializationFailure.getMessage());
                }
            }
            return FAILURE;
        }
    }

    /**
     * Feature 176: the {@code index} family mirrors the MCP {@code manage_project_index} tool.
     * {@code index status|reindex|bind|diagnose|receipts [...]} — sub-action FIRST (kebab), mirroring the
     * MCP action enum. Folds the former standalone {@code status}/{@code switch-project}/
     * {@code diagnostics} commands. A bare {@code index <project-root>} (no recognized sub-action)
     * remains a reindex for backward ergonomics.
     */
    private static int indexFamily(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            // No sub-action and no project-root → defer to the reindex path's command-specific diagnostic.
            return index(args, facade, out, err);
        }
        String action = args[0];
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        switch (action) {
            case "status": {
                // Feature 194 (D7 seam 2): `index status --project-root /x` routes here WITHOUT
                // re-entering execute(), so the uniform contract must fire on the canonical name.
                Integer rejection = rejectProjectRootFlag("status", rest, err);
                return rejection != null ? rejection : status(rest, facade, out, err);
            }
            case "diagnose": {
                Integer rejection = rejectProjectRootFlag("diagnostics", rest, err);
                return rejection != null ? rejection : diagnostics(rest, out, err);
            }
            case "bind":
                return switchProject(rest, facade, out, err);
            case "reindex":
                return index(rest, facade, out, err);
            case "receipts":
                return receipts(rest, facade, out);
            default:
                // Bare `index <project-root>` → reindex (action token is the project root positional).
                return index(args, facade, out, err);
        }
    }

    private static int index(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            err.println("Missing required argument: project-root");
            return USAGE;
        }
        // Feature 194 (FR-012): a flag-like first positional (the `er index --project-root` mis-quote
        // that created the junk --help/ and --project-root=/ workspaces) gets the targeted hint BEFORE
        // any option parsing or facade work (the --force token is never reached — PQ-1).
        if (flagLikePositionalHint(args[0], err)) {
            return USAGE;
        }
        // 126: parse format, skip --format flag in positional args
        Options options = parseOptionsAfterPositional("index", args, 1);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        // Feature 174 (Fix 1): --force triggers a forced full rebuild (RetrievalService.indexProjectForced)
        // — the operator-facing recovery path the INCOMPATIBLE remediation text names. Without it, a plain
        // re-index over a Lucene-only incompatibility could take INCREMENTAL/NOOP and reproduce stale facts.
        boolean force = options.flag("--force");
        boolean degradedOk = options.flag("--degraded-ok");
        RetrievalStatus status = facade.index(Path.of(args[0]), force);
        int exit = exitFor(status, degradedOk);
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            Map<String, Object> payload = statusPayload("index", status);
            putDegradedKeys(payload, status, exit);
            CliJson.writeStrict(out, payload);
        } else {
            out.println(renderStatus(status));
        }
        reportDegraded("index", status, degradedOk, err);
        return exit;
    }

    /**
     * Feature 533 (FR-001, FR-002, FR-006): the one exit rule of the producing commands. {@code FAILED} is 1; a
     * degraded ({@code PARTIAL}/{@code INVALID}) generation is 3 unless {@code --degraded-ok} accepts it; every
     * other state keeps HEAD's 0. The generation is already published when this is chosen.
     */
    static int exitFor(RetrievalStatus status, boolean degradedOk) {
        if ("FAILED".equalsIgnoreCase(status.freshness())) {
            return FAILURE;
        }
        return DegradationCauses.isDegraded(status.freshness()) && !degradedOk ? DEGRADED : OK;
    }

    /** Feature 533 (FR-003): {@code ok} is exactly {@code exit == 0}; a degraded result adds its state and causes. */
    private static void putDegradedKeys(Map<String, Object> payload, RetrievalStatus status, int exit) {
        payload.put("ok", exit == OK);
        if (DegradationCauses.isDegraded(status.freshness())) {
            payload.put("degraded", true);
            payload.put("degradedCauses", DegradationCauses.of(status));
        }
    }

    /** Feature 533 (FR-004): the one stderr line a degraded producing command writes. stdout is untouched. */
    private static void reportDegraded(String subject, RetrievalStatus status, boolean degradedOk, PrintStream err) {
        if (!DegradationCauses.isDegraded(status.freshness())) {
            return;
        }
        err.println(subject + " is " + status.freshness() + " (" + String.join(", ", DegradationCauses.of(status))
                + "); " + (degradedOk ? "accepted by --degraded-ok" : "exit 3 — pass --degraded-ok to accept"));
    }

    /**
     * Feature 289: documents the two new controls on the {@code search} usage line — in particular that
     * {@code --phase} is an EXCLUDE set (a listed phase is DROPPED from the results), not an include
     * filter.
     */
    private static final String SEARCH_USAGE = "Usage: search <query> (at most "
            + io.effective.retrieval.core.api.model.QueryGuardBounds.CEILING
            + " Unicode code points; a longer query is refused with search.query_ceiling_exceeded) "
            + "[--kind <k>] [--module <m>] [--max-results <n>, default "
            + io.effective.retrieval.core.api.model.SearchPageDefault.ROWS + "; continue with --cursor] [--min-confidence <EXACT|MANUAL|INFERRED|HEURISTIC>] "
            + "[--phase <BM25,GRAPH,...>] (--phase EXCLUDES the listed MatchPhase values from the results) "
            + "[--no-graph-expand] [--no-subject-seed] (both controls are ON by default; these are the "
            + "negations that restore the pre-expansion posture) "
            + "[--no-subject-anchor] (402/483: subject-anchor promotion, default ON since 483; this flag turns "
            + "it off and restores the pre-483 ranking; --subject-anchor is accepted as a no-op — the lexical rows of "
            + "the types the subject resolver resolved and the query names (whole identifier, exact case; 483) "
            + "move directly below the leading row of the lexical block (rank 1 is unchanged), order kept, scores "
            + "untouched, when they span at most 3 files; the graph appendix is unchanged) "
            + "[--include-mentions] [--include-may] (343: the two calls-facet widens on the graph "
            + "appendix's reverse `calls` hops. The FILTERS are on by default, so these are opt-in "
            + "widens: --include-mentions adds method-reference hops, --include-may adds "
            + "declaring-class-fallback hops. Independent of each other; neither affects `overrides` "
            + "expansion) [--group-by none|file] (407: file nests the same rows under one object per "
            + "source file) [--doc-sink] (506: lexical doc.* rows move below code rows; order only) "
            + "[--bm25-tail] (508: full-text rows follow the multi-token probe's rows instead of being skipped)";

    private static int search(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: query");
            err.println(SEARCH_USAGE);
            return USAGE;
        }
        Options options = Options.parse("search", Arrays.copyOfRange(args, 1, args.length));
        int maxResults = options.positiveInt("--max-results", io.effective.retrieval.core.api.model.SearchPageDefault.ROWS); // 389
        int maxResponseSize = options.positiveInt("--max-response-size", RetrievalControls.defaults().maxResponseSize());
        double minScore = options.score("--min-score", RetrievalControls.defaults().minScore());
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        // Feature 179 (US5/FR-038): when --detailLevel is absent resolve to STANDARD (the single compact
        // default, byte-identical to the legacy CONCISE default). An explicit 'summary'/'standard'/'full'
        // parses and overrides; an unknown non-blank value is a usage error. --projection is no longer
        // recognized (pre-public waiver, no alias).
        DetailLevel detailLevel;
        try {
            detailLevel = DetailLevel.parse(options.value("--detailLevel"));
        } catch (IllegalArgumentException ex) {
            err.println(ex.getMessage());
            return USAGE;
        }
        // Feature 407: --group-by none|file (value-taking; the same parse and message MCP returns).
        io.effective.retrieval.core.api.model.GroupBy groupBy;
        try {
            groupBy = io.effective.retrieval.core.api.model.GroupBy.parse(options.value("--group-by"));
        } catch (IllegalArgumentException ex) {
            err.println(ex.getMessage());
            return USAGE;
        }
        // Feature 091a/091b: structured filters.
        String rawTestScope = options.value("--test-scope");
        boolean invalidTestScope = io.effective.retrieval.core.api.model.TestScope.isInvalid(rawTestScope);
        io.effective.retrieval.core.api.model.QueryFilters filters =
                new io.effective.retrieval.core.api.model.QueryFilters(
                        commaSplit(options.value("--kind")),
                        commaSplit(options.value("--producer")),
                        commaSplit(options.value("--required")),
                        commaSplit(options.value("--prohibited")),
                        io.effective.retrieval.core.api.model.TestScope.parse(rawTestScope),
                        // Feature 091b (T026): --path comma-splits into pathFilter; malformed/leading-slash
                        // detection happens in RetrievalService ahead of the Lucene clause.
                        commaSplit(options.value("--path")));
        SearchCommand command = new SearchCommand(args[0], null, options.value("--module"),
                options.value("--cursor"), minScore, maxResults, maxResponseSize, filters);
        // Feature 289 (FR-015): --min-confidence is a case-insensitive Confidence enum name; an
        // unrecognized non-blank value falls back to no floor AND raises invalidMinConfidence (mirrors
        // --test-scope). Absent ⇒ null, no flag.
        String rawMinConfidence = options.value("--min-confidence");
        Confidence minConfidence = null;
        boolean invalidMinConfidence = false;
        if (rawMinConfidence != null && !rawMinConfidence.isBlank()) {
            try {
                minConfidence = Confidence.valueOf(rawMinConfidence.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                invalidMinConfidence = true;
            }
        }
        // Feature 289 (FR-015): --phase comma-splits into a MatchPhase EXCLUDE set, case-insensitive.
        // Unrecognized tokens are dropped (recognized tokens still apply) and raise invalidPhase ONCE
        // regardless of how many tokens were unknown.
        Set<MatchPhase> phaseFilter = new LinkedHashSet<>();
        boolean invalidPhase = false;
        for (String rawPhase : commaSplit(options.value("--phase"))) {
            try {
                phaseFilter.add(MatchPhase.valueOf(rawPhase.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                invalidPhase = true;
            }
        }
        // Feature 133: --include-fuzzy opts into BM25/fuzzy fallback (default off ⇒ negative-control suppression).
        // Feature 280: the graph-aware retrieval appendix, through the SAME RetrievalService path as
        // the MCP tool (FR-019a), same default, same cursor-fingerprint semantics.
        //
        // Feature 314 (ROADMAP #105) flipped the default to ON, so the expressive burden moves to the
        // NEGATION: `--graph-expand` remains accepted and is now a no-op restatement of the default,
        // and `--no-graph-expand` is what turns the appendix off. A flag whose only form turns the
        // behaviour on cannot turn it off once on is the default, and shipping the flip without the
        // negation would have left an operator unable to express the lexical posture at all.
        RetrievalControls controls = command.toControls(detailLevel)
                .withIncludeFuzzyMatches(options.flag("--include-fuzzy"))
                .withGraphExpand(!options.flag("--no-graph-expand"))
                .withImplExpand(options.flag("--impl-expand"))
                .withRecallFloor(options.flag("--recall-floor"))
                .withRoleDemote(!options.flag("--no-role-demote"))
                .withCollapseMembers(options.flag("--collapse-members"))
                // Feature 310: --appendix-placement <name> selects the GRAPH appendix placement strategy
                // through the SAME RetrievalService path as the MCP parameter. VALUE-taking, so it is
                // deliberately NOT in VALUELESS_FLAGS — that set marks options the parser must treat as
                // boolean; listing this one there would make the parser swallow `reserved-budget` as a
                // positional argument. Unset ⇒ the default strategy when expansion is on (FR-017).
                .withAppendixPlacement(options.value("--appendix-placement"))
                // Feature 311: --tie-break <name> selects the rule governing both bounded selections
                // in graph expansion, through the SAME RetrievalService path as the MCP `tieBreak`
                // parameter. VALUE-taking, so like --appendix-placement it is deliberately NOT in
                // VALUELESS_FLAGS — that set registers boolean flags, and an option placed there
                // consumes no argument, silently reading as unset while `subject-coupling` is swallowed
                // as a positional. Unset ⇒ the default rule when an appendix is produced (FR-011).
                .withTieBreak(options.value("--tie-break"))
                // Feature 364: value-taking, so it must NOT join VALUELESS_FLAGS.
                .withAppendixWindow(options.value("--appendix-window"))
                // Feature 319 (ROADMAP #85): subject-seeded graph expansion is default ON. A control
                // whose only flag turns it on cannot express the pre-flip posture once on is the
                // default, so --no-subject-seed is not bookkeeping — without it the CLI would lose the
                // ability to ask for the old behaviour at all (the trap feature 314 recorded as FR-028).
                // --subject-seed remains accepted and is now a no-op affirmation of the default.
                .withSubjectSeed(!options.flag("--no-subject-seed"))
                // Feature 309: --member-seed opts into member-aware subject seeding (default OFF).
                .withMemberSeed(options.flag("--member-seed"))
                // Feature 483 Stage 2 (482 FR-009): subject-anchor promotion is default ON at the CLI, with
                // --no-subject-anchor to restore the pre-flip posture (the 319/314 trap: a control whose
                // only flag turns it on cannot express "off" once on is the default). --subject-anchor
                // stays accepted as a no-op affirmation. The record default stays false (482 FR-008).
                .withSubjectAnchor(!options.flag("--no-subject-anchor"))
                .withDocSink(options.flag("--doc-sink"))
                .withBm25Tail(options.flag("--bm25-tail"))
                // Feature 289: the confidence-band floor and MatchPhase exclude set (default null/empty
                // ⇒ byte-identical, FR-017).
                .withMinConfidence(minConfidence)
                .withPhaseFilter(phaseFilter)
                // Feature 343: the two calls-facet widens on the expansion appendix. PG-2 finding, recorded
                // rather than assumed: `SearchCommand` builds RetrievalControls through the back-compat
                // constructors, which default both components to false, and this wither chain is the only
                // place the search CLI expresses them — so no SearchCommand component is needed or added.
                .withIncludeMentions(options.flag("--include-mentions"))
                .withIncludeMay(options.flag("--include-may"))
                // Feature 384 (FR-007/FR-014): --query-mode <auto|verbatim>, the CLI half of the MCP
                // `queryMode` input. VALUE-taking, so it must NOT join VALUELESS_FLAGS. Passed through
                // as a raw STRING with no CLI-local defaulting and no parse-time enum reject: an
                // unrecognised value resolves to `auto` in QueryGuardBounds.resolveMode, the same
                // single point the MCP tool resolves through. A CLI that rejected what MCP accepts
                // would be a Principle V divergence, and picocli-style enum options are the easiest
                // way to introduce one here.
                .withQueryMode(options.value("--query-mode"))
                .withGroupBy(groupBy);
        AgentNavigationResponse<RankedResult> response;
        if (invalidMinConfidence || invalidPhase) {
            // Feature 289: at least one of the two new args was invalid — route through the fullest
            // overload so both flags reach the boundary-diagnostic merge in RetrievalService.
            response = facade.searchForAgent(command.query(), command.kind(), command.module(),
                    controls, command.cursor(), invalidTestScope, invalidMinConfidence, invalidPhase);
        } else if (invalidTestScope) {
            response = command.cursor() == null
                    ? facade.searchForAgent(command.query(), command.kind(), command.module(),
                            controls, null, true)
                    : facade.searchForAgent(command.query(), command.kind(), command.module(),
                            controls, command.cursor(), true);
        } else {
            response = command.cursor() == null
                    ? facade.searchForAgent(command.query(), command.kind(), command.module(),
                            controls)
                    : facade.searchForAgent(command.query(), command.kind(), command.module(),
                            controls, command.cursor());
        }
        // 126 T009 Group A: use SearchArtifactsTool.toPayload for JSON mode (parity with MCP)
        // 093 (FR-004): --explain / --rank-explanation opt into the per-row rankExplanation object;
        // passed INLINE here (the CLI mirror of MCP's per-call RenderControls; 407 removed the shared stash).
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            boolean includeRankExplanation = options.flag("--explain") || options.flag("--rank-explanation");
            CliJson.writeStrict(out, SearchArtifactsTool.toPayload(response,
                    new io.effective.retrieval.mcp.tools.RenderControls(detailLevel, includeRankExplanation, groupBy)));
        } else {
            out.print(new io.effective.retrieval.mcp.render.SearchResultsRenderer(format).render(response));
        }
        return OK;
    }

    /**
     * Feature 105: the {@code source-search} command.
     */
    private static int sourceSearch(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: query");
            return USAGE;
        }
        Options options = Options.parse("source-search", Arrays.copyOfRange(args, 1, args.length));
        String projectRoot = options.value("--project-root");
        if (projectRoot == null || projectRoot.isBlank()) {
            err.println("Missing required option: --project-root");
            return USAGE;
        }
        // 126 T010 Group A: add --format dispatch
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        SourceSearchRequest request = new SourceSearchRequest(
                args[0],
                options.positiveInt("--max-results", SourceSearchRequest.DEFAULT_MAX_RESULTS),
                options.positiveInt("--max-response-size", SourceSearchRequest.DEFAULT_MAX_RESPONSE_SIZE),
                options.positiveInt("--max-context-lines", SourceSearchRequest.DEFAULT_MAX_CONTEXT_LINES),
                options.positiveInt("--max-line-length", SourceSearchRequest.DEFAULT_MAX_LINE_LENGTH),
                options.value("--path-prefix"),
                options.value("--path-glob"),
                options.value("--extension"));
        SourceSearchCommand command = new SourceSearchCommand(request);
        var result = new SourceContentSearchService().search(Path.of(projectRoot), request);
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, SearchSourceTool.toPayload(result));
        } else {
            out.print(command.render(result));
        }
        return OK;
    }

    /**
     * Feature 111: the {@code architecture} command.
     */
    private static int architecture(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        Options options = Options.parse("architecture", args);
        // 126 T010 Group A: add --format dispatch
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String projectRoot = options.value("--project-root");
        io.effective.retrieval.core.runtime.architecture.ArchitectureOverview overview =
                (projectRoot == null || projectRoot.isBlank())
                        ? facade.getArchitecture()
                        : facade.getArchitecture(Path.of(projectRoot));
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, GetArchitectureTool.toPayload(overview));
        } else {
            out.print(new ArchitectureCommand().render(overview));
        }
        return OK;
    }

    /**
     * Feature 113: the {@code test-coverage} command.
     */
    private static int testCoverage(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: artifact-id");
            err.println(TestCoverageCommand.usageLine());
            return USAGE;
        }
        String subjectId = args[0];
        Options options = Options.parse("test-coverage", Arrays.copyOfRange(args, 1, args.length));
        // 126 T010 Group A: add --format dispatch
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String projectRoot = options.value("--project-root");
        var view = facade.coveragePage(subjectId,
                projectRoot == null || projectRoot.isBlank() ? null : Path.of(projectRoot),
                GetTestCoverageTool.request(options.value("--cursor")));
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, GetTestCoverageTool.toPayload(view));
        } else {
            out.print(new TestCoverageCommand().render(view));
        }
        return OK;
    }

    /**
     * Feature 086: the {@code fix-context} command.
     */
    private static int fixContext(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: artifact-id");
            err.println(FixContextCommand.usageLine());
            return USAGE;
        }
        String subjectId = args[0];
        Options options = Options.parse("fix-context", Arrays.copyOfRange(args, 1, args.length));
        // 126 T010 Group A: add --format dispatch
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String projectRoot = options.value("--project-root");

        // Feature 168 — optional --token-budget / --intent. Zero/negative budget → validation envelope
        // (boundary at exactly 0 and any negative), mirroring the MCP tool (no partial packet).
        Integer tokenBudget = null;
        String budgetRaw = options.value("--token-budget");
        if (budgetRaw != null && !budgetRaw.isBlank()) {
            try {
                tokenBudget = Integer.valueOf(budgetRaw.trim());
            } catch (NumberFormatException ex) {
                err.println("Invalid --token-budget: must be an integer >= 1");
                return USAGE;
            }
            if (tokenBudget <= 0) {
                out.println("fix-context: " + AssembleFixContextTool.STATUS_INVALID_TOKEN_BUDGET
                        + " (" + AssembleFixContextTool.INVALID_TOKEN_BUDGET_HINT + ")");
                return OK;
            }
        }
        io.effective.retrieval.core.runtime.fixcontext.Intent intent =
                io.effective.retrieval.core.runtime.fixcontext.Intent.parse(options.value("--intent"));

        io.effective.retrieval.core.runtime.fixcontext.FixContextPacket packet =
                (projectRoot == null || projectRoot.isBlank())
                        ? facade.assembleFixContext(subjectId, tokenBudget, intent)
                        : facade.assembleFixContext(subjectId, tokenBudget, intent, Path.of(projectRoot));
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, AssembleFixContextTool.toPayload(packet));
        } else {
            out.print(new FixContextCommand().render(packet));
        }
        return OK;
    }

    /**
     * Feature 212 (RC1a): the {@code review-context} command. Mirrors fix-context: parses {@code --role},
     * one or more {@code --target ref:kind}, optional {@code --project-root} / {@code --format}, calls the
     * SHARED facade, and renders JSON or text via the SAME path the MCP tool uses (MCP/CLI parity).
     */
    private static int reviewContext(String[] args, RetrievalCliFacade facade, PrintStream out,
                                     PrintStream err) {
        String role = null;
        String projectRoot = null;
        String formatRaw = null;
        java.util.List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets =
                new java.util.ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String opt = args[i];
            if (!opt.startsWith("--")) {
                err.println("Unexpected argument: " + opt);
                err.println(ReviewContextCommand.usageLine());
                return USAGE;
            }
            if (i + 1 >= args.length) {
                err.println("Missing value for " + opt);
                return USAGE;
            }
            String value = args[++i];
            switch (opt) {
                case "--role" -> role = value;
                case "--project-root" -> projectRoot = value;
                case "--format" -> formatRaw = value;
                case "--target" -> {
                    int colon = value.lastIndexOf(':');
                    if (colon <= 0) {
                        err.println("Invalid --target (expected ref:kind): " + value);
                        return USAGE;
                    }
                    String ref = value.substring(0, colon);
                    String kindToken = value.substring(colon + 1);
                    io.effective.retrieval.core.api.model.review.TargetKind kind =
                            io.effective.retrieval.core.api.model.review.TargetKind.fromToken(kindToken)
                                    .orElse(null);
                    if (kind == null) {
                        err.println("Invalid target kind (artifactId|path|name): " + kindToken);
                        return USAGE;
                    }
                    targets.add(new io.effective.retrieval.core.api.model.review.ReviewTarget(ref, kind));
                }
                default -> {
                    err.println("Unknown option: " + opt);
                    err.println(ReviewContextCommand.usageLine());
                    return USAGE;
                }
            }
        }
        if (role == null || role.isBlank()) {
            err.println("Missing required option: --role");
            err.println(ReviewContextCommand.usageLine());
            return USAGE;
        }

        io.effective.retrieval.mcp.render.ResponseFormat format =
                io.effective.retrieval.mcp.render.ResponseFormat.parse(formatRaw,
                        io.effective.retrieval.mcp.render.ResponseFormat.JSON);
        io.effective.retrieval.core.api.model.review.ReviewPacket packet =
                (projectRoot == null || projectRoot.isBlank())
                        ? facade.assembleReviewContext(role, targets, java.util.List.of(), null, null, null)
                        : facade.assembleReviewContext(role, targets, java.util.List.of(), null, null, null,
                                Path.of(projectRoot));
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out,
                    io.effective.retrieval.mcp.tools.AssembleReviewContextTool.toPayload(packet, facade.edgeTypeRegistry()));
        } else {
            out.print(new ReviewContextCommand().render(packet));
        }
        return OK;
    }

    /**
     * Feature 184: the compact S-expression encoding. Reads the single S-expr argument
     * {@code (op target :key value …)}, tokenizes → parses → validates → compiles it to an existing
     * CLI command invocation, then RE-DISPATCHES through {@link #execute} so DSL≡CLI byte-identity holds
     * by construction (constitution V). A parse/validation failure emits the structured
     * {@code {error, at, suggestion}} triple — text one-liner to stderr, {@code --format json} (read from
     * the {@code q} argv, independent of any inner {@code :format}) to stdout — with USAGE (2) and NO
     * tool dispatch (FR-013/FR-015).
     */
    private static int q(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        boolean jsonError = parseFormatEarly(args)
                == io.effective.retrieval.mcp.render.ResponseFormat.JSON;
        java.util.List<String> positionals;
        try {
            positionals = CliOptionParser.qExpressions(args); // Feature 456: unknown q options fail loudly
        } catch (IllegalArgumentException ex) {
            err.println(ex.getMessage());
            return USAGE;
        }
        if (positionals.size() > 1) {
            emitParseError(out, err, jsonError, new io.effective.retrieval.cli.sexpr.ParseError(
                    "trailing_input", 1, "pass exactly one S-expression argument (quote it)"));
            return USAGE;
        }
        String expr = positionals.isEmpty() ? null : positionals.get(0);
        if (expr == null) {
            emitParseError(out, err, jsonError, io.effective.retrieval.cli.sexpr.ParseError.of(
                    io.effective.retrieval.cli.sexpr.ErrorCode.EMPTY_INPUT, 1,
                    "provide an S-expression, e.g. `(find PatientService)`"));
            return USAGE;
        }
        io.effective.retrieval.cli.sexpr.SExprCompiler.CompiledInvocation compiled;
        try {
            io.effective.retrieval.cli.sexpr.SExprForm form =
                    io.effective.retrieval.cli.sexpr.SExprParser.parse(expr);
            io.effective.retrieval.cli.sexpr.SExprValidator.validate(form);
            compiled = io.effective.retrieval.cli.sexpr.SExprCompiler.compile(form);
        } catch (io.effective.retrieval.cli.sexpr.SExprParseException ex) {
            emitParseError(out, err, jsonError, ex.parseError());
            return USAGE;
        }
        // Re-dispatch through the SAME entrypoint: byte-identity by construction.
        return execute(compiled.argv(), facade, out, err);
    }

    /** Feature 184: emits a structured S-expr parse error — JSON to stdout or a text one-liner to stderr. */
    private static void emitParseError(PrintStream out, PrintStream err, boolean json,
            io.effective.retrieval.cli.sexpr.ParseError error) {
        if (json) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("error", error.error());
            payload.put("at", error.at());
            payload.put("suggestion", error.suggestion());
            CliJson.writeStrict(out, payload);
        } else {
            err.println("error: " + error.error() + " at " + error.at() + ": " + error.suggestion());
        }
    }

    /**
     * Feature 181: the CLI-only {@code risk} operator. Serializes the SAME {@code RiskBlock} wire the MCP tools
     * embed under {@code risk} (one service path; constitution V). A non-method/unbound/unknown subject yields a
     * null risk block (the error envelope) → emit the fix-context envelope payload so the operator surfaces the
     * same status + recoveryHint as {@code fix-context}.
     */
    private static int risk(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: artifact-id");
            err.println("Usage: risk <artifact-id> [--project-root <path>] [--format json]");
            return USAGE;
        }
        String subjectId = args[0];
        Options options = Options.parse("risk", Arrays.copyOfRange(args, 1, args.length));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String projectRoot = options.value("--project-root");

        io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock risk =
                (projectRoot == null || projectRoot.isBlank())
                        ? facade.risk(subjectId)
                        : facade.risk(subjectId, Path.of(projectRoot));
        if (risk == null) {
            // Surface the same not-indexed/unsupported-subject envelope as fix-context (one service path).
            io.effective.retrieval.core.runtime.fixcontext.FixContextPacket packet =
                    (projectRoot == null || projectRoot.isBlank())
                            ? facade.assembleFixContext(subjectId)
                            : facade.assembleFixContext(subjectId, Path.of(projectRoot));
            CliJson.writeStrict(out, AssembleFixContextTool.toPayload(packet));
            return OK;
        }
        CliJson.writeStrict(out,
                io.effective.retrieval.core.runtime.fixcontext.ChangePacketWire.riskWire(risk));
        return OK;
    }

    private static int relatedContext(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: prompt");
            err.println(io.effective.retrieval.cli.commands.RelatedContextCommand.usageLine());
            return USAGE;
        }
        String prompt = args[0];
        Options options = Options.parse("related-context", Arrays.copyOfRange(args, 1, args.length));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String projectRoot = options.value("--project-root");

        io.effective.retrieval.core.runtime.context.RelatedIntent intent;
        try {
            intent = io.effective.retrieval.core.runtime.context.RelatedIntent.parseStrict(options.value("--intent"));
        } catch (IllegalArgumentException ex) {
            err.println("Invalid --intent: " + ex.getMessage());
            return USAGE;
        }
        java.util.List<String> seeds = new java.util.ArrayList<>();
        String seedsRaw = options.value("--seeds");
        if (seedsRaw != null && !seedsRaw.isBlank()) {
            for (String s : seedsRaw.split(",")) {
                if (!s.isBlank()) {
                    seeds.add(s.trim());
                }
            }
        }
        io.effective.retrieval.core.runtime.context.RelatedContextRequest.Builder builder =
                io.effective.retrieval.core.runtime.context.RelatedContextRequest.builder(prompt)
                        .seedArtifactIds(seeds).intent(intent);
        Integer maxArtifacts = options.integerOrNull("--max-artifacts");
        if (maxArtifacts != null) {
            builder.maxArtifacts(maxArtifacts);
        }
        Integer maxPaths = options.integerOrNull("--max-paths");
        if (maxPaths != null) {
            builder.maxRelationshipPaths(maxPaths);
        }
        Integer maxResponseSize = options.integerOrNull("--max-response-size");
        if (maxResponseSize != null) {
            builder.maxResponseSize(maxResponseSize);
        }
        builder.maxLinks(options.nonNegativeInt("--max-links", 60));
        io.effective.retrieval.core.runtime.context.RelatedContextResponse response =
                (projectRoot == null || projectRoot.isBlank())
                        ? facade.assembleRelatedContext(builder.build())
                        : facade.assembleRelatedContext(builder.build(), Path.of(projectRoot));
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, response);
        } else {
            out.print(new io.effective.retrieval.cli.commands.RelatedContextCommand().render(response));
        }
        return OK;
    }

    private static int get(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            err.println("Missing required argument: artifact-id");
            return USAGE;
        }
        Options options = Options.parse("get", Arrays.copyOfRange(args, 1, args.length));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        var envelope = facade.get(args[0]);
        // 130 US2: serialize the compact ArtifactRef envelope (shared with MCP get_artifact) via CliJson.
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, io.effective.retrieval.mcp.tools.GetArtifactTool.toPayload(envelope));
        } else {
            out.print(new io.effective.retrieval.mcp.render.GetArtifactRenderer(format).render(envelope));
        }
        return OK;
    }

    /**
     * Feature 149: the {@code get-fragment} command — returns the exact source code fragment for a
     * specific artifact. Modeled on the {@code get} command above; shared {@code toPayload} with
     * the MCP {@code get_code_fragment} tool for {@code --format json} (constitution V).
     */
    private static int getFragment(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            err.println("Missing required argument: artifact-id");
            return USAGE;
        }
        Options options = Options.parse("get-fragment", Arrays.copyOfRange(args, 1, args.length));
        parseFormat(options); // Validate format while retaining JSON-only fragment rendering.
        String artifactId = args[0];
        String projectRootStr = options.value("--project-root");
        Path projectRoot = (projectRootStr == null || projectRootStr.isBlank()) ? null : Path.of(projectRootStr);
        int contextLines = options.nonNegativeInt("--context-lines", 0);
        Integer evidenceIndex = options.integerOrNull("--evidence-index");
        io.effective.retrieval.core.runtime.source.FragmentResult result =
                facade.getCodeFragment(projectRoot, artifactId, evidenceIndex, contextLines);
        CliJson.writeStrict(out, io.effective.retrieval.mcp.tools.GetCodeFragmentTool.toPayload(result));
        return OK;
    }

    /**
     * Feature 151: the {@code validate-refactoring} command — pre-flight contract-safety check. Shares the
     * {@code toPayload} with the MCP {@code validate_refactoring} tool for {@code --format json}
     * (constitution V).
     */
    private static int validateRefactoring(String[] args, RetrievalCliFacade facade, PrintStream out,
                                           PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: artifact-id");
            err.println(io.effective.retrieval.cli.commands.ValidateRefactoringCommand.usageLine());
            return USAGE;
        }
        String subjectId = args[0];
        Options options = Options.parse("validate-refactoring", Arrays.copyOfRange(args, 1, args.length));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String changeType = options.value("--change-type");
        if (changeType == null || changeType.isBlank()) {
            err.println("Missing required option: --change-type");
            err.println(io.effective.retrieval.cli.commands.ValidateRefactoringCommand.usageLine());
            return USAGE;
        }
        String newName = options.value("--new-name");
        String newSignature = options.value("--new-signature");
        String newPath = options.value("--new-path");
        boolean includeInferred = !options.flag("--no-inferred");
        String projectRoot = options.value("--project-root");
        io.effective.retrieval.core.runtime.validate.ValidationResult result =
                (projectRoot == null || projectRoot.isBlank())
                        ? facade.validateRefactoring(subjectId, changeType, newName, newSignature, newPath,
                                includeInferred)
                        : facade.validateRefactoring(subjectId, changeType, newName, newSignature, newPath,
                                includeInferred, Path.of(projectRoot));
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out,
                    io.effective.retrieval.core.runtime.validate.ValidationPayload.toPayload(result));
        } else {
            out.print(new io.effective.retrieval.cli.commands.ValidateRefactoringCommand().render(result));
        }
        return OK;
    }

    /**
     * Feature 152: the {@code recommend-tests} command — change-set test recommender. Shares
     * {@code RecommendTestsTool.toPayload} with the MCP {@code recommend_tests} tool for {@code --format json}
     * (constitution V).
     */
    private static int recommendTests(String[] args, RetrievalCliFacade facade, PrintStream out,
                                      PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: artifact-id");
            err.println(io.effective.retrieval.cli.commands.RecommendTestsCommand.usageLine());
            return USAGE;
        }
        java.util.List<String> ids = new ArrayList<>();
        int i = 0;
        while (i < args.length && !args[i].startsWith("--")) {
            ids.add(args[i]);
            i++;
        }
        Options options = Options.parse("recommend-tests", Arrays.copyOfRange(args, i, args.length));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        boolean includeExtended = !options.flag("--no-extended");
        int maxTestsPerTier = options.positiveInt("--max-tests-per-tier", 0);
        String projectRoot = options.value("--project-root");
        io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult result =
                (projectRoot == null || projectRoot.isBlank())
                        ? facade.recommendTests(ids, includeExtended, maxTestsPerTier)
                        : facade.recommendTests(ids, includeExtended, maxTestsPerTier, Path.of(projectRoot));
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out,
                    io.effective.retrieval.mcp.tools.RecommendTestsTool.toPayload(result));
        } else {
            out.print(new io.effective.retrieval.cli.commands.RecommendTestsCommand().render(result));
        }
        return OK;
    }

    /**
     * Feature 191: the {@code find-unreferenced} command — deterministic negative search
     * ({@code no_test} / {@code no_incoming} / {@code orphan}). Shares
     * {@code FindUnreferencedTool.toPayload} with the MCP {@code find_unreferenced} tool for
     * {@code --format json} (constitution V — one service path, identical logical JSON).
     */
    private static int findUnreferenced(String[] args, RetrievalCliFacade facade, PrintStream out,
                                        PrintStream err) {
        Options options = Options.parse("find-unreferenced", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String mode = options.value("--mode");
        if (mode == null || mode.isBlank()) {
            err.println("Missing required option: --mode (no_test|no_incoming|orphan)");
            err.println("Usage: find-unreferenced --mode <no_test|no_incoming|orphan> [--link-type <type>] "
                    + "[--kind <kind>] [--module <glob>] [--path <glob>] [--limit <n>] [--cursor <token>] "
                    + "[--include-tests]");
            return USAGE;
        }
        // Feature 207 (I-2): default productionOnly=true (exclude src/test/ source from no_test);
        // --include-tests opts back in (productionOnly=false).
        Boolean productionOnly = options.flag("--include-tests") ? Boolean.FALSE : null;
        io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest request =
                new io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest(
                        mode,
                        options.value("--link-type"),
                        options.value("--kind"),
                        options.value("--module"),
                        options.value("--path"),
                        options.value("--limit"),
                        options.value("--cursor"),
                        productionOnly);
        io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult result =
                facade.findUnreferenced(request);
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out,
                    io.effective.retrieval.mcp.tools.FindUnreferencedTool.toPayload(result));
        } else {
            out.println("status=" + result.status() + " mode=" + result.mode()
                    + " totalMatched=" + result.totalMatched()
                    + " returned=" + result.entries().size()
                    + (result.nextCursor() != null ? " nextCursor=" + result.nextCursor() : ""));
            for (io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult.Entry entry
                    : result.entries()) {
                out.println(entry.artifactId() + " [" + entry.kind() + "] module=" + entry.module());
            }
            for (io.effective.retrieval.core.api.model.Diagnostic diagnostic : result.diagnostics()) {
                out.println("diagnostic: " + diagnostic.code() + " - " + diagnostic.message());
            }
            out.println("caveat: " + result.caveat());
        }
        return OK;
    }

    /**
     * Feature 236: the {@code smells} command — a bounded, deterministic structural-smell scan
     * (dependency.cycle/hub/unstable) over the active read root. Shares the {@code GraphSmellService}
     * path with the MCP {@code detect_smells} tool (constitution rule 5); {@code --format json} reuses
     * {@code DetectSmellsTool.toPayload} for byte-parity.
     * Usage: {@code smells [--scope <whole-project|artifactId:<id>|module:<path>>] [--kinds <csv>]
     * [--max-findings <n>] [--min-confidence <EXACT|MANUAL|INFERRED|HEURISTIC>] [--cursor <token>]}.
     */
    private static int smells(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        Options options = Options.parse("smells", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        Integer maxFindings = null;
        String maxRaw = options.value("--max-findings");
        if (maxRaw != null && !maxRaw.isBlank()) {
            try {
                maxFindings = Integer.valueOf(maxRaw.trim());
            } catch (NumberFormatException ex) {
                err.println("invalid --max-findings: " + maxRaw);
                return USAGE;
            }
        }
        io.effective.retrieval.cli.commands.SmellsCommand command =
                new io.effective.retrieval.cli.commands.SmellsCommand(
                        options.value("--scope"),
                        options.value("--kinds"),
                        maxFindings,
                        options.value("--min-confidence"),
                        options.value("--cursor"));
        io.effective.retrieval.core.api.model.smell.DetectSmellsResult result =
                facade.detectSmells(command.toRequest());
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, io.effective.retrieval.mcp.tools.DetectSmellsTool.toPayload(result));
        } else {
            out.print(command.render(result));
        }
        return OK;
    }

    /**
     * Feature 321: the {@code check-facts} command — batched, deterministic claim verification over
     * the SHARED {@code RetrievalService.checkFacts} path the MCP tool uses (constitution rule 5).
     * {@code --claims <file>} takes the same JSON array the tool's {@code claims} property accepts,
     * so there is ONE input grammar rather than two.
     */
    private static int checkFacts(String[] args, io.effective.retrieval.cli.RetrievalCliFacade facade,
                                  java.io.PrintStream out, java.io.PrintStream err) {
        // Feature 321: check-facts takes NO positional argument — every input is a flag. The
        // copyOfRange(args, 1, ...) idiom the neighbouring commands use is stripping THEIR positional
        // subject; copying it here silently swallowed the first flag of every invocation, so
        // `check-facts --claims f.json` lost --claims and reported "Unexpected argument: f.json".
        // CheckFactsCliDispatchTest is what caught it; the surface-parity suite could not, because it
        // calls the service directly and never crosses this dispatch.
        Options options = Options.parse("check-facts", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String claimsFile = options.value("--claims");
        java.util.List<io.effective.retrieval.core.api.model.claims.FactClaim> claims;
        try {
            claims = claimsFile != null
                    ? io.effective.retrieval.mcp.tools.CheckFactsTool.parseClaims(
                            parseClaimsJson(java.nio.file.Files.readString(
                                    java.nio.file.Path.of(claimsFile))))
                    : java.util.List.of(inlineClaim(options));
        } catch (java.io.IOException ex) {
            err.println("cannot read --claims file: " + ex.getMessage());
            return USAGE;
        } catch (IllegalArgumentException ex) {
            err.println(ex.getMessage());
            return USAGE;
        }
        io.effective.retrieval.cli.commands.CheckFactsCommand command =
                new io.effective.retrieval.cli.commands.CheckFactsCommand(
                        options.flag("--fail-on-refuted"));
        io.effective.retrieval.core.api.model.claims.ClaimBatchResult result;
        try {
            result = facade.checkFacts(claims);
        } catch (io.effective.retrieval.core.runtime.claims.NotIndexedException ex) {
            err.println(io.effective.retrieval.core.runtime.claims.NotIndexedException.CODE + ": "
                    + ex.getMessage());
            return 2;
        } catch (IllegalArgumentException ex) {
            err.println(ex.getMessage());
            return USAGE;
        }
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out,
                    io.effective.retrieval.mcp.tools.CheckFactsTool.toPayload(result));
        } else {
            out.print(command.render(result));
        }
        return command.exitCode(result);
    }

    /** Parse a claims JSON array into the generic structure {@code CheckFactsTool.parseClaims} takes. */
    private static Object parseClaimsJson(String json) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Object.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalArgumentException("--claims file is not valid JSON: " + ex.getOriginalMessage());
        }
    }

    /** The single-claim convenience form; the file form is the real one. */
    private static io.effective.retrieval.core.api.model.claims.FactClaim inlineClaim(Options options) {
        String predicate = options.value("--predicate");
        String subject = options.value("--subject");
        if (predicate == null || subject == null) {
            throw new IllegalArgumentException(
                    "check-facts needs either --claims <file> or --predicate and --subject");
        }
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("predicate", predicate);
        m.put("subject", java.util.Map.of("ref", subject));
        if (options.value("--object") != null) {
            m.put("object", java.util.Map.of("ref", options.value("--object")));
        }
        if (options.value("--edge-type") != null) {
            m.put("edgeType", options.value("--edge-type"));
        }
        if (options.value("--kind") != null) {
            m.put("kind", options.value("--kind"));
        }
        if (options.value("--value") != null) {
            m.put("value", options.value("--value"));
        }
        if (options.value("--max-hops") != null) {
            m.put("maxHops", Integer.valueOf(options.value("--max-hops").trim()));
        }
        return io.effective.retrieval.mcp.tools.CheckFactsTool.parseClaims(
                java.util.List.of(m)).get(0);
    }

    /**
     * Feature 193: the {@code explain-stack-trace} command — deterministic stack-trace frame
     * resolution + where-to-start recommendation. Exactly ONE of {@code --file <path>} (the
     * primary path for real multi-line traces) or {@code --text <inline>} (short/single-frame
     * convenience) is required; both/neither is a usage error (FR-001/Q3). The {@code --file}
     * path reads AT MOST the 65,536-byte input cap from disk (size checked before read) while
     * reporting the true file size in the truncation diagnostic. Shares
     * {@code ExplainStackTraceTool.toPayload} with the MCP tool for {@code --format json}
     * (constitution V — one service path, identical canonical JSON).
     */
    private static int explainStackTrace(String[] args, RetrievalCliFacade facade, PrintStream out,
                                         PrintStream err) {
        Options options = Options.parse("explain-stack-trace", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String file = options.value("--file");
        String text = options.value("--text");
        if ((file == null) == (text == null)) {
            err.println("Exactly one of --file <path> or --text <inline> is required.");
            err.println("Usage: explain-stack-trace (--file <path> | --text <inline>) [--format json|plain]");
            err.println("  --file is the primary path for real multi-line traces; --text is a "
                    + "short/single-frame convenience (shell argv limits apply).");
            return USAGE;
        }
        String stackTrace;
        long rawSizeBytes;
        if (file != null) {
            Path path = Path.of(file);
            try {
                rawSizeBytes = java.nio.file.Files.size(path);
                // Read at most the input cap (+1 byte is unnecessary: the true size is passed
                // explicitly, so the parser knows whether the byte cap was exceeded).
                try (java.io.InputStream in = java.nio.file.Files.newInputStream(path)) {
                    byte[] prefix = in.readNBytes(
                            io.effective.retrieval.core.runtime.stacktrace.StackTraceParser.MAX_INPUT_BYTES);
                    stackTrace = new String(prefix, java.nio.charset.StandardCharsets.UTF_8);
                }
            } catch (java.io.IOException ex) {
                err.println("Cannot read --file " + file + ": " + ex.getMessage());
                return FAILURE;
            }
        } else {
            stackTrace = text;
            rawSizeBytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        }
        io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult result =
                facade.explainStackTrace(stackTrace, rawSizeBytes);
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out,
                    io.effective.retrieval.mcp.tools.ExplainStackTraceTool.toPayload(result));
        } else {
            out.println("status=" + result.status()
                    + " frames=" + result.trace().frames().size()
                    + " sections=" + result.trace().sections().size()
                    + " unmapped=" + result.unmappedSummary().total());
            io.effective.retrieval.core.runtime.stacktrace.Recommendation recommendation =
                    result.recommendation();
            out.println("recommendation: " + recommendation.status()
                    + (recommendation.artifactId() != null ? " -> " + recommendation.artifactId() : "")
                    + " (" + recommendation.reason() + ")");
            for (io.effective.retrieval.core.api.model.Diagnostic diagnostic : result.diagnostics()) {
                out.println("diagnostic: " + diagnostic.code() + " - " + diagnostic.message());
            }
        }
        return OK;
    }

    private static int describeStructure(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: artifact-id");
            return USAGE;
        }
        Options options = Options.parse("describe-structure", Arrays.copyOfRange(args, 1, args.length));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        io.effective.retrieval.core.runtime.structure.StructureRequest request =
                new io.effective.retrieval.core.runtime.structure.StructureRequest(
                        args[0],
                        options.positiveInt("--max-sections",
                                io.effective.retrieval.core.runtime.structure.StructureRequest.DEFAULT_MAX_SECTIONS),
                        options.positiveInt("--max-items-per-section",
                                io.effective.retrieval.core.runtime.structure.StructureRequest.DEFAULT_MAX_ITEMS_PER_SECTION),
                        options.positiveInt("--max-outgoing-links",
                                io.effective.retrieval.core.runtime.structure.StructureRequest.DEFAULT_MAX_OUTGOING_LINKS),
                        options.positiveInt("--max-incoming-links",
                                io.effective.retrieval.core.runtime.structure.StructureRequest.DEFAULT_MAX_INCOMING_LINKS),
                        options.positiveInt("--max-response-size",
                                io.effective.retrieval.core.runtime.structure.StructureRequest.DEFAULT_MAX_RESPONSE_SIZE),
                        !"false".equalsIgnoreCase(options.value("--include-relationships")));
        // Feature 230 (C2/FR-020): --detail-level standard|full (default standard); parsed via the SHARED
        // DetailLevel.parse (summary→standard; unknown non-blank → IllegalArgumentException). detailLevel is
        // transport-only — it is threaded into BOTH the JSON payload and the render path, NOT the request.
        io.effective.retrieval.core.api.model.DetailLevel detailLevel =
                io.effective.retrieval.core.api.model.DetailLevel.parse(options.value("--detail-level"));
        io.effective.retrieval.core.api.model.structure.ArtifactStructure structure = facade.describeStructure(request);
        // 130 US2: serialize the compact Map payload (shared with MCP describe_artifact_structure) so
        // Rule 1 drops the per-item null/empty fields; replaces raw record serialization.
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, io.effective.retrieval.mcp.tools.DescribeArtifactStructureTool
                    .toPayload(structure, detailLevel));
        } else {
            out.print(new io.effective.retrieval.mcp.render.DescribeArtifactStructureRenderer(format)
                    .render(structure, detailLevel));
        }
        return OK;
    }

    /**
     * Feature 176: {@code cluster-info} mirrors the MCP {@code get_cluster_info} tool — no positional /
     * no {@code --cluster-id} / no {@code --artifact-id} → list; {@code --cluster-id ID} → describe;
     * {@code --artifact-id ID} → containing-cluster. {@code --cluster-id} and {@code --artifact-id} are
     * mutually exclusive.
     */
    private static int clusterInfo(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        Options options = Options.parse("cluster-info", args);
        String clusterId = options.value("--cluster-id");
        String artifactId = options.value("--artifact-id");
        if (clusterId != null && artifactId != null) {
            err.println("--cluster-id and --artifact-id are mutually exclusive; pass at most one.");
            return USAGE;
        }
        if (clusterId != null) {
            // describeCluster expects the id as args[0] then options.
            return describeCluster(prepend(clusterId, stripOption(args, "--cluster-id")), facade, out, err);
        }
        if (artifactId != null) {
            return clusterForArtifact(prepend(artifactId, stripOption(args, "--artifact-id")), facade, out, err);
        }
        return listClusters(args, facade, out, err);
    }

    /**
     * Feature 176: {@code trace-boundary-flow} mirrors the MCP {@code trace_boundary_flow} tool —
     * {@code --entrypoint E} → forward navigation; {@code --table T} → reverse navigation; the two are
     * mutually exclusive and exactly one is required.
     */
    private static int traceBoundaryFlow(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        Options options = Options.parse("trace-boundary-flow", args);
        String entrypoint = options.value("--entrypoint");
        String table = options.value("--table");
        if (entrypoint != null && table != null) {
            err.println("--entrypoint and --table are mutually exclusive; pass exactly one.");
            return USAGE;
        }
        if (entrypoint == null && table == null) {
            err.println("exactly one of --entrypoint or --table is required.");
            return USAGE;
        }
        if (entrypoint != null) {
            return traceFromEntrypoint(prepend(entrypoint, stripOption(args, "--entrypoint")), facade, out, err);
        }
        return traceFromTable(prepend(table, stripOption(args, "--table")), facade, out, err);
    }

    /** Feature 176: returns args with the named option (and its value) removed. */
    private static String[] stripOption(String[] args, String optionName) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals(optionName)) {
                i++; // skip the value too
                continue;
            }
            out.add(args[i]);
        }
        return out.toArray(new String[0]);
    }

    private static String[] prepend(String head, String[] tail) {
        String[] out = new String[tail.length + 1];
        out[0] = head;
        System.arraycopy(tail, 0, out, 1, tail.length);
        return out;
    }

    private static int clusterForArtifact(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: artifact-id");
            return USAGE;
        }
        Options options = Options.parse("cluster-for-artifact", Arrays.copyOfRange(args, 1, args.length));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest request =
                new io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest(args[0],
                        options.positiveInt("--max-response-size",
                                io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest.DEFAULT_MAX_RESPONSE_SIZE));
        io.effective.retrieval.core.api.model.cluster.ClusterPacket packet = facade.clusterForArtifact(request);
        // 130 T036: route JSON mode through the SHARED ClusterPacketRenderer.toPayload Map for MCP parity.
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, io.effective.retrieval.mcp.render.ClusterPacketRenderer.toPayload(packet));
        } else {
            out.print(new io.effective.retrieval.mcp.render.ClusterPacketRenderer(format).render(packet));
        }
        return OK;
    }

    private static int describeCluster(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0 || args[0].startsWith("--")) {
            err.println("Missing required argument: cluster-id");
            return USAGE;
        }
        Options options = Options.parse("describe-cluster", Arrays.copyOfRange(args, 1, args.length));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest request =
                new io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest(args[0],
                        options.positiveInt("--max-members",
                                io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest.DEFAULT_MAX_MEMBERS),
                        options.positiveInt("--max-lineage-neighbors",
                                io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest.DEFAULT_MAX_LINEAGE_NEIGHBORS),
                        options.positiveInt("--max-response-size",
                                io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest.DEFAULT_MAX_RESPONSE_SIZE),
                        options.positiveInt("--members-offset", 1) - 1,
                        options.positiveInt("--lineage-offset", 1) - 1);
        io.effective.retrieval.core.api.model.cluster.ClusterPacket packet = facade.describeCluster(request);
        // 130 T036: route JSON mode through the SHARED ClusterPacketRenderer.toPayload Map for MCP parity.
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, io.effective.retrieval.mcp.render.ClusterPacketRenderer.toPayload(packet));
        } else {
            out.print(new io.effective.retrieval.mcp.render.ClusterPacketRenderer(format).render(packet));
        }
        return OK;
    }

    private static int listClusters(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        Options options = Options.parse("list-clusters", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        io.effective.retrieval.core.runtime.cluster.ListClustersRequest request =
                new io.effective.retrieval.core.runtime.cluster.ListClustersRequest(
                        options.value("--cursor"),
                        options.positiveInt("--max-results",
                                io.effective.retrieval.core.runtime.cluster.ListClustersRequest.DEFAULT_MAX_RESULTS),
                        options.positiveInt("--max-response-size",
                                io.effective.retrieval.core.runtime.cluster.ListClustersRequest.DEFAULT_MAX_RESPONSE_SIZE));
        io.effective.retrieval.core.api.model.cluster.ClusterPacket packet = facade.listClusters(request);
        // 130 T036: route JSON mode through the SHARED ClusterPacketRenderer.toPayload Map for MCP parity.
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, io.effective.retrieval.mcp.render.ClusterPacketRenderer.toPayload(packet));
        } else {
            out.print(new io.effective.retrieval.mcp.render.ClusterPacketRenderer(format).render(packet));
        }
        return OK;
    }

    private static int trace(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length < 2) {
            err.println("Missing required arguments: from-artifact-id to-artifact-id");
            return USAGE;
        }
        Options options = Options.parse("trace", Arrays.copyOfRange(args, 2, args.length));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        var result = facade.trace(args[0], args[1]);
        // 130 T035/T036: route JSON mode through the SHARED TracePathRenderer.toPayload Map so the CLI
        // is byte-identical to the MCP `trace_path` tool (FR-016) and hops are the uniform compact
        // ArtifactRef (no artifactId/sourceLocation string; empty arrays omitted).
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out,
                    io.effective.retrieval.mcp.render.TracePathRenderer.toPayload(result, facade.status()));
        } else {
            out.print(new io.effective.retrieval.mcp.render.TracePathRenderer(format).render(result));
        }
        return OK;
    }

    private static int traverse(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            err.println("Missing required argument: from-artifact-id [to-artifact-id] "
                    + "[--max-depth N] [--max-paths N] [--link-types csv] [--direction forward|reverse|both]");
            return USAGE;
        }
        String from = args[0];
        String to = (args.length >= 2 && !args[1].startsWith("--")) ? args[1] : null;
        Options options = Options.parse("traverse", Arrays.copyOfRange(args, to == null ? 1 : 2, args.length));
        int maxDepth = options.positiveInt("--max-depth",
                RetrievalService.TRAVERSE_DEFAULT_MAX_DEPTH);
        int maxPaths = options.positiveInt("--max-paths",
                RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS);
        String linkTypesCsv = options.value("--link-types");
        java.util.Set<String> linkFilter = linkTypesCsv == null ? java.util.Set.of()
                : java.util.Arrays.stream(linkTypesCsv.split(","))
                        .map(String::trim).filter(s -> !s.isBlank())
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        String dirRaw = options.value("--direction");
        RetrievalService.TraverseDirection dir;
        try {
            dir = dirRaw == null
                    ? RetrievalService.TraverseDirection.FORWARD
                    : RetrievalService.TraverseDirection
                            .valueOf(dirRaw.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            err.println("Invalid --direction: " + dirRaw + " (expected forward|reverse|both)");
            return USAGE;
        }
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        var traverseResult = facade.traverse(new RetrievalService
                .TraverseQuery(from, to, maxDepth, maxPaths, linkFilter, dir,
                        options.flag("--include-lexical")));
        // 130 T036: route JSON mode through the SHARED TraverseRenderer.toPayload Map so the CLI is
        // byte-identical to the MCP `traverse` tool (FR-016 parity) and gets full Rule 1/3 compaction.
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, io.effective.retrieval.mcp.render.TraverseRenderer.toPayload(
                    traverseResult, facade.edgeTypeRegistry()));
        } else {
            out.print(new io.effective.retrieval.mcp.render.TraverseRenderer(format).render(traverseResult));
        }
        return OK;
    }

    private static int impact(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            err.println("Missing required argument: artifact-id");
            return USAGE;
        }
        // Feature 531: the artifact id is optional once --ids or --from-diff names the origins instead.
        boolean positional = !args[0].startsWith("--");
        Options options = Options.parse("impact", Arrays.copyOfRange(args, positional ? 1 : 0, args.length));
        ImpactCommand command = new ImpactCommand(positional ? args[0] : null, options.value("--link-types"),
                null, options.positiveInt("--max-depth", 8),
                RetrievalControls.defaults().minScore(),
                options.positiveInt("--max-results", RetrievalControls.defaults().maxResults()),
                options.positiveInt("--max-response-size", RetrievalControls.defaults().maxResponseSize()),
                options.flag("--include-lexical"),
                // Feature 343: both calls-facet widens are valueless opt-ins (the FILTER is the default),
                // so they follow --include-lexical's shape, not --no-graph-expand's negation shape.
                options.flag("--include-mentions"),
                options.flag("--include-may"), options.value("--cursor"), // 412: MCP impact's `cursor`
                options.flag("--include-import-only")); // 490: MCP impact's `includeImportOnly`
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        var impactResult = facade.impact(ImpactCommand.withOriginModes(command.toQuery(), options.value("--ids"),
                options.flag("--from-diff"), options.value("--base"), options.value("--head"),
                options.value("--diff-path")));
        // 130 US2: serialize the compact ArtifactRef payload (shared with MCP impact) via CliJson.
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, io.effective.retrieval.mcp.tools.ImpactTool.toPayload(impactResult, facade.edgeTypeRegistry()));
        } else {
            out.print(new io.effective.retrieval.mcp.render.ImpactRenderer(format).render(impactResult));
        }
        return OK;
    }

    // Feature 182: explain <from> [<to>] [--style summary|proof] [--max-paths N] [--max-depth N]
    // [--direction forward|reverse|both] [--link-types csv]. Target proofs are shared with the MCP
    // explain_related tool (byte-identical JSON). With no <to> → forward-flow special case (the prior
    // explain_flow behavior, carrying ExplainFlowTool.toPayload verbatim). Feature 284 (G5.2): on the
    // single-arg (no <to>) branch, the flow query has no path-count field, so --max-paths (documented
    // for traverse/two-arg explain) aliases the flow result bound instead of being silently dropped;
    // precedence is --max-results > --max-paths > default.
    private static int explain(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            err.println("Missing required argument: from-artifact-id");
            err.println("Usage: explain <from> [--max-hops N] [--min-score S] [--max-paths N] "
                    + "[--max-results N] [--max-response-size BYTES] [--format json|markdown|plain]");
            err.println("       explain <from> <to> [--style summary|proof] [--direction forward|reverse|both] "
                    + "[--max-depth N] [--max-paths N] [--link-types csv] [--format json|markdown|plain]");
            err.println("  Single-arg 'explain <id>' explains forward flow; there is no path count, so "
                    + "--max-paths bounds the result set (alias for --max-results; --max-results wins).");
            return USAGE;
        }
        String from = args[0];
        if (from == null || from.isBlank()) {
            err.println("invalid_parameters: from is required.");
            return USAGE;
        }
        // The second positional is the optional `to` endpoint (anything not starting with '-').
        boolean hasTo = args.length >= 2 && !args[1].startsWith("-");
        String to = hasTo ? args[1] : null;
        int optionsStart = hasTo ? 2 : 1;
        Options options = Options.parse(hasTo ? "explain related" : "explain flow", Arrays.copyOfRange(args, optionsStart, args.length));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);

        if (to == null) {
            // Forward-flow special case. Flow has no path-count field, so --max-paths (documented
            // for traverse/two-arg explain) aliases the flow result bound here instead of being
            // silently dropped. Precedence: --max-results > --max-paths > default.
            int maxResults = options.positiveInt("--max-results",
                    options.positiveInt("--max-paths", RetrievalControls.defaults().maxResults()));
            ExplainCommand command = new ExplainCommand(from, options.positiveInt("--max-hops", 8),
                    options.score("--min-score", RetrievalControls.defaults().minScore()),
                    maxResults,
                    options.positiveInt("--max-response-size", RetrievalControls.defaults().maxResponseSize()));
            var flowResult = facade.explainFlow(command.toQuery());
            if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
                CliJson.writeStrict(out, io.effective.retrieval.mcp.tools.ExplainFlowTool.toPayload(flowResult));
            } else {
                out.print(new io.effective.retrieval.mcp.render.ExplainFlowRenderer(format).render(flowResult));
            }
            return OK;
        }

        String style = options.value("--style");
        if (style == null || style.isBlank()) {
            style = io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest.STYLE_PROOF;
        }
        if (!io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest.STYLE_PROOF.equals(style)
                && !io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest.STYLE_SUMMARY.equals(style)) {
            err.println("invalid_parameters: style must be one of: proof, summary (was '" + style + "').");
            return USAGE;
        }
        var request = new io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest(from, to, style,
                options.positiveInt("--max-paths", 0), options.positiveInt("--max-depth", 0),
                options.value("--direction"), CliOptionParser.explainLinkTypes(options.value("--link-types")));
        var trace = facade.explainRelated(request);
        // FR-015/SC-005: JSON mode serializes the SAME ExplainRelatedTool.toPayload shape as MCP.
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, io.effective.retrieval.mcp.tools.ExplainRelatedTool.toPayload(trace, facade.edgeTypeRegistry()));
        } else {
            out.print(new io.effective.retrieval.mcp.render.ExplainRelatedRenderer(format).render(trace));
        }
        return OK;
    }

    private static int traceFromEntrypoint(String[] args, RetrievalCliFacade facade, PrintStream out,
                                           PrintStream err) {
        if (args.length == 0) {
            err.println("Missing required argument: entrypoint");
            return USAGE;
        }
        Options options = Options.parse("trace-from-entrypoint", Arrays.copyOfRange(args, 1, args.length));
        io.effective.retrieval.cli.commands.TraceFromEntrypointCommand command =
                new io.effective.retrieval.cli.commands.TraceFromEntrypointCommand(args[0],
                        options.value("--method"),
                        options.positiveInt("--max-depth", RetrievalControls.defaults().maxDepth()),
                        options.positiveInt("--max-results", RetrievalControls.defaults().maxResults()),
                        options.value("--cursor"));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        var result = facade.traceFromEntrypoint(command.entrypoint(), command.method(), command.controls(),
                command.cursor());
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out,
                    io.effective.retrieval.mcp.tools.TraceFromEntrypointTool.toPayload(result));
        } else {
            out.print(new io.effective.retrieval.mcp.render.TraceFromEntrypointRenderer(format).render(result));
        }
        return OK;
    }

    private static int traceFromTable(String[] args, RetrievalCliFacade facade, PrintStream out,
                                      PrintStream err) {
        if (args.length == 0) {
            err.println("Missing required argument: tableName");
            return USAGE;
        }
        Options options = Options.parse("trace-from-table", Arrays.copyOfRange(args, 1, args.length));
        io.effective.retrieval.cli.commands.TraceFromTableCommand command =
                new io.effective.retrieval.cli.commands.TraceFromTableCommand(args[0],
                        options.positiveInt("--max-depth", RetrievalControls.defaults().maxDepth()),
                        options.positiveInt("--max-results", RetrievalControls.defaults().maxResults()),
                        options.value("--cursor"));
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        var result = facade.traceFromTable(command.tableName(), command.controls(), command.cursor());
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, io.effective.retrieval.mcp.tools.TraceFromTableTool.toPayload(result));
        } else {
            out.print(new io.effective.retrieval.mcp.render.TraceFromTableRenderer(format).render(result));
        }
        return OK;
    }

    /**
     * Feature 370: operator summary of the MCP call trace. Index-independent. The body lives in
     * {@code McpTraceCommand} -- this class is under the hot-class size freeze (feature 324), and a
     * command body is exactly the kind of logic that freeze exists to keep out.
     */
    private static int mcpTrace(String[] args, PrintStream out, PrintStream err) {
        return io.effective.retrieval.cli.commands.McpTraceCommand.run(args, out, err, OK, USAGE, FAILURE);
    }

    /**
     * Feature 371: {@code link-census} — the edge-utilization census over the bound project's
     * {@code index-manifest.json}. The registry is handed in from the facade (a live read that opens
     * no index); every count is the read model's.
     */
    private static int linkCensus(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        return io.effective.retrieval.cli.commands.LinkCensusCommand.run(
                args, facade.edgeTypeRegistry(), out, err, OK, USAGE, FAILURE);
    }

    private static int loc(String[] args, PrintStream out, PrintStream err) {
        LocOptions options = LocOptions.parse(args);
        if (!Files.isDirectory(options.root())) {
            err.println("Invalid project root: " + options.root());
            return USAGE;
        }
        FeatureLocCounter.LocReport report = new FeatureLocCounter().count(options.root());
        LocCommand command = new LocCommand(options.minimumRatio());
        // 126: unify --json flag with --format json; both yield strict compact JSON
        if (options.json() || options.format() == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, locPayload(report, options.minimumRatio()));
        } else {
            out.print(command.render(report));
        }
        return options.enforce() && !report.passes(options.minimumRatio()) ? FAILURE : OK;
    }

    /**
     * Feature 272 (T048, US3) — the {@code structural-search} verb: predicate-tree structural attribute
     * search. {@code --query <json>} (or {@code --query @file.json}) carries the SAME request object the
     * MCP {@code structural_search} tool accepts (the {@code match} tree plus optional controls);
     * {@code --max-results}/{@code --max-response-size}/{@code --cursor}/{@code --detail-level} OVERRIDE the
     * matching JSON keys when present. The merged map is fed through the SHARED
     * {@code StructuralSearchTool.parse(...)} self-validation, routed through {@code RetrievalCliFacade}, and
     * rendered via the SHARED {@code StructuralSearchTool.toPayload(...)} so MCP and CLI JSON are
     * byte-identical (FR-001/SC-005). A reject (unknown key / malformed predicate) is emitted as the SAME
     * {@code invalid_parameters} envelope on stdout (JSON) and returns the usage exit code.
     */
    private static int structuralSearch(String[] args, RetrievalCliFacade facade, PrintStream out,
                                        PrintStream err) {
        Options options = Options.parse("structural-search", args);
        parseFormat(options); // validates --format (json|markdown|plain); v1 renders canonical JSON for all.
        String queryRaw = options.value("--query");
        if (queryRaw == null || queryRaw.isBlank()) {
            err.println("Missing required argument: --query");
            err.println("Usage: structural-search --query <json|@file> [--max-results N] "
                    + "[--max-response-size BYTES] [--cursor TOKEN] [--detail-level summary|standard|full] "
                    + "[--format json|markdown|plain]");
            return USAGE;
        }
        String json;
        try {
            json = readQueryArgument(queryRaw);
        } catch (java.io.IOException ex) {
            err.println("Cannot read --query @file: " + ex.getMessage());
            return FAILURE;
        }
        Map<String, Object> input;
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(json, Map.class);
            input = new LinkedHashMap<>(parsed);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            err.println("Invalid --query JSON: " + ex.getOriginalMessage());
            return USAGE;
        }
        // The explicit control flags OVERRIDE the JSON request controls (parity-safe: the SAME keys the
        // MCP tool reads). Absent flags leave the JSON value (or the schema default) untouched.
        overrideOption(input, "maxResults", options.value("--max-results"));
        overrideOption(input, "maxResponseSize", options.value("--max-response-size"));
        overrideOption(input, "cursor", options.value("--cursor"));
        overrideOption(input, "detailLevel", options.value("--detail-level"));

        io.effective.retrieval.mcp.tools.StructuralSearchTool.Parsed parsed =
                io.effective.retrieval.mcp.tools.StructuralSearchTool.parse(input);
        if (parsed.reject() != null) {
            // The reject envelope is the SAME shape the MCP tool emits; serialize it identically.
            CliJson.writeStrict(out, parsed.reject());
            return USAGE;
        }
        io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome outcome =
                facade.structuralSearch(parsed.request());
        // JSON mode is the byte-parity contract (RC-003). markdown/plain are renderers out of parity scope;
        // v1 renders the same canonical JSON payload shape for every format (no separate renderer yet).
        CliJson.writeStrict(out,
                io.effective.retrieval.mcp.tools.StructuralSearchTool.toPayload(outcome, parsed.detailLevel()));
        return OK;
    }

    /**
     * Feature 292 — the {@code resolve} verb: name→id symbol resolution. Flags map to the MCP
     * {@code resolve_symbol} tool; rendering uses the shared {@code ResolveSymbolTool.toPayload} for
     * byte-identical JSON (FR-015/SC-004).
     */
    private static int resolve(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        Options options = Options.parse("resolve", args);
        parseFormat(options);
        Map<String, Object> input = new LinkedHashMap<>();
        String name = options.value("--name");
        if (name != null) input.put("name", name);
        boolean targets = options.flag("--caller-targets");
        String kind = options.value("--kind");
        if (kind != null && (!kind.isBlank() || targets)) input.put("kind", kind);
        String limit = options.value("--limit");
        String page = options.value("--caller-page");
        if (page != null) {
            input.put("callerPage", page);
            if (limit != null) input.put("limit", limit.matches("[1-9][0-9]?") ? Integer.parseInt(limit) : 0);
        } else if (limit != null && !limit.isBlank()) input.put("limit", limit.trim());
        if (targets) input.put("callerTargets", true);
        io.effective.retrieval.mcp.tools.ResolveSymbolTool.Parsed parsed =
                io.effective.retrieval.mcp.tools.ResolveSymbolTool.parse(input);
        if (parsed.reject() != null) {
            CliJson.writeStrict(out, parsed.reject());
            return USAGE;
        }
        var outcome = facade.resolveSymbol(parsed.request());
        var result = io.effective.retrieval.mcp.tools.ResolveSymbolTool.toPayload(outcome, parsed.callerTargets());
        CliJson.writeStrict(out, result);
        return targets && result.containsKey("error") ? FAILURE : OK;
    }

    /** Reads a {@code --query} argument: inline JSON, or {@code @path} loading the file contents. */
    private static String readQueryArgument(String raw) throws java.io.IOException {
        if (raw.startsWith("@")) {
            return Files.readString(Path.of(raw.substring(1)), java.nio.charset.StandardCharsets.UTF_8);
        }
        return raw;
    }

    /** Sets {@code input[key]=value} (string) when {@code value} is present, overriding the JSON request. */
    private static void overrideOption(Map<String, Object> input, String key, String value) {
        if (value != null && !value.isBlank()) {
            input.put(key, value.trim());
        }
    }

    /**
     * Feature 533 (US3, contracts/receipts.md): {@code index receipts [--path P] [--reason R] [--plugin ID]
     * [--cursor C] [--limit N]}. Always JSON, the same body as {@code manage_project_index action=receipts}. A coded
     * refusal (path outside the root, stale cursor, conflicting arguments) exits 2; every answer, "unavailable"
     * included, exits 0.
     */
    private static int receipts(String[] args, RetrievalCliFacade facade, PrintStream out) {
        Options options = Options.parse("index receipts", args);
        String format = options.value("--format");
        if (format != null && !format.equalsIgnoreCase("json")) {
            throw new IllegalArgumentException("index receipts answers in JSON only: --format json");
        }
        Map<String, Object> payload = facade.receipts(
                new io.effective.retrieval.core.runtime.index.receipts.SkipReceiptQuery.Request(
                        options.value("--path"), options.value("--reason"), options.value("--plugin"),
                        options.value("--cursor"), options.integerOrNull("--limit")));
        CliJson.writeStrict(out, payload);
        return payload.containsKey("error") ? USAGE : OK;
    }

    private static int status(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        // 126: status now accepts optional --format flag
        Options options = Options.parse("status", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        RetrievalStatus status = facade.status();
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, statusPayload("status", status));
        } else {
            out.println(renderStatus(status));
        }
        return OK;
    }

    /**
     * Feature 107 US3: the {@code switch-project <projectRoot>} command.
     */
    private static int switchProject(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        // Feature 194 (FR-012): a flag-like first positional previously fell into the misleading
        // "Missing required argument" message (SwitchProjectCommand.parse nulls --prefixed
        // positionals — adjudication Q3); it now gets the targeted hint. Genuinely-empty args keep
        // the FR-013 message verbatim below.
        if (args.length > 0 && flagLikePositionalHint(args[0], err)) {
            return USAGE;
        }
        SwitchProjectCommand command = SwitchProjectCommand.parse(args);
        if (command == null) {
            err.println("Missing required argument: project-root");
            return USAGE;
        }
        // 126: parse format from remaining args after the project-root positional
        Options options = parseOptionsAfterPositional("switch-project", args, 1);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        RetrievalStatus status = facade.switchProject(command.projectRoot());
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            CliJson.writeStrict(out, statusPayload("switch-project", status));
        } else {
            out.println(renderStatus(status));
        }
        return OK;
    }

    private static int diagnostics(String[] args, PrintStream out, PrintStream err) {
        // 126: add --format dispatch; JSON emits a structured payload
        Options options = Options.parse("diagnostics", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            List<String> hintTypes = new DiagnosticsCommand(null).recoveryHintTypes();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", true);
            payload.put("command", "diagnostics");
            payload.put("recoveryHintTypes", hintTypes);
            CliJson.writeStrict(out, payload);
        } else {
            out.println("Recovery hint types:");
            new DiagnosticsCommand(null).recoveryHintTypes().forEach(hint -> out.println("  " + hint));
        }
        return OK;
    }

    private static int plugins(String[] args, PrintStream out, PrintStream err) {
        // Feature 100 T043 (I-4): sub-command routing for config-schema and root-scope.
        // Sub-commands are positioned BEFORE any --flag tokens (same convention as workflow).
        String subcommand = null;
        int subIndex = -1;
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--")) {
                i++; // skip the flag's value token
                continue;
            }
            subcommand = args[i];
            subIndex = i;
            break;
        }
        if ("config-schema".equals(subcommand)) {
            String[] rest = subIndex >= 0 ? removeIndex(args, subIndex) : args;
            return pluginsConfigSchema(rest, out, err);
        }
        if ("root-scope".equals(subcommand)) {
            String[] rest = subIndex >= 0 ? removeIndex(args, subIndex) : args;
            return pluginsRootScope(rest, out, err);
        }
        if (subcommand != null) {
            // Unknown sub-command: error with the subcommand name in the message
            err.println("Unknown plugins sub-command: " + subcommand
                    + ". Valid sub-commands: list, docs, config-schema, root-scope");
            return USAGE;
        }
        // No subcommand: inventory / usage
        // 126: add --format dispatch
        Options options = Options.parse("plugins", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", true);
            payload.put("command", "plugins");
            payload.put("subcommands", List.of("list", "docs", "config-schema", "root-scope"));
            CliJson.writeStrict(out, payload);
        } else {
            out.println("Plugin commands:");
            out.println("  plugins list");
            out.println("  plugins docs");
            out.println("  plugins config-schema <plugin-id>");
            out.println("  plugins root-scope <plugin-id>");
        }
        return OK;
    }

    /**
     * Feature 177 (FR-019, Principle V, 158 lesson): {@code tool-docs <toolName> [--section
     * params|output|manual|examples|all]} — the CLI parity for the MCP {@code get_tool_docs} tool. It routes
     * through the SAME {@link io.effective.retrieval.mcp.tools.GetToolDocsTool} handler (and thus the shared
     * {@code ToolDocsService} catalog) so MCP and CLI cannot diverge. Emits the identical structured result
     * (success payload or {@code invalid_parameters} envelope) as JSON. The env-var MCP tiering does NOT gate
     * the CLI — it documents the full live registered surface regardless.
     *
     * <p>Feature 269 (FR-006): this is a PURE passthrough — it only sets {@code toolName} when a positional
     * arg is present and {@code section} from {@code --section}, with NO section whitelist and NO
     * toolName-required validation of its own. So {@code tool-docs --section catalog} / {@code --section
     * workflows} (no positional) reaches {@link io.effective.retrieval.mcp.tools.GetToolDocsTool#handle}
     * with no {@code toolName} and works for free once the handler dispatches the tool-independent sections
     * first; {@code tool-docs <tool> --section routing} flows through the same handler. No CLI parser change
     * is needed; the {@code ToolDocsRoutingParityTest} exercises this real entrypoint.
     */
    private static int toolDocs(String[] args, PrintStream out, PrintStream err) {
        // First non-flag token is the toolName (required for the per-tool sections; OPTIONAL and ignored for
        // the tool-independent catalog/workflows sections, Feature 269); remaining --flags carry --section.
        String toolName = null;
        int toolNameIndex = -1;
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--")) {
                if (!CliOptionParser.isValueless(args[i])) {
                    i++; // skip the flag's value token
                }
                continue;
            }
            toolName = args[i];
            toolNameIndex = i;
            break;
        }
        String[] optionArgs = toolNameIndex >= 0 ? removeIndex(args, toolNameIndex) : args;
        Options options = Options.parse("tool-docs", optionArgs);
        Map<String, Object> input = new LinkedHashMap<>();
        if (toolName != null) {
            input.put("toolName", toolName);
        }
        String section = options.value("--section");
        if (section != null) {
            input.put("section", section);
        }
        Object result = new io.effective.retrieval.mcp.tools.GetToolDocsTool().handle(input);
        CliJson.writeStrict(out, result);
        // A structured invalid_parameters envelope is a usage error (exit 2); a successful doc lookup is OK.
        boolean isError = result instanceof Map<?, ?> map && "invalid_parameters".equals(map.get("error"));
        return isError ? USAGE : OK;
    }

    /**
     * Feature 100 T043: {@code plugins config-schema <plugin-id>} — returns the declared
     * config schema keys for the given plugin. Purely declarative (C-4); never runs validation.
     */
    private static int pluginsConfigSchema(String[] args, PrintStream out, PrintStream err) {
        // First non-flag positional arg is the plugin id; Options.parse only accepts --flag tokens.
        String pluginId = null;
        int pluginIdIndex = -1;
        for (int i = 0; i < args.length; i++) {
            if (!args[i].startsWith("--")) {
                pluginId = args[i];
                pluginIdIndex = i;
                break;
            }
        }
        String[] flagArgs = pluginIdIndex >= 0 ? removeIndex(args, pluginIdIndex) : args;
        Options options = Options.parse("plugins config-schema", flagArgs);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        PluginMetadataTools tools = new PluginMetadataTools();
        java.util.List<io.effective.retrieval.core.api.model.PluginConfigKey> schema =
                pluginId != null ? tools.pluginConfigSchema(pluginId) : java.util.List.of();
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", true);
            payload.put("pluginId", pluginId != null ? pluginId : "");
            payload.put("configSchema", schema.stream()
                    .map(k -> {
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("key", k.key());
                        entry.put("valueType", k.valueType());
                        entry.put("defaultValue", k.defaultValue());
                        entry.put("description", k.description());
                        return entry;
                    })
                    .toList());
            CliJson.writeStrict(out, payload);
        } else {
            out.println("Config schema for plugin: " + (pluginId != null ? pluginId : "(unknown)"));
            if (schema.isEmpty()) {
                out.println("  (no declared config schema)");
            } else {
                for (io.effective.retrieval.core.api.model.PluginConfigKey k : schema) {
                    out.println("  " + k.key() + " [" + k.valueType() + "]"
                            + (k.defaultValue() != null ? " default=" + k.defaultValue() : "")
                            + " — " + k.description());
                }
            }
        }
        return OK;
    }

    /**
     * Feature 100 T043: {@code plugins root-scope <plugin-id>} — returns the root resolution
     * type for the given plugin (cold-state introspection; no live project needed).
     * Legacy-resolver plugins (mybatis, spring-beans) return {@code resolution: "legacy"} (D-4).
     */
    private static int pluginsRootScope(String[] args, PrintStream out, PrintStream err) {
        // First non-flag positional arg is the plugin id; Options.parse only accepts --flag tokens.
        String pluginId = null;
        int pluginIdIndex = -1;
        for (int i = 0; i < args.length; i++) {
            if (!args[i].startsWith("--")) {
                pluginId = args[i];
                pluginIdIndex = i;
                break;
            }
        }
        String[] flagArgs = pluginIdIndex >= 0 ? removeIndex(args, pluginIdIndex) : args;
        Options options = Options.parse("plugins root-scope", flagArgs);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        PluginMetadataTools tools = new PluginMetadataTools();
        Map<String, Object> scope = pluginId != null
                ? tools.pluginResolvedRootScope(pluginId)
                : Map.of();
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", true);
            payload.put("pluginId", pluginId != null ? pluginId : "");
            payload.putAll(scope);
            CliJson.writeStrict(out, payload);
        } else {
            out.println("Root scope for plugin: " + (pluginId != null ? pluginId : "(unknown)"));
            if (scope.isEmpty()) {
                out.println("  (plugin not found)");
            } else {
                scope.forEach((k, v) -> out.println("  " + k + ": " + v));
            }
        }
        return OK;
    }

    /**
     * Feature 091a: splits a comma-separated CLI filter value into a de-blanked set.
     */
    private static java.util.Set<String> commaSplit(String value) {
        if (value == null || value.isBlank()) {
            return java.util.Set.of();
        }
        java.util.LinkedHashSet<String> result = new java.util.LinkedHashSet<>();
        for (String part : value.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    private static String defaultValue(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    // -----------------------------------------------------------------------
    // Feature 094 (D-4): snapshot command — export/import sub-command router
    // Mirrors the `plugins <sub>` convention (JavaRetrievalCli.java:607-653).
    // -----------------------------------------------------------------------

    /**
     * Feature 094 T034: {@code snapshot <sub-command> [--flags]} — ONE top-level command with
     * {@code export} and {@code import} sub-commands. Sub-command is the first non-flag token
     * (before any {@code --flags}), mirroring {@code plugins} and {@code workflow}.
     */
    private static int snapshot(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        // Sub-command is the first non-flag positional token (before --flags).
        String subcommand = null;
        int subIndex = -1;
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--")) {
                i++; // skip the flag's value token
                continue;
            }
            subcommand = args[i];
            subIndex = i;
            break;
        }
        if ("export".equals(subcommand)) {
            String[] rest = subIndex >= 0 ? removeIndex(args, subIndex) : args;
            return snapshotExport(rest, facade, out, err);
        }
        if ("import".equals(subcommand)) {
            String[] rest = subIndex >= 0 ? removeIndex(args, subIndex) : args;
            return snapshotImport(rest, facade, out, err);
        }
        if (subcommand != null) {
            // Unknown sub-command: error with the valid sub-commands listed.
            err.println("Unknown snapshot sub-command: " + subcommand
                    + ". Valid sub-commands: export, import");
            return USAGE;
        }
        // Bare `snapshot` — bounded usage/inventory payload.
        Options options = Options.parse("snapshot", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", true);
            payload.put("command", "snapshot");
            payload.put("subcommands", List.of("export", "import"));
            CliJson.writeStrict(out, payload);
        } else {
            out.println("Snapshot commands:");
            out.println("  snapshot export --project-root <path> [--out <bundle-path>] [--format json|text]");
            out.println("  snapshot import --project-root <path> [--in <bundle-path>] [--overwrite] [--degraded-ok] "
                    + "[--format json|text]");
            out.println(DEGRADED_EXIT_HELP);
        }
        return OK;
    }

    /**
     * Feature 094 T034: {@code snapshot export} — exports the workspace at {@code --project-root}
     * (or the active project) to a bundle at {@code --out} (or the default bundle path).
     */
    private static int snapshotExport(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        Options options = Options.parse("snapshot export", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String projectRootStr = options.value("--project-root");
        String outStr = options.value("--out");

        Path projectRoot = (projectRootStr != null && !projectRootStr.isBlank())
                ? Path.of(projectRootStr) : null;
        Path bundleTarget;
        if (outStr != null && !outStr.isBlank()) {
            bundleTarget = Path.of(outStr);
        } else if (projectRoot != null) {
            bundleTarget = projectRoot.resolve(io.effective.retrieval.core.runtime.service.RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
        } else {
            err.println("snapshot export requires --project-root or --out to determine the bundle path");
            return USAGE;
        }

        // Delegate to the CLI facade (which delegates to the shared RetrievalService).
        RetrievalStatus status = facade.exportSnapshot(bundleTarget);

        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", !"FAILED".equalsIgnoreCase(status.freshness()));
            payload.put("command", "snapshot export");
            payload.put("bundlePath", bundleTarget.toString());
            payload.put("freshness", status.freshness());
            payload.put("generationId", status.artifactGenerationId());
            payload.put("diagnosticCount", status.diagnostics().size());
            payload.put("diagnostics", status.diagnostics().stream()
                    .map(d -> Map.of("code", d.code(), "severity", String.valueOf(d.severity()),
                            "message", d.message()))
                    .toList());
            CliJson.writeStrict(out, payload);
        } else {
            out.println("snapshot export: " + renderStatus(status));
            out.println("bundle: " + bundleTarget);
        }
        return "FAILED".equalsIgnoreCase(status.freshness()) ? FAILURE : OK;
    }

    /**
     * Feature 094 T034: {@code snapshot import} — imports a bundle at {@code --in}
     * (or the default bundle path) into the workspace at {@code --project-root}. Requires
     * {@code --overwrite} to replace an existing coherent workspace.
     */
    private static int snapshotImport(String[] args, RetrievalCliFacade facade, PrintStream out, PrintStream err) {
        Options options = Options.parse("snapshot import", args);
        io.effective.retrieval.mcp.render.ResponseFormat format = parseFormat(options);
        String projectRootStr = options.value("--project-root");
        String inStr = options.value("--in");
        boolean overwrite = options.flag("--overwrite");
        boolean degradedOk = options.flag("--degraded-ok");

        Path projectRoot = (projectRootStr != null && !projectRootStr.isBlank())
                ? Path.of(projectRootStr) : null;
        Path bundleSource;
        if (inStr != null && !inStr.isBlank()) {
            bundleSource = Path.of(inStr);
        } else if (projectRoot != null) {
            bundleSource = projectRoot.resolve(io.effective.retrieval.core.runtime.service.RetrievalService.DEFAULT_BUNDLE_RELATIVE_PATH);
        } else {
            err.println("snapshot import requires --project-root or --in to determine the bundle path");
            return USAGE;
        }

        // Delegate to the CLI facade (which delegates to the shared RetrievalService).
        RetrievalStatus status = facade.importSnapshot(bundleSource, overwrite);
        int exit = exitFor(status, degradedOk);

        if (format == io.effective.retrieval.mcp.render.ResponseFormat.JSON) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", exit == OK);
            payload.put("command", "snapshot import");
            payload.put("bundlePath", bundleSource.toString());
            payload.put("freshness", status.freshness());
            payload.put("generationId", status.artifactGenerationId());
            payload.put("diagnosticCount", status.diagnostics().size());
            payload.put("diagnostics", status.diagnostics().stream()
                    .map(d -> Map.of("code", d.code(), "severity", String.valueOf(d.severity()),
                            "message", d.message()))
                    .toList());
            putDegradedKeys(payload, status, exit);
            CliJson.writeStrict(out, payload);
        } else {
            out.println("snapshot import: " + renderStatus(status));
        }
        reportDegraded("imported index", status, degradedOk, err);
        return exit;
    }

    static String renderStatus(RetrievalStatus status) {
        String rendered = "artifactGenerationId=" + status.artifactGenerationId()
                + ", graphGenerationId=" + status.graphGenerationId()
                + ", freshness=" + status.freshness()
                + ", diagnostics=" + status.diagnostics().size()
                // Feature 345 (T062, FR-022/SC-009): the human line NEVER omits completeness. An absent
                // field reads as "fine", so UNKNOWN is printed as the literal token rather than dropped.
                + ", completeness="
                + io.effective.retrieval.mcp.render.CompletenessPayload.render(status.completeness())
                + ", census="
                + io.effective.retrieval.mcp.render.CensusSummaryPayload.render(status.censusSummary());
        // Feature 345 (T041, RC-003/SC-009): the HUMAN line carries the violation too. An operator
        // reading "freshness=INVALID, diagnostics=1" learns that something is wrong and nothing about
        // what — and the operator is exactly the audience this diagnostic is written for.
        // Rendered through CoverageViolationPayload.render, not Map.toString: the map's iteration order
        // is deterministic only because it happens to be a LinkedHashMap, so this operator-facing line
        // was pinned by nothing.
        String coverageViolation = io.effective.retrieval.mcp.render.CoverageViolationPayload
                .render(io.effective.retrieval.mcp.render.CoverageViolationPayload.of(status.diagnostics()));
        if (coverageViolation != null) {
            rendered += ", coverageViolation=" + coverageViolation;
        }
        if (status.validationSummary() != null) {
            rendered += ", validationSummary=" + renderSummary(status.validationSummary());
        }
        return rendered;
    }

    /**
     * 126: builds the minimal JSON payload for operational status commands (C5).
     */
    static Map<String, Object> statusPayload(String command, RetrievalStatus status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", true);
        payload.put("command", command);
        payload.put("freshness", status.freshness());
        payload.put("artifactGenerationId", status.artifactGenerationId());
        payload.put("graphGenerationId", status.graphGenerationId());
        payload.put("diagnosticCount", status.diagnostics().size());
        if (status.diagnostics().stream().anyMatch(d -> switch (d.code()) {
            case "index.publication_incomplete", "index.input_unreadable", "index.input_changed",
                    "index.artifact_extraction_refused",
                    "index.artifact_extraction_incomplete" -> true;
            default -> false;
        })) {
            payload.put("diagnostics", status.diagnostics());
        }
        // Feature 345 (T041, FR-026): the SAME projection the MCP payload renders, so the two surfaces
        // cannot use different key names. diagnosticCount is an int — without this the CLI could report
        // INVALID with a count of 1 and no way to learn the violation.
        payload.put("coverageViolation",
                io.effective.retrieval.mcp.render.CoverageViolationPayload.of(status.diagnostics()));
        // Feature 345 (T062): the SAME two projections the MCP payload renders, so FR-026 parity is
        // structural rather than asserted twice. Unconditional — no verdict gate, no terminal gate.
        payload.put("completeness",
                io.effective.retrieval.mcp.render.CompletenessPayload.of(status.completeness()));
        payload.put("censusSummary",
                io.effective.retrieval.mcp.render.CensusSummaryPayload.of(status.censusSummary()));
        return payload;
    }

    /**
     * 126: builds the minimal JSON payload for the {@code loc} command.
     */
    private static Map<String, Object> locPayload(FeatureLocCounter.LocReport report, double minimumRatio) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", true);
        payload.put("command", "loc");
        payload.put("productionJavaLoc", report.productionJavaLoc());
        payload.put("executableTestLoc", report.executableTestLoc());
        payload.put("ratio", Double.isInfinite(report.ratio()) ? "Infinity" : report.ratio());
        payload.put("minimumRatio", minimumRatio);
        payload.put("passes", report.passes(minimumRatio));
        payload.put("requiredTestLoc", report.requiredTestLoc(minimumRatio));
        payload.put("testLocGap", report.testLocGap(minimumRatio));
        List<Map<String, Object>> modules = new ArrayList<>();
        for (FeatureLocCounter.ModuleLocCount module : report.modules()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("module", module.module());
            m.put("productionJavaLoc", module.productionJavaLoc());
            m.put("executableTestLoc", module.executableTestLoc());
            m.put("ratio", Double.isInfinite(module.ratio()) ? "Infinity" : module.ratio());
            m.put("testLocGap", module.testLocGap(minimumRatio));
            modules.add(m);
        }
        payload.put("modules", modules);
        return payload;
    }

    private static String renderSummary(IndexingValidationSummary summary) {
        return "{generationId=" + bound(summary.generationId(), 128)
                + ";artifactGenerationId=" + bound(summary.artifactGenerationId(), 128)
                + ";graphGenerationId=" + bound(summary.graphGenerationId(), 128)
                + ";freshness=" + summary.freshness()
                + ";elapsedMillis=" + summary.elapsedMillis()
                + ";activePlugins=" + renderList(summary.activePlugins(), 100, 128)
                + ";artifactCount=" + summary.artifactCount()
                + ";artifactKindCounts=" + renderMap(summary.artifactKindCounts())
                // Feature 112: unambiguous totals (graph/dropped may be empty for a legacy manifest).
                + ";generatedLinkCount=" + summary.generatedLinkCount()
                + ";graphLinkCount=" + (summary.graphLinkCount() == null ? "" : summary.graphLinkCount())
                + ";droppedLinkCount=" + (summary.droppedLinkCount() == null ? "" : summary.droppedLinkCount())
                + ";linkTypeCounts=" + renderMap(summary.linkTypeCounts())
                + ";diagnosticCounts=" + renderMap(summary.diagnosticCounts())
                + ";diagnosticSummaries=" + renderDiagnosticSummaries(summary.diagnosticSummaries())
                + ";pluginStatuses=" + renderPluginStatuses(summary.pluginStatuses())
                + ";rootOriginCounts=" + renderMap(summary.rootOriginCounts())
                + ";truncated=" + summary.truncated()
                + ";truncation=" + renderTruncation(summary.truncation())
                + ";followUpHints=" + renderList(summary.followUpHints(), 10, 256) + "}";
    }

    private static String renderMap(Map<String, Integer> values) {
        return "{" + String.join("|", values.entrySet().stream()
                .limit(100)
                .map(entry -> bound(entry.getKey(), 128) + ":" + entry.getValue())
                .toList()) + "}";
    }

    private static String renderList(Iterable<String> values, int maxItems, int maxLength) {
        java.util.ArrayList<String> rendered = new java.util.ArrayList<>();
        values.forEach(value -> {
            if (rendered.size() < maxItems) {
                rendered.add(bound(value, maxLength));
            }
        });
        return "[" + String.join("|", rendered) + "]";
    }

    private static String renderPluginStatuses(
            Iterable<IndexingValidationSummary.PluginStatusSummary> statuses
    ) {
        java.util.ArrayList<String> rendered = new java.util.ArrayList<>();
        statuses.forEach(status -> {
            if (rendered.size() >= 100) {
                return;
            }
            rendered.add(bound(status.pluginId(), 128)
                + ":" + bound(status.version(), 128)
                + ":" + bound(status.runStatus(), 64)
                + ":" + status.artifactCount()
                + ":" + status.linkCount()
                + ":" + status.diagnosticCount());
        });
        return "[" + String.join("|", rendered) + "]";
    }

    private static String renderDiagnosticSummaries(
            Iterable<io.effective.retrieval.core.api.model.DiagnosticSummary> summaries
    ) {
        java.util.ArrayList<String> rendered = new java.util.ArrayList<>();
        for (io.effective.retrieval.core.api.model.DiagnosticSummary summary : summaries) {
            if (rendered.size() >= 100) {
                break;
            }
            rendered.add(bound(summary.code(), 128)
                    + ":" + summary.sampledCount()
                    + ":" + summary.omittedCount()
                    + ":" + summary.totalCount());
        }
        return "[" + String.join("|", rendered) + "]";
    }

    private static String renderTruncation(IndexingValidationSummary.Truncation truncation) {
        return "{maxItems=" + truncation.maxItems()
                + ";originalItems=" + truncation.originalItems()
                + ";returnedItems=" + truncation.returnedItems()
                + ";omittedItems=" + truncation.omittedItems()
                + ";reason=" + bound(truncation.reason(), 128) + "}";
    }

    private static String bound(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private static void usage(PrintStream err) {
        err.println("Usage: java-retrieval <command> [options]");
        err.println("Supported commands: " + String.join(", ", new JavaRetrievalCli().commandNames()));
        // Feature 194 (FR-018): the index/switch-project root is POSITIONAL — the mis-quote guard.
        err.println("index <project-root> [--force] | switch-project <project-root> — the project root is "
                + "positional; these commands do not accept --project-root.");
        // Feature 533 (FR-005): the degraded exit is discoverable from help, beside the line 194 pins.
        err.println(DEGRADED_EXIT_HELP);
        // Feature 364 (FR-010): the three appendix postures were reachable and undocumented — an
        // agent that learns flags from `--help` could not find any of them. Listed together because
        // they compose: placement chooses the merged ORDER, tie-break chooses WHICH neighbours
        // survive, window chooses where the order is CUT. Unknown values degrade to the default and
        // the response reports what ran, so a typo never fails a retrieval.
        err.println("search <query> [--appendix-placement reserved-budget|trailing] "
                + "[--tie-break subject-coupling|alphabetical] "
                + "[--appendix-window reserved|additive] — appendix controls; additive is the default "
                + "for --appendix-window, unknown names resolve to it, and the response says which ran.");
        // Feature 384 (FR-014): the guard's threshold and its escape hatch must be discoverable from
        // the CLI's own help, not only from the MCP schema description. A caller who cannot predict
        // when their query is rewritten has to read source to find out, and Principle V asks the two
        // surfaces to document the same behaviour, not just to implement it.
        err.println("search <query> [--query-mode auto|verbatim] — above "
                + io.effective.retrieval.core.api.model.QueryGuardBounds.THRESHOLD
                + " code points a query is reduced to its first line plus the identifiers extracted "
                + "from its body, and the response reports the query actually executed; "
                + "--query-mode verbatim disables that and searches the text exactly as given. "
                + "Shorter queries are never reduced. Unknown values resolve to auto.");
        err.println("resolve --name <symbol> [--caller-targets [--caller-page first|TOKEN]] (java.method only in caller mode)");
        err.println(SourceSearchCommand.usageLine());
        err.println(ArchitectureCommand.usageLine());
        err.println(TestCoverageCommand.usageLine());
        err.println(FixContextCommand.usageLine());
        err.println(ReviewContextCommand.usageLine());
        err.println(io.effective.retrieval.cli.commands.RelatedContextCommand.usageLine());
        err.println(io.effective.retrieval.cli.commands.ValidateRefactoringCommand.usageLine());
        err.println(io.effective.retrieval.cli.commands.LinkCensusCommand.usageLine()); // Feature 371
    }

    /**
     * 053 D14 / FR-010: parses the {@code --format} flag value (one of
     * {@code json}, {@code markdown}, {@code plain}). Returns the matched
     * {@link io.effective.retrieval.mcp.render.ResponseFormat}, defaulting
     * to JSON when the flag is absent. Throws
     * {@link IllegalArgumentException} on unknown values so the
     * top-level catch maps to USAGE exit (FR-010).
     */
    private static io.effective.retrieval.mcp.render.ResponseFormat parseFormat(Options options) {
        String raw = options.value("--format");
        if (raw == null || raw.isBlank()) {
            return io.effective.retrieval.mcp.render.ResponseFormat.JSON;
        }
        try {
            return io.effective.retrieval.mcp.render.ResponseFormat
                    .valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid --format: " + raw + " (expected json|markdown|plain)");
        }
    }

    /**
     * 126: parse format from raw args without throwing, for the global catch handler.
     * Returns JSON if the format cannot be determined (safe default).
     */
    private static io.effective.retrieval.mcp.render.ResponseFormat parseFormatEarly(String[] args) {
        for (int i = 0; i < args.length - 1; i++) {
            if ("--format".equals(args[i])) {
                String raw = args[i + 1];
                try {
                    return io.effective.retrieval.mcp.render.ResponseFormat
                            .valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    return io.effective.retrieval.mcp.render.ResponseFormat.JSON;
                }
            }
        }
        return io.effective.retrieval.mcp.render.ResponseFormat.JSON;
    }

    /**
     * Parses options from args starting at {@code startIndex}, ignoring positional args before that.
     */
    /** Returns a copy of {@code args} with the element at {@code index} removed. */
    private static String[] removeIndex(String[] args, int index) {
        java.util.List<String> list = new java.util.ArrayList<>(Arrays.asList(args));
        list.remove(index);
        return list.toArray(new String[0]);
    }

    private static Options parseOptionsAfterPositional(String domain, String[] args, int startIndex) {
        if (startIndex >= args.length) {
            return Options.parse(domain, new String[0]);
        }
        return Options.parse(domain, Arrays.copyOfRange(args, startIndex, args.length));
    }

    private static final class Options {
        private final Map<String, String> values;

        private Options(Map<String, String> values) {
            this.values = values;
        }

        static Options parse(String domain, String[] args) {
            return new Options(CliOptionParser.parse(domain, args));
        }

        String value(String option) {
            return values.get(option);
        }

        /** Feature 133: true iff a valueless boolean flag was present on the command line. */
        boolean flag(String option) {
            return values.containsKey(option);
        }

        int positiveInt(String option, int fallback) {
            String value = values.get(option);
            if (value == null) {
                return fallback;
            }
            try {
                int parsed = Integer.parseInt(value);
                if (parsed <= 0) {
                    throw new NumberFormatException("non-positive");
                }
                return parsed;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid value for " + option + ": " + value);
            }
        }

        /** Feature 149: returns an Integer from the named option, or null if not specified. */
        Integer integerOrNull(String option) {
            String value = values.get(option);
            if (value == null) {
                return null;
            }
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid value for " + option + ": " + value);
            }
        }

        /** Feature 149: returns a non-negative int from the named option, or fallback if not specified. */
        int nonNegativeInt(String option, int fallback) {
            String value = values.get(option);
            if (value == null) {
                return fallback;
            }
            try {
                int parsed = Integer.parseInt(value);
                if (parsed < 0) {
                    throw new NumberFormatException("negative");
                }
                return parsed;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid value for " + option + ": " + value);
            }
        }

        double score(String option, double fallback) {
            String value = values.get(option);
            if (value == null) {
                return fallback;
            }
            try {
                double parsed = Double.parseDouble(value);
                if (parsed < 0.0 || parsed > 1.0) {
                    throw new NumberFormatException("out of range");
                }
                return parsed;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid value for " + option + ": " + value);
            }
        }
    }

    private record LocOptions(Path root, boolean json, io.effective.retrieval.mcp.render.ResponseFormat format, boolean enforce, double minimumRatio) {
        static LocOptions parse(String[] args) {
            Path root = Path.of(".");
            boolean rootProvided = false;
            boolean json = false;
            io.effective.retrieval.mcp.render.ResponseFormat format = io.effective.retrieval.mcp.render.ResponseFormat.JSON;
            boolean enforce = false;
            double minimumRatio = LocCommand.DEFAULT_MINIMUM_RATIO;
            List<String> values = new ArrayList<>(List.of(args));
            for (int i = 0; i < values.size(); i++) {
                String arg = values.get(i);
                if ("--json".equals(arg)) {
                    json = true;
                } else if ("--enforce".equals(arg)) {
                    enforce = true;
                } else if ("--minimum-ratio".equals(arg)) {
                    if (i + 1 >= values.size()) {
                        throw new IllegalArgumentException("Missing value for --minimum-ratio");
                    }
                    minimumRatio = parseMinimumRatio(values.get(++i));
                } else if ("--format".equals(arg)) {
                    if (i + 1 >= values.size()) {
                        throw new IllegalArgumentException("Missing value for --format");
                    }
                    String raw = values.get(++i);
                    try {
                        format = io.effective.retrieval.mcp.render.ResponseFormat
                                .valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
                    } catch (IllegalArgumentException ex) {
                        throw new IllegalArgumentException("Invalid --format: " + raw + " (expected json|markdown|plain)");
                    }
                } else if (arg.startsWith("--")) {
                    throw new IllegalArgumentException("Unknown option: " + arg);
                } else if (!rootProvided) {
                    root = Path.of(arg);
                    rootProvided = true;
                } else {
                    throw new IllegalArgumentException("Unexpected argument: " + arg);
                }
            }
            return new LocOptions(root, json, format, enforce, minimumRatio);
        }

        private static double parseMinimumRatio(String value) {
            try {
                double parsed = Double.parseDouble(value);
                if (parsed <= 0.0 || Double.isInfinite(parsed) || Double.isNaN(parsed)) {
                    throw new NumberFormatException("non-positive");
                }
                return parsed;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid value for --minimum-ratio: " + value);
            }
        }
    }
}
