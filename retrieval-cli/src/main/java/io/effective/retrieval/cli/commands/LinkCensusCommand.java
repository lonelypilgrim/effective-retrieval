package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReadModel;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationReport;
import io.effective.retrieval.core.runtime.linkcensus.LinkTypeUtilizationRow;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 371 — {@code er link-census}: the operator view of the edge-utilization census.
 *
 * <p><strong>Parsing, wiring and rendering only.</strong> Every count comes from
 * {@link LinkTypeUtilizationReadModel#census}, which is the code the census sabotage suite drives. A
 * second counter here would let the CLI and the read model disagree while both still passed, and
 * would re-encode the four-source union and the five surviving states in Java — the exact drift this
 * instrument exists to detect.
 *
 * <p><strong>Two time bases, stated rather than hidden.</strong> {@code producedCount} and
 * {@code survivingCount} are bound to the generation named in the header; {@code tier},
 * {@code declaringPlugin} and {@code followedBy} are LIVE at census time — they are read from the
 * loaded plugins and the consumers themselves, not from anything the manifest recorded. The header
 * says so in both renderings, because a reader who assumes one time base will misread every row where
 * a plugin's declaration changed since the index was built.
 *
 * <p><strong>Every published count carries its population.</strong> The headline counts are emitted
 * beside {@code rowCount} — the census population — so a number cannot be quoted without the set it
 * was counted over.
 *
 * <p><strong>The empty followed-set survives strict JSON.</strong> {@code CliJson} omits empty
 * collections, and an orphan row is precisely the row whose {@code followedBy} is empty. Each row
 * therefore also carries {@code followedByCount} and {@code orphaned}, which are a number and a
 * boolean and are never omitted — the headline would otherwise be unverifiable from the payload it
 * was computed from.
 *
 * <p>This command never writes: it reads the bound project's {@code index-manifest.json} and reports.
 */
public final class LinkCensusCommand {

    /** Printed instead of a count whose input was never obtained. */
    static final String NOT_MEASURED = "NOT_MEASURED";

    /**
     * No bound index (or no manifest at the resolved root). A coded error, never an empty census: an
     * empty census reads as "this project has no link types", which is a different fact from "I could
     * not look".
     */
    public static final String CODE_NOT_INDEXED = "link-census.not_indexed";

    /** The manifest is present but could not be read or parsed. Again: not an empty census. */
    public static final String CODE_MANIFEST_UNREADABLE = "link-census.manifest_unreadable";

    /**
     * What the snapshot generation field says when no snapshot was read. Spelled out rather than
     * omitted: the produced counts are manifest-bound and the surviving counts were not obtained at
     * all, and a report naming only one generation invites the reader to assume both came from it.
     */
    public static final String SNAPSHOT_GENERATION_NOT_READ = "(not read)";

    /** Options parsed from argv. {@code projectRoot} is null when {@code --project-root} was absent. */
    public record Options(Path projectRoot, boolean json, boolean semanticGroupExpand, String error) {
    }

    private LinkCensusCommand() {
    }

    public static String usageLine() {
        return "link-census [--project-root <path>] [--json] [--semantic-group-expand] — per link type: "
                + "produced, surviving, tier, declaring plugin, and which automatic expansions follow it.";
    }

    public static Options parse(String[] args) {
        Path projectRoot = null;
        boolean json = false;
        boolean semanticGroupExpand = false;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--json".equals(arg)) {
                json = true;
            } else if ("--semantic-group-expand".equals(arg)) {
                semanticGroupExpand = true;
            } else if ("--project-root".equals(arg) && i + 1 < args.length) {
                projectRoot = Path.of(args[++i]);
            } else if (arg.startsWith("--project-root=")) {
                projectRoot = Path.of(arg.substring("--project-root=".length()));
            } else {
                // Unknown options are rejected, never ignored: a silently dropped flag is how a
                // posture-selecting command reports the WRONG posture while looking like it worked.
                return new Options(null, false, false, "Unknown option: " + arg);
            }
        }
        return new Options(projectRoot, json, semanticGroupExpand, null);
    }

    /**
     * The read root: {@code --project-root}, else {@code EFFECTIVE_RETRIEVAL_ROOT}, else the working
     * directory — the same order {@code RetrievalCliFacade} uses for every other CLI read command, so
     * {@code link-census} and {@code status} cannot disagree about which project they are describing.
     */
    public static Path resolveRoot(Path explicit) {
        if (explicit != null) {
            return explicit.toAbsolutePath().normalize();
        }
        String override = System.getenv("EFFECTIVE_RETRIEVAL_ROOT");
        Path root = (override == null || override.isBlank())
                ? Path.of(System.getProperty("user.dir"))
                : Path.of(override);
        return root.toAbsolutePath().normalize();
    }

    /**
     * Runs the command end to end. Exit codes are passed in rather than duplicated here, so the CLI
     * keeps one definition of OK / USAGE / FAILURE.
     *
     * @param registry the live edge-type registry, or {@code null} when the invoking facade has no
     *                 runtime factory bound — the census then reports a registry population of zero
     *                 rather than pretending the declared universe is empty
     */
    public static int run(String[] args, EdgeTypeRegistry registry, PrintStream out, PrintStream err,
                          int ok, int usage, int failure) {
        return run(args, registry, out, err, ok, usage, failure, LinkCensusCommand::defaultCensus);
    }

    /**
     * The census this command runs, as a port.
     *
     * <p>Feature 401 (ROADMAP #314): this command hands {@code census} a {@link RetrievalControls}
     * built at {@link #run}'s body with {@code graphExpand} hard-wired ON and no flag controlling it
     * — a record-vs-served divergence that, before 401, <b>nothing observed</b>. It does not pass
     * through {@code RetrievalCliFacade}, so the capture every other command's controls are read
     * through cannot reach it, and {@code LinkCensusCommandTest} asserts only the parsed
     * {@link Options}.
     *
     * <p>An earlier draft extracted a {@code controlsFor(Options)} helper instead. That is a weaker
     * observation: nothing would fail if {@code run} stopped calling it, and the guard would stay
     * green against a method nothing uses. A port is the object {@code census} actually receives.
     */
    @FunctionalInterface
    public interface CensusPort {
        LinkTypeUtilizationReport census(LinkTypeGroupRegistry groups,
                                         Set<String> registryTypes,
                                         Map<String, Integer> manifestCounts,
                                         Set<String> inactiveTypes,
                                         Map<String, Integer> snapshotCounts,
                                         boolean snapshotTruncated,
                                         String generationId,
                                         RetrievalControls controls);
    }

    private static LinkTypeUtilizationReport defaultCensus(LinkTypeGroupRegistry groups,
                                                           Set<String> registryTypes,
                                                           Map<String, Integer> manifestCounts,
                                                           Set<String> inactiveTypes,
                                                           Map<String, Integer> snapshotCounts,
                                                           boolean snapshotTruncated,
                                                           String generationId,
                                                           RetrievalControls controls) {
        return new LinkTypeUtilizationReadModel(groups).census(registryTypes, manifestCounts,
                inactiveTypes, snapshotCounts, snapshotTruncated, generationId, controls);
    }

    public static int run(String[] args, EdgeTypeRegistry registry, PrintStream out, PrintStream err,
                          int ok, int usage, int failure, CensusPort census) {
        Options options = parse(args);
        if (options.error() != null) {
            err.println(options.error());
            return usage;
        }
        Path root = resolveRoot(options.projectRoot());
        Path manifestPath = IndexingCoordinator.manifestPath(root);
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(root);

        if (!Files.exists(manifestPath)) {
            // Both artifacts are named: the produced counts come from the first and the surviving
            // counts would come from the second, and an operator who is told only about one will look
            // in the wrong place.
            err.println(CODE_NOT_INDEXED + ": no index manifest at " + manifestPath
                    + " (graph snapshot would be " + snapshotPath + "). Index the project first: er index "
                    + root);
            return failure;
        }

        IndexingManifest manifest;
        try {
            Optional<IndexingManifest> loaded = new IndexingManifestStore().load(manifestPath);
            if (loaded.isEmpty()) {
                // The file vanished between the existence check and the read. Still "I could not
                // look", not "there is nothing to see".
                err.println(CODE_NOT_INDEXED + ": index manifest disappeared while reading it: "
                        + manifestPath);
                return failure;
            }
            manifest = loaded.get();
        } catch (RuntimeException ex) {
            // Covers both the IO wrapper and the manifest's own construction-time validation: a
            // truncated or invalid manifest is unreadable, and reporting an empty census for it would
            // publish a measurement nobody made.
            err.println(CODE_MANIFEST_UNREADABLE + ": " + manifestPath + ": " + ex.getMessage());
            return failure;
        }

        // Feature 371: the production overload, which builds the ownership oracle from the loaded
        // plugins' own descriptors. Passing OwnershipOracle.permissive() here would leave the
        // unowned-declaration rule inert.
        LinkTypeGroupRegistry groups = LinkTypeGroupRegistry.fromServiceLoader(
                Thread.currentThread().getContextClassLoader());

        RetrievalControls controls = RetrievalControls.defaults()
                .withGraphExpand(true)
                .withSemanticGroupExpand(options.semanticGroupExpand());

        Set<String> registryTypes = registry == null ? Set.of() : registry.knownTypes();

        // inactiveTypes / snapshotCounts are deliberately empty here: this command reads the manifest
        // only, and the read model reports NOT_COUNTED for the surviving column rather than printing a
        // zero it never measured.
        LinkTypeUtilizationReport report = census.census(
                groups,
                registryTypes,
                manifest.linkTypeCounts(),
                Set.of(),
                Map.of(),
                false,
                manifest.generationId(),
                controls);

        Map<String, Object> payload = payload(report, registryTypes.size(),
                manifestPath, snapshotPath, diagnostics(groups));
        if (options.json()) {
            io.effective.retrieval.cli.CliJson.writeStrict(out, payload);
        } else {
            out.print(renderTable(payload));
        }
        return ok;
    }

    /**
     * Feature 501: the registry's coded lines, then the packet policy's (a declaration for a type the frozen
     * baseline already follows is refused by the policy, not the registry, so it would otherwise go unreported).
     */
    public static List<String> diagnostics(LinkTypeGroupRegistry groups) {
        List<String> lines = new ArrayList<>(groups.diagnostics());
        lines.addAll(new RelatedExpansionPolicy(groups.packetExpansions()).diagnostics());
        return List.copyOf(lines);
    }

    /**
     * The JSON payload. {@link #renderTable} reads this same structure, so the two renderings carry
     * identical numbers by construction rather than by review.
     */
    public static Map<String, Object> payload(LinkTypeUtilizationReport report,
                                              int registryTypeCount,
                                              Path manifestPath,
                                              Path snapshotPath,
                                              List<String> registryDiagnostics) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", report.schema());
        root.put("generationId", report.generationId());
        root.put("generationIdSource", String.valueOf(manifestPath));
        root.put("snapshotGenerationId", SNAPSHOT_GENERATION_NOT_READ);
        root.put("snapshotPath", String.valueOf(snapshotPath));
        root.put("semanticGroupExpand", report.semanticGroupExpand());
        // The consumed column depends on THREE posture bits, not one. graphExpand is fixed true and
        // implExpand fixed false by this command, so implements/overrides/extends are reported orphaned
        // — true under this posture and false under implExpand=true. Naming only the bit the operator
        // can set would make the other two invisible assumptions behind a published number.
        root.put("graphExpand", true);
        root.put("implExpand", false);
        root.put("timeBasis", TIME_BASIS);
        root.put("rowCount", report.rows().size());
        root.put("registryTypeCount", registryTypeCount);

        // Headline counts. Each is published against rowCount above, which is their population.
        root.put("orphanCount", report.orphanCount());
        root.put("unintentionalOrphanCount", report.unintentionalOrphanCount());
        root.put("undeclaredCount", report.undeclaredCount());
        root.put("declaredTierCount", report.declaredTierCount());

        // Two counts are only publishable when their INPUT was obtained. Without snapshot counts every
        // row is NOT_COUNTED, so producedButNotSurviving can never be true; without the inactive-plugin
        // set the INACTIVE_PLUGIN source is unreachable. Printing either as `0` would assert an absence
        // -- "no link type is fully pruned" -- which this census is forbidden from doing and which the
        // feature's own evidence contradicts (110,010 -> 74,798 on openmrs-core). They are emitted as
        // NOT_MEASURED, with the reason, rather than as a finding.
        if (report.producedButNotSurvivingMeasured()) {
            root.put("producedButNotSurvivingCount", report.producedButNotSurvivingCount());
        } else {
            root.put("producedButNotSurvivingCount", NOT_MEASURED);
            root.put("producedButNotSurvivingUnmeasuredReason", "snapshot not read");
        }
        if (report.producerInactiveMeasured()) {
            root.put("producerInactiveCount", report.producerInactiveCount());
        } else {
            root.put("producerInactiveCount", NOT_MEASURED);
            root.put("producerInactiveUnmeasuredReason", "inactive-plugin set not resolved");
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (LinkTypeUtilizationRow row : report.rows()) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("linkType", row.linkType());
            one.put("sources", row.sources().stream().map(Enum::name).toList());
            one.put("producedCount", row.producedCount());
            one.put("survivingCount", row.survivingCount());
            one.put("survivingState", row.survivingState().name());
            one.put("tier", row.tier() == null ? null : row.tier().name());
            one.put("declaringPlugin", row.declaringPlugin());
            one.put("followedBy", row.followedBy());
            // The empty followed-set is the orphan finding, and strict JSON omits empty lists. These
            // two survive omission, so the headline stays checkable against the rows.
            one.put("followedByCount", row.followedBy().size());
            one.put("orphaned", row.orphaned());
            rows.add(one);
        }
        root.put("rows", rows);
        if (registryDiagnostics != null && !registryDiagnostics.isEmpty()) {
            root.put("linkTypeGroupDiagnostics", registryDiagnostics);
        }
        return root;
    }

    /**
     * The required honesty statement. Not decoration: produced/surviving are generation-bound and the
     * tier/consumer columns are live, so a reader with one time base in mind will misread the rows
     * where the two disagree.
     */
    public static final String TIME_BASIS =
            "producedCount/survivingCount are GENERATION-BOUND (read at the generation named above); "
                    + "tier, declaringPlugin and followedBy are LIVE at census time (read from the "
                    + "loaded plugins and the consumers themselves).";

    /** The human rendering, built from the same payload the JSON rendering serializes. */
    public static String renderTable(Map<String, Object> payload) {
        StringBuilder out = new StringBuilder();
        out.append("Link-type utilization census\n");
        out.append("  schema               : ").append(payload.get("schema")).append('\n');
        out.append("  generationId         : ").append(payload.get("generationId")).append('\n');
        out.append("  generation source    : ").append(payload.get("generationIdSource")).append('\n');
        out.append("  snapshot generationId: ").append(payload.get("snapshotGenerationId"))
                .append(" [").append(payload.get("snapshotPath")).append("]\n");
        out.append("  semanticGroupExpand  : ").append(payload.get("semanticGroupExpand")).append('\n');
        out.append("  link types (rows)    : ").append(payload.get("rowCount")).append('\n');
        out.append("  registry-declared    : ").append(payload.get("registryTypeCount")).append('\n');
        out.append("  NOTE: ").append(payload.get("timeBasis")).append('\n');

        Object population = payload.get("rowCount");
        out.append("\nheadline counts (population: ").append(population).append(" link types)\n");
        for (String key : new String[] {"orphanCount", "unintentionalOrphanCount",
                "producedButNotSurvivingCount", "undeclaredCount", "producerInactiveCount",
                "declaredTierCount"}) {
            Object value = payload.get(key);
            out.append("  ").append(key).append(" : ");
            if (NOT_MEASURED.equals(value)) {
                // Never "0 of 51" for a count whose input was absent — that reads as a finding.
                Object reason = payload.get(key.replace("Count", "UnmeasuredReason"));
                out.append(NOT_MEASURED).append(" (").append(reason).append(')').append('\n');
            } else {
                out.append(value).append(" of ").append(population).append('\n');
            }
        }

        out.append("\nrows\n");
        Object rows = payload.get("rows");
        if (rows instanceof List<?> list) {
            for (Object rowObject : list) {
                if (!(rowObject instanceof Map<?, ?> row)) {
                    continue;
                }
                out.append("  ").append(row.get("linkType")).append('\n');
                out.append("      produced   : ").append(row.get("producedCount")).append('\n');
                out.append("      surviving  : ").append(row.get("survivingCount"))
                        .append(" [").append(row.get("survivingState")).append("]\n");
                out.append("      tier       : ").append(nullSafe(row.get("tier"))).append('\n');
                out.append("      plugin     : ").append(nullSafe(row.get("declaringPlugin"))).append('\n');
                out.append("      sources    : ").append(row.get("sources")).append('\n');
                out.append("      followedBy : ").append(row.get("followedBy"))
                        .append(" (").append(row.get("followedByCount"))
                        .append(row.get("orphaned") == Boolean.TRUE ? ", ORPHAN" : "").append(")\n");
            }
        }
        Object diagnostics = payload.get("linkTypeGroupDiagnostics");
        if (diagnostics instanceof List<?> list && !list.isEmpty()) {
            out.append("\nlink-type group diagnostics (").append(list.size()).append(")\n");
            for (Object diagnostic : list) {
                out.append("  ").append(diagnostic).append('\n');
            }
        }
        return out.toString();
    }

    /** {@code null} renders as an explicit "none", never as a blank cell that reads as zero. */
    private static String nullSafe(Object value) {
        return value == null ? "(none declared)" : String.valueOf(value);
    }
}
