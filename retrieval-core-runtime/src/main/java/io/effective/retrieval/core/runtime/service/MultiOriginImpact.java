package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.api.model.DiffSummary;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactOrigin;
import io.effective.retrieval.core.api.model.ImpactOrigins;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.SeedRange;
import io.effective.retrieval.core.runtime.impact.ImpactKindHistogram;
import io.effective.retrieval.core.runtime.impact.diff.DiffSeeds;
import io.effective.retrieval.core.runtime.impact.diff.GitDiffReader;
import io.effective.retrieval.core.runtime.impact.diff.IndexedFileHashes;
import io.effective.retrieval.core.runtime.impact.multi.ImpactFingerprint;
import io.effective.retrieval.core.runtime.impact.multi.OriginCursor;
import io.effective.retrieval.core.runtime.impact.multi.OriginMerge;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import io.effective.retrieval.core.runtime.structure.UncertaintyViewMapper;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Feature 531 (FR-001..FR-017): {@code impact} over several origins — an explicit {@code artifactIds} list or the
 * artifacts a git diff's changed lines fall in. Request-level steps run once (mode check, freshness, one snapshot);
 * each distinct origin contributes exactly what a single-origin call computes ({@link ImpactReadModel#contribution});
 * {@link OriginMerge} unions the full contributions; page steps run once over the merged list. Every reply, refusals
 * included, carries the {@code origins} envelope.
 */
final class MultiOriginImpact {

    private static final String PRODUCER = "core-runtime";

    private final ImpactReadModel readModel;
    private final ImpactReadModel.ServiceCallbacks callbacks;
    private final UncertaintyReadModel uncertaintyReadModel;

    MultiOriginImpact(ImpactReadModel readModel, ImpactReadModel.ServiceCallbacks callbacks,
            UncertaintyReadModel uncertaintyReadModel) {
        this.readModel = readModel;
        this.callbacks = callbacks;
        this.uncertaintyReadModel = uncertaintyReadModel;
    }

    ImpactResult run(ImpactQuery query) {
        RetrievalStatus status = callbacks.status();
        String generationId = status.artifactGenerationId() == null ? "not-indexed" : status.artifactGenerationId();
        GenerationFreshnessState freshness = callbacks.impactFreshness(status);
        int modes = (query.artifactId() != null ? 1 : 0) + (query.artifactIds() != null ? 1 : 0)
                + (query.diffSeeds() != null ? 1 : 0);
        // FR-001: the mode check runs before any validation and before any git process starts.
        if (query.modeConflict() || modes != 1) {
            return refusal(freshness, null, diagnostic("impact.origin_mode_conflict", DiagnosticSeverity.WARN,
                    "Give exactly one origin mode: artifactId, artifactIds, or seedsFromDiff (with baseRef, headRef "
                            + "and diffPaths only alongside seedsFromDiff).",
                    "Send one of artifactId, artifactIds or seedsFromDiff.", generationId, Map.of()));
        }
        if (!callbacks.isWired() || "NOT_INDEXED".equals(status.freshness())) {
            return refusal(GenerationFreshnessState.NOT_INDEXED, null, callbacks.diagnostic("impact.not_indexed",
                    DiagnosticSeverity.WARN, "Impact analysis requires an indexed project.", generationId));
        }
        RetrievalControls controls = query.controls();
        var root = callbacks.projectRoot();
        String epoch = null;
        if (GenerationPublication.hasReceipt(root)) {
            var publication = GenerationPublication.inspect(root);
            if (publication.incomplete() || !generationId.equals(publication.generation())
                    || publication.servingEpoch() == null) {
                throw GenerationPublication.failure(generationId, "read", null);
            }
            epoch = publication.servingEpoch();
        }
        ImpactResult result = query.artifactIds() != null
                ? explicit(query, controls, status, freshness, generationId, epoch)
                : fromDiff(query, controls, status, freshness, generationId, epoch);
        if (result.origins().identity() == null) return result;
        // readVerified protects receipt-backed calls. Also check directly wired and legacy readers.
        RetrievalStatus after = callbacks.status();
        if (!generationId.equals(after.artifactGenerationId()) || !generationId.equals(after.graphGenerationId())
                || callbacks.impactFreshness(after) != freshness || (epoch != null) != GenerationPublication.hasReceipt(root)) {
            return refusal(GenerationFreshnessState.STALE, null, ownershipFailure(generationId));
        }
        return result;
    }

    private ImpactResult explicit(ImpactQuery query, RetrievalControls controls, RetrievalStatus status,
            GenerationFreshnessState freshness, String generationId, String epoch) {
        TreeSet<String> ids = new TreeSet<>();
        for (String id : query.artifactIds()) {
            if (id == null || id.isBlank()) {
                return refusal(freshness, null, callbacks.diagnostic("impact.invalid_artifact_id",
                        DiagnosticSeverity.WARN, "Every artifactIds entry must be a non-blank artifact ID.",
                        generationId));
            }
            ids.add(id.trim());
        }
        if (ids.isEmpty()) {
            return refusal(freshness, null, diagnostic("impact.no_origins", DiagnosticSeverity.WARN,
                    "artifactIds is empty, so there is no origin to analyse.",
                    "Pass at least one artifact ID in artifactIds.", generationId, Map.of()));
        }
        if (ids.size() > ImpactOrigins.ORIGIN_CAP) {
            return refusal(freshness, null, capExceeded(ids.size(), generationId,
                    "Split the list into requests of at most " + ImpactOrigins.ORIGIN_CAP + " ids."));
        }
        List<Diagnostic> diagnostics = new ArrayList<>();
        GraphSnapshot snapshot = snapshot(status, generationId, diagnostics);
        if (snapshot == null) {
            return refusal(GenerationFreshnessState.STALE, null, diagnostics);
        }
        return merged(List.copyOf(ids), Map.of(), null, snapshot, controls, query, status,
                callbacks.snapshotIsStale(snapshot) ? GenerationFreshnessState.STALE : freshness, diagnostics,
                generationId, epoch);
    }

    private ImpactResult fromDiff(ImpactQuery query, RetrievalControls controls, RetrievalStatus status,
            GenerationFreshnessState freshness, String generationId, String epoch) {
        DiffSeedRequest request = query.diffSeeds();
        GitDiffReader reader = new GitDiffReader(callbacks.processLauncher(), "git");
        GitDiffReader.Outcome outcome = reader.read(callbacks.projectRoot(), request);
        if (outcome instanceof GitDiffReader.Refused refused) {
            return refusal(freshness, null, diagnostic(refused.code(), DiagnosticSeverity.WARN, refused.message(),
                    remedy(refused.code()), generationId, Map.of()));
        }
        GitDiffReader.Read read = (GitDiffReader.Read) outcome;
        List<Diagnostic> diagnostics = new ArrayList<>();
        GraphSnapshot snapshot = snapshot(status, generationId, diagnostics);
        if (snapshot == null) {
            return refusal(GenerationFreshnessState.STALE, null, diagnostics);
        }
        Optional<IndexedFileHashes.Indexed> indexed = readModel.diffIndexMemo().indexed(callbacks.workspace());
        // The refusals below keep what snapshot() already reported (e.g. retrieval.stale_generation).
        if (indexed.isEmpty()) {
            diagnostics.add(diagnostic("impact.diff_unavailable", DiagnosticSeverity.WARN,
                    "The index has no indexed fingerprints (the fact cache is missing or unreadable), so no changed "
                            + "file can be matched to a side.",
                    "Re-index the project, then retry.", generationId, Map.of()));
            return refusal(freshness, null, diagnostics);
        }
        // The side rule compares these fingerprints with git bytes, then maps lines onto the snapshot's spans: both
        // must describe one generation, or a file could be read on one side and mapped onto another version's spans.
        // A cache naming no generation is never taken as matching, even a snapshot that names none either.
        String owner = indexed.get().ownerGenerationId();
        if (owner == null || !owner.equals(snapshot.artifactGenerationId())) {
            diagnostics.add(diagnostic("impact.diff_unavailable", DiagnosticSeverity.WARN,
                    "The indexed fingerprints belong to another index generation than the loaded graph (an index run "
                            + "is publishing, one stopped part-way, or a snapshot was imported without its fact "
                            + "cache), so no changed file can be matched to a side.",
                    "Retry once indexing has finished, or re-index the project.", generationId, Map.of()));
            return refusal(freshness, null, diagnostics);
        }
        Map<String, String> fingerprints = indexed.get().hashes();
        GitDiffReader.Contents contents = reader.contents(callbacks.projectRoot(), read);
        if (contents.refused() != null) {
            diagnostics.add(diagnostic(contents.refused().code(), DiagnosticSeverity.WARN,
                    contents.refused().message(), remedy(contents.refused().code()), generationId, Map.of()));
            return refusal(freshness, null, diagnostics);
        }
        DiffSeeds.Result seeds = DiffSeeds.compute(read.files(), contents.files(),
                fingerprints::get, readModel.diffIndexMemo().spans(snapshot),
                id -> !ImpactReadModel.declaredMembers(snapshot, id).isEmpty());
        boolean overCap = seeds.seeds().size() > ImpactOrigins.ORIGIN_CAP;
        DiffSummary summary = DiffSeeds.summarize(seeds, read.baseCommit(), read.headCommit(),
                read.untrackedCount(), read.untrackedPaths(), overCap);
        GenerationFreshnessState effective = callbacks.snapshotIsStale(snapshot)
                ? GenerationFreshnessState.STALE : freshness;
        if (overCap) {
            diagnostics.add(capExceeded(seeds.seeds().size(), generationId,
                    "Narrow the diff with diffPaths (topFiles lists the files with the most seeds), or a closer "
                            + "baseRef."));
            return refusal(effective, summary, diagnostics);
        }
        if (seeds.seeds().isEmpty()) {
            diagnostics.add(diagnostic("impact.no_origins", DiagnosticSeverity.INFO,
                    "The diff changed no indexed artifact, so there is no origin to analyse.",
                    "See diff.unmapped for the changed regions that seeded nothing.", generationId, Map.of()));
            return refusal(effective, summary, diagnostics);
        }
        return merged(List.copyOf(seeds.seeds().keySet()), seeds.seeds(), summary, snapshot, controls, query, status,
                effective, diagnostics, generationId, epoch);
    }

    private ImpactResult merged(List<String> requested, Map<String, List<SeedRange>> seededBy, DiffSummary summary,
            GraphSnapshot snapshot, RetrievalControls controls, ImpactQuery query, RetrievalStatus status,
            GenerationFreshnessState freshness, List<Diagnostic> diagnostics, String generationId, String epoch) {
        var settings = readModel.settings();
        Map<String, ImpactReadModel.OriginContribution> byRequested = new LinkedHashMap<>();
        TreeMap<String, OriginMerge.Contribution> byResolved = new TreeMap<>();
        boolean budgetOrCycle = false;
        for (String id : requested) {
            ImpactReadModel.OriginContribution contribution = readModel.contribution(snapshot, id, controls,
                    generationId, settings);
            byRequested.put(id, contribution);
            diagnostics.addAll(contribution.resolutionDiagnostics());
            if (contribution.status().equals(ImpactOrigin.RESOLVED)
                    && !byResolved.containsKey(contribution.resolvedId())) {
                List<Diagnostic> walk = new ArrayList<>(contribution.walkDiagnostics());
                if (contribution.cycleDiagnostic() != null) {
                    walk.add(contribution.cycleDiagnostic());
                }
                budgetOrCycle |= contribution.traversal().budgetExhausted() || contribution.traversal().cycleDetected();
                byResolved.put(contribution.resolvedId(), new OriginMerge.Contribution(contribution.resolvedId(),
                        contribution.rows(), walk));
            }
        }
        OriginMerge.Result merge = OriginMerge.merge(List.copyOf(byResolved.values()), byResolved.keySet(),
                readModel.impactOrder(settings));
        diagnostics.addAll(merge.diagnostics());

        List<ImpactOrigin> entries = new ArrayList<>(requested.size());
        for (String id : requested) {
            ImpactReadModel.OriginContribution contribution = byRequested.get(id);
            boolean resolved = contribution.status().equals(ImpactOrigin.RESOLVED);
            DiffSeeds.Capped seeds = seededBy.containsKey(id) ? DiffSeeds.cap(seededBy.get(id)) : null;
            entries.add(new ImpactOrigin(id, contribution.status(), resolved ? contribution.resolvedId() : null,
                    resolved ? contribution.location() : null,
                    resolved ? merge.reachedBy().get(contribution.resolvedId()) : null,
                    seeds == null ? null : seeds.ranges(), seeds == null ? null : seeds.total()));
        }
        String fingerprint = ImpactFingerprint.of(callbacks.projectRoot(), snapshot.artifactGenerationId(),
                snapshot.graphGenerationId(), epoch, byResolved.keySet(), controls, settings.nodeBudget(),
                settings.kinds(), query.diffSeeds(), summary, seededBy);
        var identity = new ImpactOrigins.CursorIdentity(fingerprint, snapshot.artifactGenerationId(),
                snapshot.graphGenerationId(), epoch);
        ImpactOrigins origins = new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, entries, summary, identity);
        OriginCursor.Decoded cursor = OriginCursor.decode(query.cursor(), fingerprint, merge.rows().size());
        if (cursor.mismatch()) {
            diagnostics.add(readModel.cursorMismatch(generationId));
        } else if (cursor.invalid()) {
            diagnostics.add(callbacks.diagnostic("impact.invalid_cursor", DiagnosticSeverity.WARN,
                    "Impact cursor is invalid; returning the first page.", generationId));
        }
        List<ImpactHop> rows = merge.rows();
        // FR-017: the origin blocks are charged once, before any row is admitted.
        int blockBytes = ResponseEstimator.impactOriginsBytes(origins);
        ImpactReadModel.ImpactPage page;
        if (blockBytes > controls.maxResponseSize()) {
            page = new ImpactReadModel.ImpactPage(List.of(), 0, false, List.of(callbacks.diagnostic(
                    "impact.response_item_exceeds_bound", DiagnosticSeverity.WARN,
                    "The origins and diff blocks alone exceed max_response_size; no rows were served.",
                    generationId)));
        } else {
            page = readModel.impactPage(rows, cursor.offset(), controls.maxResults(),
                    controls.maxResponseSize() - blockBytes, generationId);
        }
        diagnostics.addAll(page.diagnostics());

        boolean absenceUntrustworthy = StructuralPlausibilityRegistry.absenceUnreliable(status.diagnostics());
        if (absenceUntrustworthy) {
            diagnostics.addAll(StructuralPlausibilityRegistry.absenceUnreliableIn(status.diagnostics()));
        }
        if (!byResolved.isEmpty() && merge.everyContributionEmpty() && !budgetOrCycle && !absenceUntrustworthy) {
            List<String> resolvedIds = List.copyOf(byResolved.keySet());
            diagnostics.add(new Diagnostic("impact.no_dependents", DiagnosticSeverity.INFO,
                    resolvedIds.size() == 1 ? resolvedIds.getFirst() + " has no recorded dependents."
                            : "None of the " + resolvedIds.size() + " origins has a recorded dependent.",
                    resolvedIds, null, List.of(), Diagnostic.GENERIC_RECOMMENDED_ACTION, generationId, PRODUCER));
        }

        ContinuationMetadata continuation = null;
        if (page.hasMore()) {
            String next = OriginCursor.encode(fingerprint, page.nextOffset());
            String followup = query.diffSeeds() != null
                    ? ImpactFollowupCommand.renderDiff(query.diffSeeds(), controls, next)
                    : ImpactFollowupCommand.renderIds(requested, controls, next);
            continuation = new ContinuationMetadata(next, page.nextOffset(), followup,
                    List.of("lower max_depth", "raise max_results"), true, List.of());
        }
        int byteEstimate = ResponseEstimator.impactBytes(page.hops()) + blockBytes;
        PageInfo pageInfo = new PageInfo(rows.size(), page.hops().size(), page.hasMore(),
                rows.size() - page.nextOffset(), continuation == null ? null : continuation.cursor(), byteEstimate,
                ResponseEstimator.tokens(byteEstimate));
        ImpactResult result = new ImpactResult(null, page.hops(), freshness, continuation, diagnostics, null,
                pageInfo, null, null, null, origins);
        // FR-008: the histogram and uncertainty cover the full merged list, not the page.
        result = result.withImpactedKindHistogram(ImpactKindHistogram.build(rows));
        if (byResolved.isEmpty()) {
            return result;
        }
        return result.withUncertainty(UncertaintyViewMapper.toView(uncertaintyReadModel.composeImpactSubset(rows)));
    }

    /** One snapshot load for the whole request, with today's stale diagnostics; null when it cannot be read. */
    private GraphSnapshot snapshot(RetrievalStatus status, String generationId, List<Diagnostic> diagnostics) {
        GenerationFreshnessState freshness = callbacks.impactFreshness(status);
        if (freshness == GenerationFreshnessState.STALE) {
            diagnostics.add(callbacks.diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                    "Lucene and graph generations differ.", generationId));
        }
        GraphSnapshot snapshot;
        try {
            snapshot = callbacks.loadGraphSnapshot();
        } catch (RuntimeException ex) {
            diagnostics.add(callbacks.diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                    "Graph snapshot is missing or unreadable.", generationId));
            return null;
        }
        if (snapshot == null || status.artifactGenerationId() == null || generationId.isBlank()
                || !generationId.equals(status.graphGenerationId()) || !generationId.equals(snapshot.artifactGenerationId())
                || !generationId.equals(snapshot.graphGenerationId()) || callbacks.snapshotIsStale(snapshot)
                || freshness == GenerationFreshnessState.STALE) {
            diagnostics.clear();
            diagnostics.add(ownershipFailure(generationId));
            return null;
        }
        return snapshot;
    }

    private Diagnostic ownershipFailure(String generationId) {
        return diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                "The impact graph and active index could not be verified as one generation.",
                "Retry after indexing finishes or re-index the project.", generationId, Map.of());
    }

    private Diagnostic capExceeded(int requested, String generationId, String remedy) {
        return diagnostic("impact.origin_cap_exceeded", DiagnosticSeverity.WARN,
                requested + " distinct origins exceed the cap of " + ImpactOrigins.ORIGIN_CAP
                        + "; nothing was analysed (the set is never truncated).",
                remedy, generationId, Map.of("requested", requested, "cap", ImpactOrigins.ORIGIN_CAP));
    }

    private static String remedy(String code) {
        return switch (code) {
            case "impact.diff_bad_ref" -> "Pass a ref that names one commit, or omit it (baseRef defaults to HEAD; an "
                    + "omitted headRef is the working tree).";
            case "impact.diff_bad_path" -> "Pass diffPaths relative to the project root, without '..', a leading "
                    + "'/' or '-', or control characters.";
            default -> "Check that git is installed and the project root is inside a git work tree.";
        };
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String remedy,
            String generationId, Map<String, Object> details) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(), remedy, generationId, PRODUCER,
                details);
    }

    private static ImpactResult refusal(GenerationFreshnessState freshness, DiffSummary summary,
            Diagnostic diagnostic) {
        return refusal(freshness, summary, List.of(diagnostic));
    }

    private static ImpactResult refusal(GenerationFreshnessState freshness, DiffSummary summary,
            List<Diagnostic> diagnostics) {
        return new ImpactResult(null, List.of(), freshness, null, diagnostics, null, null, null, null, null,
                new ImpactOrigins(ImpactOrigins.ORIGIN_CAP, List.of(), summary));
    }
}
