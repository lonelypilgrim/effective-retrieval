package io.effective.retrieval.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Closed option domains for the CLI's generic parser; handlers retain typed-value semantics. */
final class CliOptionParser {
    // Feature 133: valueless boolean flags — present ⇒ true, no following value consumed.
    // Feature 094: --overwrite is a valueless boolean flag for `snapshot import`.
    // 093: --explain / --rank-explanation opt into the per-row rankExplanation object (default off).
    // Feature 174: --force is a valueless boolean flag for `index` (forced full-rebuild recovery).
    // Feature 533: --degraded-ok (index, snapshot import) accepts a PARTIAL/INVALID result with exit 0.
    // Feature 207: --include-tests is a valueless opt-out flag for `find-unreferenced` (productionOnly=false).
    // Feature 287: --include-lexical opts into the `lexical.` cross-tier link tier for impact/traverse
    // (default OFF ⇒ byte-identical to the pre-feature build).
    private static final java.util.Set<String> VALUELESS_FLAGS = java.util.Set.of("--caller-targets", "--include-fuzzy",
            "--overwrite", "--no-inferred", "--explain", "--rank-explanation", "--force", "--degraded-ok",
            "--include-tests", "--graph-expand", "--no-graph-expand", "--impl-expand",
            "--recall-floor", "--no-role-demote",
            "--collapse-members", "--include-lexical", "--subject-seed", "--member-seed",
            "--no-subject-seed", "--subject-anchor", "--no-subject-anchor", "--fail-on-refuted", "--doc-sink",
            "--bm25-tail",
            // Feature 343: both calls-facet widens are VALUELESS booleans, so this set is where they
            // belong. The opposite trap (a value-taking option listed here, silently swallowing its
            // value as a positional) is what --appendix-placement and --tie-break document; it does
            // not apply to these two.
            "--include-mentions", "--include-may",
            // Feature 490: impact's import-only widen, valueless like the two above.
            "--include-import-only",
            // Feature 531: impact's diff-seed mode switch.
            "--from-diff");

    /**
     * Feature 531: options that may repeat, with the separator their values are joined by, in order. {@code --ids} is
     * a comma list; {@code --diff-path} values are paths taken verbatim (a path may hold a comma), so they are joined
     * by NUL, which no command-line argument can contain.
     */
    private static final Map<String, String> REPEATABLE = Map.of(
            "--diff-path", io.effective.retrieval.cli.commands.ImpactCommand.PATH_SEPARATOR, "--ids", ",");

    private static final Map<String, Set<String>> DOMAINS = Map.ofEntries(
            Map.entry("architecture", options("--format --project-root")),
            Map.entry("check-facts file", options("--claims --fail-on-refuted --format")),
            Map.entry("check-facts inline", options("--edge-type --fail-on-refuted --format --kind --max-hops --object --predicate "
                    + "--subject --value")),
            Map.entry("cluster-for-artifact", options("--format --max-response-size")),
            Map.entry("cluster-info", options("--artifact-id --cluster-id --cursor --format --lineage-offset --max-lineage-neighbors "
                    + "--max-members --max-response-size --max-results --members-offset")),
            Map.entry("describe-cluster", options("--format --lineage-offset --max-lineage-neighbors --max-members --max-response-size "
                    + "--members-offset")),
            Map.entry("describe-structure", options("--detail-level --format --include-relationships --max-incoming-links "
                    + "--max-items-per-section --max-outgoing-links --max-response-size --max-sections")),
            Map.entry("diagnostics", options("--format")),
            Map.entry("explain flow", options("--format --max-hops --max-paths --max-response-size --max-results --min-score")),
            Map.entry("explain related", options("--direction --format --link-types --max-depth --max-paths --style")),
            Map.entry("explain-stack-trace", options("--file --format --text")),
            Map.entry("find-unreferenced", options("--cursor --format --include-tests --kind --limit --link-type --mode --module --path")),
            Map.entry("fix-context", options("--format --intent --project-root --token-budget")),
            Map.entry("get", options("--format")),
            Map.entry("get-fragment", options("--context-lines --evidence-index --format --project-root")),
            Map.entry("impact", options("--base --cursor --diff-path --format --from-diff --head --ids "
                    + "--include-import-only --include-lexical --include-may "
                    + "--include-mentions --link-types "
                    + "--max-depth --max-response-size --max-results")),
            Map.entry("index", options("--degraded-ok --force --format")),
            Map.entry("index receipts", options("--cursor --format --limit --path --plugin --reason")),
            Map.entry("list-clusters", options("--cursor --format --max-response-size --max-results")),
            Map.entry("plugins", options("--format")),
            Map.entry("plugins config-schema", options("--format")),
            Map.entry("plugins root-scope", options("--format")),
            Map.entry("recommend-tests", options("--format --max-tests-per-tier --no-extended --project-root")),
            Map.entry("related-context", options("--format --intent --max-artifacts --max-links --max-paths --max-response-size "
                    + "--project-root --seeds")),
            Map.entry("resolve", options("--caller-targets --caller-page --format --kind --limit --name")),
            Map.entry("risk", options("--format --project-root")),
            Map.entry("search", options("--appendix-placement --appendix-window --bm25-tail --collapse-members --cursor --detailLevel "
                    + "--doc-sink --explain --format --graph-expand --group-by --impl-expand --include-fuzzy "
                    + "--include-may --include-mentions --kind --max-response-size --max-results "
                    + "--member-seed --min-confidence --min-score --module --no-graph-expand --no-role-demote "
                    + "--no-subject-anchor --no-subject-seed --path --phase --producer --prohibited --query-mode "
                    + "--rank-explanation --recall-floor --required --subject-anchor --subject-seed "
                    + "--test-scope --tie-break")),
            Map.entry("smells", options("--cursor --format --kinds --max-findings --min-confidence --scope")),
            Map.entry("snapshot", options("--format")),
            Map.entry("snapshot export", options("--format --out --project-root")),
            Map.entry("snapshot import", options("--degraded-ok --format --in --overwrite --project-root")),
            Map.entry("source-search", options("--extension --format --max-context-lines --max-line-length --max-response-size "
                    + "--max-results --path-glob --path-prefix --project-root")),
            Map.entry("status", options("--format")),
            Map.entry("structural-search", options("--cursor --detail-level --format --max-response-size --max-results --query")),
            Map.entry("switch-project", options("--format")),
            Map.entry("test-coverage", options("--cursor --format --project-root")),
            Map.entry("tool-docs", options("--section")),
            Map.entry("trace", options("--format")),
            Map.entry("trace-boundary-flow", options("--cursor --entrypoint --format --max-depth --max-results --method --table")),
            Map.entry("trace-from-entrypoint", options("--cursor --format --max-depth --max-results --method")),
            Map.entry("trace-from-table", options("--cursor --format --max-depth --max-results")),
            Map.entry("traverse", options("--direction --format --include-lexical --link-types --max-depth --max-paths")),
            Map.entry("validate-refactoring", options("--change-type --format --new-name --new-path --new-signature --no-inferred "
                    + "--project-root")),
            Map.entry("check-facts", options("--claims --edge-type --fail-on-refuted --format --kind --max-hops --object --predicate "
                    + "--subject --value")));

    private CliOptionParser() {}

    private static Set<String> options(String names) {
        return Set.of(names.split(" "));
    }

    private static Set<String> domain(String name) {
        Set<String> supported = DOMAINS.get(name);
        if (supported == null) {
            throw new IllegalStateException("Unknown CLI option domain: " + name);
        }
        return supported;
    }

    static boolean isValueless(String option) {
        return VALUELESS_FLAGS.contains(option);
    }

    private static void requireSupported(String domain, Set<String> supported, String option) {
        if (!supported.contains(option)) {
            throw new IllegalArgumentException("Unknown option: " + option + " (command: " + domain + ")");
        }
    }

    /**
     * Feature 456 (FR-003): q's argv. The only q-level option is {@code --format <value>}; every other
     * {@code --} token, including {@code --} itself and any {@code --name=value} spelling, is an unknown
     * option, and a {@code --format} with no following non-option token is a missing value. Before 456 q
     * skipped these silently. Returns the positional tokens in order; q keeps its own one-expression rule.
     */
    static List<String> qExpressions(String[] args) {
        List<String> positionals = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String token = args[i];
            if (token.equals("--format")) {
                if (i + 1 >= args.length || args[i + 1].startsWith("--")) {
                    throw new IllegalArgumentException("Missing value for --format");
                }
                i++;
            } else if (token.startsWith("--")) {
                throw new IllegalArgumentException("Unknown option: " + token + " (command: q)");
            } else {
                positionals.add(token);
            }
        }
        return positionals;
    }

    static Set<String> explainLinkTypes(String raw) {
        if (raw == null || raw.isEmpty()) return Set.of();
        return io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest
                .normalizeScope(List.of(raw.split(",", -1)));
    }

    static Map<String, String> parse(String name, String[] args) {
        Set<String> supported = domain(name);
        boolean paging = "resolve".equals(name) && java.util.Arrays.asList(args).contains("--caller-page");
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (!option.startsWith("--")) {
                throw new IllegalArgumentException("Unexpected argument: " + option);
            }
            requireSupported(name, supported, option);
            if (paging && values.containsKey(option)) {
                throw new IllegalArgumentException("Do not repeat " + option + " when paging caller targets.");
            }
            // One compatibility exception: bare negation or the historically accepted literal true.
            if (option.equals("--no-extended")) {
                if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                    String value = args[++i];
                    if (!value.equals("true")) {
                        throw new IllegalArgumentException("Invalid value for --no-extended: " + value
                                + " (expected literal true or no value)");
                    }
                }
                values.put(option, "true");
                continue;
            }
            if (isValueless(option)) {
                values.put(option, "true");
                continue;
            }
            if (i + 1 >= args.length || args[i + 1].startsWith("--")) {
                throw new IllegalArgumentException("Missing value for " + option);
            }
            String value = args[++i];
            if ("explain related".equals(name) && "--link-types".equals(option) && values.containsKey(option)) {
                throw new IllegalArgumentException("Provide --link-types once as a comma-separated list");
            }
            values.merge(option, value, (earlier, later) -> REPEATABLE.containsKey(option)
                    ? earlier + REPEATABLE.get(option) + later : later);
        }
        if (name.equals("check-facts")) {
            String mode = values.containsKey("--claims") ? "check-facts file" : "check-facts inline";
            Set<String> modeOptions = domain(mode);
            values.keySet().forEach(option -> requireSupported(mode, modeOptions, option));
        }
        return values;
    }
}
