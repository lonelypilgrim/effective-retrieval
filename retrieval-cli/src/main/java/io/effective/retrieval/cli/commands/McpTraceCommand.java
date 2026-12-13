package io.effective.retrieval.cli.commands;

import io.effective.retrieval.mcp.trace.CensusReading;
import io.effective.retrieval.mcp.trace.TraceCensusLine;
import io.effective.retrieval.mcp.trace.TraceConfigResources;
import io.effective.retrieval.mcp.trace.TraceSummariser;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Renders the MCP call-trace summary for an operator (feature 370, contracts/mcp-trace-cli.md).
 *
 * <p><strong>Parsing and rendering only.</strong> Every count is delegated to
 * {@link TraceSummariser}, which is the same code the sabotage suite drives. A second counter here
 * would let capture and summary diverge while both still passed, and would re-encode FR-016a's
 * rules in Java, hollowing out FR-020.
 *
 * <p>The command never writes to or deletes from the trace directory: retention is the operator's.
 */
public final class McpTraceCommand {

    /** Options parsed from argv. {@code directory} is null when {@code --dir} was absent. */
    public record Options(Path directory, boolean json, String generation, String error) {
    }

    private McpTraceCommand() {
    }

    public static Options parse(String[] args) {
        Path directory = null;
        boolean json = false;
        String generation = null;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--json".equals(arg)) {
                json = true;
            } else if ("--dir".equals(arg) && i + 1 < args.length) {
                directory = Path.of(args[++i]);
            } else if (arg.startsWith("--dir=")) {
                directory = Path.of(arg.substring("--dir=".length()));
            } else if ("--generation".equals(arg) && i + 1 < args.length) {
                generation = args[++i];
            } else if (arg.startsWith("--generation=")) {
                generation = arg.substring("--generation=".length());
            } else {
                return new Options(null, false, null, "Unknown option: " + arg);
            }
        }
        if (directory == null) {
            return new Options(null, json, generation, "Missing required option: --dir");
        }
        return new Options(directory, json, generation, null);
    }

    /**
     * Runs the command end to end. Exit codes are passed in rather than duplicated here, so the
     * CLI keeps one definition of OK / USAGE / FAILURE.
     */
    public static int run(String[] args, java.io.PrintStream out, java.io.PrintStream err,
                          int ok, int usage, int failure) {
        Options options = parse(args);
        if (options.error() != null) {
            err.println(options.error());
            return usage;
        }
        TraceSummariser.Summary summary;
        try {
            summary = summariser().summarise(options.directory());
        } catch (java.io.IOException ex) {
            // A missing or unreadable directory is a coded error, never an empty summary -- an
            // empty summary would read as "no activity", which is a different fact.
            err.println("trace.dir_unreadable: " + ex.getMessage());
            return failure;
        }
        Map<String, Object> payload = payload(summary, options.generation());
        if (options.json()) {
            io.effective.retrieval.cli.CliJson.writeStrict(out, payload);
        } else {
            out.print(renderTable(payload));
        }
        return ok;
    }

    public static TraceSummariser summariser() {
        return new TraceSummariser(TraceConfigResources.load());
    }

    /**
     * The JSON payload. Identical numbers to {@link #renderTable}: both read this structure, so the
     * two renderings cannot drift.
     */
    public static Map<String, Object> payload(TraceSummariser.Summary summary, String generationFilter) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("sessionsRead", summary.sessionsRead());
        root.put("entriesRead", summary.entriesRead());
        root.put("entriesDiscarded", summary.entriesDiscarded());
        root.put("sessionsWithZeroCalls", summary.sessionsWithZeroCalls());
        if (!summary.discardReasons().isEmpty()) {
            root.put("discardReasons", summary.discardReasons());
        }
        List<Map<String, Object>> generations = new ArrayList<>();
        for (TraceSummariser.GenerationBlock block : summary.generations()) {
            if (generationFilter != null && !generationFilter.equals(block.generationId())) {
                continue;
            }
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("generationId", block.generationId());
            List<Map<String, Object>> counts = new ArrayList<>();
            for (TraceSummariser.CountResult count : block.counts()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", count.name());
                entry.put("blockedItem", count.blockedItem());
                entry.put("value", count.value());
                // FR-017: a count without its population is a contract violation. The population
                // travels with the number so a reader cannot quote one without the other.
                entry.put("population", count.population());
                counts.add(entry);
            }
            one.put("counts", counts);
            generations.add(one);
        }
        root.put("generations", generations);
        // Feature 381 (FR-017): the per-session index census, so a reader can tell "the agent got
        // nothing" from "there was nothing to get" without consulting a byte count.
        List<Map<String, Object>> censuses = new ArrayList<>();
        for (TraceSummariser.SessionCensus census : summary.censuses()) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("sessionId", census.sessionId());
            one.put("reading", describe(census));
            if (census.line() != null) {
                one.put("state", census.line().state());
                one.put("generationId", census.line().generationId());
                one.put("artifactCount", census.line().artifactCount());
                one.put("linkCount", census.line().linkCount());
            } else if (census.refusalReason() != null) {
                one.put("refusalReason", census.refusalReason());
            }
            censuses.add(one);
        }
        root.put("indexCensus", censuses);
        return root;
    }

    /** The census was never taken: no status observation was attempted (FR-012). */
    public static final String CENSUS_NOT_TAKEN = "no census was taken";

    /**
     * The operator-facing reading of one session's census.
     *
     * <p><strong>The classification comes from {@link CensusReading} and is not re-derived
     * here.</strong> A second implementation would let the no-threshold guarantee hold in the guard
     * while failing in the product — true where it is measured and false where it ships. What this
     * method adds is wording; what it must never add is a rule.
     *
     * <p>Six outcomes on the {@code state} x {@code artifactCount} axis, and three on the
     * INDEPENDENT {@code linkCount} axis. A renderer that special-cased only the artifact count
     * would collapse {@code linkCount: 0} into {@code linkCount: null} — the same sentinel bug, on
     * the axis the artifact-count guard cannot see, and the one hole H2's partial closure rests on.
     */
    public static String describe(TraceSummariser.SessionCensus census) {
        if (census.refusalReason() != null) {
            // Refused, and NAMED. Never rendered as a valid state, as 0, or as *not taken*.
            return "census refused: " + census.refusalReason();
        }
        if (census.line() == null) {
            return CENSUS_NOT_TAKEN;
        }
        TraceCensusLine line = census.line();
        CensusReading reading = CensusReading.of(line);
        if (!TraceCensusLine.STATE_BOUND.equals(reading.state())) {
            return TraceCensusLine.STATE_UNBOUND.equals(reading.state())
                    ? "no project was bound"
                    : "the index state could not be read";
        }
        return "bound to generation " + line.generationId()
                + " -- " + artifacts(reading, line) + ", " + links(reading, line);
    }

    /**
     * <p><strong>The {@code NOT_APPLICABLE} arm below is UNREACHABLE from here, and is required.</strong>
     * {@link #describe} returns for every non-{@code bound} state before either of these methods is
     * called, and {@link CensusReading} produces {@code NOT_APPLICABLE} only when the state is not
     * {@code bound} — so no census that reaches this switch can carry it. It stays because the switch
     * is exhaustive over the enum and dropping the arm would not compile; it is NOT a live branch,
     * and a reader counting behaviours here should count three, not four. The same holds for
     * {@link #links}.
     */
    private static String artifacts(CensusReading reading, TraceCensusLine line) {
        return switch (reading.artifacts()) {
            case MEASURED_PRESENT -> line.artifactCount() + " artifacts";
            case MEASURED_EMPTY -> "0 artifacts (the index is empty: there was nothing to get)";
            case NOT_MEASURABLE -> "artifact count not measurable";
            case NOT_APPLICABLE -> "no artifacts to count";
        };
    }

    /** See {@link #artifacts}: the {@code NOT_APPLICABLE} arm is unreachable here and required. */
    private static String links(CensusReading reading, TraceCensusLine line) {
        return switch (reading.relations()) {
            case MEASURED_PRESENT -> line.linkCount() + " navigable links";
            case MEASURED_EMPTY -> "0 navigable links (no relations existed)";
            case NOT_MEASURABLE -> "navigable link count not measurable";
            case NOT_APPLICABLE -> "no links to count";
        };
    }

    /** The human rendering, built from the same payload the JSON rendering serializes. */
    public static String renderTable(Map<String, Object> payload) {
        StringBuilder out = new StringBuilder();
        out.append("MCP call trace summary\n");
        out.append("  sessions read       : ").append(payload.get("sessionsRead")).append('\n');
        out.append("  entries read        : ").append(payload.get("entriesRead")).append('\n');
        out.append("  entries discarded   : ").append(payload.get("entriesDiscarded")).append('\n');
        out.append("  sessions, zero calls: ").append(payload.get("sessionsWithZeroCalls")).append('\n');
        Object census = payload.get("indexCensus");
        if (census instanceof List<?> censusList && !censusList.isEmpty()) {
            out.append("\nindex census\n");
            for (Object one : censusList) {
                if (one instanceof Map<?, ?> row) {
                    out.append("  ").append(row.get("sessionId")).append(": ")
                            .append(row.get("reading")).append('\n');
                }
            }
        }
        Object generations = payload.get("generations");
        if (generations instanceof List<?> list) {
            for (Object blockObject : list) {
                if (!(blockObject instanceof Map<?, ?> block)) {
                    continue;
                }
                out.append("\ngeneration ").append(block.get("generationId")).append('\n');
                Object counts = block.get("counts");
                if (counts instanceof List<?> countList) {
                    for (Object countObject : countList) {
                        if (!(countObject instanceof Map<?, ?> count)) {
                            continue;
                        }
                        out.append("  ").append(count.get("name"))
                                .append(" [").append(count.get("blockedItem")).append("]\n");
                        out.append("      value      : ").append(count.get("value")).append('\n');
                        out.append("      population : ").append(count.get("population")).append('\n');
                    }
                }
            }
        }
        return out.toString();
    }
}
