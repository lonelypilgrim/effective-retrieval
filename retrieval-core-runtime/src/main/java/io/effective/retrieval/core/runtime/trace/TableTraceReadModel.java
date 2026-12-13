package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * Feature 169 (Capability 2) — composes the {@code trace_from_table} read-model: resolve the canonical
 * {@code db.table} root → TWO opposite-direction sections via {@link TableSectionWalker} → BEST-EFFORT
 * TYPE-level covering tests. Honest emptiness with stable-coded diagnostics; AMBIGUOUS surfaces the
 * diagnostic and NO silent root.
 */
public final class TableTraceReadModel {

    private final GraphSnapshot snapshot;
    private final Function<String, Optional<Artifact>> lookup;
    private final TableSectionWalker walker;
    private final Function<String, TestCoverageView> testCoverage;
    private final TraceHopFactory hops;
    private final String generationId;
    private final GenerationFreshnessState freshnessState;

    public TableTraceReadModel(GraphSnapshot snapshot, Function<String, Optional<Artifact>> lookup,
                               Function<String, TestCoverageView> testCoverage, String generationId,
                               GenerationFreshnessState freshnessState) {
        this.snapshot = snapshot;
        this.lookup = lookup;
        this.walker = new TableSectionWalker(snapshot, lookup);
        this.testCoverage = testCoverage;
        this.hops = new TraceHopFactory(lookup);
        this.generationId = generationId;
        this.freshnessState = freshnessState;
    }

    public TableTraceResult compose(String requestedName, String resolvedId, boolean ambiguous,
                                    List<String> ambiguousCandidates, int maxDepth, int maxResults,
                                    String cursor) {
        return compose(requestedName, resolvedId, ambiguous, ambiguousCandidates, maxDepth, maxResults, cursor,
                null, Integer.MAX_VALUE);
    }

    /**
     * Feature 524 (FR-004; plan D2): as the 7-argument form, with each page's row count chosen so that
     * {@code servedBytes} of the page fits {@code budget} ({@link TracePageFit}). A {@code null} {@code servedBytes}
     * pages by row count alone.
     */
    public TableTraceResult compose(String requestedName, String resolvedId, boolean ambiguous,
                                    List<String> ambiguousCandidates, int maxDepth, int maxResults,
                                    String cursor, ToIntFunction<? super TableTraceResult> servedBytes, int budget) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        TraceSegmentCursorCodec.DecodeResult decoded =
                TracePager.decode(cursor, generationId, "table", diagnostics);

        if (ambiguous) {
            diagnostics.add(TraceDiagnostics.of("table.ambiguous", DiagnosticSeverity.WARN,
                    "Table name resolves to multiple qualified tables; no silent root chosen.", generationId,
                    ambiguousCandidates, Map.of("candidates", ambiguousCandidates)));
            return empty(requestedName, maxDepth, maxResults, diagnostics);
        }

        if (resolvedId == null || resolvedId.isBlank() || !snapshot.exists(resolvedId)) {
            diagnostics.add(TraceDiagnostics.warn("table.no_match",
                    "No table artifact matched: " + requestedName, generationId));
            return empty(requestedName, maxDepth, maxResults, diagnostics);
        }

        List<StatementReaderWriter> readers = walker.myBatisSection(resolvedId);
        List<EntityRepositoryMapper> mappers = walker.jpaSection(resolvedId);
        List<TraceHop> tests = bestEffortTests(readers, mappers);

        if (readers.isEmpty() && mappers.isEmpty()) {
            diagnostics.add(TraceDiagnostics.info("table.no_readers_writers",
                    "No MyBatis statements or JPA entities reference this table.", generationId));
        } else if (readers.isEmpty() || mappers.isEmpty()) {
            diagnostics.add(TraceDiagnostics.info("table.section_empty",
                    "One trace_from_table section is honestly empty for this idiom.", generationId));
        }
        if (tests.isEmpty()) {
            diagnostics.add(TraceDiagnostics.info("table.no_covering_tests",
                    "No covering tests found (best-effort; interface/entity subjects yield empty coverage).",
                    generationId));
        }
        omissionDiagnostic(readers, mappers).ifPresent(diagnostics::add);

        List<Integer> sizes = List.of(readers.size(), mappers.size(), tests.size());
        int byteEstimate = TraceByteEstimator.tableBytes(readers, mappers, tests);
        // Feature 524: the row count per page is chosen by TracePageFit; every attempt builds from scratch.
        BiFunction<Integer, List<Diagnostic>, TableTraceResult> pageOfSize = (rows, extra) -> {
            TraceSegmentPager.Page page = TracePager.page(sizes, byteEstimate, decoded, rows, generationId);
            List<StatementReaderWriter> pagedReaders =
                    TracePager.pick(readers, page.includedIndexesPerSegment().get(0));
            List<EntityRepositoryMapper> pagedMappers =
                    TracePager.pick(mappers, page.includedIndexesPerSegment().get(1));
            List<TraceHop> pagedTests = TracePager.pick(tests, page.includedIndexesPerSegment().get(2));

            List<TraceHop> allHops = new ArrayList<>();
            for (StatementReaderWriter row : pagedReaders) {
                allHops.add(row.statement());
                if (row.mapperType() != null) {
                    allHops.add(row.mapperType());
                }
            }
            for (EntityRepositoryMapper row : pagedMappers) {
                allHops.add(row.entity());
                if (row.repository() != null) {
                    allHops.add(row.repository());
                }
            }
            allHops.addAll(pagedTests);

            List<Diagnostic> pageDiagnostics = new ArrayList<>(diagnostics);
            pageDiagnostics.addAll(extra);
            TraceResponseEnvelope envelope = TracePager.envelope(resolvedId, maxDepth, maxResults, page,
                    allHops, freshnessState, pageDiagnostics);
            return new TableTraceResult(envelope, pagedReaders, pagedMappers, pagedTests);
        };
        int before = TracePager.rowsBefore(sizes, decoded);
        int total = sizes.stream().mapToInt(Integer::intValue).sum();
        return TracePageFit.fit(pageOfSize, servedBytes, budget, maxResults, total - before, before, "table",
                generationId);
    }

    /**
     * Feature 447 (GPH-16): one INFO diagnostic over the WHOLE result (computed before paging, so every
     * page carries it) when any row lists one of several qualifying associations. Totals are over
     * DISTINCT subjects: a statement reaching the table as both READ and WRITE has two rows but is
     * counted once. Both totals are always present.
     */
    private Optional<Diagnostic> omissionDiagnostic(
            List<StatementReaderWriter> readers, List<EntityRepositoryMapper> mappers) {
        Map<String, Integer> mapperTypes = new TreeMap<>();
        for (StatementReaderWriter row : readers) {
            if (row.omittedMapperTypes() > 0) {
                mapperTypes.put(row.statement().artifactId(), row.omittedMapperTypes());
            }
        }
        Map<String, Integer> repositories = new TreeMap<>();
        for (EntityRepositoryMapper row : mappers) {
            if (row.omittedRepositories() > 0) {
                repositories.put(row.entity().artifactId(), row.omittedRepositories());
            }
        }
        if (mapperTypes.isEmpty() && repositories.isEmpty()) {
            return Optional.empty();
        }
        int mapperTotal = mapperTypes.values().stream().mapToInt(Integer::intValue).sum();
        int repositoryTotal = repositories.values().stream().mapToInt(Integer::intValue).sum();
        Set<String> affected = new TreeSet<>(mapperTypes.keySet());
        affected.addAll(repositories.keySet());
        return Optional.of(TraceDiagnostics.of("table.secondary_associations_omitted", DiagnosticSeverity.INFO,
                "Only the lowest-id mapper type per statement and repository per entity is listed; "
                        + mapperTotal + " mapper type(s) and " + repositoryTotal + " repository(ies) are "
                        + "omitted. Covering tests were looked up only for listed associations.",
                generationId, List.copyOf(affected),
                Map.of("omittedMapperTypes", mapperTotal, "omittedRepositories", repositoryTotal)));
    }

    private List<TraceHop> bestEffortTests(List<StatementReaderWriter> readers,
                                           List<EntityRepositoryMapper> mappers) {
        Set<String> subjects = new LinkedHashSet<>();
        for (StatementReaderWriter row : readers) {
            if (row.mapperType() != null) {
                subjects.add(row.mapperType().artifactId());
            }
        }
        for (EntityRepositoryMapper row : mappers) {
            subjects.add(row.entity().artifactId());
            if (row.repository() != null) {
                subjects.add(row.repository().artifactId());
            }
        }
        List<String> ordered = new ArrayList<>(subjects);
        ordered.sort(Comparator.naturalOrder());

        List<TraceHop> tests = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String subjectId : ordered) {
            TraceCoverage.appendCoveringTests(tests, seen, subjectId, testCoverage, lookup);
        }
        return tests;
    }

    private TableTraceResult empty(String subject, int maxDepth, int maxResults,
                                   List<Diagnostic> diagnostics) {
        TraceResponseEnvelope envelope = new TraceResponseEnvelope(subject, maxDepth, maxResults, null,
                false, new TraceResponseConfidence(null, null, Map.of()), freshnessState,
                diagnostics, null);
        return new TableTraceResult(envelope, List.of(), List.of(), List.of());
    }
}
