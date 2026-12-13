package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.Set;

public record ImpactCommand(
        String artifactId,
        String allowedLinkTypes,
        String intermediateKinds,
        int maxDepth,
        double minScore,
        int maxResults,
        int maxResponseSize,
        // Feature 287: --include-lexical opt-in to the `lexical.` cross-tier link tier (default false).
        boolean includeLexical,
        // Feature 343: --include-mentions widens the `calls` hops to include method references.
        boolean includeMentions,
        // Feature 343: --include-may widens the `calls` hops to include declaring-class fallbacks.
        boolean includeMay,
        // Feature 412: --cursor resumes at the page an earlier answer's continuation names.
        String cursor,
        // Feature 490: --include-import-only also walks import-only type-reference links.
        boolean includeImportOnly
) {
    // Feature 490: back-compat 11-arg constructor (the prior canonical signature) — no import-only widen.
    public ImpactCommand(String artifactId, String allowedLinkTypes, String intermediateKinds, int maxDepth,
            double minScore, int maxResults, int maxResponseSize, boolean includeLexical, boolean includeMentions,
            boolean includeMay, String cursor) {
        this(artifactId, allowedLinkTypes, intermediateKinds, maxDepth, minScore, maxResults, maxResponseSize,
                includeLexical, includeMentions, includeMay, cursor, false);
    }

    // Back-compat 7-arg constructor (the prior canonical signature) — includeLexical defaults to false.
    public ImpactCommand(String artifactId, String allowedLinkTypes, String intermediateKinds, int maxDepth,
            double minScore, int maxResults, int maxResponseSize) {
        this(artifactId, allowedLinkTypes, intermediateKinds, maxDepth, minScore, maxResults, maxResponseSize,
                false);
    }

    // Feature 343: back-compat 8-arg constructor (the prior canonical signature ending in includeLexical)
    // — both calls-facet widens default to false, so every existing positional call site compiles and
    // behaves unchanged.
    public ImpactCommand(String artifactId, String allowedLinkTypes, String intermediateKinds, int maxDepth,
            double minScore, int maxResults, int maxResponseSize, boolean includeLexical) {
        this(artifactId, allowedLinkTypes, intermediateKinds, maxDepth, minScore, maxResults, maxResponseSize,
                includeLexical, false, false);
    }

    // Feature 412: back-compat 10-arg constructor (the prior canonical signature) — no cursor, page one.
    public ImpactCommand(String artifactId, String allowedLinkTypes, String intermediateKinds, int maxDepth,
            double minScore, int maxResults, int maxResponseSize, boolean includeLexical, boolean includeMentions,
            boolean includeMay) {
        this(artifactId, allowedLinkTypes, intermediateKinds, maxDepth, minScore, maxResults, maxResponseSize,
                includeLexical, includeMentions, includeMay, null);
    }

    public ImpactQuery toQuery() {
        RetrievalControls defaults = RetrievalControls.defaults();
        RetrievalControls controls = new RetrievalControls(defaults.minScore(), maxResults, maxResponseSize,
                defaults.maxHops(), maxDepth, defaults.bm25MaxCandidates(), defaults.includeLowConfidence(),
                split(allowedLinkTypes), split(intermediateKinds))
                .withIncludeLexical(includeLexical)
                // Feature 343: the CLI threads both widens through the SAME RetrievalControls the MCP tool
                // sets, so `er impact` and MCP `impact` answer identically for identical postures.
                .withIncludeMentions(includeMentions)
                .withIncludeMay(includeMay)
                .withIncludeImportOnly(includeImportOnly);
        return new ImpactQuery(artifactId, controls, cursor);
    }

    /**
     * Feature 531 (FR-018, D9): the CLI's origin modes, the same rule as the MCP tool. {@code artifactId} alone (the
     * positional) is today's query, unchanged. {@code --ids} (comma-separated) and {@code --from-diff} are the new
     * modes; {@code --base}, {@code --head} and {@code --diff-path} need {@code --from-diff}. Each {@code --diff-path}
     * is one path, verbatim, exactly as MCP's {@code diffPaths} entry (repeats arrive NUL-joined). No mode or two modes is
     * a {@code modeConflict}, refused before any git work.
     */
    public static ImpactQuery withOriginModes(ImpactQuery single, String ids, boolean fromDiff, String baseRef,
            String headRef, String diffPaths) {
        boolean diffArguments = baseRef != null || headRef != null || diffPaths != null;
        int modes = (single.artifactId() != null ? 1 : 0) + (ids != null ? 1 : 0) + (fromDiff ? 1 : 0);
        if (modes == 1 && single.artifactId() != null && !diffArguments) {
            return single;
        }
        boolean conflict = modes != 1 || (diffArguments && !fromDiff);
        io.effective.retrieval.core.api.model.DiffSeedRequest diff = fromDiff
                ? new io.effective.retrieval.core.api.model.DiffSeedRequest(baseRef, headRef,
                        diffPaths == null ? null : paths(diffPaths))
                : null;
        return new ImpactQuery(single.artifactId(), ids == null ? null : idList(ids), diff, conflict, single.controls(),
                single.cursor());
    }

    /** The NUL that joins repeated {@code --diff-path} values (no command-line argument can contain it). */
    public static final String PATH_SEPARATOR = "\u0000";

    /** Every NUL-joined {@code --diff-path} value, verbatim; an empty one is kept so the read model refuses it. */
    private static java.util.List<String> paths(String value) {
        return Arrays.stream(value.split(PATH_SEPARATOR, -1)).toList();
    }

    /**
     * Splits {@code --ids} at commas outside {@code ()}, {@code <>} and {@code []}: a method id lists its parameter
     * types with commas ({@code #m(A,List<B,C>)}), and those commas belong to the id.
     */
    static java.util.List<String> idList(String value) {
        java.util.List<String> ids = new java.util.ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '(' || c == '<' || c == '[') {
                depth++;
            } else if ((c == ')' || c == '>' || c == ']') && depth > 0) {
                depth--;
            } else if (c == ',' && depth == 0) {
                ids.add(value.substring(start, i).trim());
                start = i + 1;
            }
        }
        ids.add(value.substring(start).trim());
        return java.util.List.copyOf(ids);
    }

    public String render(ImpactResult result) {
        StringBuilder output = new StringBuilder();
        output.append("Impact analysis for: ").append(result.originArtifactId()).append('\n');
        // Feature 512 (FR-009): the subject's own location, only on a resolved subject.
        if (result.originLocation() != null) {
            output.append("Location: ")
                    .append(io.effective.retrieval.core.api.output.ArtifactRefFactory.displayLocation(
                            result.originLocation()))
                    .append('\n');
        }
        output.append("Freshness: ").append(result.freshnessState()).append('\n').append('\n');
        output.append("Confidence: highest=").append(result.responseConfidence().highest())
                .append(", lowest=").append(result.responseConfidence().lowest())
                .append(", counts=").append(result.responseConfidence().countsByBand()).append('\n').append('\n');
        // Feature 229 (FR-012): the kind breakdown over the FULL impacted set, rendered consistently
        // with the MCP impact renderer. Omitted on empty paths (null histogram).
        if (result.impactedKindHistogram() != null && !result.impactedKindHistogram().isEmpty()) {
            output.append("Kind breakdown:").append('\n');
            result.impactedKindHistogram().forEach(entry ->
                    output.append("  ").append(entry.kind()).append(": ").append(entry.count()).append('\n'));
            output.append('\n');
        }
        output.append("Dependents (").append(result.impacted().size()).append("):").append('\n');
        for (ImpactHop hop : result.impacted()) {
            output.append("  [").append(hop.hopDistance()).append("] ").append(hop.artifactId())
                    .append("  (").append(hop.linkType()).append(", confidence=").append(hop.confidence());
            if (hop.hopDistance() > 1) {
                output.append(", via distance ").append(hop.hopDistance());
            }
            if (hop.linkSites() != null) {
                output.append(", sites=").append(String.join(",", hop.linkSites()));
            }
            if (hop.linkMembers() != null) {
                output.append(", members=").append(String.join(",", hop.linkMembers()));
            }
            output.append(")").append('\n');
            if (hop.sourceLocation() != null && !hop.sourceLocation().isBlank()) {
                output.append("      ").append(hop.sourceLocation()).append('\n');
            }
        }
        if (!result.diagnostics().isEmpty()) {
            output.append("Diagnostics:").append('\n');
            result.diagnostics().forEach(diagnostic -> {
                output.append("  ")
                        .append(diagnostic.code()).append(" [").append(diagnostic.severity()).append("] ")
                        .append(diagnostic.message()).append('\n');
                if (!diagnostic.affectedArtifactIds().isEmpty()) {
                    output.append("      Affected: ")
                            .append(String.join(", ", diagnostic.affectedArtifactIds()))
                            .append('\n');
                }
                if (!diagnostic.details().isEmpty()) {
                    // Feature 188 (FR-006): Diagnostic.details is Map.copyOf — per-JVM iteration
                    // order — so the text line sorts by key for deterministic output.
                    output.append("      Details: ")
                            .append(diagnostic.details().entrySet().stream()
                                    .sorted(java.util.Map.Entry.comparingByKey())
                                    .map(entry -> entry.getKey() + "=" + entry.getValue())
                                    .collect(Collectors.joining(", ")))
                            .append('\n');
                }
            });
        }
        // Feature 167 (US2/C-2): the impact-subset uncertainty block (counts + reasonSummary), rendered
        // consistently with the MCP impact payload. Absent on a non-resolving origin (null view).
        UncertaintyRenderer.renderImpact(output, result.uncertainty());
        ContinuationMetadata continuation = result.continuation();
        if (continuation != null && continuation.hasMore()) {
            output.append("... use --cursor ").append(continuation.cursor()).append(" to see more").append('\n');
        }
        return output.toString();
    }

    private Set<String> split(String value) {
        if (value == null || value.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(part -> !part.isBlank())
                .collect(Collectors.toUnmodifiableSet());
    }
}
