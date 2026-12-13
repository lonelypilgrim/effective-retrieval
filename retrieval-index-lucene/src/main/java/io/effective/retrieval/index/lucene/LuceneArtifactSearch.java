package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Bm25TailOutcome;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContentMatchEvidence;
import io.effective.retrieval.core.api.model.ContentMatchRole;
import io.effective.retrieval.core.api.model.ContentSourceStatus;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.QueryLiterals;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate;
import io.effective.retrieval.core.api.model.TestScope;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import org.apache.lucene.search.WildcardQuery;
import org.apache.lucene.util.automaton.TooComplexToDeterminizeException;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexNotFoundException;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.SegmentInfos;
import org.apache.lucene.index.StandardDirectoryReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.FuzzyQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.RegexpQuery;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.automaton.RegExp;

public class LuceneArtifactSearch {
    /**
     * Feature 125: the registered MEMBER kinds eligible for the cross-artifact containing-type
     * JOIN in {@link #multiTokenProbe}. A "member" is an artifact whose qualifiedName/id encodes a
     * containing TYPE plus a member (method) name. The set is generic (no naming convention); it is
     * the single extension point should a future plugin emit additional member kinds.
     */
    static final Set<String> MEMBER_KINDS =
            Set.of("java.method", "java.constructor", "test.junit.method");

    /** Feature 297: Java TYPE kinds eligible as rollup parents (mirrors {@code JavaDeclaresLinkExtractor.TYPE_KINDS}). */
    static final Set<String> TYPE_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation");

    /** Feature 297: per-parent cap on attached member child rows (FR-006). */
    private static final int MEMBER_COLLAPSE_CAP = 10;

    /**
     * Feature 157: the engine/Lucene index schema version, exposed so the incremental fact cache
     * (in {@code retrieval-core-runtime}) can fold it into the profile-input hash and the cache header
     * and fall back to a full rebuild on a schema change (FR-009/FR-010). Mirrors the package-private
     * {@code LuceneIndexSchema.VERSION}.
     */
    public static final String INDEX_SCHEMA_VERSION = LuceneIndexSchema.VERSION;

    /**
     * Feature 351 (FR-015a): the RESOLVED tokenization mode for {@code profile}, as a plain
     * {@code String}, so {@code retrieval-core-runtime} can fold it into the persisted indexing-input
     * fingerprint without importing any {@code org.apache.lucene.*} type or this module's
     * package-private enum — the same boundary crossing {@link #INDEX_SCHEMA_VERSION} already makes at
     * that call site (Constitution I).
     *
     * <p><b>Resolved, not "as written in the profile".</b> The distinction is the point. Hashing only
     * the profile key would leave a hole exactly where this feature matters most: when the built-in
     * default changes, a project with no {@code tokenization} key has byte-identical YAML, the hash
     * would not move, no full rebuild would fire, and an incremental run would be free to write
     * identifier-aware terms into a legacy-stamped index — two vocabularies inside one generation.
     *
     * <p>Diagnostics are deliberately NOT emitted here. {@link #configure} already reports a malformed
     * value once; reporting it again from the fingerprint path would double every warning.
     */
    public static String resolveTokenizationMode(ProjectProfile profile) {
        return SearchSettings.fromProfile(profile, null).tokenization().wireValue();
    }

    /**
     * Feature 174 (FR-001/R6): the linked Lucene library major.minor (e.g. {@code "10.4"}), derived at
     * class-load time from {@code org.apache.lucene.util.Version.LATEST} — NOT a hardcoded literal, so a
     * future Lucene bump auto-updates it. Exposed as a plain {@code String} so {@code retrieval-core-runtime}
     * (which must stay Lucene-import-free, Constitution I) can fold it into the persisted compatibility
     * fingerprint without importing any {@code org.apache.lucene.*} type.
     */
    public static final String LUCENE_LIBRARY_VERSION =
            org.apache.lucene.util.Version.LATEST.major + "." + org.apache.lucene.util.Version.LATEST.minor;

    /**
     * Feature 351: the analyzer pair, both derived from ONE {@link TokenizationMode} (FR-015). Under
     * the default {@code LEGACY} mode both are a bare {@link StandardAnalyzer}, so every pre-351 code
     * path is byte-identical (FR-020).
     *
     * <p>Not {@code final} any more: the mode comes from the project profile, which arrives at
     * {@link #configure} rather than at construction. Both fields are only ever written under the
     * instance monitor, beside the {@code cachedSettings} they are derived from, so a reader can never
     * observe an index analyzer from one mode and a query analyzer from another.
     *
     * <p>{@code indexAnalyzer} configures the {@link IndexWriter}; {@code queryAnalyzer} tokenizes
     * query text. They differ only in the graph flatten, which is index-side only.
     */
    /**
     * Feature 385 (ROADMAP #278): the bounds applied during the CURRENT search call.
     *
     * <p>Read through {@link #searchCandidatesWithBounds}, which is {@code synchronized} on the same
     * monitor as the search it wraps, so the pair is atomic against another thread's search. A public
     * getter read after the fact would not be: it would be two acquisitions with a gap between them,
     * and the value could belong to somebody else's query.
     */
    private final List<QueryBound> queryBounds = new ArrayList<>();

    /**
     * Feature 508 (plan D2): what the opt-in BM25 tail did during the CURRENT search call; {@code null} when the
     * lane was not reached or the control is off. Cleared on entry and read under the same monitor as
     * {@link #queryBounds}, so {@link #searchCandidatesWithBounds} returns it atomically with its rows.
     */
    private Bm25TailOutcome lastBm25Tail;

    /** Feature 385: the result of a sub-search that was skipped rather than run ungated. */
    private static final TopDocs EMPTY_HITS =
            new TopDocs(new org.apache.lucene.search.TotalHits(0,
                    org.apache.lucene.search.TotalHits.Relation.EQUAL_TO), new ScoreDoc[0]);

    private Analyzer indexAnalyzer = IdentifierAnalyzers.forIndexing(TokenizationMode.DEFAULT);
    private Analyzer queryAnalyzer = IdentifierAnalyzers.forQuerying(TokenizationMode.DEFAULT);
    private Directory directory = new ByteBuffersDirectory();
    private ProjectProfile profile;
    private Consumer<Diagnostic> diagnosticSink;
    private SearchSettings cachedSettings;
    /** Feature 351: the mode the two analyzers above were built from. See {@link #applyTokenizationMode}. */
    private TokenizationMode currentTokenizationMode = TokenizationMode.DEFAULT;
    /**
     * Feature 351: the workspace of the index currently served, remembered ONLY so
     * {@link #applyTokenizationMode}'s mid-life stamp check can name it in the failure. Null until a
     * {@link #load} has succeeded; an in-memory directory has no workspace and none is invented.
     */
    private Path loadedWorkspace;

    /**
     * Feature 272 (T015/T017): the boundary-safe structural-attribute projection (kind -> declared
     * core-api {@code StructuralAttribute} records). Set ONCE after plugin load (the registry is only
     * known post-construction; same lifecycle as {@code IndexingCoordinator.setEdgeTypeRegistry}), then
     * read by ALL THREE {@code fromArtifact} sites ({@code index}, {@code applyIncremental},
     * {@code indexFullRebuildToWorkspace}). Defaults to an empty map so a search instance constructed
     * without plugins (every existing test/programmatic path) indexes ZERO attr.* fields — byte-identical
     * to before. This module never imports {@code core-runtime}: it sees only the core-api record map.
     */
    private Map<String, List<io.effective.retrieval.core.api.model.structural.StructuralAttribute>>
            structuralAttributeProjection = Map.of();

    /**
     * Feature 270 (T9 test seam): invoked inside {@link #indexFullRebuildToWorkspace} AFTER the temp
     * index is committed but BEFORE {@code atomicSwapDirectory}/{@code replaceDirectory}. Default no-op
     * in production; a test installs a hook to assert the served {@code directory} still serves the
     * PRIOR committed index at the pre-swap point (FR-012 — the temp build is never exposed to readers).
     */
    private Runnable fullRebuildPreSwapHook = () -> { };

    /**
     * Feature 270 (T3 test seam): counts {@link #storedDocuments()} invocations so a test can assert the
     * full-rebuild path performs NO whole-corpus re-materialization (FR-002). Production never reads it.
     */
    private int storedDocumentsCalls = 0;
    /**
     * Feature 314 (ROADMAP #105) T019 seam: how many stored documents the multi-token probe
     * materializes. Same shape as {@link #storedDocumentsCalls} (feature 270's T3 seam) and for the
     * same reason — the property under test is a COUNT, which is identical on every host and fails a
     * build when it regresses, where a latency is neither.
     *
     * <p>Feature 314's measured finding: the probe fetches and re-analyzes the complete stored
     * document for every wildcard hit and then discards most of them, and the seed re-search — which
     * strips the caller's kind narrowing by design — pays that on far more documents than the
     * user-visible search does. This counter is what makes "and now it does not" assertable.
     */
    private int probeDocumentsMaterialized = 0;
    /**
     * Feature 497 (FR-006) seam: how many stored documents the IDENTIFIER probe ({@link #probeMatches})
     * materializes. Separate from {@link #probeDocumentsMaterialized}, which feature 314 pins to the
     * multi-token probe alone; sharing one counter would move those exact counts.
     */
    private int identifierProbeDocumentsMaterialized = 0;

    /**
     * Feature 196 (L1, FR-001/FR-004): the cached reader/searcher state serving ALL reads. Reads no
     * longer open a fresh {@link DirectoryReader} per query; they revalidate this cache against the
     * ON-DISK latest commit's unique id ({@link SegmentInfos#getId()}, ~0.1 ms) and reopen only when
     * the index actually changed (any FR-002 trigger). Every in-class mutation seam additionally
     * calls {@link #invalidateCachedReader()} (Q1 belt-and-braces).
     *
     * <p>Threading (FR-004): the MCP server loop is single-threaded ({@code McpServerMain.serve}
     * sequential frame loop) and the CLI is a one-shot process, so a shared cached reader is safe by
     * construction today. All read/write methods stay {@code synchronized} (NOT weakened), so the
     * field swap is published under the monitor — a future multi-threaded transport cannot observe a
     * half-swapped or closed-but-served reader.
     */
    private CachedReaderState cachedReader;

    /** Feature 196 (D1): owner directory + reader + searcher + pinned unique commit id. */
    private record CachedReaderState(Directory owner, DirectoryReader reader, IndexSearcher searcher,
                                     byte[] commitId) {
    }

    /**
     * Feature 272 (T015): install the structural-attribute projection used by the generic
     * {@code attr.<key>} index loop. Called once after plugins load (by the runtime factory); a null
     * argument resets to the empty map. Set under the monitor so the field swap is published before any
     * subsequent {@code index}/{@code applyIncremental}/{@code indexFullRebuildToWorkspace} reads it.
     */
    public synchronized void setStructuralAttributeProjection(
            Map<String, List<io.effective.retrieval.core.api.model.structural.StructuralAttribute>> projection) {
        this.structuralAttributeProjection = projection == null ? Map.of() : Map.copyOf(projection);
    }

    public synchronized void configure(ProjectProfile profile, Consumer<Diagnostic> diagnosticSink) {
        // Eagerly validate + emit any search.malformed_settings diagnostic so
        // it reaches the IndexingCoordinator's globalDiagnostics list BEFORE
        // the manifest is built (REVIEW-4 I2). Subsequent queries reuse the
        // cached value per FR-009.
        SearchSettings resolved = SearchSettings.fromProfile(profile, diagnosticSink);
        // Feature 351: the tokenization guard runs BEFORE any field is assigned. It can THROW
        // (FR-012a — a profile that disagrees with the served index's stamp is refused), and a throw
        // after a partial assignment would leave the instance carrying the new profile's field
        // weights and affix lists while still serving under the old mode: a configuration that half
        // took effect, which is harder to reason about than one that plainly failed. Nothing is
        // written until the guard has passed.
        applyTokenizationMode(resolved.tokenization(), true);
        this.profile = profile;
        this.diagnosticSink = diagnosticSink;
        this.cachedSettings = resolved;
    }

    /**
     * Feature 351 (final review I1): the mode the analyzers are CURRENTLY built from, as an enum.
     *
     * <p>Distinct from {@link #servedTokenizationMode}, which reads the index STAMP. During a full
     * rebuild the two legitimately disagree, and the coordinator needs the analyzer side so it can put
     * it back if the rebuild throws.
     */
    public synchronized TokenizationMode servedTokenizationModeEnum() {
        return currentTokenizationMode;
    }

    /**
     * Feature 351 (final review I1): restore the analyzers to {@code mode} after a full rebuild
     * failed, so a rebuild that threw does not leave new-mode analyzers over the old-mode index the
     * instance is still serving.
     *
     * <p>The stamp check is skipped for the same reason {@code configureForFullRebuild} skips it —
     * this is a restoration TO the mode the served index was already built under, so validating
     * against that index would be circular. It is the exact inverse of the call that opened the
     * window, and it is why this feature's documented window is bounded by the swap rather than by
     * nothing.
     */
    public synchronized void restoreServingTokenizationMode(TokenizationMode mode) {
        // Re-derive from the STAMP first, and fall back to the caller's prior mode only when the
        // commit cannot be read. Blindly restoring `mode` is right only when the rebuild died BEFORE
        // the atomic swap. indexFullRebuildToWorkspace can also throw AFTER the swap has succeeded --
        // replaceDirectory(FSDirectory.open(...)) raising IOException is the concrete case -- and then
        // the index on disk is the NEW one, so restoring the OLD analyzers over it would install
        // exactly the disagreement this call exists to prevent, in the opposite direction. Reading the
        // stamp answers "what is actually on disk now?", which is the question that matters in both
        // cases. Flagged by the final review (MINOR 1) as the direction the I1 fix made worse.
        TokenizationMode onDisk = null;
        if (indexPresent()) {
            try {
                onDisk = TokenizationMode.fromWireValueOrNull(
                        SegmentInfos.readLatestCommit(directory).getUserData()
                                .get(LuceneIndexSchema.COMMIT_TOKENIZATION_MODE));
            } catch (IOException ignored) {
                // Unreadable mid-failure commit: fall back to the caller's prior mode below.
            }
        }
        applyTokenizationMode(onDisk == null ? mode : onDisk, false);
    }

    /**
     * Feature 351 (FR-012, serve-path leg): adopt the tokenization mode the PROFILE selects, without
     * touching any other setting.
     *
     * <p>Called before {@link #load} by a process that only SERVES. It exists because
     * {@code RetrievalRuntimeFactory.create} constructs this class and never configures it — the only
     * two production {@code configure} calls are inside {@code IndexingCoordinator.commitToLucene},
     * i.e. only during an index RUN. Without this, a fresh process reached {@code load()} carrying the
     * built-in default and refused every identifier-aware index on disk, with a message asserting
     * "the active profile selects legacy" while the profile said the opposite — because the serve
     * path had never read the profile at all. That made the opt-in unusable across a process
     * boundary: index, restart, search, refused, and the advice to re-index rebuilds the same index
     * and is refused identically.
     *
     * <p><b>Deliberately narrower than {@code configure}.</b> It applies the mode and nothing else.
     * A serve-only process today runs on {@link SearchSettings#DEFAULT} for field weights and affix
     * lists, because nothing configures it; routing the full profile in here would silently move
     * BM25 scores for every such process. That may well be a defect, but it is a PRE-EXISTING one
     * and not this feature's to change under cover of a tokenization fix — it is recorded as a
     * residual instead.
     *
     * <p>Validation stays ON: a mid-life profile edit against an already-open index must still be
     * refused (FR-012a). On the fresh-instance path there is no index yet, so the check is a no-op
     * and {@link #load} performs the real stamp comparison — now against the mode the profile
     * actually selects, which is what FR-012 specifies.
     */
    public synchronized void applyServingTokenizationMode(ProjectProfile profile,
            Consumer<Diagnostic> diagnosticSink) {
        applyTokenizationMode(SearchSettings.fromProfile(profile, diagnosticSink).tokenization(), true);
    }

    /**
     * Feature 351 (RC-004): {@link #configure} for the path that is about to REPLACE the index —
     * the coordinator's full-rebuild branch.
     *
     * <p>Identical to {@code configure} except that the FR-012a stamp check is skipped, because the
     * index whose stamp it would read is being replaced by this same operation. Validating it would
     * refuse the mode change on the strength of an index that is about to cease existing, and that
     * is not a hypothetical: it is what shipped. {@code ProfileInputHash} includes the resolved mode,
     * so changing it moves the fingerprint and {@code IncrementalIndexingPlan} correctly decides
     * {@code FULL_REBUILD} — and then {@code commitToLucene} called {@code configure}, the guard read
     * the OLD index's OLD stamp, and the job died with {@code LuceneArtifactSearchException} before
     * the rebuild it had already chosen could run. RC-004 promises the mismatch "self-heals as a full
     * rebuild ... rather than failing the operator's command"; without this method it could not.
     *
     * <p><b>The exemption is exactly one check wide.</b> {@code configure} keeps the guard, because a
     * mid-life re-configuration NOT followed by a rebuild would leave the query side asking for a
     * vocabulary the index does not hold — the defect FR-012a exists to prevent. Callers on the
     * incremental path must keep using {@code configure}: writing new-mode terms into an old-mode
     * index is genuinely corrupt and must still be refused.
     *
     * <p><b>Known transient window.</b> Between this call and the rebuild's atomic swap, the served
     * directory still holds the old-mode index while the analyzers are new-mode, so a concurrent
     * query in that window is analyzed against a vocabulary the still-served index does not have. The
     * effect is degraded recall for the duration of one rebuild, not incorrect data, and it resolves
     * at the swap. The alternative — failing the operator's index command outright — is strictly
     * worse, and any query issued during a full rebuild is already reading a superseded generation.
     */
    public synchronized void configureForFullRebuild(ProjectProfile profile,
            Consumer<Diagnostic> diagnosticSink) {
        SearchSettings resolved = SearchSettings.fromProfile(profile, diagnosticSink);
        applyTokenizationMode(resolved.tokenization(), false);
        this.profile = profile;
        this.diagnosticSink = diagnosticSink;
        this.cachedSettings = resolved;
    }

    /**
     * Feature 351 (FR-012a): install the analyzers for {@code mode} — but ONLY after establishing that
     * the index currently being served was built under it.
     *
     * <p>This ordering is the requirement, not an implementation detail. {@code configure} can be
     * called on an instance that already has an index open (a long-lived server re-reading its
     * profile). Swapping the analyzers first and validating later — or never — would leave the query
     * side asking for one vocabulary while the index holds another, which is precisely the defect this
     * feature exists to remove, re-entered from the configuration side rather than the upgrade path.
     * So the check happens BEFORE the assignment, and a disagreement throws with the analyzers
     * untouched: the instance keeps serving correctly under the mode its index was built with, and the
     * operator re-indexes.
     *
     * <p>An empty in-memory directory (no commit yet) has nothing to disagree with and is left alone.
     */
    private void applyTokenizationMode(TokenizationMode mode, boolean validateServedStamp) {
        if (mode == currentTokenizationMode) {
            return;
        }
        if (validateServedStamp && indexPresent()) {
            // loadedWorkspace is null for an in-memory index built without a load(); name it rather
            // than emitting "index null" in the operator's failure.
            Path named = loadedWorkspace == null ? Path.of("<in-memory>") : loadedWorkspace;
            LuceneIndexSchema.validateSupported(directory, named, mode);
        }
        Analyzer previousIndex = this.indexAnalyzer;
        Analyzer previousQuery = this.queryAnalyzer;
        this.currentTokenizationMode = mode;
        this.indexAnalyzer = IdentifierAnalyzers.forIndexing(mode);
        this.queryAnalyzer = IdentifierAnalyzers.forQuerying(mode);
        // Mirror replaceDirectory's discipline: the superseded pair is released only AFTER the swap is
        // published, so no read can observe a closed analyzer. An Analyzer holds per-thread reusable
        // TokenStreamComponents; a long-lived server re-reading its profile would otherwise accumulate
        // a pair per call. Best-effort, like closeQuietly: a failure to release the OLD analyzer must
        // not fail the re-configuration that already succeeded.
        closeQuietly(previousIndex);
        closeQuietly(previousQuery);
        invalidateCachedReader();
    }

    /**
     * The mode this instance indexes and queries under. Reads {@link #currentTokenizationMode} rather
     * than {@code currentSettings()} so the stamp written at commit is always the mode the analyzers
     * were actually built from — never a profile value that failed {@link #applyTokenizationMode}'s
     * check and therefore never took effect.
     */
    private TokenizationMode tokenizationMode() {
        return currentTokenizationMode;
    }

    /**
     * Feature 351 test seam: the settings actually in effect. Package-private and test-only, so
     * {@code TokenizationLiveReconfigureTest} can assert that a REFUSED {@code configure} left no
     * part of the rejected profile behind — a claim about internal state that no query can observe,
     * since the whole point is that the rejected values never took effect.
     */
    SearchSettings currentSettingsForTest() {
        return currentSettings();
    }

    private SearchSettings currentSettings() {
        if (cachedSettings == null) {
            // No-configure path (tests, programmatic usage without profile).
            cachedSettings = SearchSettings.DEFAULT;
        }
        return cachedSettings;
    }

    public synchronized void index(List<Artifact> newArtifacts) {
        index(newArtifacts, generationFrom(newArtifacts), IndexWriterConfig.OpenMode.CREATE_OR_APPEND);
    }

    public synchronized void index(List<Artifact> newArtifacts, String generationId) {
        index(newArtifacts, generationId, IndexWriterConfig.OpenMode.CREATE);
    }

    public synchronized Optional<Artifact> getById(String id) {
        if (id == null || id.isBlank() || !hasIndex()) {
            return Optional.empty();
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            String trimmed = id.trim();
            Query exact = new TermQuery(new Term(LuceneIndexSchema.ID, trimmed));
            TopDocs docs = searcher.search(exact, 1);
            if (docs.scoreDocs.length == 0) {
                Query normalized = new TermQuery(new Term(LuceneIndexSchema.ID_NORMALIZED,
                        LuceneIndexSchema.normalize(trimmed)));
                docs = searcher.search(normalized, 1);
                if (docs.scoreDocs.length == 0) {
                    return Optional.empty();
                }
            }
            Document document = searcher.storedFields().document(docs.scoreDocs[0].doc);
            return Optional.of(ArtifactSearchDocument.toArtifact(document));
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to read Lucene artifact by ID", ex);
        }
    }

    /**
     * Feature 472 (FR-005a/FR-007): the stored literal content ({@code SearchLiteralFields}) of each id,
     * in one query on the exact {@code ID} field. Null and blank ids are ignored; an id with no document,
     * or whose document holds no literal content, is absent from the answer. Unlike {@link #getById}, there is no normalized-id fallback: candidate rows carry the stored
     * id verbatim.
     */
    public synchronized Map<String, String> literalTexts(Collection<String> ids) {
        Set<String> unique = new LinkedHashSet<>();
        if (ids != null) {
            for (String id : ids) {
                if (id != null && !id.isBlank()) {
                    unique.add(id.trim());
                }
            }
        }
        if (unique.isEmpty() || !hasIndex()) {
            return Map.of();
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            List<org.apache.lucene.util.BytesRef> terms = new ArrayList<>(unique.size());
            for (String id : unique) {
                terms.add(new org.apache.lucene.util.BytesRef(id));
            }
            org.apache.lucene.search.Query byId = new org.apache.lucene.search.TermInSetQuery(LuceneIndexSchema.ID, terms);
            // Every hit, not unique.size(): an id indexed twice must not crowd another id out (diff r1).
            TopDocs docs = searcher.search(byId, Math.max(1, searcher.count(byId)));
            org.apache.lucene.index.StoredFields stored = searcher.storedFields();
            Set<String> wanted = Set.of(LuceneIndexSchema.ID, LuceneIndexSchema.LITERAL_TEXT);
            Map<String, String> texts = new LinkedHashMap<>();
            for (org.apache.lucene.search.ScoreDoc hit : docs.scoreDocs) {
                Document document = stored.document(hit.doc, wanted);
                String literal = document.get(LuceneIndexSchema.LITERAL_TEXT);
                if (literal != null) {
                    texts.putIfAbsent(document.get(LuceneIndexSchema.ID), literal);
                }
            }
            return texts;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to read Lucene literal texts by ID", ex);
        }
    }

    /**
     * Feature 292 — whether the artifact index is bound and readable (honest {@code index_unavailable}).
     */
    public synchronized boolean hasIndex() {
        return indexPresent();
    }

    /**
     * Feature 292 (FR-007) — a kind hint is recognized iff {@code docFreq > 0} on an exact {@code KIND} term.
     */
    public synchronized boolean kindPresent(String kindHint) {
        if (kindHint == null || kindHint.isBlank() || !indexPresent()) {
            return false;
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            return searcher.getIndexReader().docFreq(new Term(LuceneIndexSchema.KIND, kindHint)) > 0;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to read kind docFreq", ex);
        }
    }

    /**
     * Feature 292 (FR-004 sub-case a) — whether {@code typePart} is a stored owner FQN on {@code containingType}.
     */
    public synchronized boolean ownerFqnPresent(String ownerFqn) {
        if (ownerFqn == null || ownerFqn.isBlank() || !indexPresent()) {
            return false;
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            String field = LuceneIndexSchema.attrField("containingType");
            return searcher.getIndexReader().docFreq(new Term(field, ownerFqn)) > 0;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to read containingType docFreq", ex);
        }
    }

    /**
     * Feature 369 (FR-005) — does {@code token} occur as an artifact IDENTIFIER in the served index?
     *
     * <p><strong>Equality, structurally.</strong> The three fields read here are written through
     * {@code addKeyword} ⇒ {@code StringField} ({@code ArtifactSearchDocument.java:964-966}, written
     * at {@code :333}, {@code :340}, {@code :342}), so they are un-analyzed and a {@link TermQuery}
     * on them <em>is</em> equality — containment is not merely excluded by policy, it is unreachable.
     * That matters because containment would let {@code order} resolve against {@code OrderService},
     * {@code OrderType} and {@code OrderFrequency}: a substring test true of almost any token.
     *
     * <p><strong>{@code count} rather than {@code docFreq}</strong>, unlike {@link #kindPresent} and
     * {@link #ownerFqnPresent} above. {@code docFreq} counts documents pending deletion, while the
     * evaluator this was priced against walks LIVE docs; importing two deletion semantics would
     * surface later as an unexplained disagreement about which documents each side saw.
     *
     * <p>The token is expected already lowercased by the caller's split; the normalized fields are
     * written {@code trim().toLowerCase(Locale.ROOT)} ({@code LuceneIndexSchema.java:255-257}).
     */
    public synchronized boolean identifierPresent(String token) {
        if (token == null || token.isBlank() || !indexPresent()) {
            return false;
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            for (String field : List.of(LuceneIndexSchema.ID_NORMALIZED,
                    LuceneIndexSchema.NAME_NORMALIZED, LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED)) {
                if (searcher.count(new TermQuery(new Term(field, token))) > 0) {
                    return true;
                }
            }
            return false;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to count identifier term", ex);
        }
    }

    /**
     * Feature 507 (Amendment A1.1): does some artifact's source file have {@code name} as its path, or end in
     * {@code /name}? Read from the un-analyzed {@code sourceLocation} and {@code pathRelative} keyword fields, so
     * a file the ranked page never reached (documentation outranking the class) still counts.
     *
     * <p>The suffix is a walk of each field's term dictionary (one term per distinct path) with a plain
     * {@code endsWith}, not a leading-wildcard query: the name is query text of up to 4,096 bytes, and a
     * {@code *}-prefixed automaton over it is the compile-refusal shape ROADMAP #278 guards. A matched term is
     * confirmed with a live-document count, so a path whose artifacts were all deleted does not count.
     */
    public synchronized boolean sourceFilePresent(String name) {
        if (name == null || name.isBlank() || !indexPresent()) {
            return false;
        }
        String suffix = "/" + name;
        try {
            IndexSearcher searcher = acquireSearcher();
            for (String field : List.of(LuceneIndexSchema.SOURCE_LOCATION, LuceneIndexSchema.PATH_RELATIVE)) {
                if (searcher.count(new TermQuery(new Term(field, name))) > 0) {
                    return true;
                }
                for (org.apache.lucene.index.LeafReaderContext leaf : searcher.getIndexReader().leaves()) {
                    org.apache.lucene.index.Terms terms = leaf.reader().terms(field);
                    if (terms == null) {
                        continue;
                    }
                    org.apache.lucene.index.TermsEnum paths = terms.iterator();
                    for (org.apache.lucene.util.BytesRef term = paths.next(); term != null; term = paths.next()) {
                        String path = term.utf8ToString();
                        if (path.endsWith(suffix) && searcher.count(new TermQuery(new Term(field, path))) > 0) {
                            return true;
                        }
                    }
                }
            }
            return false;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to read source-file terms", ex);
        }
    }

    /**
     * Feature 292 (§2) — exact-keyword candidate retrieval for one classified interpretation. Returns the
     * FULL hit set for service post-filters; only an optional internal collector ceiling (test-tunable)
     * bounds Lucene materialization — never the user-facing {@code limit}.
     */
    /** Lucene-layer safety ceiling on exact-name materialization (before service post-filters). */
    public static final int RESOLVE_LUCENE_COLLECTOR_CAP = 50_000;

    /**
     * Feature 357 (FR-004): PER-INSTANCE, not static. It was a {@code static volatile} until a
     * deterministic reproduction showed one test class's lowered cap changing what an unrelated test
     * class observed in the same JVM under class-level parallelism. Test-only: nothing on the MCP or
     * CLI service path sets it, and the production default is unchanged.
     */
    private volatile int resolveCollectorCap = RESOLVE_LUCENE_COLLECTOR_CAP;

    /** Test-only (feature 357: instance-scoped). Never call this on a serving instance. */
    public void setResolveCollectorCapForTests(int cap) {
        resolveCollectorCap = cap;
    }

    /**
     * Feature 480: the two ranking signals' strengths, PER-INSTANCE for the same reason as
     * {@link #resolveCollectorCap} (feature 357). Production uses the shipped constants; only tests move them.
     */
    private volatile double leadBoost = IssueQuerySignals.LEAD_BOOST;
    private volatile double literalFraction = IssueQuerySignals.LITERAL_FRACTION;

    /** Test-only (feature 480). Never call this on a serving instance. */
    void setIssueSignalsForTests(double leadBoost, double literalFraction) {
        this.leadBoost = leadBoost;
        this.literalFraction = literalFraction;
    }

    public synchronized ResolveSymbolCandidateHits resolveSymbolCandidates(
            String simpleName,
            String qualifiedNameOrNull,
            String kindHintOrNull,
            String containingTypeFqnOrNull) {
        if (simpleName == null || simpleName.isBlank() || !indexPresent()) {
            return ResolveSymbolCandidateHits.empty();
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            BooleanQuery.Builder builder = new BooleanQuery.Builder();
            BooleanQuery.Builder nameShould = new BooleanQuery.Builder();
            nameShould.add(new TermQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED,
                    LuceneIndexSchema.normalize(simpleName))), BooleanClause.Occur.SHOULD);
            if (qualifiedNameOrNull != null && !qualifiedNameOrNull.isBlank()) {
                nameShould.add(new TermQuery(new Term(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED,
                        LuceneIndexSchema.normalize(qualifiedNameOrNull))), BooleanClause.Occur.SHOULD);
            }
            nameShould.setMinimumNumberShouldMatch(1);
            builder.add(nameShould.build(), BooleanClause.Occur.MUST);
            if (kindHintOrNull != null && !kindHintOrNull.isBlank()) {
                builder.add(new TermQuery(new Term(LuceneIndexSchema.KIND, kindHintOrNull)),
                        BooleanClause.Occur.MUST);
            }
            if (containingTypeFqnOrNull != null && !containingTypeFqnOrNull.isBlank()) {
                builder.add(new TermQuery(new Term(LuceneIndexSchema.attrField("containingType"),
                        containingTypeFqnOrNull)), BooleanClause.Occur.MUST);
            }
            Query query = builder.build();
            int collectorCap = resolveCollectorCap;
            TopDocs docs = searcher.search(query, collectorCap);
            boolean luceneCollectorTruncated = docs.totalHits.value() > docs.scoreDocs.length;
            List<ResolveCandidate> hits = new ArrayList<>();
            for (ScoreDoc scoreDoc : docs.scoreDocs) {
                Document document = searcher.storedFields().document(scoreDoc.doc);
                hits.add(toResolveCandidate(document, simpleName, qualifiedNameOrNull));
            }
            return new ResolveSymbolCandidateHits(hits, luceneCollectorTruncated);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to execute resolve symbol candidates", ex);
        }
    }

    /**
     * Feature 317 (FR-006) — bounded fuzzy lookup over the same simple-name field an exact resolve
     * queries ({@link LuceneIndexSchema#NAME_NORMALIZED}).
     *
     * <p><b>Scope of that claim, narrowed after the final review.</b> This reads the name field only;
     * the exact-resolve path additionally applies the {@code TypeBranch}/{@code MemberBranch}
     * post-filters and the {@code containingType} narrowing. So a near-miss is drawn from the same
     * field, NOT guaranteed to survive those filters — this read ignores a {@code Type#member} query's
     * type part entirely (feature 521's {@code resolveSymbolMemberNearMisses} orders by it instead). An earlier version of this comment claimed a
     * suggestion "can never name a symbol the caller could not then resolve", which is stronger than
     * the code guarantees.
     *
     * <p><b>The metric is Damerau-Levenshtein with transpositions, maxEdits = 2</b> — what
     * {@link FuzzyQuery} accepts against — and NOT the plain Levenshtein used by the CLI's
     * {@code Suggestions}. The two disagree on transpositions ({@code OrderSevrice → OrderService}
     * is 1 here, 2 there), which is why {@link NearMissCandidate#distance()} is recomputed with a
     * matching implementation below rather than derived from the Lucene score: the score is a
     * similarity, not an edit distance, and publishing it as one would be wrong.
     *
     * <p>Case-insensitivity is free: the field is written through
     * {@link LuceneIndexSchema#normalize} (trim + lowercase), and the query term is normalized the
     * same way.
     *
     * <p>Bounded three ways: {@link FuzzyQuery}'s default {@code maxExpansions} caps how many TERMS
     * the automaton expands to (the tightest of the three, and the one an earlier comment here
     * failed to mention), {@link #NEAR_MISS_COLLECTOR_CAP} caps materialized hits, and
     * {@code returnCap} caps the returned list.
     * Never throws on an absent index; a blank name or a non-positive cap scans nothing.
     *
     * @param simpleName     the name that failed to resolve
     * @param kindHintOrNull a kind to narrow by; callers pass it ONLY after {@link #kindPresent}
     *                       confirms it, mirroring the exact-resolve path
     * @param returnCap      maximum candidates to return
     * @since 317
     */
    public synchronized List<NearMissCandidate> resolveSymbolNearMisses(
            String simpleName, String kindHintOrNull, int returnCap) {
        if (simpleName == null || simpleName.isBlank() || returnCap <= 0 || !indexPresent()) {
            return List.of();
        }
        String normalized = LuceneIndexSchema.normalize(simpleName);
        try {
            IndexSearcher searcher = acquireSearcher();
            BooleanQuery.Builder builder = new BooleanQuery.Builder();
            builder.add(new FuzzyQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED, normalized),
                    NEAR_MISS_MAX_EDITS), BooleanClause.Occur.MUST);
            if (kindHintOrNull != null && !kindHintOrNull.isBlank()) {
                builder.add(new TermQuery(new Term(LuceneIndexSchema.KIND, kindHintOrNull)),
                        BooleanClause.Occur.MUST);
            }
            // Collect more than returnCap before ordering: Lucene ranks by similarity score, and the
            // contract orders by (distance, name, id). Taking the top `returnCap` by SCORE could
            // drop a closer candidate the ordering would have placed first.
            TopDocs docs = searcher.search(builder.build(), NEAR_MISS_COLLECTOR_CAP);
            Map<String, NearMissCandidate> byId = new LinkedHashMap<>();
            for (ScoreDoc scoreDoc : docs.scoreDocs) {
                Document document = searcher.storedFields().document(scoreDoc.doc);
                String name = document.get(LuceneIndexSchema.NAME);
                String id = document.get(LuceneIndexSchema.ID);
                if (name == null || id == null) {
                    continue;
                }
                String nameNormalized = document.get(LuceneIndexSchema.NAME_NORMALIZED);
                int distance = damerauLevenshtein(normalized,
                        nameNormalized == null ? LuceneIndexSchema.normalize(name) : nameNormalized);
                if (distance > NEAR_MISS_MAX_EDITS) {
                    continue;
                }
                byId.putIfAbsent(id, new NearMissCandidate(name, distance, id));
            }
            return byId.values().stream()
                    .sorted(NEAR_MISS_ORDER)
                    .limit(returnCap)
                    .toList();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to execute resolve symbol near-miss lookup", ex);
        }
    }

    /**
     * Feature 520 (FR-002, FR-003): near-misses for a dotted type name. With a null or blank
     * {@code dottedQualifiedNameOrNull} this is exactly {@link #resolveSymbolNearMisses(String, String, int)}.
     *
     * <p>Otherwise two reads are merged by artifact id, under the same kind narrowing:
     * <ul>
     *   <li>317's fuzzy read, unchanged: distance 0 to 2, the first {@link #NEAR_MISS_COLLECTOR_CAP} hits;</li>
     *   <li>an exact read of the normalized simple name, up to the exact resolve's own collector ceiling, so a
     *       same-name artifact cannot be lost to the fuzzy read's collection when more than 200 share the name. That
     *       read already ran on this term for this request; if it was cut, its
     *       {@code resolve.candidate_scan_truncated} diagnostic is already on the reply.</li>
     * </ul>
     * Rows are ordered by distance, then by the trailing and then leading segments their stored qualified name shares
     * with the written one ({@link QualifiedNameOverlap}), then by 317's name and id. The row shape is unchanged.
     *
     * @param dottedQualifiedNameOrNull the dotted TYPE interpretation's written name, or null for any other request
     * @since 520
     */
    public synchronized List<NearMissCandidate> resolveSymbolNearMisses(
            String simpleName, String kindHintOrNull, int returnCap, String dottedQualifiedNameOrNull) {
        if (dottedQualifiedNameOrNull == null || dottedQualifiedNameOrNull.isBlank()) {
            return resolveSymbolNearMisses(simpleName, kindHintOrNull, returnCap);
        }
        return overlapNearMisses(simpleName, kindHintOrNull, returnCap, dottedQualifiedNameOrNull,
                OverlapKey.QUALIFIED_NAME);
    }

    /**
     * Feature 521 (FR-001, FR-002): near-misses for a member name written with an owner ({@code Type#member},
     * {@code pkg.Type#member}, {@code pkg.Type.member}). With a null or blank {@code writtenOwnerOrNull} this is
     * exactly {@link #resolveSymbolNearMisses(String, String, int)}.
     *
     * <p>Otherwise it reads as {@link #resolveSymbolNearMisses(String, String, int, String)} does (317's fuzzy read
     * merged with the exact same-name read, under the same kind narrowing), but the overlap counts compare each row's
     * owner ({@link QualifiedNameOverlap#owner(String)}) with the written owner, not its whole qualified name: rows
     * are ordered by distance, then shared trailing and then leading owner segments, then 317's name and id. The row
     * shape is unchanged.
     *
     * <p>Unlike 520's case, the exact read is not always one the request already made: when the written owner is an
     * indexed type, the exact resolve was narrowed by {@code containingType}, so this un-narrowed same-name read is
     * new work, bounded by the exact read's ceiling (final diff gate; measured at 1.12x mean on present-owner misses).
     *
     * @param writtenOwnerOrNull the MEMBER interpretation's type part as written, or null for any other request
     * @since 521
     */
    public synchronized List<NearMissCandidate> resolveSymbolMemberNearMisses(
            String simpleName, String kindHintOrNull, int returnCap, String writtenOwnerOrNull) {
        if (writtenOwnerOrNull == null || writtenOwnerOrNull.isBlank()) {
            return resolveSymbolNearMisses(simpleName, kindHintOrNull, returnCap);
        }
        return overlapNearMisses(simpleName, kindHintOrNull, returnCap, writtenOwnerOrNull, OverlapKey.OWNER);
    }

    /** Features 520 and 521: the merged fuzzy and exact reads, ordered by the overlap of {@code key} with {@code written}. */
    private List<NearMissCandidate> overlapNearMisses(
            String simpleName, String kindHintOrNull, int returnCap, String written, OverlapKey key) {
        if (simpleName == null || simpleName.isBlank() || returnCap <= 0 || !indexPresent()) {
            return List.of();
        }
        String normalized = LuceneIndexSchema.normalize(simpleName);
        try {
            IndexSearcher searcher = acquireSearcher();
            Map<String, DottedNearMiss> byId = new LinkedHashMap<>();
            collectDottedNearMisses(searcher, new FuzzyQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED, normalized),
                    NEAR_MISS_MAX_EDITS), kindHintOrNull, NEAR_MISS_COLLECTOR_CAP, normalized, written, key, byId);
            collectDottedNearMisses(searcher, new TermQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED, normalized)),
                    kindHintOrNull, resolveCollectorCap, normalized, written, key, byId);
            return byId.values().stream()
                    .sorted(DOTTED_NEAR_MISS_ORDER)
                    .limit(returnCap)
                    .map(DottedNearMiss::candidate)
                    .toList();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to execute resolve symbol near-miss lookup", ex);
        }
    }

    /** Which part of a row's stored qualified name the overlap counts compare with the written name. */
    private enum OverlapKey {
        /** Feature 520: the whole stored qualified name, against a written dotted type name. */
        QUALIFIED_NAME,
        /** Feature 521: the stored name's owner, against the owner a member name was written under. */
        OWNER;

        String of(String stored) {
            return this == OWNER ? QualifiedNameOverlap.owner(stored) : stored;
        }
    }

    private static void collectDottedNearMisses(IndexSearcher searcher, Query nameQuery, String kindHintOrNull,
            int collectorCap, String normalized, String written, OverlapKey key, Map<String, DottedNearMiss> byId)
            throws IOException {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        builder.add(nameQuery, BooleanClause.Occur.MUST);
        if (kindHintOrNull != null && !kindHintOrNull.isBlank()) {
            builder.add(new TermQuery(new Term(LuceneIndexSchema.KIND, kindHintOrNull)), BooleanClause.Occur.MUST);
        }
        TopDocs docs = searcher.search(builder.build(), collectorCap);
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            String name = document.get(LuceneIndexSchema.NAME);
            String id = document.get(LuceneIndexSchema.ID);
            if (name == null || id == null || byId.containsKey(id)) {
                continue;
            }
            String nameNormalized = document.get(LuceneIndexSchema.NAME_NORMALIZED);
            int distance = damerauLevenshtein(normalized,
                    nameNormalized == null ? LuceneIndexSchema.normalize(name) : nameNormalized);
            if (distance > NEAR_MISS_MAX_EDITS) {
                continue;
            }
            String compared = key.of(document.get(LuceneIndexSchema.QUALIFIED_NAME));
            byId.put(id, new DottedNearMiss(new NearMissCandidate(name, distance, id),
                    QualifiedNameOverlap.sharedSuffix(compared, written),
                    QualifiedNameOverlap.sharedPrefix(compared, written)));
        }
    }

    /** Feature 520: a collected row with its overlap counts, computed once before sorting. */
    private record DottedNearMiss(NearMissCandidate candidate, int sharedSuffix, int sharedPrefix) {
    }

    /** Feature 317: the declared near-miss bound (Damerau edits). */
    static final int NEAR_MISS_MAX_EDITS = 2;

    /**
     * Feature 317: how many fuzzy hits are materialized before the (distance, name, id) ordering is
     * applied. Larger than any sane {@code returnCap} so that among the terms the automaton yields,
     * the ordering — not Lucene's similarity score — decides which candidates survive. Note this is
     * NOT the tightest bound: {@code FuzzyQuery}'s {@code maxExpansions} limits terms first. That
     * happens to be distance-ordered, so the outcome is unaffected, but this constant is not the
     * reason.
     */
    static final int NEAR_MISS_COLLECTOR_CAP = 200;

    /**
     * Feature 317: the total order behind {@code nearMisses}. Ascending distance, then name
     * (case-insensitive, {@code Locale.ROOT}), then artifact id. The id leg is what makes it total:
     * two artifacts can legitimately share a simple name, and without it the result would depend on
     * Lucene's doc order.
     */
    private static final Comparator<NearMissCandidate> NEAR_MISS_ORDER =
            Comparator.comparingInt(NearMissCandidate::distance)
                    .thenComparing(candidate -> candidate.name().toLowerCase(java.util.Locale.ROOT))
                    .thenComparing(NearMissCandidate::artifactId);

    /**
     * Feature 520 (FR-002): distance, then shared tail, then shared head (both descending), then 317's order.
     * Declared after {@link #NEAR_MISS_ORDER}, which it reuses, so static initialisation sees that order built.
     */
    private static final Comparator<DottedNearMiss> DOTTED_NEAR_MISS_ORDER =
            Comparator.<DottedNearMiss>comparingInt(row -> row.candidate().distance())
                    .thenComparing(Comparator.comparingInt(DottedNearMiss::sharedSuffix).reversed())
                    .thenComparing(Comparator.comparingInt(DottedNearMiss::sharedPrefix).reversed())
                    .thenComparing(DottedNearMiss::candidate, NEAR_MISS_ORDER);

    /**
     * Optimal string alignment distance (Damerau-Levenshtein restricted to adjacent transpositions)
     * — the metric {@link FuzzyQuery} accepts against, so the published
     * {@link NearMissCandidate#distance()} agrees with membership in the result set.
     *
     * <p>Deliberately NOT the plain Levenshtein in {@code retrieval-cli}'s {@code Suggestions}: that
     * one is package-private in a module which depends on this one (so it is unreachable), and its
     * metric differs on transpositions. Feature 317's spec states the divergence rather than letting
     * two "edit distance" implementations quietly disagree.
     */
    static int damerauLevenshtein(String a, String b) {
        // Feature 496 (plan D5): the body moved verbatim to the shared core-api function.
        return io.effective.retrieval.core.api.text.EditDistance.osa(a, b);
    }

    /** Feature 515 (FR-005): distinct stored names walked when building the piece map. */
    public static final int TOKEN_INDEX_MAX_NAMES = 2_000_000;
    /** Feature 515 (FR-005): qualifying names carried into the document fetch. */
    public static final int TOKEN_NEAR_MISS_NAME_CAP = 1_000;
    /** Feature 515 (FR-005): documents collected by the fetch. */
    public static final int TOKEN_NEAR_MISS_COLLECTOR_CAP = 1_000;

    // Feature 515: per-instance and test-only, as feature 357 requires of every cap seam.
    private volatile int tokenIndexMaxNames = TOKEN_INDEX_MAX_NAMES;
    private volatile int tokenNearMissNameCap = TOKEN_NEAR_MISS_NAME_CAP;
    private volatile int tokenNearMissCollectorCap = TOKEN_NEAR_MISS_COLLECTOR_CAP;
    private TokenNearMissIndex tokenIndex;
    private int tokenNearMissReads;
    private int tokenIndexBuilds;

    /** Test-only (feature 515). Never call this on a serving instance. */
    public synchronized void setTokenNearMissCapsForTests(int maxNames, int nameCap, int collectorCap) {
        tokenIndexMaxNames = maxNames;
        tokenNearMissNameCap = nameCap;
        tokenNearMissCollectorCap = collectorCap;
        tokenIndex = null;
    }

    /** Test-only (feature 515, FR-008): how many token near-miss reads this instance was asked for. */
    public synchronized int tokenNearMissReadsForTests() {
        return tokenNearMissReads;
    }

    /** Test-only (feature 515): whether a piece map is held (released when the reader is invalidated). */
    synchronized boolean tokenIndexHeldForTests() {
        return tokenIndex != null;
    }

    /** Test-only (feature 515): how many times the piece map was built. */
    synchronized int tokenIndexBuildsForTests() {
        return tokenIndexBuilds;
    }

    /**
     * Feature 515 (FR-002..FR-005) — indexed names whose identifier pieces all occur in {@code simpleName},
     * for {@code resolve_symbol}'s {@code tokenNearMisses}. The candidate names come from a piece map built
     * once per served reader ({@link TokenNearMissIndex}); a reader change rebuilds it. Never throws on an
     * absent index; a blank name or a non-positive cap scans nothing.
     *
     * @param kindHintOrNull a kind to narrow by; callers pass it ONLY after {@link #kindPresent} confirms it
     * @since 515
     */
    public synchronized TokenNearMissHits resolveSymbolTokenNearMisses(
            String simpleName, String kindHintOrNull, int returnCap) {
        tokenNearMissReads++;
        if (simpleName == null || simpleName.isBlank() || returnCap <= 0 || !indexPresent()) {
            return TokenNearMissHits.EMPTY;
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            if (tokenIndex == null || tokenIndex.searcher() != searcher) {
                tokenIndex = TokenNearMissIndex.build(searcher, tokenIndexMaxNames);
                tokenIndexBuilds++;
            }
            return tokenIndex.read(simpleName, kindHintOrNull, returnCap, tokenNearMissNameCap,
                    tokenNearMissCollectorCap);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to execute resolve symbol token near-miss lookup", ex);
        }
    }

    private ResolveCandidate toResolveCandidate(Document document, String simpleName, String qualifiedNameOrNull) {
        String storedQn = document.get(LuceneIndexSchema.QUALIFIED_NAME);
        String storedName = document.get(LuceneIndexSchema.NAME);
        ResolveMatchStrength strength = ResolveMatchStrength.SIMPLE_NAME;
        String qnNorm = document.get(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED);
        if (qualifiedNameOrNull != null && !qualifiedNameOrNull.isBlank()
                && qnNorm != null && !qnNorm.isBlank()
                && LuceneIndexSchema.normalize(qualifiedNameOrNull).equals(qnNorm)) {
            strength = ResolveMatchStrength.QUALIFIED_NAME;
        } else if ((qualifiedNameOrNull == null || qualifiedNameOrNull.isBlank())
                && storedName != null && simpleName != null
                && LuceneIndexSchema.normalize(simpleName).equals(document.get(LuceneIndexSchema.NAME_NORMALIZED))) {
            strength = ResolveMatchStrength.SIMPLE_NAME;
        }
        Map<String, List<String>> attrValues = new LinkedHashMap<>();
        for (org.apache.lucene.index.IndexableField field : document.getFields()) {
            String fieldName = field.name();
            if (LuceneIndexSchema.isAttrField(fieldName) && field.stringValue() != null) {
                String key = fieldName.substring(LuceneIndexSchema.ATTR_PREFIX.length());
                attrValues.computeIfAbsent(key, unused -> new ArrayList<>()).add(field.stringValue());
            }
        }
        return new ResolveCandidate(
                document.get(LuceneIndexSchema.ID),
                storedName,
                storedQn,
                document.get(LuceneIndexSchema.KIND),
                document.get(LuceneIndexSchema.SOURCE_LOCATION),
                readLocation(document),
                confidence(document.get(LuceneIndexSchema.CONFIDENCE)),
                attrValues,
                strength);
    }

    /** Read only the live commit. Never opens a reader or recovers a temporary directory. */
    public static Optional<String> liveCommitGeneration(Path workspace) {
        Path directory = artifactIndexDirectory(workspace);
        if (!Files.isDirectory(directory)) {
            return Optional.empty();
        }
        try (var fs = FSDirectory.open(directory.toRealPath(), org.apache.lucene.store.NoLockFactory.INSTANCE)) {
            return Optional.ofNullable(SegmentInfos.readLatestCommit(fs).getUserData()
                    .get(LuceneIndexSchema.COMMIT_GENERATION_ID));
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    /** Checks the committed file inventory without opening a search reader or mapping segment data. */
    public static Optional<String> bundleCommitGeneration(Path workspace) {
        Path directory = artifactIndexDirectory(workspace);
        if (!Files.isDirectory(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        try (var fs = FSDirectory.open(directory, org.apache.lucene.store.NoLockFactory.INSTANCE)) {
            SegmentInfos commit = SegmentInfos.readLatestCommit(fs);
            for (String file : commit.files(true)) {
                if (!Files.isRegularFile(directory.resolve(file), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    return Optional.empty();
                }
            }
            return Optional.ofNullable(commit.getUserData().get(LuceneIndexSchema.COMMIT_GENERATION_ID));
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    /**
     * Feature 196 (Q2, FR-002(c)): reader-free — reads the ON-DISK latest commit's user data via
     * {@link SegmentInfos#readLatestCommit}, so this can NEVER be satisfied by a cached reader's
     * stale view (the {@code RetrievalService.loadStoredIndex} idempotency guard compares manifest
     * generation against disk truth by construction). Byte-identical output to the previous
     * reader-based read (same commit user-data map, same blank filter) at ~0.1 ms instead of a
     * ~0.8 ms reader open. The empty/missing-index case stays {@link Optional#empty()} via the
     * {@code hasIndex()} guard; a RACED-empty directory (index removed between the guard and the
     * commit read) maps to {@link Optional#empty()} too — never an unmapped throw (plan-critique
     * I-2); any other {@link IOException} keeps today's {@link IllegalStateException} contract.
     */
    public synchronized Optional<String> currentGenerationId() {
        if (!hasIndex()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(SegmentInfos.readLatestCommit(directory).getUserData()
                            .get(LuceneIndexSchema.COMMIT_GENERATION_ID))
                    .filter(value -> !value.isBlank());
        } catch (IndexNotFoundException ex) {
            return Optional.empty();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to read Lucene artifact index generation", ex);
        }
    }

    /**
     * Feature 196 (L1, Q4): serve reads from the cached reader/searcher, revalidated per call
     * against the ON-DISK latest commit's UNIQUE id ({@link SegmentInfos#getId()} — collision-proof
     * across independent rewrites of the same path, unlike the version counter that
     * {@code openIfChanged}/{@code isCurrent()} compare). Callers hold the monitor (all read methods
     * are {@code synchronized}) and have already passed the {@code hasIndex()} guard.
     *
     * <p>FR-017 (Q3) refresh-failure contract: if the revalidation read throws, the cached state is
     * discarded immediately (a reader whose currency cannot be verified is never retained) and the
     * call falls back to ONE fresh per-call open — cached on success, today's exception contract on
     * failure; the next call retries from a {@code null} cache (non-poisoning).
     */
    private IndexSearcher acquireSearcher() throws IOException {
        byte[] onDiskCommitId;
        try {
            onDiskCommitId = SegmentInfos.readLatestCommit(directory).getId();
        } catch (IOException ex) {
            invalidateCachedReader();
            return openAndCacheReader();
        }
        CachedReaderState state = cachedReader;
        if (state != null && state.owner() == directory && Arrays.equals(state.commitId(), onDiskCommitId)) {
            return state.searcher();
        }
        invalidateCachedReader();
        return openAndCacheReader();
    }

    /**
     * Feature 196 (Q4): one fresh open, pinning the commit id from the OPENED reader's own
     * {@link SegmentInfos} (not a second disk read — removes the read-then-open TOCTOU).
     * {@link DirectoryReader#open(Directory)} always returns a {@link StandardDirectoryReader}.
     */
    private IndexSearcher openAndCacheReader() throws IOException {
        DirectoryReader reader = DirectoryReader.open(directory);
        byte[] commitId = ((StandardDirectoryReader) reader).getSegmentInfos().getId();
        cachedReader = new CachedReaderState(directory, reader, new IndexSearcher(reader), commitId);
        return cachedReader.searcher();
    }

    /**
     * Feature 196 (FR-003): the ONLY cache destructor — nulls the field BEFORE closing so the
     * superseded reader is closed exactly once by construction; a close failure is swallowed and
     * must not corrupt serving from the replacement.
     */
    private void invalidateCachedReader() {
        CachedReaderState state = cachedReader;
        cachedReader = null;
        // Feature 515 (plan gate r1): the token map pins the superseded searcher; release it with the reader.
        tokenIndex = null;
        if (state != null) {
            try {
                state.reader().close();
            } catch (IOException ignored) {
                // FR-003: best-effort close; the replacement reader serves regardless.
            }
        }
    }

    /**
     * Feature 196 (D10): package-private leak/close observability TEST seam — lets tests assert
     * reader-instance stability across no-change reads and {@code getRefCount()==0} on superseded
     * readers. No production behavior rides on it.
     */
    synchronized DirectoryReader peekCachedReader() {
        return cachedReader == null ? null : cachedReader.reader();
    }

    /**
     * Feature 196: package-private TEST seam for injecting failure-wrapping directories
     * (FR-017/FR-003 simulations). Delegates to the production {@link #replaceDirectory} swap path.
     */
    synchronized void replaceDirectoryForTest(Directory replacement) {
        replaceDirectory(replacement);
    }

    private void index(List<Artifact> newArtifacts, String generationId, IndexWriterConfig.OpenMode openMode) {
        try (IndexWriter writer = writer(openMode)) {
            for (Artifact artifact : newArtifacts == null ? List.<Artifact>of() : newArtifacts) {
                // Feature 157 (D6/RISK-2): the update term keys on the case-EXACT ID, NOT ID_NORMALIZED.
                // normalize()=trim().toLowerCase is non-injective, so two artifact ids differing only in
                // case would clobber each other at index time when both survive dedup. Keying on the
                // case-exact ID removes that latent full-rebuild collision and is the same injective term
                // the incremental deleteById/updateById path uses (FR-018).
                writer.updateDocument(new Term(LuceneIndexSchema.ID, artifact.id()),
                        ArtifactSearchDocument.fromArtifact(artifact, generationId,
                                structuralAttributeProjection, diagnosticSink));
            }
            writer.setLiveCommitData(LuceneIndexSchema.commitMetadata(tokenizationMode(), generationId).entrySet());
            writer.commit();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to index Lucene artifact documents", ex);
        } finally {
            // Feature 196 (Q1, FR-002(a)): write-side invalidation hook — the in-place commit (or
            // even a failed partial write) supersedes any cached reader; the read-side commit-id
            // check is the independent belt.
            invalidateCachedReader();
        }
    }

    /**
     * Feature 157 (D6/FR-018): removes exactly the document(s) for {@code id} from the IN-MEMORY
     * served {@code directory}, keyed on the case-EXACT {@link LuceneIndexSchema#ID} term (NOT
     * {@code ID_NORMALIZED}, which is non-injective and would over-delete a case-variant sibling).
     * Primarily a unit-test entry point for the injectivity guard (T-3); the incremental persistent
     * path is {@link #applyIncremental}. No-op when the id is blank or no index exists.
     */
    public synchronized void deleteById(String id) {
        if (id == null || id.isBlank() || !hasIndex()) {
            return;
        }
        Optional<String> generationId = currentGenerationId();
        try (IndexWriter writer = writer(IndexWriterConfig.OpenMode.CREATE_OR_APPEND)) {
            writer.deleteDocuments(new Term(LuceneIndexSchema.ID, id));
            writer.setLiveCommitData(LuceneIndexSchema.commitMetadata(tokenizationMode(), generationId.orElse(null)).entrySet());
            writer.commit();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to delete Lucene artifact by ID", ex);
        } finally {
            // Feature 196 (Q1, FR-002(a)): write-side invalidation hook.
            invalidateCachedReader();
        }
    }

    /**
     * Feature 157 (D6/FR-006/FR-019, T016): the NEW incremental Lucene path (NOT a reuse of
     * {@link #index(List)}). Opens the PERSISTENT on-disk {@code FSDirectory} at {@code workspace}
     * with {@code CREATE_OR_APPEND}, interleaves eviction + update against the case-EXACT
     * {@link LuceneIndexSchema#ID} term, commits a NEW-generation live commit, and repoints the
     * served {@code directory} at the committed {@code FSDirectory} so the next read observes the
     * change. (Feature 196: reads are served from a cached reader revalidated per call against the
     * on-disk commit id — see {@link #acquireSearcher()}; the {@code replaceDirectory} repoint
     * below invalidates the cache before the prior directory closes, FR-002(b)/D3.)
     *
     * <ul>
     *   <li>{@code evictedIds} — ids that the changed files NO LONGER produce: each is
     *       {@code deleteDocuments(Term(ID, id))} (FR-018 injective).</li>
     *   <li>{@code changedOrAdded} — the full post-dedup artifact set whose documents must reflect
     *       the new content: each is {@code updateDocument(Term(ID, id), fromArtifact(...))}, which
     *       re-runs document construction so 092's un-stored weighted fields auto re-derive.</li>
     * </ul>
     *
     * <p>Feature 165 (FR-001/FR-012): {@code changedOrAdded} is now the CHANGED WRITE-SET (the final
     * artifacts whose content fingerprint is new or differs from the prior committed fingerprint), NOT
     * the full post-dedup union — the unchanged majority is left in place from the prior generation
     * (keeping its prior per-doc {@code GENERATION_ID} = provenance). Each re-written document IS stamped
     * with the run {@code generationId}; the COMMIT generation advances every run (the freshness/drift
     * pointer is unchanged). The method RETURNS the deterministically-ordered (sorted) set of ids it
     * {@code updateDocument}'d, so a test/diagnostic can assert the exact written set ({@code updateDocument}
     * reports no count). Passing the full union (the conservative FR-007 fallback) remains correct —
     * update-by-id is idempotent — and yields a written set equal to the union's ids.
     */
    public synchronized java.util.Set<String> applyIncremental(Path workspace, List<String> evictedIds,
            List<Artifact> changedOrAdded, String generationId) {
        Path indexDirectory = artifactIndexDirectory(workspace);
        java.util.Set<String> writtenIds = new java.util.TreeSet<>();
        try {
            Files.createDirectories(indexDirectory);
            FSDirectory persistent = FSDirectory.open(indexDirectory);
            try (IndexWriter writer = writer(persistent, IndexWriterConfig.OpenMode.CREATE_OR_APPEND)) {
                for (String evictedId : evictedIds == null ? List.<String>of() : evictedIds) {
                    if (evictedId != null && !evictedId.isBlank()) {
                        writer.deleteDocuments(new Term(LuceneIndexSchema.ID, evictedId));
                    }
                }
                for (Artifact artifact : changedOrAdded == null ? List.<Artifact>of() : changedOrAdded) {
                    writer.updateDocument(new Term(LuceneIndexSchema.ID, artifact.id()),
                            ArtifactSearchDocument.fromArtifact(artifact, generationId,
                                    structuralAttributeProjection, diagnosticSink));
                    writtenIds.add(artifact.id());
                }
                writer.setLiveCommitData(LuceneIndexSchema.commitMetadata(tokenizationMode(), generationId).entrySet());
                writer.commit();
            }
            // Repoint the served directory at the committed persistent FSDirectory (RISK-4). The next
            // per-query DirectoryReader.open observes the commit; replaceDirectory closes the prior
            // (in-memory or stale) directory.
            replaceDirectory(persistent);
        } catch (IOException ex) {
            throw LuceneArtifactSearchException.save(workspace, ex);
        }
        return writtenIds;
    }

    public synchronized List<RankedResult> search(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls
    ) {
        RetrievalControls effective = controls == null ? RetrievalControls.defaults() : controls;
        return searchCandidates(query, kindFilter, moduleFilter, effective).stream()
                .limit(effective.maxResults())
                .toList();
    }

    /**
     * Feature 272 (Increment 2) — execute a validated {@link StructuralPredicate} as a boolean match
     * over the {@code attr.<key>}/{@code kind} fields and return the matching artifacts (UNRANKED; the
     * service orders + ranks + paginates). Lucene types are confined here: core-runtime passes the
     * core-api predicate + the registered-kind universe; this method compiles via the package-private
     * {@link StructuralQueryCompiler} (the SAME normative {@code attrField}/kind-universe rule the
     * indexer + validator use) and reads each hit's stored {@code attr.*} values for the
     * {@code matchedAttributes} disclosure. {@code maxHits} bounds the collected set (the service then
     * applies its own {@code maxResults}/{@code maxResponseSize}); an empty/missing index yields an
     * empty list (honest empty — freshness is reported by the service).
     */
    public synchronized List<StructuralHit> structuralSearch(StructuralPredicate predicate,
            Set<String> registeredKinds, int maxHits) {
        if (predicate == null || !hasIndex() || maxHits <= 0) {
            return List.of();
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            Query query = StructuralQueryCompiler.compile(predicate, registeredKinds);
            TopDocs docs = searcher.search(query, maxHits);
            List<StructuralHit> hits = new ArrayList<>();
            for (ScoreDoc scoreDoc : docs.scoreDocs) {
                Document document = searcher.storedFields().document(scoreDoc.doc);
                hits.add(toStructuralHit(document));
            }
            return hits;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to execute structural search", ex);
        }
    }

    private StructuralHit toStructuralHit(Document document) {
        String sourceLocation = document.get(LuceneIndexSchema.SOURCE_LOCATION);
        Map<String, List<String>> attrValues = new LinkedHashMap<>();
        for (org.apache.lucene.index.IndexableField field : document.getFields()) {
            String fieldName = field.name();
            if (LuceneIndexSchema.isAttrField(fieldName) && field.stringValue() != null) {
                String key = fieldName.substring(LuceneIndexSchema.ATTR_PREFIX.length());
                attrValues.computeIfAbsent(key, unused -> new ArrayList<>()).add(field.stringValue());
            }
        }
        return new StructuralHit(
                document.get(LuceneIndexSchema.ID),
                document.get(LuceneIndexSchema.NAME),
                document.get(LuceneIndexSchema.QUALIFIED_NAME),
                document.get(LuceneIndexSchema.KIND),
                sourceLocation,
                readLocation(document),
                confidence(document.get(LuceneIndexSchema.CONFIDENCE)),
                attrValues);
    }

    /**
     * Feature 385: the candidate list together with the query-shape bounds that were applied while
     * building it.
     *
     * <p>{@code synchronized} on the same monitor as {@link #searchCandidates}, and Java monitors are
     * reentrant, so the results and their bounds are read as one unit. The alternative — a public
     * "bounds of the last search" getter — is two lock acquisitions with a gap, and under concurrent
     * callers the second one can return somebody else's bounds.
     */
    public synchronized BoundedCandidates searchCandidatesWithBounds(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls
    ) {
        List<RankedResult> results = searchCandidates(query, kindFilter, moduleFilter, controls);
        return new BoundedCandidates(results, List.copyOf(queryBounds), lastBm25Tail);
    }

    /**
     * Feature 385: a candidate list and the bounds that shaped the query which produced it. Feature 508 adds the
     * BM25-tail outcome ({@code null} when the lane was not reached).
     */
    public record BoundedCandidates(List<RankedResult> results, List<QueryBound> bounds, Bm25TailOutcome bm25Tail) {
        public BoundedCandidates {
            results = List.copyOf(results == null ? List.of() : results);
            bounds = List.copyOf(bounds == null ? List.of() : bounds);
        }

        public BoundedCandidates(List<RankedResult> results, List<QueryBound> bounds) {
            this(results, bounds, null);
        }
    }

    public synchronized List<RankedResult> searchCandidates(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls
    ) {
        // Feature 385: the accumulator belongs to THIS call. Cleared on every entry, including the
        // early returns below, so a caller that reads bounds after an empty-query search cannot be
        // handed the previous query's.
        queryBounds.clear();
        lastBm25Tail = null;
        if (query == null || query.isBlank()) {
            return List.of();
        }
        if (!hasIndex()) {
            return List.of();
        }
        RetrievalControls effective = controls == null ? RetrievalControls.defaults() : controls;
        // Feature 091a (I2): collapse the legacy positional kindFilter INTO the structured QueryFilters so
        // there is a SINGLE kind-filter path. A one-element merged kindFilter set reproduces the old
        // single-value behavior exactly; the positional moduleFilter is retained as a sibling argument.
        QueryFilters filters = mergeKindFilter(kindFilter, effective.queryFilters());
        String normalizedQuery = LuceneIndexSchema.normalize(query);
        Set<String> kindSet = filters.kindFilter();
        if (isLegacyDatabaseTableId(query) && (kindSet.isEmpty() || kindSet.contains("db.table"))) {
            List<Artifact> legacyMatches = findByLegacyId(query, effective.maxResults() + 1).stream()
                    .filter(artifact -> moduleFilter == null || moduleFilter.equals(artifact.module()))
                    // Feature 091b (D-1): apply the user-level pathFilter to the resolved artifact's
                    // :L-stripped sourceLocation. findByLegacyId itself uses EMPTY pathFilter (D-1)
                    // but the results must still honor the caller's pathFilter (OR-over-globs, C2).
                    .filter(artifact -> filters.pathFilter().isEmpty()
                            || legacyPathFilterMatches(filters.pathFilter(), artifact.sourceLocation()))
                    .toList();
            if (legacyMatches.size() == 1) {
                Artifact artifact = legacyMatches.getFirst();
                return List.of(new RankedResult(artifact.id(), artifact.id(), artifact.name(),
                        artifact.qualifiedName(), MatchPhase.EXACT, 1, 1.0, List.of("legacyId"),
                        artifact.sourceLocation(), artifact.sourceLocation() != null && !artifact.sourceLocation().isBlank(),
                        "Legacy database table ID resolved to canonical qualified table ID",
                        io.effective.retrieval.core.api.model.ResponseConfidenceCalculator.confidenceFromEvidence(
                                artifact.evidence())));
            }
            return List.of();
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            SearchSettings settings = currentSettings();
            double derankingFactor = settings.testDerankingFactor();
            // Feature 066: the query domain core is computed from the ORIGINAL-case query (camelCase
            // intact), not the lowercased-concatenated normalizedQuery.
            List<String> queryDomainCore = AffixStripper.domainCore(query,
                    settings.affixPrefixes(), settings.affixSuffixes());
            List<SearchPhaseResult> candidates = new ArrayList<>();
            candidates.addAll(exactMatches(searcher, normalizedQuery, filters, moduleFilter, derankingFactor));
            candidates.addAll(probeMatches(searcher, normalizedQuery, filters, moduleFilter, derankingFactor,
                    queryDomainCore, settings.affixPrefixes(), settings.affixSuffixes()));
            // Feature 144: deterministic structured-content matches. Added HERE (after probe, before the
            // multiToken short-circuit below) so CONTENT rows survive the early `return rank(...)`.
            candidates.addAll(contentMatches(searcher, normalizedQuery, filters, moduleFilter, derankingFactor));
            List<String> queryTokens = whitespaceTokens(normalizedQuery);
            // Feature 508 (FR-003): the not-applied ladder, first true wins. Overwritten below when the tail ran.
            if (effective.bm25Tail()) {
                lastBm25Tail = Bm25TailOutcome.notApplied(queryTokens.size() < 2
                        ? SearchDiagnosticCodes.BM25_TAIL_REASON_SINGLE_TOKEN
                        : SearchDiagnosticCodes.BM25_TAIL_REASON_PROBE_NOT_ELIGIBLE);
            }
            if (queryTokens.size() >= 2) {
                // 052 FR-002: derive case-aware splits from the original (pre-normalize)
                // query so a camelCase leading token like "containerSearch" yields the
                // constituent wildcard terms [container, search] in addition to the
                // already-lowercase leading token.
                List<String> leadingTokenSplits = caseAwareLeadingSplits(query);
                List<SearchPhaseResult> multiToken = multiTokenProbe(searcher, queryTokens, leadingTokenSplits,
                        filters, moduleFilter, derankingFactor);
                // A score-ineligible probe must not suppress the lexical fallback.
                if (multiToken.stream()
                        .anyMatch(candidate -> candidate.normalizedScore() >= effective.minScore())) {
                    candidates.addAll(multiToken);
                    if (effective.bm25Tail()) {
                        // Feature 508 (FR-002): the same bounded BM25 lane as below, added before ranking.
                        // Phase-first order puts every tail row after every EXACT/PROBE/CONTENT row, and
                        // dedup keeps the probe route, so no probe row moves and no score is blended.
                        candidates.addAll(bm25Matches(searcher, query, filters, moduleFilter,
                                effective.bm25MaxCandidates(), derankingFactor, settings.fieldWeights(),
                                effective.minScore()));
                        int appended = (int) dedupeEligible(candidates, effective).stream()
                                .filter(candidate -> candidate.phase() == MatchPhase.BM25).count();
                        lastBm25Tail = appended > 0 ? Bm25TailOutcome.applied(appended)
                                : Bm25TailOutcome.notApplied(SearchDiagnosticCodes.BM25_TAIL_REASON_NO_NEW_ROW);
                    }
                    return rank(candidates, effective);
                }
            }
            candidates.addAll(bm25Matches(searcher, query, filters, moduleFilter, effective.bm25MaxCandidates(),
                    derankingFactor, settings.fieldWeights(), effective.minScore()));
            return rank(candidates, effective);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to search Lucene artifact index", ex);
        }
    }

    public synchronized List<Artifact> findByLegacyId(String legacyId, int maxResults) {
        if (legacyId == null || legacyId.isBlank() || !hasIndex() || maxResults <= 0) {
            return List.of();
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            Query query = withFilters(new TermQuery(new Term(LuceneIndexSchema.LEGACY_ID_NORMALIZED,
                    LuceneIndexSchema.normalize(legacyId))),
                    // D-1: the internal db.table lookup uses an EMPTY pathFilter; the user-level
                    // pathFilter check happens at the service layer (RetrievalService), not here.
                    new QueryFilters(Set.of("db.table"), Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()), null);
            TopDocs docs = searcher.search(query, maxResults);
            List<Artifact> matches = new ArrayList<>();
            for (ScoreDoc scoreDoc : docs.scoreDocs) {
                Document document = searcher.storedFields().document(scoreDoc.doc);
                matches.add(ArtifactSearchDocument.toArtifact(document));
            }
            matches.sort(Comparator.comparing(Artifact::id));
            return matches;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to search Lucene artifact index by legacy ID", ex);
        }
    }

    public synchronized void save(Path workspace) {
        Path indexDirectory = artifactIndexDirectory(workspace);
        Path tempDirectory = indexDirectory.resolveSibling(indexDirectory.getFileName() + ".tmp."
                + ProcessHandle.current().pid() + "-" + System.nanoTime());
        try {
            Files.createDirectories(indexDirectory.getParent());
            List<Document> documents = storedDocuments();
            Optional<String> generationId = currentGenerationId();
            // Feature 157 (D7/FR-007): write the fresh CREATE index to a SIBLING temp directory, then
            // atomic-swap it into place — NEVER clear the live directory before the replacement is durable
            // (mirroring GraphSnapshotStore). This closes the prior clear-then-rewrite crash window: an
            // interrupted save leaves the previously persisted index intact (SC-003).
            Files.createDirectories(tempDirectory);
            try (Directory target = FSDirectory.open(tempDirectory);
                    IndexWriter writer = writer(target, IndexWriterConfig.OpenMode.CREATE)) {
                for (Document document : documents) {
                    writer.addDocument(ArtifactSearchDocument.fromStoredFields(document));
                }
                writer.setLiveCommitData(LuceneIndexSchema.commitMetadata(tokenizationMode(), generationId.orElse(null)).entrySet());
                writer.commit();
            }
            atomicSwapDirectory(tempDirectory, indexDirectory);
            tempDirectory = null;
            // Feature 196 (Q1, FR-002(d)): the full-rebuild save() seam. The swap rewrote the
            // ON-DISK files under the live FSDirectory WITHOUT a replaceDirectory call — a cached
            // reader refreshed at the index() commit could keep the unlinked pre-save segment files
            // alive (the OS holds the FDs) and silently serve pre-save bytes. Drop it; the next read
            // reopens against the fresh CREATE commit (whose unique commit id differs anyway —
            // the read-side check is the independent belt).
            invalidateCachedReader();
        } catch (IOException ex) {
            throw LuceneArtifactSearchException.save(workspace, ex);
        } finally {
            if (tempDirectory != null) {
                try {
                    clearDirectory(tempDirectory);
                    Files.deleteIfExists(tempDirectory);
                } catch (IOException ignored) {
                    // Best-effort cleanup of the abandoned temp index.
                }
            }
        }
    }

    /**
     * Feature 270: the full-rebuild persist path. Builds the artifact index DIRECTLY into the on-disk
     * temp {@link FSDirectory} from the live {@code artifacts} (a single {@code fromArtifact} analysis
     * pass), then atomic-swaps it into place and repoints the served {@code directory} at the committed
     * on-disk index — WITHOUT first building the whole index in the in-memory {@link ByteBuffersDirectory}
     * and WITHOUT the {@link #save(Path)}-time {@link #storedDocuments()} re-materialization + second
     * analysis pass. Index-time peak heap is therefore bounded by the {@link IndexWriter} RAM buffer
     * (the shared {@link #writer(Directory, IndexWriterConfig.OpenMode)} default, identical to the legacy
     * persist writer) instead of scaling with corpus size.
     *
     * <p>Replaces {@code index(artifacts)} + {@code save(workspace)} for the full-rebuild branch of
     * {@code IndexingCoordinator.doIndex}. It deliberately REUSES the exact seams the incremental path
     * ({@link #applyIncremental}) and {@link #save(Path)} already use, differing only in {@code CREATE}
     * mode + atomic swap:
     * <ul>
     *   <li>{@code fromArtifact} construction — the SAME path {@code index()} builds the served index
     *       with and {@code applyIncremental} persists with, so {@code fromArtifact} is the single
     *       source of truth for the persisted index (no in-memory/on-disk divergence);</li>
     *   <li>{@code setLiveCommitData} generation metadata (FR-006);</li>
     *   <li>{@link #atomicSwapDirectory} (157 crash-safety — the live index is untouched until the new
     *       index is fully durable; an interrupted rebuild leaves the prior index intact, temp cleaned);</li>
     *   <li>{@link #replaceDirectory} (196 reader invalidation + repoint to the on-disk {@code FSDirectory}
     *       — the SAME end-state {@code applyIncremental} leaves, so a subsequent incremental run is
     *       unaffected, FR-008).</li>
     * </ul>
     *
     * <p>{@code synchronized} like its siblings: served reads during a rebuild are mutually excluded and
     * the served {@code directory} is repointed only AFTER the swap, so a reader can never observe the
     * in-progress temp build (FR-012).
     */
    public synchronized void indexFullRebuildToWorkspace(Path workspace, List<Artifact> artifacts,
            String generationId) {
        Path indexDirectory = artifactIndexDirectory(workspace);
        Path tempDirectory = indexDirectory.resolveSibling(indexDirectory.getFileName() + ".tmp."
                + ProcessHandle.current().pid() + "-" + System.nanoTime());
        try {
            Files.createDirectories(indexDirectory.getParent());
            Files.createDirectories(tempDirectory);
            try (Directory target = FSDirectory.open(tempDirectory);
                    IndexWriter writer = writer(target, IndexWriterConfig.OpenMode.CREATE)) {
                for (Artifact artifact : artifacts == null ? List.<Artifact>of() : artifacts) {
                    // Feature 270: build straight from the live artifact (ONE analysis pass) — no
                    // in-memory whole-index copy, no storedDocuments() re-materialization, no re-analysis.
                    writer.addDocument(ArtifactSearchDocument.fromArtifact(artifact, generationId,
                            structuralAttributeProjection, diagnosticSink));
                }
                writer.setLiveCommitData(LuceneIndexSchema.commitMetadata(tokenizationMode(), generationId).entrySet());
                writer.commit();
            }
            // Feature 270 (T9 test seam): the temp index is now committed but NOT yet promoted; the served
            // directory still serves the prior committed index here (FR-012). No-op in production.
            fullRebuildPreSwapHook.run();
            atomicSwapDirectory(tempDirectory, indexDirectory);
            tempDirectory = null;
            // Repoint the served directory at the committed on-disk FSDirectory (== applyIncremental's
            // end-state); replaceDirectory invalidates the cached reader and closes the prior directory.
            replaceDirectory(FSDirectory.open(indexDirectory));
        } catch (IOException ex) {
            throw LuceneArtifactSearchException.save(workspace, ex);
        } finally {
            if (tempDirectory != null) {
                try {
                    clearDirectory(tempDirectory);
                    Files.deleteIfExists(tempDirectory);
                } catch (IOException ignored) {
                    // Best-effort cleanup of the abandoned temp index (mirrors save()).
                }
            }
        }
    }

    // Feature 270 (test seams): install a pre-swap hook (T9 FR-012 white-box check) and inspect the
    // storedDocuments() call count (T3 FR-002 no-re-materialization). Package-visible; production-inert.
    synchronized void setFullRebuildPreSwapHookForTest(Runnable hook) {
        this.fullRebuildPreSwapHook = hook == null ? () -> { } : hook;
    }

    synchronized int storedDocumentsCallsForTest() {
        return storedDocumentsCalls;
    }

    /** Feature 314 T019: stored documents materialized by the multi-token probe since the last reset. */
    synchronized int probeDocumentsMaterializedForTest() {
        return probeDocumentsMaterialized;
    }

    /** Feature 314 T019: reset the probe-materialization counter between measured requests. */
    synchronized void resetProbeDocumentsMaterializedForTest() {
        probeDocumentsMaterialized = 0;
    }

    /** Feature 497 FR-006: stored documents materialized by the identifier probe since the last reset. */
    synchronized int identifierProbeDocumentsMaterializedForTest() {
        return identifierProbeDocumentsMaterialized;
    }

    /** Feature 497 FR-006: reset the identifier-probe materialization counter. */
    synchronized void resetIdentifierProbeDocumentsMaterializedForTest() {
        identifierProbeDocumentsMaterialized = 0;
    }

    /** True iff the served directory is the on-disk {@link FSDirectory} (e.g. MMap), not the in-memory
     * {@link ByteBuffersDirectory} — feature 270 T8/T9 (FR-007/FR-008 served end-state). */
    synchronized boolean servedDirectoryIsFileSystemBackedForTest() {
        return directory instanceof FSDirectory;
    }

    /**
     * Feature 157 (D7): atomically replaces the live index directory with the freshly-written temp
     * directory. Tries {@code ATOMIC_MOVE} of the whole directory; if the target already exists (a
     * prior index) or the filesystem cannot atomically move a non-empty directory, falls back to
     * "move the old aside, move the new in, delete the old" — the only NON-atomic window is the brief
     * gap between the two moves, and even then the old index is recoverable until the final delete, so
     * an interrupted swap never leaves NO index. The new index is always fully durable before any
     * delete of the old one.
     */
    private static void atomicSwapDirectory(Path tempDirectory, Path liveDirectory) throws IOException {
        if (!Files.exists(liveDirectory)) {
            try {
                Files.move(tempDirectory, liveDirectory, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempDirectory, liveDirectory);
                return;
            }
        }
        Path retired = liveDirectory.resolveSibling(liveDirectory.getFileName() + ".retired."
                + ProcessHandle.current().pid() + "-" + System.nanoTime());
        Files.move(liveDirectory, retired);
        try {
            Files.move(tempDirectory, liveDirectory);
        } catch (IOException ex) {
            // Restore the prior index so a failed swap never leaves the project index-less.
            try {
                Files.move(retired, liveDirectory);
            } catch (IOException restoreFailure) {
                ex.addSuppressed(restoreFailure);
            }
            throw ex;
        }
        clearDirectory(retired);
        Files.deleteIfExists(retired);
    }

    /**
     * Feature 157 (SC-003): recovers from an interrupted {@link #atomicSwapDirectory}. The live index
     * directory is absent; look for a sibling left by a crashed swap and adopt it by renaming it back to
     * {@code liveDirectory}:
     * <ul>
     *   <li>a {@code <name>.retired.*} sibling = the prior known-good index (crash AFTER move(live→retired),
     *       BEFORE move(temp→live)) — PREFERRED;</li>
     *   <li>else a {@code <name>.tmp.*} sibling that holds a committed index (crash after commit, before the
     *       first move) — the freshly-written replacement.</li>
     * </ul>
     * Returns {@code true} iff a sibling was adopted (the live dir now exists). Best-effort and quiet: a
     * recovery failure simply leaves the live dir absent so the caller falls back to an empty in-memory
     * index, exactly as before. When multiple candidate siblings exist (rare overlapping crashes), the
     * lexicographically-greatest name (the most recent pid-nanoTime suffix) wins for determinism.
     */
    private static boolean recoverInterruptedSwap(Path liveDirectory) {
        Path parent = liveDirectory.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            return false;
        }
        String base = liveDirectory.getFileName().toString();
        Path retired = bestSibling(parent, base + ".retired.");
        Path candidate = retired != null ? retired : bestSibling(parent, base + ".tmp.");
        if (candidate == null) {
            return false;
        }
        try (Directory probe = FSDirectory.open(candidate)) {
            if (!DirectoryReader.indexExists(probe)) {
                return false; // a partial/empty sibling is not a recoverable index.
            }
        } catch (IOException ex) {
            return false;
        }
        try {
            Files.move(candidate, liveDirectory);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    /** The lexicographically-greatest sibling under {@code parent} whose name starts with {@code prefix}. */
    private static Path bestSibling(Path parent, String prefix) {
        try (var entries = Files.list(parent)) {
            return entries
                    .filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith(prefix))
                    .max(Comparator.comparing(p -> p.getFileName().toString()))
                    .orElse(null);
        } catch (IOException ex) {
            return null;
        }
    }

    private static void clearDirectory(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            List<Path> entries = paths.sorted(Comparator.reverseOrder()).toList();
            for (Path entry : entries) {
                if (!entry.equals(directory)) {
                    Files.deleteIfExists(entry);
                }
            }
        }
    }

    public synchronized void load(Path workspace) {
        load(workspace, true);
    }

    /** Bind the live index without adopting a staged or retired directory. */
    public synchronized void loadLive(Path workspace) {
        load(workspace, false);
    }

    private void load(Path workspace, boolean recoverStaging) {
        Path indexDirectory = artifactIndexDirectory(workspace);
        if (!Files.exists(indexDirectory)) {
            // Feature 157 (SC-003): an interrupted atomicSwapDirectory can leave the live dir absent with
            // the prior index stranded at a sibling `artifacts.retired.*` (crash AFTER move(live→retired),
            // BEFORE move(temp→live)) or a fully-committed-but-unswapped `artifacts.tmp.*` (crash before the
            // first move). Sweep for such a sibling and adopt it (rename back) so an interrupted swap
            // recovers the prior index instead of silently emptying — mirroring GraphSnapshotStore.
            if (recoverStaging && recoverInterruptedSwap(indexDirectory)) {
                // Fall through to the normal open path below now that the live dir is restored.
            } else {
                replaceDirectory(new ByteBuffersDirectory());
                return;
            }
        }
        Directory loaded = null;
        try {
            loaded = FSDirectory.open(indexDirectory);
            if (!DirectoryReader.indexExists(loaded)) {
                loaded.close();
                loaded = null;
                replaceDirectory(new ByteBuffersDirectory());
                return;
            }
            LuceneIndexSchema.validateSupported(loaded, workspace, tokenizationMode());
            replaceDirectory(loaded);
            this.loadedWorkspace = workspace;
            loaded = null;
        } catch (IOException ex) {
            closeQuietly(loaded);
            throw LuceneArtifactSearchException.load(workspace, ex);
        } catch (RuntimeException ex) {
            closeQuietly(loaded);
            throw ex;
        }
    }

    /**
     * Feature 383 (FR-004): give back the open index — the cached reader and the {@link Directory} —
     * so an evicted project stops costing file descriptors and mapped address space.
     *
     * <p><b>Why the bound-project cache needs this at all.</b> Dropping a
     * {@code RetrievalService} reference is enough for its heap (artifact list, parsed graph
     * snapshot): those become unreachable and the collector takes them. It is not enough here. A
     * loaded index holds an {@code FSDirectory}, and on Lucene 10 an {@code MMapDirectory} maps its
     * segments through a shared {@code Arena} that is released on an explicit close and is NOT
     * reclaimed when the owner merely becomes unreachable. Without this method, bounding the cache
     * would swap a measured heap exhaustion for a quieter descriptor and address-space leak.
     *
     * <p><b>Released, not poisoned.</b> This installs a fresh empty {@link ByteBuffersDirectory}
     * rather than leaving a closed one behind, so the instance stays valid and simply answers
     * nothing. Callers of the facade look a service up and then use it outside any lock, so one can
     * still hold a reference across an eviction; empty results are a far better outcome for that
     * caller than an {@code AlreadyClosedException} surfacing on an unrelated call.
     *
     * <p>The whole body is {@link #replaceDirectory} because that method already encodes the exact
     * ordering a release needs, and encodes it once: the cached reader closes FIRST and the
     * superseded directory second, so no read path can observe a reader over a closed directory.
     * Reusing it also makes {@code close()} idempotent for free — a second call swaps one empty
     * in-memory directory for another.
     */
    public synchronized void close() {
        replaceDirectory(new ByteBuffersDirectory());
        this.loadedWorkspace = null;
    }

    private void replaceDirectory(Directory replacement) {
        // Feature 196 (D3, FR-002(b)/FR-003): the cached READER closes FIRST, the superseded
        // directory second — no read path can observe a reader over a closed directory (all reads
        // and this swap share the monitor), and no AlreadyClosedException escapes to a caller.
        invalidateCachedReader();
        Directory previous = directory;
        directory = replacement;
        if (previous != replacement) {
            closeQuietly(previous);
        }
    }

    /** Feature 351: best-effort release of a superseded analyzer. See {@link #applyTokenizationMode}. */
    private static void closeQuietly(Analyzer target) {
        if (target == null) {
            return;
        }
        try {
            target.close();
        } catch (RuntimeException ignored) {
            // The replacement is already installed and serving; releasing the old one is housekeeping.
        }
    }

    private void closeQuietly(Directory target) {
        if (target == null) {
            return;
        }
        try {
            target.close();
        } catch (IOException ignored) {
            // Best effort cleanup; the original load/search failure is more useful to callers.
        }
    }

    private List<SearchPhaseResult> exactMatches(
            IndexSearcher searcher,
            String normalizedQuery,
            QueryFilters filters,
            String moduleFilter,
            double derankingFactor
    ) throws IOException {
        Query query = withFilters(new TermQuery(new Term(LuceneIndexSchema.ID_NORMALIZED, normalizedQuery)),
                filters, moduleFilter);
        TopDocs docs = searcher.search(query, 1);
        List<SearchPhaseResult> matches = new ArrayList<>();
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            matches.add(result(document, MatchPhase.EXACT, 1.0, List.of("id"), "Exact artifact ID match",
                    derankingFactor, List.of(normalizedQuery)));
        }
        return matches;
    }

    private List<SearchPhaseResult> probeMatches(
            IndexSearcher searcher,
            String normalizedQuery,
            QueryFilters filters,
            String moduleFilter,
            double derankingFactor,
            List<String> queryDomainCore,
            List<String> affixPrefixes,
            List<String> affixSuffixes
    ) throws IOException {
        List<SearchPhaseResult> exact = new ArrayList<>();
        List<SearchPhaseResult> partial = new ArrayList<>();
        // Feature 090: candidate generation is an INDEXED superset query instead of a
        // MatchAllDocsQuery full-scan. probeCandidateQuery returns a provable superset of every
        // document the per-doc predicate below can accept (exact 1.0 / affix domain-core 0.95 /
        // contains 0.85); the predicate is UNCHANGED, so the accepted set — and, after the
        // candidateOrder() re-sort, the output — is byte-identical to the old full-scan. Cost drops
        // from O(allDocs) to O(matchingDocs). The numDocs cap can never truncate (hits <= numDocs).
        // Feature 388: the units are computed ONCE (their construction-cap record with them) and the
        // query is assembled from a prefix, so a rewrite-time refusal beside the parent's filter
        // clauses re-caps the domain-core prefix without re-recording 385's bound.
        ProbeUnits units = probeUnits(normalizedQuery, queryDomainCore);
        BoundedSearch bounded = searchWithinCeiling(searcher, Math.max(1, searcher.getIndexReader().numDocs()),
                units.domainCore().size(), k -> withFilters(probeCandidateQuery(units, k), filters, moduleFilter),
                SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_FILTERED_CAPPED);
        if (bounded.docs() == null) {
            return exact;
        }
        TopDocs docs = bounded.docs();
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            identifierProbeDocumentsMaterialized++; // feature 497 FR-006 seam
            String name = document.get(LuceneIndexSchema.NAME_NORMALIZED);
            String qualifiedName = document.get(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED);
            boolean exactName = name.equals(normalizedQuery);
            boolean exactQualifiedName = qualifiedName.equals(normalizedQuery);
            if (exactName || exactQualifiedName) {
                exact.add(result(document, MatchPhase.PROBE, 1.0,
                        matchedFields(exactName, exactQualifiedName), "Deterministic identifier probe matched",
                        derankingFactor, List.of(normalizedQuery)));
            } else if (isDomainCoreMatch(queryDomainCore, document.get(LuceneIndexSchema.NAME),
                    affixPrefixes, affixSuffixes)) {
                // Feature 066: the query's affix-stripped domain core is a subset of the artifact
                // name's domain core. Promote above the 0.85 contains tier (below exact 1.0) so a
                // plain domain query (organization) surfaces a framework-affixed type
                // (IbatisOrganizationDao) as a strong match — even when contains() is false.
                partial.add(result(document, MatchPhase.PROBE, 0.95,
                        List.of("name"), "Affix-stripped domain-core probe match",
                        derankingFactor, List.copyOf(queryDomainCore)));
            } else if (!normalizedQuery.isBlank()
                    && (name.contains(normalizedQuery) || qualifiedName.contains(normalizedQuery))) {
                partial.add(result(document, MatchPhase.PROBE, 0.85,
                        matchedFields(name.contains(normalizedQuery), qualifiedName.contains(normalizedQuery)),
                        "Partial deterministic identifier probe matched", derankingFactor,
                        List.of(normalizedQuery)));
            }
        }
        exact.sort(candidateOrder());
        partial.sort(candidateOrder());
        exact.addAll(partial);
        return exact;
    }

    /**
     * Feature 388: the probe's clauses, computed once per search — the fixed exact/contains clauses
     * and the compiled domain-core wildcards — so {@link #probeCandidateQuery(ProbeUnits, int)} can assemble the query from any
     * prefix of the wildcards without recompiling them and without re-recording 385's cap.
     */
    record ProbeUnits(List<Query> fixed, List<Query> domainCore) {
    }

    /**
     * Feature 090: the INDEXED candidate-generation query for {@link #probeMatches}, assembled by
     * {@link #probeCandidateQuery(ProbeUnits, int)} from the units this method computes. Returns a Lucene query whose matched document set is a provable SUPERSET of every document the probe
     * predicate can accept into any of its three tiers, so applying the unchanged predicate over the
     * resulting candidates yields exactly the same accepted documents as the old full-scan, while
     * touching only matching documents instead of the whole index.
     *
     * <p>Composition (all {@code SHOULD}; wrapped by {@link #withFilters} by the caller so structured
     * filters apply identically to the full-scan path):
     * <ul>
     *   <li>{@code TermQuery(nameNormalized, nq)} and {@code TermQuery(qualifiedNameNormalized, nq)}
     *       — cover the EXACT (1.0) tier ({@code name.equals(nq) || qualifiedName.equals(nq)}).
     *   <li>{@code WildcardQuery(nameNormalized, *nq*)} and the qualified-name equivalent — cover the
     *       CONTAINS (0.85) tier ({@code name.contains(nq) || qualifiedName.contains(nq)}).
     *   <li>the CONJUNCTION of one {@code WildcardQuery(nameNormalized, *t*)} per domain-core token
     *       {@code t} (feature 497) — covers the affix domain-core (0.95) tier. That tier requires the
     *       name's domain core to contain EVERY query domain-core token; each is a constituent of the
     *       name, and every constituent is a substring of {@code nameNormalized} (constituents split on
     *       {@code [^A-Za-z0-9]+} and case boundaries, then lowercase with {@code Locale.ROOT}, as
     *       {@link LuceneIndexSchema#normalize} does). So an accepted name matches every wildcard, even
     *       when {@code nq} itself is not a substring of it (the contains-miss case), and a name
     *       matching only some of them is never a candidate. Any subset of the conjuncts (385's cap,
     *       an uncompilable token skipped, 388's prefix) is still a superset.
     * </ul>
     * Wildcard metacharacters are escaped via {@link #escapeWildcard} so {@code * ? \} match
     * literally (mirroring {@code String.contains}/{@code equals}) and never break query parsing.
     * The exact-term clauses are redundant with the {@code *nq*} wildcards for a non-empty {@code nq}
     * but are kept so the EXACT tier's coverage is explicit; they do not change the matched set.
     */

    ProbeUnits probeUnits(String normalizedQuery, List<String> queryDomainCore) {
        BooleanQuery.Builder fixedBuilder = new BooleanQuery.Builder();
        fixedBuilder.add(new TermQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED, normalizedQuery)),
                BooleanClause.Occur.SHOULD);
        fixedBuilder.add(new TermQuery(new Term(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED, normalizedQuery)),
                BooleanClause.Occur.SHOULD);
        int clauses = 2 + addContainsTierClauses(fixedBuilder, normalizedQuery);
        List<Query> fixed = new ArrayList<>();
        for (BooleanClause clause : fixedBuilder.build().clauses()) {
            fixed.add(clause.query());
        }
        List<String> domainCoreTerms = new ArrayList<>(new LinkedHashSet<>(queryDomainCore));
        domainCoreTerms.removeIf(token -> token == null || token.isEmpty());
        List<String> retained = QueryShapeBounds.isEnabled(
                        SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED)
                ? QueryShapeBounds.capped(domainCoreTerms,
                        QueryShapeBounds.remainingClauseBudget(clauses))
                : domainCoreTerms;
        int uncompilable = 0;
        List<Query> domainCore = new ArrayList<>();
        for (String token : retained) {
            Query wildcard = containsWildcardOrNull(LuceneIndexSchema.NAME_NORMALIZED, token,
                    SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED);
            if (wildcard == null) {
                // A single long token compiles into the same pathological automaton the whole query
                // does. Counted into this site's bound rather than a separate one: the unit is the
                // same (a domain-core token), and a caller cannot act differently on the two causes.
                uncompilable++;
                continue;
            }
            domainCore.add(wildcard);
        }
        // ONE record, from both causes. An earlier version recorded the budget cap first and then
        // deleted and re-recorded it when a token also failed to compile — correct only while this
        // method is called exactly once per search, an invariant nothing enforced. Counting both
        // causes before recording needs no such invariant.
        int dropped = (domainCoreTerms.size() - retained.size()) + uncompilable;
        if (dropped > 0) {
            recordBound(QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_DOMAIN_CORE_TOKENS_CAPPED,
                    retained.size() - uncompilable, dropped));
        }
        return new ProbeUnits(List.copyOf(fixed), List.copyOf(domainCore));
    }

    /**
     * The probe query over the fixed clauses and the first {@code k} domain-core wildcards. Keeps the
     * name 385's sabotage test asserts as the frame of a construction-time refusal.
     *
     * <p>Feature 497: the wildcards are ONE {@code SHOULD} clause, a conjunction ({@code FILTER}) of
     * all {@code k}, added only when {@code k >= 1}. The 0.95 tier accepts a name only when its domain
     * core contains every query domain-core token, so a name matching one wildcard and not another can
     * never be accepted; the per-token disjunction loaded every such name and threw it away (on CAMEL,
     * a long query's median was 87,957 loads and 0 acceptances). Any prefix of the conjuncts is still a
     * superset, which is what lets 385's cap and 388's rewrite-time prefix shorten the list. FILTER,
     * not MUST, because the probe assigns its own scores; the two match the same documents.
     *
     * <p>Nesting DOES move 388's refusal, by one unit. Rewrite inlines a flat disjunction beside the
     * parent's filter clauses, and that builder refused the old shape at ceiling + 1 clauses. It does not
     * inline this conjunction, so the refusal comes from the engine's leaf count, which admits
     * ceiling + 1 leaves: under {@code p} parent clauses the re-cap keeps {@code min(1020, 1021 - p)}
     * units, and one parent clause no longer refuses at all (497 FR-004 as amended).
     */
    static Query probeCandidateQuery(ProbeUnits units, int k) {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (Query fixed : units.fixed()) {
            builder.add(fixed, BooleanClause.Occur.SHOULD);
        }
        if (k > 0) {
            BooleanQuery.Builder all = new BooleanQuery.Builder();
            for (Query wildcard : units.domainCore().subList(0, k)) {
                all.add(wildcard, BooleanClause.Occur.FILTER);
            }
            builder.add(all.build(), BooleanClause.Occur.SHOULD);
        }
        return builder.build();
    }

    /**
     * Feature 385 (ROADMAP #278, FR-006): add the two CONTAINS-tier wildcard clauses, or skip both and
     * record why.
     *
     * <p>The bound is the engine's own refusal, caught at the frame where it was measured to occur —
     * {@code Operations.determinize}, reached from the {@link WildcardQuery} constructor, not from
     * rewrite and not from search. That is what makes this behaviour-preserving by construction: for
     * every query that succeeds today the catch block is unreachable, so no argument about
     * equivalence is required.
     *
     * <p><b>A length threshold was refused, and refuted.</b> Measured, the failure begins at 315
     * characters of one repeated character and at 6,167 characters of repeated prose — the trigger is
     * determinization EFFORT, not query size. Every character threshold is simultaneously too low for
     * one of those and too high for the other.
     *
     * <p>Both clauses are dropped together, never one of two: dropping only the name clause would
     * leave the qualified-name clause to throw on the same input.
     *
     * <p>Feature 090's superset property is preserved for every query on which this does not fire.
     * Where it does, the CONTAINS tier is reported as <b>skipped, not proven empty</b> — a match would
     * have required an artifact whose name is at least as long as the query, which is a condition the
     * response states rather than an emptiness it assumes.
     *
     * @return the number of clauses added: two normally, zero when the tier was skipped.
     */
    /**
     * Feature 385 (ROADMAP #278): build a {@code *term*} wildcard, or return {@code null} when the
     * search engine refuses to compile it.
     *
     * <p>Every wildcard built from the QUERY STRING goes through here. The failure census that scoped
     * this feature listed one whole-query automaton site, because that is the one that fired first;
     * running the shortest measured failure (315 identical characters) showed the per-token wildcards
     * reaching the same refusal the moment the nearer site stopped throwing.
     *
     * <p>Structured token filters compile through {@code identifierTokenClause}. Feature 409
     * refuses that whole request when a filter cannot compile, because skipping a filter changes
     * which artifacts are eligible.
     *
     * <p>The refusal is caught at the CONSTRUCTOR frame, where it was measured to occur
     * ({@code Operations.determinize} via {@code WildcardQuery.toAutomaton}), and a term that compiles
     * here was measured to search without a deferred failure — so catching here is sufficient, not
     * merely necessary.
     */
    private static Query containsWildcardOrNull(String field, String term, String reason) {
        if (!QueryShapeBounds.isEnabled(reason)) {
            // The sabotage escape, and it takes the CALLER'S reason rather than one fixed code. A
            // single shared escape would make every site throw whenever any one bound was disabled,
            // so no site could be falsified on its own — the shared constructor would swallow the
            // refusal for everybody, and deleting one site's skip would turn no test red.
            return new WildcardQuery(new Term(field, "*" + escapeWildcard(term) + "*"));
        }
        try {
            return new WildcardQuery(new Term(field, "*" + escapeWildcard(term) + "*"));
        } catch (TooComplexToDeterminizeException ex) {
            return null;
        }
    }

    private int addContainsTierClauses(BooleanQuery.Builder builder, String normalizedQuery) {
        if (!QueryShapeBounds.isEnabled(SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED)) {
            builder.add(new WildcardQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED,
                    "*" + escapeWildcard(normalizedQuery) + "*")), BooleanClause.Occur.SHOULD);
            builder.add(new WildcardQuery(new Term(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED,
                    "*" + escapeWildcard(normalizedQuery) + "*")), BooleanClause.Occur.SHOULD);
            return 2;
        }
        Query name = containsWildcardOrNull(LuceneIndexSchema.NAME_NORMALIZED, normalizedQuery,
                SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED);
        Query qualifiedName = containsWildcardOrNull(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED,
                normalizedQuery, SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED);
        if (name == null || qualifiedName == null) {
            // Both or neither. The two clauses compile the same term over different fields, so one
            // failing means the other would too; dropping only one would leave the survivor to throw
            // on the very input this bound exists for.
            recordBound(QueryBound.containsTierSkipped(normalizedQuery.length()));
            return 0;
        }
        builder.add(name, BooleanClause.Occur.SHOULD);
        builder.add(qualifiedName, BooleanClause.Occur.SHOULD);
        return 2;
    }

    /**
     * Feature 066: a strong domain match — the artifact NAME is genuinely AFFIXED (an edge prefix or
     * suffix was actually stripped, so its domain core differs from its full constituents) AND the
     * query's (non-empty) domain core is a subset of that artifact-name domain core. Requiring the
     * artifact to be affixed keeps the promotion additive: non-affixed names (whose interior tokens
     * merely happen to include the query token) keep their existing contains/BM25 tiers, so only the
     * affixed-implementation gap this feature targets is promoted. The artifact name is the
     * ORIGINAL-case stored field so CamelCase boundaries survive splitting.
     */
    private boolean isDomainCoreMatch(List<String> queryDomainCore, String artifactName,
            List<String> affixPrefixes, List<String> affixSuffixes) {
        if (queryDomainCore.isEmpty()) {
            return false;
        }
        List<String> constituents = CamelCaseTokenExpander.constituents(artifactName);
        List<String> core = AffixStripper.domainCore(artifactName, affixPrefixes, affixSuffixes);
        if (core.equals(constituents)) {
            // Not an affixed name (or the would-empty guard restored it) — leave existing tiers intact.
            return false;
        }
        return core.containsAll(queryDomainCore);
    }

    private List<SearchPhaseResult> multiTokenProbe(
            IndexSearcher searcher,
            List<String> queryTokens,
            List<String> leadingTokenSplits,
            QueryFilters filters,
            String moduleFilter,
            double derankingFactor
    ) throws IOException {
        String leadingToken = queryTokens.get(0);
        // 119: token[0] is the type/context token; the FINAL token is the member token scored on the
        // member ladder. Intermediate tokens remain a presence gate only (a FILTER clause since 314).
        String memberToken = queryTokens.get(queryTokens.size() - 1);
        Set<String> nonLeadingTokens = new LinkedHashSet<>(queryTokens.subList(1, queryTokens.size()));
        List<SearchPhaseResult> exact = new ArrayList<>();
        List<SearchPhaseResult> partial = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        List<String> queryMatchedTokens = new ArrayList<>(queryTokens);

        int skippedPresenceGates = 0;
        Query exactQuery = withNonLeadingTokenPresenceOrNull(withFilters(
                new TermQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED, leadingToken)),
                filters, moduleFilter), nonLeadingTokens,
                SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED);
        TopDocs exactDocs = exactQuery == null ? null
                : searchOrNull(searcher, exactQuery, Math.max(1, searcher.getIndexReader().numDocs()),
                        SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED);
        if (exactDocs == null) {
            // Skipped, not run ungated: the rows this branch emits claim every query token matched.
            skippedPresenceGates++;
            exactDocs = EMPTY_HITS;
        }
        for (ScoreDoc scoreDoc : exactDocs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            probeDocumentsMaterialized++; // feature 314 T019 seam
            // Feature 314: the non-leading-token presence predicate is now a FILTER clause on
            // `exactQuery`, so every document reaching here already satisfies it (see
            // withNonLeadingTokenPresence). The post-fetch re-check that used to live here was
            // unreachable after the pushdown, and an unreachable guard is not a safety net.
            if (seenIds.add(document.get(LuceneIndexSchema.ID))) {
                exact.add(result(document, MatchPhase.PROBE, 1.0,
                        List.of("nameNormalized", "searchableText"),
                        "Multi-token structural probe exact-name match", derankingFactor,
                        queryMatchedTokens));
            }
        }

        // 052: build the leading-token candidate set as {leadingToken} ∪ (constituent
        // splits of the leading token in its original case, computed upstream). Each
        // becomes an OR'd wildcard against nameNormalized. FR-002 OR semantics: any
        // one wildcard match promotes (subject to the non-leading-token presence check).
        List<String> leadingProbeTerms = new ArrayList<>();
        leadingProbeTerms.add(leadingToken);
        for (String split : leadingTokenSplits) {
            if (split.length() >= 2 && !split.equals(leadingToken) && !leadingProbeTerms.contains(split)) {
                leadingProbeTerms.add(split);
            }
        }
        int skippedProbeTerms = 0;
        for (String probeTerm : leadingProbeTerms) {
            // Feature 385: a probe term the engine cannot compile is skipped, not thrown on. A single
            // long leading token reaches the same refusal the whole-query contains tier does.
            Query probeWildcard = containsWildcardOrNull(LuceneIndexSchema.NAME_NORMALIZED, probeTerm,
                    SearchDiagnosticCodes.QUERY_BOUND_PROBE_TERMS_SKIPPED);
            if (probeWildcard == null) {
                skippedProbeTerms++;
                continue;
            }
            Query containsQuery = withNonLeadingTokenPresenceOrNull(withFilters(probeWildcard,
                    filters, moduleFilter), nonLeadingTokens,
                    SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED);
            TopDocs containsDocs = containsQuery == null ? null
                    : searchOrNull(searcher, containsQuery,
                            Math.max(1, searcher.getIndexReader().numDocs()),
                            SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED);
            if (containsDocs == null) {
                skippedPresenceGates++;
                continue;
            }
            for (ScoreDoc scoreDoc : containsDocs.scoreDocs) {
                Document document = searcher.storedFields().document(scoreDoc.doc);
                probeDocumentsMaterialized++; // feature 314 T019 seam
                String nameNormalized = document.get(LuceneIndexSchema.NAME_NORMALIZED);
                if (nameNormalized.equals(leadingToken)) {
                    continue;
                }
                if (seenIds.add(document.get(LuceneIndexSchema.ID))) {
                    List<String> matchedTokens = new ArrayList<>(queryMatchedTokens);
                    if (!probeTerm.equals(leadingToken) && !matchedTokens.contains(probeTerm)) {
                        matchedTokens.add(probeTerm);
                    }
                    // 119: field-aware banded ladder score (replaces the prior flat 0.9). The leading
                    // token is laddered against the candidate's simple type name and the member token
                    // against its name, so a real type match outranks an incidental split-name match.
                    MemberQueryRanker.MemberCandidate candidate = MemberQueryRanker.MemberCandidate.from(
                            document.get(LuceneIndexSchema.ID),
                            document.get(LuceneIndexSchema.ID_NORMALIZED),
                            nameNormalized,
                            document.get(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED),
                            document.get(LuceneIndexSchema.SOURCE_LOCATION));
                    MemberQueryRanker.MemberRankScore ladder = MemberQueryRanker.score(
                            new MemberQueryRanker.MemberQuery(leadingToken, memberToken), candidate);
                    partial.add(result(document, MatchPhase.PROBE, ladder.score(),
                            List.of("nameNormalized", "searchableText"),
                            ladder.explanation(), derankingFactor, matchedTokens));
                }
            }
        }

        // Feature 125: ADDITIVE cross-artifact containing-type join. The branches above require all
        // tokens to co-locate on ONE artifact (leading token == an artifact's own name AND every
        // non-leading token a WHOLE token in its searchableText). A "containing-type CONTEXT + member
        // token" query (e.g. "OrderServiceTest discontinue") inherently spans two artifacts — the type
        // and the method — so it matches none above. Here we admit MEMBER artifacts whose parsed simple
        // CONTAINING-TYPE matches the leading token AND whose own name matches the FINAL (member) token,
        // both on the SAME 119 ladder (no BM25 — this is recall/filter, not 092/BM25F). Intermediate
        // tokens (excluding the final member token) remain a presence gate on the member's text.
        if (skippedProbeTerms > 0) {
            recordBound(QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_PROBE_TERMS_SKIPPED,
                    leadingProbeTerms.size() - skippedProbeTerms, skippedProbeTerms));
        }
        if (skippedPresenceGates > 0) {
            recordBound(QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_PRESENCE_GATE_SKIPPED,
                    0, skippedPresenceGates));
        }
        Set<String> intermediateTokens =
                new LinkedHashSet<>(queryTokens.subList(1, queryTokens.size() - 1));
        containingTypeJoin(searcher, leadingToken, memberToken, intermediateTokens, filters,
                moduleFilter, derankingFactor, queryMatchedTokens, seenIds, partial);

        exact.sort(candidateOrder());
        partial.sort(candidateOrder());
        exact.addAll(partial);
        return exact;
    }

    /**
     * Feature 125: cross-artifact containing-type join. Fetches MEMBER-kind candidates whose
     * qualifiedName contains the leading token in ONE {@code numDocs}-capped wildcard pass (the
     * containing type is a substring of the qualifiedName), then ACCEPTS a candidate only when the 119
     * ladder lands BOTH operands in a real band against the parsed SIMPLE type / the member name:
     * {@code typeTier ∈ {EXACT,PREFIX,CONTAINS}} (NOT the substring/split fallbacks — those would
     * re-admit package-segment false positives) AND {@code memberTier ∈ {EXACT,PREFIX,CONTAINS}}, the
     * intermediate tokens are all present in the member's searchableText, and the id is not already
     * seen. Accepted candidates are appended to the SAME {@code partial} bucket (deterministically
     * re-sorted by the caller) with the SAME matchedFields as the 119 split-wildcard branch.
     */
    private void containingTypeJoin(
            IndexSearcher searcher,
            String leadingToken,
            String memberToken,
            Set<String> intermediateTokens,
            QueryFilters filters,
            String moduleFilter,
            double derankingFactor,
            List<String> queryMatchedTokens,
            Set<String> seenIds,
            List<SearchPhaseResult> partial
    ) throws IOException {
        if (leadingToken.isBlank() || memberToken.isBlank()) {
            return;
        }
        // Feature 385: this wildcard is a MUST clause, so an uncompilable leading token cannot be
        // handled by dropping the clause — that would widen the query from "must contain this" to
        // "anything", which is a correctness change and not a bound. The whole join is skipped
        // instead, and the skip is reported.
        // Keyed to the JOIN's own code, not the probe-term one. They were the same key while they
        // shared a code; after the split, a sabotage of `join_skipped` left this construction guarded
        // by a different bound and the join quietly did not throw — the escape and the report must
        // name the same bound or the sabotage tests the wrong one.
        Query leadingContains = containsWildcardOrNull(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED,
                leadingToken, SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED);
        if (leadingContains == null) {
            recordBound(QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED, 0, 1));
            return;
        }
        BooleanQuery.Builder memberKindOr = new BooleanQuery.Builder();
        for (String kind : MEMBER_KINDS) {
            memberKindOr.add(new TermQuery(new Term(LuceneIndexSchema.KIND, kind)),
                    BooleanClause.Occur.SHOULD);
        }
        BooleanQuery.Builder base = new BooleanQuery.Builder();
        base.add(leadingContains, BooleanClause.Occur.MUST);
        // Member-kind restriction as a FILTER: it INTERSECTS any caller-supplied kindFilter (a user
        // kind:java.class query yields no join results; kind:java.method ∩ members == java.method).
        base.add(memberKindOr.build(), BooleanClause.Occur.FILTER);
        Query joinQuery = withNonLeadingTokenPresenceOrNull(
                withFilters(base.build(), filters, moduleFilter), intermediateTokens,
                SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED);
        TopDocs docs = joinQuery == null ? null
                : searchOrNull(searcher, joinQuery, Math.max(1, searcher.getIndexReader().numDocs()),
                        SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED);
        if (docs == null) {
            // A distinct loss from a skipped probe TERM: a whole retrieval tier produced nothing, and
            // collapsing the two under one code would let a term count hide it.
            recordBound(QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_JOIN_SKIPPED, 0, 1));
            return;
        }
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            probeDocumentsMaterialized++; // feature 314 T019 seam
            String id = document.get(LuceneIndexSchema.ID);
            if (seenIds.contains(id)) {
                continue;
            }
            MemberQueryRanker.MemberCandidate candidate = MemberQueryRanker.MemberCandidate.from(
                    id,
                    document.get(LuceneIndexSchema.ID_NORMALIZED),
                    document.get(LuceneIndexSchema.NAME_NORMALIZED),
                    document.get(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED),
                    document.get(LuceneIndexSchema.SOURCE_LOCATION));
            MemberQueryRanker.MemberRankScore ladder = MemberQueryRanker.score(
                    new MemberQueryRanker.MemberQuery(leadingToken, memberToken), candidate);
            if (!isAcceptedJoinTier(ladder)) {
                continue;
            }
            if (seenIds.add(id)) {
                List<String> matchedTokens = new ArrayList<>(queryMatchedTokens);
                partial.add(result(document, MatchPhase.PROBE, ladder.score(),
                        List.of("nameNormalized", "searchableText"),
                        ladder.explanation(), derankingFactor, matchedTokens));
            }
        }
    }

    /**
     * Feature 125: the join admits a candidate only when the leading token matches its SIMPLE type
     * (EXACT/PREFIX/CONTAINS) AND the member token matches its name (EXACT/PREFIX/CONTAINS). The type
     * SUBSTRING_FALLBACK / SPLIT_ONLY tiers are rejected — they fire when the leading token is in a
     * package segment / only a split, the package-collision false positives the join must avoid.
     */
    private static boolean isAcceptedJoinTier(MemberQueryRanker.MemberRankScore ladder) {
        boolean typeOk = ladder.typeTier() == MemberQueryRanker.TypeTier.EXACT
                || ladder.typeTier() == MemberQueryRanker.TypeTier.PREFIX
                || ladder.typeTier() == MemberQueryRanker.TypeTier.CONTAINS;
        boolean memberOk = ladder.memberTier() == MemberQueryRanker.MemberTier.EXACT
                || ladder.memberTier() == MemberQueryRanker.MemberTier.PREFIX
                || ladder.memberTier() == MemberQueryRanker.MemberTier.CONTAINS;
        return typeOk && memberOk;
    }

    /** Feature 388: the content tier's disjunction over a prefix of its capped token list. */
    private static Query contentTokenQuery(List<String> tokens) {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        for (String token : tokens) {
            builder.add(new TermQuery(new Term(LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED, token)),
                    BooleanClause.Occur.SHOULD);
        }
        return builder.build();
    }

    /**
     * Feature 144: the deterministic structured-content match phase. Issues one whole-token
     * {@link TermQuery} per whitespace token of the normalized query against the multi-valued
     * {@code contentTokenNormalized} field (SHOULD/OR), wrapped by {@link #withFilters} so structured
     * filters apply identically. Each hit is a {@link MatchPhase#CONTENT} row, score 1.0, reusing the
     * artifact's stored confidence (never invented), with the matched content value(s) reported. Exact
     * whole-token equality only — a {@code TermQuery} on a keyword field cannot match a substring.
     */
    private List<SearchPhaseResult> contentMatches(
            IndexSearcher searcher,
            String normalizedQuery,
            QueryFilters filters,
            String moduleFilter,
            double derankingFactor
    ) throws IOException {
        Set<String> queryTokens = new LinkedHashSet<>(whitespaceTokens(normalizedQuery));
        if (queryTokens.isEmpty()) {
            return List.of();
        }
        // Feature 385: one clause per distinct token, so this builder reaches the ceiling at ~1,024
        // tokens. Latent on the integrated path -- the text-scoring fan-out's ceiling is three times
        // tighter and fires first -- but a ceiling that nothing reaches today is still a ceiling.
        List<String> allContentTokens = List.copyOf(queryTokens);
        List<String> contentTokens =
                QueryShapeBounds.isEnabled(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED)
                        ? QueryShapeBounds.capped(allContentTokens, QueryShapeBounds.clauseCeiling())
                        : allContentTokens;
        if (contentTokens != allContentTokens) {
            recordBound(QueryBound.capped(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED,
                    contentTokens.size(), allContentTokens.size() - contentTokens.size()));
        }
        // Feature 388: built from a prefix of the capped list, so a rewrite-time refusal beside the
        // parent's filter clauses re-caps this tier's own tokens and nothing else.
        BoundedSearch bounded = searchWithinCeiling(searcher, Math.max(1, searcher.getIndexReader().numDocs()),
                contentTokens.size(), k -> withFilters(contentTokenQuery(contentTokens.subList(0, k)),
                        filters, moduleFilter),
                SearchDiagnosticCodes.QUERY_BOUND_CONTENT_FILTERED_CAPPED);
        if (bounded.docs() == null) {
            return List.of();
        }
        TopDocs docs = bounded.docs();
        List<SearchPhaseResult> matches = new ArrayList<>();
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            Document document = searcher.storedFields().document(scoreDoc.doc);
            List<String> matchedValues = new ArrayList<>();
            for (String value : document.getValues(LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED)) {
                if (queryTokens.contains(value)) {
                    matchedValues.add(value);
                }
            }
            if (matchedValues.isEmpty()) {
                continue; // defensive: an exact TermQuery hit always has a matching value
            }
            matchedValues.sort(Comparator.naturalOrder());
            // Feature 146 (FR-003a, R4): defines-dominant classification of the matched value(s) against
            // the artifact's plugin-published DEFINING set (stored, same normalization). If ANY matched
            // value is in the defining set the result DEFINES the matched entity (matchedTable = the first
            // such value in natural order); otherwise it only REFERENCES it (matchedTable = first matched
            // value). matchedValues is non-empty (guard above). Generic: no plugin/kind knowledge here.
            Set<String> definingTokens = new HashSet<>(
                    List.of(document.getValues(LuceneIndexSchema.DEFINING_CONTENT_TOKEN_NORMALIZED)));
            ContentSourceStatus sourceStatus = contentSourceStatus(document.get(LuceneIndexSchema.CONTENT_SOURCE_STATUS));
            ContentMatchEvidence contentMatch = classifyContentMatch(matchedValues, definingTokens, sourceStatus);
            matches.add(result(document, MatchPhase.CONTENT, 1.0, List.of("contentToken"),
                    "Deterministic structured-content token match", derankingFactor,
                    List.copyOf(matchedValues)).withContentMatch(contentMatch));
        }
        matches.sort(candidateOrder());
        return matches;
    }

    /**
     * Feature 146 (R4): defines-dominant role classification. {@code matchedValues} is the natural-order
     * sorted set of matched content tokens; {@code definingTokens} is the artifact's stored defining set.
     * Returns DEFINES + the first matched value that is also defining, else REFERENCES + the first matched
     * value. Deterministic (sorted input + first-match). Never returns null (matchedValues is non-empty).
     */
    private static ContentMatchEvidence classifyContentMatch(
            List<String> matchedValues,
            Set<String> definingTokens,
            ContentSourceStatus sourceStatus
    ) {
        for (String value : matchedValues) {
            if (definingTokens.contains(value)) {
                return new ContentMatchEvidence(ContentMatchRole.DEFINES, value, sourceStatus);
            }
        }
        return new ContentMatchEvidence(ContentMatchRole.REFERENCES, matchedValues.get(0), sourceStatus);
    }

    /**
     * Feature 351 (FR-014, T040): the tokens the BM25 tier actually issues, and the ONE place the
     * tokenization mode decides anything about querying.
     *
     * <p>The two arms are mutually exclusive by construction rather than by discipline — there is no
     * branch that could reach both. Running the index-side chain AND the query-side expander together
     * would double-expand: the same identifier would contribute its parts twice, inflating
     * {@code matchedTokens} with a vocabulary only one of the two produced.
     *
     * <ul>
     *   <li><b>LEGACY</b> — {@code tokens(query)} (stock, under {@code searchableText}) unioned with
     *       {@link CamelCaseTokenExpander#expandQuery}, exactly as feature 052 shipped it. The union is
     *       what makes the mode byte-identical to the parent commit.</li>
     *   <li><b>IDENTIFIER_AWARE</b> — the query analyzed under {@code bodyText}, i.e. through the same
     *       chain that wrote the index. All three weighted fields share one chain, so one tokenization
     *       serves all three clauses. The expander is NOT consulted: its constituents are what the
     *       index now holds natively, and re-adding them is the double-expansion above.</li>
     * </ul>
     *
     * <p>Both arms drop tokens shorter than two characters (FR-007), which is the pre-351 rule: a
     * one-character constituent ({@code aValue} → {@code a}) matches nearly everything and carries no
     * signal.
     *
     * <p>Package-private so {@code Bm25ExpanderExclusivityTest} can assert the issued set directly.
     * A behavioural assertion cannot discriminate here: on seven of ten probed identifiers the
     * expander's output is a SUBSET of the chain's, so unioning it changes no term and no ranking.
     */
    /**
     * Feature 351 (FR-018): the public, mode-aware view of {@link #issuedBm25Tokens(String)} for the
     * agent-facing {@code search.query_expanded} hint.
     *
     * <p>This exists so the hint can report the tokens the search path ISSUED instead of re-deriving
     * them. Before 351 the hint called {@code CamelCaseTokenExpander.expandQuery} a second time, in a
     * different module, and published the result as {@code querySearched}. The two happened to agree
     * while there was only one derivation; under identifier-aware tokenization they would not, and the
     * response would name tokens no clause was built for.
     *
     * <p>Calling the production derivation is not "re-deriving": it is the same function the BM25
     * query is built from, under the same mode. A blank query, or one the analyzer reduces to nothing,
     * yields an empty list — the hint then has nothing to advertise, which is correct.
     */
    public synchronized List<String> issuedQueryTokens(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        if (currentTokenizationMode == TokenizationMode.LEGACY) {
            // FR-020 wins here, and the reason is worth stating because the alternative looks better.
            //
            // The legacy hint has ALWAYS published the expander's constituents in the expander's order,
            // while `matchedTokens` publishes the issued set in the ISSUED order — analyzer tokens
            // first, then the expander's additions. Both name the same SET; they have simply never
            // agreed on order. Routing the legacy hint through issuedBm25Tokens fixes that, and doing
            // so moved a committed search-envelope golden, which is FR-020's primary regression gate
            // catching a real change in a shipped payload.
            //
            // So legacy keeps its shipped order verbatim, and this IS a second derivation of the kind
            // FR-018 forbids. An earlier version of this comment claimed the two were "set-equal by
            // construction"; that was FALSE and the final review measured it. issuedBm25Tokens' legacy
            // arm adds the analyzer tokens WITHOUT this method's `length >= 2` filter, and
            // CamelCaseTokenExpander.constituents splits on [^A-Za-z0-9]+ and so yields nothing for
            // non-Latin text. Both make the hint a strict SUBSET, not an equal:
            //
            //     q="a b"      bm25=[a, b]               hint=[]
            //     q="日本語"    bm25=[日, 本, 語, 日本語]   hint=[日本語]
            //
            // The choice stands -- FR-020 forbids moving a shipped payload, and routing the legacy
            // hint through the issued set demonstrably moves a committed search-envelope golden -- but
            // it is an ACCEPTED DEVIATION from FR-018 for the legacy mode, recorded as such in the
            // spec's residuals, not a case where FR-018 is satisfied. identifier-aware mode, which has
            // no shipped payload to preserve, meets FR-018 exactly. The divergence disappears if the
            // default ever flips.
            List<String> expanded = new ArrayList<>();
            for (String token : CamelCaseTokenExpander.expandQuery(query)) {
                if (token.length() >= 2) {
                    expanded.add(token);
                }
            }
            return List.copyOf(expanded);
        }
        try {
            return List.copyOf(issuedBm25Tokens(query));
        } catch (IOException ex) {
            // Analyzing a string touches no file; an IOException here would be a Lucene-internal
            // failure, and a refinement HINT must never take down a search that otherwise succeeded.
            return List.of();
        }
    }

    /**
     * Feature 351 (FR-016): the tokenization mode of the index this instance is SERVING, as a plain
     * {@code String} for the search response envelope.
     *
     * <p>Read from the index STAMP, not from the profile. Those are the two values whose disagreement
     * {@code validateSupported} exists to catch, so reporting the profile would report the one that is
     * not in effect. On a served index they always agree — a disagreeing stamp is refused at open and
     * at re-configuration — which is exactly why reading the stamp is safe as well as correct.
     *
     * <p>With no committed index there is no stamp; the configured mode is reported instead, because
     * it is the mode a search WOULD run under and a null would be less informative than the truth.
     */
    public synchronized String servedTokenizationMode() {
        if (indexPresent()) {
            try {
                // SegmentInfos.readLatestCommit, NOT DirectoryReader.open. This runs on EVERY search
                // response, in BOTH modes, so it lands on legacy users too -- and opening a reader
                // here materializes per-segment structures purely to read four bytes of commit user
                // data, bypassing feature 196's cached reader that exists to eliminate exactly that
                // per-call open. currentGenerationId() a thousand lines above reads commit user data
                // this way for the same reason; this now matches it. Flagged by the final review as a
                // new, unmeasured per-search cost on a 935k-document index.
                String stamped = SegmentInfos.readLatestCommit(directory).getUserData()
                        .get(LuceneIndexSchema.COMMIT_TOKENIZATION_MODE);
                TokenizationMode mode = TokenizationMode.fromWireValueOrNull(stamped);
                if (mode != null) {
                    return mode.wireValue();
                }
            } catch (IOException ignored) {
                // An unreadable commit is already reported by the load path; a response FIELD must not
                // be the thing that fails a search that otherwise succeeded.
            }
        }
        return currentTokenizationMode.wireValue();
    }

    LinkedHashSet<String> issuedBm25Tokens(String query) throws IOException {
        LinkedHashSet<String> issued = new LinkedHashSet<>();
        if (currentTokenizationMode == TokenizationMode.IDENTIFIER_AWARE) {
            for (String token : analyzeWith(queryAnalyzer, LuceneIndexSchema.BODY_TEXT, query)) {
                if (token.length() >= 2) {
                    issued.add(token);
                }
            }
            return issued;
        }
        List<String> analyzerTokens = tokens(query);
        if (analyzerTokens.isEmpty()) {
            // Preserved from 052: an empty analyzer set means the BM25 tier contributes nothing, even
            // if the expander would have produced constituents. Adding them here would change which
            // queries reach BM25 at all, which is not this feature's business.
            return issued;
        }
        issued.addAll(analyzerTokens);
        for (String expanded : CamelCaseTokenExpander.expandQuery(query)) {
            if (expanded.length() >= 2) {
                issued.add(expanded);
            }
        }
        return issued;
    }

    private List<SearchPhaseResult> bm25Matches(
            IndexSearcher searcher,
            String query,
            QueryFilters filters,
            String moduleFilter,
            int maxCandidates,
            double derankingFactor,
            SearchSettings.FieldWeights weights,
            double minScore
    ) throws IOException {
        LinkedHashSet<String> issuedTokens = issuedBm25Tokens(query);
        if (issuedTokens.isEmpty()) {
            return List.of();
        }
        // 092 (BM25F): fan EACH issued token across the three weighted analyzed fields with per-field
        // boosts (heading 3.0 / codeRefs 1.5 / body 1.0 by default), all SHOULD. We DO NOT query
        // SEARCHABLE_TEXT (FR-014): bodyText holds exactly the same string, so querying both would
        // double-count every body term. A field with no terms (empty heading/codeRefs) simply never
        // matches — no NaN, no empty-Term error. For a code/non-doc artifact only bodyText is populated,
        // so its single weight-1.0 clause reproduces the old single-field score up to a constant that
        // min-max normalization divides out (FR-005, guarded by T-B). The default BM25Similarity is
        // unchanged (FR-012); weighting is purely query-time boosts.
        // Feature 385 (ROADMAP #278): this is the site that carries 103 of the 134 measured failures,
        // and the roadmap row named the other one. buildBm25FieldQuery fans EVERY issued token across
        // the three weighted fields, so it reaches the 1,024-clause ceiling at 342 issued tokens.
        // Capped here rather than inside buildBm25FieldQuery: that method is walked structurally by
        // 092's FR-014 field-set guard, and its signature and behaviour stay exactly as they were.
        //
        // The retained prefix is issued ORDER, which is the order analysis produced. Feature 384
        // measured that the opening of a verbose report carries the retrieval signal (+0.0659
        // Recall@10 for first-line-plus-identifiers over the whole report), so a query-order prefix
        // keeps the half that ranks. A specificity ordering may well be better and has no measurement
        // behind it here; it would also make truncation depend on index statistics, so the same query
        // against two indexes would keep different tokens.
        List<String> allIssued = List.copyOf(issuedTokens);
        List<String> matchedTokens =
                QueryShapeBounds.isEnabled(SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED)
                        ? QueryShapeBounds.capped(allIssued, QueryShapeBounds.maxIssuedTokens())
                        : allIssued;
        if (matchedTokens != allIssued) {
            recordBound(QueryBound.capped(
                    SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED,
                    matchedTokens.size(), allIssued.size() - matchedTokens.size()));
        }
        // Feature 388 (ROADMAP #291): the capped builder plus the parent's filter clauses can still be
        // refused at rewrite; the tier re-runs with the largest issued-order prefix the engine accepts,
        // and the rows below carry THAT prefix as their matched tokens.
        // Feature 480 (FR-001): on a title-over-body query, the lead line's tokens weigh LEAD_BOOST more.
        // buildBm25FieldQuery is untouched (092's FR-014 field-set guard walks it); with no lead line the
        // query below IS that method's query (FR-002).
        String leadLine = QueryLiterals.leadLine(query);
        Set<String> leadTokens = leadLine == null || leadBoost == 1.0
                ? Set.of() : issuedBm25Tokens(leadLine);
        IntFunction<Query> tokenQuery = k -> leadTokens.isEmpty()
                ? buildBm25FieldQuery(matchedTokens.subList(0, k), weights)
                : IssueQuerySignals.leadWeighted(matchedTokens.subList(0, k), weights, leadTokens,
                        leadBoost);
        BoundedSearch bounded = searchWithinCeiling(searcher, maxCandidates, matchedTokens.size(),
                k -> withFilters(tokenQuery.apply(k), filters, moduleFilter),
                SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED);
        if (bounded.docs() == null) {
            return List.of();
        }
        List<String> issuedPrefix = matchedTokens.subList(0, bounded.retained());
        TopDocs docs = bounded.docs();
        float maxScore = 0.0f;
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            maxScore = Math.max(maxScore, scoreDoc.score);
        }
        // Feature 480 (FR-005): a rare literal the report quotes verbatim adds a constant share of the top
        // score to the few documents whose literal content holds it. One more search, only when it applies;
        // if the engine refuses the wrapped query, the unboosted result stands.
        boolean boosted = false;
        if (literalFraction > 0.0 && maxScore > 0.0f) {
            // Both searches go through 385's searchOrNull (spec gate / 388 census): a refused nomination skips
            // that candidate, a refused boosted query keeps the token result. The boost is an addition, never a
            // precondition, so nothing is recorded as capped (FR-005).
            IssueQuerySignals.Search skipOnRefusal = (q, n) ->
                    searchOrNull(searcher, q, n, SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED);
            Set<String> literalIds;
            try {
                literalIds = IssueQuerySignals.rareLiteralIds(searcher, skipOnRefusal, query,
                        this::tokensUnchecked, q -> withFilters(q, filters, moduleFilter),
                        IssueQuerySignals.RARE_LITERAL_MAX_DOCS);
            } catch (IndexSearcher.TooManyClauses ex) {
                literalIds = Set.of();   // bound disabled and a nomination at the ceiling: no boost (diff gate r2)
            }
            if (!literalIds.isEmpty()) {
                TopDocs boostedDocs;
                try {
                    boostedDocs = skipOnRefusal.run(withFilters(IssueQuerySignals.withLiteralBoost(
                            tokenQuery.apply(bounded.retained()), literalIds,
                            (float) (literalFraction * maxScore)), filters, moduleFilter),
                            // + |ids|: an entrant can never push a row the unboosted search returned off the end
                            maxCandidates + literalIds.size());
                } catch (IndexSearcher.TooManyClauses ex) {
                    // With the filtered-capped bound disabled searchOrNull rethrows; the boost carries one
                    // clause more than the accepted token query, and an addition must never fail the search.
                    boostedDocs = null;
                }
                if (boostedDocs != null) {
                    // Diff gate r1: the spare slots exist for literal holders only. A holder already in the
                    // unboosted page leaves its slot to the unboosted rank-N+1 row, which gained nothing and
                    // must not be admitted: the admitted set is the unboosted page plus boosted holders (FR-005).
                    docs = IssueQuerySignals.admitted(docs, boostedDocs, literalIds, searcher.storedFields());
                    boosted = true;
                }
            }
        }
        List<Document> documents = new ArrayList<>(docs.scoreDocs.length);
        double[] scores = new double[docs.scoreDocs.length];
        for (int i = 0; i < docs.scoreDocs.length; i++) {
            Document document = searcher.storedFields().document(docs.scoreDocs[i].doc);
            documents.add(document);
            double normalized = maxScore <= 0.0f ? 0.0 : docs.scoreDocs[i].score / maxScore;
            // Boosted, deranking is applied here so the knee below sees the score admission will see.
            scores[i] = boosted ? applyDeranking(normalized, document, derankingFactor) : normalized;
        }
        if (boosted) {
            // Feature 480 (FR-005, spec gate r3): normalized by the UNBOOSTED top, a boosted row can exceed
            // 1.0; clamping it would tie it with the top row and leave the order to the id tiebreak. The
            // knee keeps admission on the unboosted scale and order on the boosted one.
            IssueQuerySignals.kneeNormalize(scores, minScore);
        }
        List<SearchPhaseResult> matches = new ArrayList<>(documents.size());
        for (int i = 0; i < documents.size(); i++) {
            matches.add(result(documents.get(i), MatchPhase.BM25, scores[i], List.of("searchableText"),
                    "Query-local BM25 text match", boosted ? 1.0 : derankingFactor, issuedPrefix));
        }
        return matches;
    }

    /**
     * 092 (BM25F): build the per-token weighted BM25 query — fan EACH issued token across the three
     * weighted analyzed fields ({@code headingText}/{@code bodyText}/{@code codeRefsText}) with per-field
     * boosts, all {@code SHOULD}. Package-private and behavior-preserving so it can be walked structurally
     * by {@code FR-014} guard tests: the returned query's {@link Term} field set MUST be exactly the three
     * weighted fields and MUST NOT contain {@link LuceneIndexSchema#SEARCHABLE_TEXT} (querying it AND
     * {@code bodyText} — which holds the identical string — would double-count every body term, FR-014).
     */
    static BooleanQuery buildBm25FieldQuery(List<String> issuedTokens, SearchSettings.FieldWeights weights) {
        BooleanQuery.Builder text = new BooleanQuery.Builder();
        for (String token : issuedTokens) {
            addWeightedClause(text, LuceneIndexSchema.HEADING_TEXT, token, weights.heading());
            addWeightedClause(text, LuceneIndexSchema.BODY_TEXT, token, weights.body());
            addWeightedClause(text, LuceneIndexSchema.CODE_REFS_TEXT, token, weights.codeRefs());
        }
        return text.build();
    }

    /**
     * 092 (BM25F): add a single UNCONDITIONAL boosted SHOULD clause for {@code token} over the weighted
     * analyzed {@code field}. {@code BoostQuery(TermQuery, boost)} is the Lucene 10 idiom
     * ({@code Query.setBoost} was removed); the {@code double} weight is cast to {@code float} at
     * build time (deterministic). FR-018 guarantees a non-negative weight.
     */
    private static void addWeightedClause(BooleanQuery.Builder builder, String field, String token, double weight) {
        builder.add(new BoostQuery(new TermQuery(new Term(field, token)), (float) weight),
                BooleanClause.Occur.SHOULD);
    }

    /**
     * Feature 314 (ROADMAP #105): add the non-leading-token presence predicate to a probe query as
     * Lucene {@code FILTER} clauses, so documents that cannot satisfy it are never fetched.
     *
     * <p><b>Why this is output-preserving</b> (contract {@code output-preservation.md} O-ARG). The
     * predicate this replaces read the document's stored {@code searchableText}, re-analyzed it with
     * {@link #tokens}, and required every supplied token to be present. {@code tokens} analyzes with
     * {@link #queryAnalyzer} under the field name {@code searchableText}; that field is written as a
     * Lucene {@code TextField} with {@code Field.Store.YES} and the writer is configured with
     * {@link #indexAnalyzer} — over the SAME string. So a term is in a document's query-time token set
     * exactly when {@code TermQuery(searchableText, term)} matches that document: set equality, not
     * approximation.
     *
     * <p><b>Feature 351 preserved this deliberately.</b> The two analyzers are no longer one object,
     * so the argument above would collapse if they analyzed {@code searchableText} differently. They
     * do not: {@code searchableText} is absent from {@code IdentifierAnalyzers.IDENTIFIER_CHAIN_FIELDS}
     * in BOTH directions, so it falls to the stock {@code StandardAnalyzer} on the write side and the
     * read side under either {@link TokenizationMode}. That exclusion is not an optimisation — it is
     * what keeps this equivalence a theorem rather than a hope, and it is why the identifier chain
     * cannot be extended to this field without first replacing the pushdown. The old predicate's empty-text arm is
     * preserved because a document with an empty {@code searchableText} produces no indexed term and
     * therefore matches no {@code TermQuery}.
     *
     * <p>The predicate has therefore MOVED into the query rather than being pre-filtered ahead of a
     * retained copy. Retaining the post-fetch check would have left a branch no input can reach, and
     * an unreachable guard is not a safety net — it is unreachable code that reads like one. What
     * carries the safety instead is
     * {@code ProbePredicatePushdownTest#the_analyzer_equivalence_the_remedy_rests_on_holds_in_both_directions},
     * which pins the equivalence in both directions.
     *
     * <p>{@code FILTER} clauses do not contribute to score, and neither probe branch uses the Lucene
     * score in any case (the exact branch assigns a literal 1.0; the wildcard branch scores on the
     * feature-119 member ladder), so ranking is untouched.
     *
     * <p>With an empty token set the query is returned unchanged, which is what keeps every
     * single-token and no-non-leading-token request byte-identical to the pre-314 path.
     *
     * <p>The measured effect (feature 314 evidence §4): the multi-token probe materialized and
     * re-analyzed the complete stored document for every {@code numDocs}-capped wildcard hit before
     * discarding most of them, and the seed re-search — which strips the caller's kind narrowing by
     * design (feature 280 FR-002c) — paid that on far more documents than the user-visible search.
     */
    /**
     * Feature 385: record one applied bound, at most once per reason.
     *
     * <p>A site can be bounded more than once in a single search — {@code withNonLeadingTokenPresence}
     * is called from three places in the multi-token probe, and a 1,200-token query bounded all three.
     * The contract is one code per applied bound, so three identical codes on one envelope would be a
     * report about the implementation's call graph rather than about the caller's query.
     *
     * <p>When a reason repeats, the entry reporting the LARGEST loss wins, and the smaller sibling is
     * NOT added to it. Summing would be wrong for the presence filter, whose three call sites bound
     * overlapping token sets — the sum would claim a loss larger than the query. So the reported
     * number is "the largest single loss at this site", not "the total lost across every call to it",
     * and a smaller skip at the same site is represented by the code being present rather than by its
     * own count. Under-reporting a sibling was preferred to over-reporting a total that is not real.
     */
    private void recordBound(QueryBound bound) {
        for (int i = 0; i < queryBounds.size(); i++) {
            if (queryBounds.get(i).reason().equals(bound.reason())) {
                if (bound.dropped() > queryBounds.get(i).dropped()) {
                    queryBounds.set(i, bound);
                }
                return;
            }
        }
        queryBounds.add(bound);
    }

    /**
     * Feature 385: apply the non-leading-token presence gate, or report that it cannot be applied.
     *
     * <p><b>All or nothing, and that is a correctness requirement rather than a simplification.</b>
     * These are {@code FILTER} clauses — required matches. An earlier version of this feature CAPPED
     * them, dropping the overflow, which is the very change {@code containingTypeJoin} refuses forty
     * lines below: dropping a required clause widens the query from "must contain these" to "must
     * contain some of these". Worse, the rows that branch emits carry {@code matchedTokens} listing
     * EVERY query token, so a widened result would have asserted evidence it never obtained — and
     * feature 314 deleted the post-fetch re-check precisely because the pushdown made it total. It is
     * total again here or the caller is told the gate did not run.
     *
     * <p>The bound is the engine's own refusal, caught where it happens, so it cannot fire on a query
     * the engine would have accepted. A previous attempt computed a flattened clause count to predict
     * the refusal instead; Lucene inlines a nested boolean only when that preserves semantics — a
     * pure disjunction under {@code FILTER} is never inlined — so the prediction was STRICTER than
     * the engine and would have skipped gates on queries that worked. Predicting the engine's
     * arithmetic is how this feature's own contract gets broken; catching its answer is not.
     *
     * @return the gated query, or {@code null} when the gate cannot be applied in full — in which
     *         case the caller MUST skip its sub-search rather than run it ungated.
     */
    private static Query withNonLeadingTokenPresenceOrNull(Query query, Set<String> nonLeadingTokens,
            String reason) {
        if (nonLeadingTokens.isEmpty()) {
            return query; // nothing to filter on — byte-identical to the pre-314 query
        }
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        builder.add(query, BooleanClause.Occur.MUST);
        boolean bounded = QueryShapeBounds.isEnabled(reason);
        try {
            for (String token : nonLeadingTokens) {
                builder.add(new TermQuery(new Term(LuceneIndexSchema.SEARCHABLE_TEXT, token)),
                        BooleanClause.Occur.FILTER);
            }
            return builder.build();
        } catch (IndexSearcher.TooManyClauses ex) {
            if (!bounded) {
                // The sabotage escape. Without it this catch swallows the refusal unconditionally and
                // deleting the skip and its report would turn no test red — the guard would exist and
                // be unfalsifiable, which is exactly what the two reviewers found here twice.
                throw ex;
            }
            return null;
        }
    }

    /**
     * Feature 388 (ROADMAP #291): run a tier's filtered search, or re-run it with the largest prefix
     * of the tier's own query-scaled units the engine accepts.
     *
     * <p>Feature 385 capped each builder against the ceiling at construction. Lucene's
     * {@code BooleanQuery.rewrite} then inlines the only-{@code MUST} disjunction {@link #withFilters}
     * builds beside the parent's {@code FILTER} clauses, so a FLAT builder at the ceiling is refused at
     * rewrite as soon as one filter is present — and the text tier's 1,023 clauses leave room for
     * exactly one. (Since 497 the identifier probe's wildcards are a nested conjunction, which is not
     * inlined; its refusal is the engine's leaf count, one unit later.) The refusal is caught here, at
     * the search call, and the accepted prefix length is
     * found by asking the engine about the COMBINED query the tier would search (FR-002, C13a): never
     * the inner disjunction, which accepts lengths the combined query refuses, and never a clause
     * count, which is the arithmetic 385's contract forbids predicting.
     *
     * <p>The accepted path is untouched: one search, no probe (C13). After a re-cap the tier searches
     * {@code combinedBuild.apply(k)} — the same construction, a shorter prefix — not the query a probe
     * rewrote. The filters are never touched: only the prefix shrinks (FR-006).
     *
     * <p><b>Two edges, both stated rather than hidden.</b> When no prefix of length ≥ 1 is accepted the
     * site is skipped WHOLE and reported {@code {0, k0}}: for the text and content tiers an empty
     * prefix is an empty query, and for the probe it would be the exact/contains clauses alone — those
     * are skipped with it and the record, which counts domain-core units, does not name them (C10).
     * When {@code k0 == 0} there is no unit to shorten: the filters alone exceed the ceiling, no prefix
     * can repair that, no record could describe it (a bound with {@code dropped == 0} is
     * unconstructible), and the engine's refusal propagates. Neither edge is reachable through an
     * exposed surface at the default ceiling; both are pinned in isolation.
     *
     * @param k0 the tier's unit count AFTER 385's construction cap, so {@code {k, k0 − k}} reconciles
     *           with that cap's own record (C11)
     * @return the hits and the prefix length they were searched with; {@code docs} is {@code null}
     *         when no prefix is accepted and the tier is skipped whole
     */
    BoundedSearch searchWithinCeiling(IndexSearcher searcher, int n, int k0, IntFunction<Query> combinedBuild,
            String reason) throws IOException {
        // Built OUTSIDE the catch: a construction-time refusal is 385's business and must propagate
        // exactly as it did (its sabotage tests assert the throw at the builder's own frame).
        Query asBuilt = combinedBuild.apply(k0);
        try {
            return new BoundedSearch(searcher.search(asBuilt, n), k0);
        } catch (IndexSearcher.TooManyClauses refused) {
            if (!QueryShapeBounds.isEnabled(reason) || k0 == 0) {
                // The sabotage escape (as searchOrNull), and the shape with no unit to shorten: a
                // refusal with zero units means the filters alone exceed the ceiling, which no prefix
                // can repair and no record could describe.
                throw refused;
            }
            int k;
            try {
                k = QueryShapeBounds.largestAccepted(k0, candidate -> {
                    try {
                        return rewrites(searcher, combinedBuild.apply(candidate));
                    } catch (IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                });
            } catch (java.io.UncheckedIOException ex) {
                // Rethrown as the checked type this method declares, so an I/O fault during a probe
                // reaches the same handlers the as-built search's would (final-review finding).
                throw ex.getCause();
            }
            recordBound(QueryBound.capped(reason, k, k0 - k));
            return new BoundedSearch(k == 0 ? null : searcher.search(combinedBuild.apply(k), n), k);
        }
    }

    /** Feature 388: what a tier searched — the hits (null when skipped) and the prefix length used. */
    record BoundedSearch(TopDocs docs, int retained) {
    }

    /** The engine's answer on one candidate: does it accept this combined query at rewrite? */
    private static boolean rewrites(IndexSearcher searcher, Query query) throws IOException {
        try {
            searcher.rewrite(query);
            return true;
        } catch (IndexSearcher.TooManyClauses ex) {
            return false;
        }
    }

    /** Feature 480: the documents a query's rare literals would boost, unfiltered, for the helper-level test. */
    synchronized Set<String> rareLiteralIdsForTest(String query, int maxDocs) throws IOException {
        IndexSearcher searcher = acquireSearcher();
        return IssueQuerySignals.rareLiteralIds(searcher, searcher::search, query, this::tokensUnchecked, q -> q, maxDocs);
    }

    /** Feature 480: as above, with the engine refusing every nomination {@code refuse} names. */
    synchronized Set<String> rareLiteralIdsRefusingForTest(String query, int maxDocs,
            java.util.function.Predicate<Query> refuse) throws IOException {
        IndexSearcher searcher = acquireSearcher();
        IssueQuerySignals.Search engine = searcher::search;
        IssueQuerySignals.Search search = (q, n) -> refuse.test(q) ? null : engine.run(q, n);
        return IssueQuerySignals.rareLiteralIds(searcher, search, query, this::tokensUnchecked, q -> q, maxDocs);
    }

    /** Feature 388: the bounds recorded so far, for the helper-level test. */
    List<QueryBound> recordedBoundsForTest() {
        return List.copyOf(queryBounds);
    }

    /**
     * Feature 385: run a probe sub-search, or report that the engine refused to execute it.
     *
     * <p>Construction is not the only place the engine can refuse. {@code BooleanQuery.rewrite} hoists
     * a nested boolean's clauses into its parent, so a query every builder accepted can still exceed
     * the clause ceiling when it is rewritten — measured, from a 1,200-token query that passed
     * construction and threw inside the containing-type join's search. Catching here covers that
     * without predicting when it will happen.
     *
     * @return the hits, or {@code null} when the sub-search could not be executed.
     */
    private TopDocs searchOrNull(IndexSearcher searcher, Query query, int n, String reason)
            throws IOException {
        boolean bounded = QueryShapeBounds.isEnabled(reason);
        try {
            return searcher.search(query, n);
        } catch (IndexSearcher.TooManyClauses ex) {
            if (!bounded) {
                throw ex;
            }
            return null;
        }
    }


    /**
     * 052 FR-002: splits the FIRST whitespace-separated word of the original
     * (case-preserving) query via CamelCaseTokenExpander.split(). Returns the
     * lowercase constituents — including the lowercase original — that the
     * multi-token probe will try as additional wildcard probe terms against
     * nameNormalized. Returns an empty list when the original query is null
     * or blank.
     */
    private static List<String> caseAwareLeadingSplits(String originalQuery) {
        if (originalQuery == null || originalQuery.isBlank()) {
            return List.of();
        }
        String first = originalQuery.trim().split("\\s+")[0];
        return CamelCaseTokenExpander.split(first);
    }

    private static String escapeWildcard(String token) {
        StringBuilder builder = new StringBuilder(token.length());
        for (int index = 0; index < token.length(); index++) {
            char ch = token.charAt(index);
            if (ch == '*' || ch == '?' || ch == '\\') {
                builder.append('\\');
            }
            builder.append(ch);
        }
        return builder.toString();
    }

    private static List<String> whitespaceTokens(String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        for (String token : normalizedQuery.trim().split("\\s+")) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private List<RankedResult> rank(List<SearchPhaseResult> candidates, RetrievalControls controls) {
        List<SearchPhaseResult> sorted = dedupeEligible(candidates, controls);
        List<RankedResult> ranked = new ArrayList<>();
        for (int index = 0; index < sorted.size(); index++) {
            SearchPhaseResult candidate = sorted.get(index);
            // Feature 127: include the new kind/module/moduleSource/location fields from stored document
            ranked.add(new RankedResult(candidate.artifactId(), candidate.artifactId(), candidate.name(),
                    candidate.qualifiedName(), candidate.phase(), index + 1, candidate.normalizedScore(),
                    candidate.matchedFields(), candidate.sourceLocation(), candidate.evidenceAvailable(),
                    candidate.explanation(), candidate.confidence(), candidate.matchedTokens(),
                    candidate.kind(), candidate.module(), candidate.moduleSource(), candidate.location(),
                    candidate.contentMatch(), candidate.role(), List.of(), 0));
        }
        if (!controls.collapseMembers()) {
            return ranked;
        }
        return collapseMembersUnderTypes(ranked);
    }

    /**
     * The eligible candidates, one per artifact (the highest-priority route the caller admits), in rank order.
     * Feature 508 extracted it from {@link #rank} so the BM25 tail counts the very list {@code rank} ranks,
     * before member collapse.
     */
    private List<SearchPhaseResult> dedupeEligible(List<SearchPhaseResult> candidates, RetrievalControls controls) {
        Map<String, SearchPhaseResult> collapsed = new LinkedHashMap<>();
        candidates.stream()
                .filter(candidate -> candidate.normalizedScore() >= controls.minScore())
                .sorted(candidateOrder())
                .forEach(candidate -> collapsed.putIfAbsent(candidate.artifactId(), candidate));
        return collapsed.values().stream()
                .sorted(candidateOrder())
                .toList();
    }

    /**
     * Feature 297: collapse member-kind rows under their containing type when both are present.
     * Index-local parent resolution via qualifiedName prefix; single-level nesting only.
     */
    private static List<RankedResult> collapseMembersUnderTypes(List<RankedResult> ranked) {
        Map<String, RankedResult> typesByQn = new LinkedHashMap<>();
        for (RankedResult row : ranked) {
            if (row.kind() != null && TYPE_KINDS.contains(row.kind()) && row.qualifiedName() != null
                    && !row.qualifiedName().isBlank()) {
                typesByQn.putIfAbsent(row.qualifiedName(), row);
            }
        }
        Map<String, List<RankedResult>> pendingMembers = new LinkedHashMap<>();
        Set<String> collapsedMemberIds = new java.util.HashSet<>();
        for (RankedResult row : ranked) {
            if (row.kind() == null || !MEMBER_KINDS.contains(row.kind())) {
                continue;
            }
            String containingType = containingTypeFromQualifiedName(row.qualifiedName());
            if (containingType != null && typesByQn.containsKey(containingType)) {
                pendingMembers.computeIfAbsent(containingType, unused -> new ArrayList<>()).add(row);
                collapsedMemberIds.add(row.artifactId());
            }
        }
        List<RankedResult> topLevel = new ArrayList<>(ranked.size() - collapsedMemberIds.size());
        for (RankedResult row : ranked) {
            if (collapsedMemberIds.contains(row.artifactId())) {
                continue;
            }
            List<RankedResult> members = pendingMembers.get(row.qualifiedName());
            if (members != null && !members.isEmpty()) {
                int cap = Math.min(MEMBER_COLLAPSE_CAP, members.size());
                int omitted = members.size() - cap;
                topLevel.add(row.withMembers(List.copyOf(members.subList(0, cap)), omitted));
            } else {
                topLevel.add(row);
            }
        }
        List<RankedResult> reranked = new ArrayList<>(topLevel.size());
        for (int index = 0; index < topLevel.size(); index++) {
            reranked.add(topLevel.get(index).withRank(index + 1));
        }
        return reranked;
    }

    private static String containingTypeFromQualifiedName(String qualifiedName) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return null;
        }
        int hash = qualifiedName.indexOf('#');
        return hash >= 0 ? qualifiedName.substring(0, hash) : null;
    }

    private SearchPhaseResult result(
            Document document,
            MatchPhase phase,
            double score,
            List<String> matchedFields,
            String explanation,
            double derankingFactor,
            List<String> matchedTokens
    ) {
        String sourceLocation = document.get(LuceneIndexSchema.SOURCE_LOCATION);
        double finalScore = applyDeranking(score, document, derankingFactor);
        // Feature 127: read kind, module, moduleSource, and location from stored fields
        String kind = document.get(LuceneIndexSchema.KIND);
        String module = document.get(LuceneIndexSchema.MODULE);
        ModuleSource moduleSource = "root".equals(module) ? ModuleSource.DEFAULTED : ModuleSource.DECLARED;
        SourceLocation location = readLocation(document);
        String role = document.get(LuceneIndexSchema.attrField("role"));
        return new SearchPhaseResult(
                document.get(LuceneIndexSchema.ID),
                document.get(LuceneIndexSchema.NAME),
                document.get(LuceneIndexSchema.QUALIFIED_NAME),
                phase,
                Math.max(0.0, Math.min(1.0, finalScore)),
                matchedFields,
                sourceLocation,
                sourceLocation != null && !sourceLocation.isBlank(),
                explanation,
                confidence(document.get(LuceneIndexSchema.CONFIDENCE)),
                matchedTokens,
                kind,
                module,
                moduleSource,
                location,
                null,
                role);
    }

    /**
     * Feature 127: reads the 5 stored coordinate fields and reconstructs a {@link SourceLocation}.
     * Falls back to UNKNOWN/NONE if the fields are absent (e.g. a pre-127 document from a loaded
     * index that has not been re-indexed).
     */
    private static SourceLocation readLocation(Document document) {
        String rawPrecision = document.get(LuceneIndexSchema.RANGE_PRECISION);
        String rawSource = document.get(LuceneIndexSchema.COORDINATE_SOURCE);
        if (rawPrecision == null || rawPrecision.isBlank()
                || rawSource == null || rawSource.isBlank()) {
            // Pre-127 document — return honest UNKNOWN
            return new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);
        }
        RangePrecision precision;
        CoordinateSource coordinateSource;
        try {
            precision = RangePrecision.valueOf(rawPrecision);
            coordinateSource = CoordinateSource.valueOf(rawSource);
        } catch (IllegalArgumentException ex) {
            return new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);
        }
        String path = document.get(LuceneIndexSchema.PATH_RELATIVE);
        if (path != null && path.isBlank()) {
            path = null;
        }
        String rawStart = document.get(LuceneIndexSchema.START_LINE);
        String rawEnd = document.get(LuceneIndexSchema.END_LINE);
        Integer startLine = parseLineNumber(rawStart);
        Integer endLine = parseLineNumber(rawEnd);
        // 127 review C2: a corrupted/partially-written stored document (e.g. precision=ARTIFACT_RANGE
        // but a blank START_LINE) would otherwise make the SourceLocation invariant throw and crash the
        // whole search request. Degrade to honest UNKNOWN/NONE instead.
        try {
            return new SourceLocation(path, startLine, endLine, precision, coordinateSource);
        } catch (IllegalArgumentException ex) {
            return new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE);
        }
    }

    private static Integer parseLineNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static double applyDeranking(double rawScore, Document document, double factor) {
        String testScope = document.get(LuceneIndexSchema.TEST_SCOPE);
        if (testScope == null || !testScope.equals("true")) {
            return rawScore;
        }
        return rawScore * factor;
    }

    /**
     * Feature 091a: merges the legacy positional kindFilter (a single value) into the structured
     * {@link QueryFilters} so there is a single kind-filter path (I2). When the positional value is
     * blank, the structured kind set is used verbatim; otherwise the positional value is UNIONed with
     * any structured kind values (a single positional value reproduces the old single-value behavior).
     */
    private static QueryFilters mergeKindFilter(String positionalKindFilter, QueryFilters filters) {
        QueryFilters base = filters == null ? QueryFilters.empty() : filters;
        if (positionalKindFilter == null || positionalKindFilter.isBlank()) {
            return base;
        }
        LinkedHashSet<String> kinds = new LinkedHashSet<>(base.kindFilter());
        kinds.add(positionalKindFilter.trim());
        return new QueryFilters(kinds, base.producerFilter(), base.requiredTokens(),
                base.prohibitedTokens(), base.testScope(), base.pathFilter());
    }

    /**
     * Feature 091a: wraps the scoring {@code query} as a MUST clause and adds the structured filters as
     * NON-SCORING clauses — every kind/producer/required-token/testScope clause is {@code Occur.FILTER}
     * and every prohibited-token clause is {@code Occur.MUST_NOT}, so they narrow the doc set WITHOUT
     * contributing to the BM25 score (Gate-1 C1: order + set are invariant; BM25 absolute normalized
     * scores may still rescale because normalization is over the returned set). kindFilter/producerFilter
     * are OR-of-values (a nested SHOULD BooleanQuery wrapped in one FILTER clause); requiredTokens are
     * AND (one FILTER clause each, analyzer-normalized to match the index); prohibitedTokens are AND-NOT.
     *
     * <p><b>Feature 388 (ROADMAP #291): these clauses are counted WITH the wrapped query's at rewrite.</b>
     * {@code BooleanQuery.rewrite} inlines the clauses of the only {@code MUST} clause when it is a pure
     * disjunction — which is what every scoring tier hands in — beside the {@code FILTER} clauses added
     * here. A flat builder feature 385 capped at exactly the ceiling therefore refuses at rewrite as soon
     * as one clause is added here (the text tier's 1,023 leave room for exactly one). The identifier
     * probe's nested conjunction (497) is not inlined and is bounded by the leaf count instead. Every ceiling-capped
     * site that calls this method searches through {@link #searchWithinCeiling}, and the census pins
     * that; the constant-per-call claim in this method's own note is true and was the blind spot.
     */
    private Query withFilters(Query query, QueryFilters filters, String moduleFilter) {
        QueryFilters effective = filters == null ? QueryFilters.empty() : filters;
        BooleanQuery.Builder builder = new BooleanQuery.Builder();
        builder.add(query, BooleanClause.Occur.MUST);
        addOrFilter(builder, LuceneIndexSchema.KIND, effective.kindFilter());
        addOrFilter(builder, LuceneIndexSchema.PRODUCER, effective.producerFilter());
        // Feature 132: each required/prohibited token is satisfied by the SAME identifier fields the
        // probe ladder uses, not only by a StandardAnalyzer term on searchableText. StandardTokenizer
        // keeps a dotted package path as one token (org.openmrs.api.impl.patientserviceimpl), so a
        // required token for the SIMPLE type name (PatientServiceImpl) never matched searchableText and
        // the AND-filter wrongly dropped every candidate. The widened clause matches searchableText OR a
        // *token* substring on nameNormalized/qualifiedNameNormalized (read-time, no re-index).
        for (String token : effective.requiredTokens()) {
            Query clause = identifierTokenClause(token, "requiredTokens");
            if (clause != null) {
                builder.add(clause, BooleanClause.Occur.FILTER);
            }
        }
        for (String token : effective.prohibitedTokens()) {
            Query clause = identifierTokenClause(token, "prohibitedTokens");
            if (clause != null) {
                builder.add(clause, BooleanClause.Occur.MUST_NOT);
            }
        }
        if (effective.testScope() == TestScope.PROD) {
            builder.add(new TermQuery(new Term(LuceneIndexSchema.TEST_SCOPE, "false")), BooleanClause.Occur.FILTER);
        } else if (effective.testScope() == TestScope.TEST) {
            builder.add(new TermQuery(new Term(LuceneIndexSchema.TEST_SCOPE, "true")), BooleanClause.Occur.FILTER);
        }
        if (moduleFilter != null && !moduleFilter.isBlank()) {
            builder.add(new TermQuery(new Term(LuceneIndexSchema.MODULE, moduleFilter)), BooleanClause.Occur.FILTER);
        }
        // Feature 091b (T013): pathFilter as ONE non-scoring FILTER clause — an OR of per-glob
        // RegexpQuery(sourceLocation, <glob-regex>, RegExp.NONE). An empty pathFilter adds ZERO
        // clauses (FR-010 zero-drift). Malformed/leading-slash globs are excluded before this point.
        addPathFilter(builder, effective.pathFilter());
        return builder.build();
    }

    /**
     * Feature 091b: adds a single {@code Occur.FILTER} wrapping a nested OR ({@code SHOULD}) of
     * per-glob {@link RegexpQuery}s over {@link LuceneIndexSchema#SOURCE_LOCATION}. An empty glob
     * set adds NO clause (FR-010). Each query uses {@link RegExp#NONE} (no optional syntax —
     * disables intersection {@code &}, empty {@code #}, anystring {@code @}, named-automaton
     * {@code <id>}, and numerical-interval {@code <n-m>}); character classes {@code [...]}/
     * {@code [^...]} are CORE syntax with no flag guard and work correctly under {@code NONE}.
     * The {@code "} character is escaped in the pattern by {@link #globToLuceneRegex} because
     * quoted-string syntax {@code "..."} is also always-active (no flag guard). Well-formed
     * globs are translated by {@link #globToLuceneRegex}; malformed/leading-slash globs MUST be
     * dropped (WARN emitted at the service boundary) before this method is called. {@code RegexpQuery}
     * internally calls {@link org.apache.lucene.util.automaton.Operations#determinize} so the
     * NFA produced by character-class negation is safely converted to a DFA before use.
     */
    private static void addPathFilter(BooleanQuery.Builder builder, Set<String> pathFilter) {
        if (pathFilter == null || pathFilter.isEmpty()) {
            return;
        }
        BooleanQuery.Builder or = new BooleanQuery.Builder();
        for (String glob : pathFilter) {
            String regex = globToLuceneRegex(glob);
            try {
                or.add(new RegexpQuery(new Term(LuceneIndexSchema.SOURCE_LOCATION, regex), RegExp.NONE),
                        BooleanClause.Occur.SHOULD);
            } catch (TooComplexToDeterminizeException ex) {
                throw new SearchFilterComplexityException("pathFilter", ex);
            }
        }
        builder.add(or.build(), BooleanClause.Occur.FILTER);
    }

    private static void addOrFilter(BooleanQuery.Builder builder, String field, Set<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        BooleanQuery.Builder or = new BooleanQuery.Builder();
        for (String value : values) {
            or.add(new TermQuery(new Term(field, value)), BooleanClause.Occur.SHOULD);
        }
        builder.add(or.build(), BooleanClause.Occur.FILTER);
    }

    /**
     * Feature 091b (T012): translates an Ant path glob to a Lucene {@code RegExp} pattern.
     *
     * <p>Reuses the {@link io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher#toRegex}
     * algorithm adapted for Lucene's {@code RegExp} dialect: Lucene patterns are anchored by
     * default (no {@code ^}/{@code $}), and the {@code RegexpQuery} MUST be constructed with
     * {@link RegExp#NONE} flags to disable optional extended syntax (intersection {@code &amp;},
     * empty-language {@code #}, anystring {@code @}, named-automaton {@code &lt;id&gt;}, and
     * numerical-interval {@code &lt;n-m&gt;}). Character classes {@code [...]}/{@code [^...]}
     * are CORE Lucene {@code RegExp} syntax (no flag guard in {@code parseCharClassExp}) and
     * therefore work correctly under {@code NONE} — this is the basis for the {@code [^/]}
     * single-segment expansion used for {@code *} and {@code ?}.
     *
     * <p>Escape set applied in literal portions: {@code \.[]{}()+-^$|<>"}.
     * <ul>
     *   <li>{@code \.[]{}()+-^$|} — standard regex metacharacters (same as {@code AntPathMatcher}).
     *   <li>{@code <} and {@code >} — belt-and-suspenders: harmless under {@code NONE} (interval
     *       and named-automaton syntax disabled), but escaped to prevent accidental triggering if
     *       the flag set ever changes.
     *   <li>{@code "} — quoted-string syntax {@code "..."} in Lucene's {@code RegExp} is ALWAYS
     *       active (no flag guard in {@code parseSimpleExp}); a {@code "} in a stored path must
     *       be escaped so it is treated as a literal character, not a string-literal delimiter.
     * </ul>
     *
     * <p>The generated regex APPENDS an optional {@code (:L[0-9].*)?} group so that a stored
     * {@code sourceLocation} carrying a trailing {@code :L<start>-L<end>} line-range suffix is
     * still matched on its path portion (C2 / research RQ1).
     *
     * <p>Package-private for unit testing in {@code GlobToLuceneRegexTest}. Callers (withFilters)
     * must validate globs BEFORE calling and must NOT pass leading-slash or malformed globs.
     */
    static String globToLuceneRegex(String antGlob) {
        StringBuilder regex = new StringBuilder();
        int i = 0;
        int len = antGlob.length();
        while (i < len) {
            char c = antGlob.charAt(i);
            // Recognize "/**" as the unit: /admin/** → /admin(/.*)?
            // Using (/.*)?  (standard Lucene capturing group with ?) instead of (?:/.*)?
            // because Lucene's RegExp does NOT support non-capturing groups (?:...).
            if (c == '/' && i + 2 < len
                    && antGlob.charAt(i + 1) == '*' && antGlob.charAt(i + 2) == '*') {
                boolean atEnd = (i + 3 == len);
                boolean midSlash = (i + 3 < len && antGlob.charAt(i + 3) == '/');
                if (atEnd) {
                    regex.append("(/.*)?");
                    i += 3;
                    continue;
                } else if (midSlash) {
                    regex.append("(/.*)?/");
                    i += 4;
                    continue;
                }
                // Fallthrough: "/**xyz" — treat '/' as literal and continue.
            }
            if (c == '*' && i + 1 < len && antGlob.charAt(i + 1) == '*') {
                regex.append(".*");
                i += 2;
            } else if (c == '*') {
                regex.append("[^/]*");
                i++;
            } else if (c == '?') {
                // Lucene RegExp '?' means zero-or-one; use [^/] for glob's "one non-/ char"
                regex.append("[^/]");
                i++;
            } else if ("\\.[]{}()+-^$|<>\"".indexOf(c) >= 0) {
                // Escape literal metachars. See Javadoc for the rationale per character.
                regex.append('\\').append(c);
                i++;
            } else {
                regex.append(c);
                i++;
            }
        }
        // Append an optional :L<line-range> suffix group so stored paths with a line annotation
        // still match on their path portion (e.g. src/Foo.java:L10-L20 matches **/*.java).
        // Uses (:L[0-9].*)? — Lucene's standard group + ? quantifier.
        regex.append("(:L[0-9].*)?");
        return regex.toString();
    }

    /**
     * Checks the Lucene regex syntax of a translated path glob under {@link RegExp#NONE}.
     * Translation or parser errors are classified as malformed by the search read model.
     * The determinization limit is applied separately by {@link RegexpQuery} during search.
     */
    public static boolean isValidGlobRegex(String glob) {
        if (glob == null) {
            return false;
        }
        try {
            String regex = globToLuceneRegex(glob);
            new RegExp(regex, RegExp.NONE);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Feature 091b (D-1, F-3): OR-over-globs pathFilter match applied to the legacy db.table
     * fast-path results in {@link #searchCandidates}. Delegates to
     * {@link io.effective.retrieval.core.api.plugin.sdk.PathFilterMatcher#matches} — the single
     * source of truth for {@code :L}-strip + {@code AntPathMatcher} OR-match semantics (C2).
     */
    private static boolean legacyPathFilterMatches(Set<String> pathFilter, String sourceLocation) {
        return io.effective.retrieval.core.api.plugin.sdk.PathFilterMatcher.matches(pathFilter, sourceLocation);
    }

    /**
     * Feature 132: the per-token filter clause. A token is satisfied if ALL of its analyzer terms are
     * present in {@code searchableText} (clause 1 — AND within a possibly multi-word raw token, the
     * pre-132 semantics) OR the lowercased token appears as a substring of the {@code nameNormalized}
     * (clause 2) or {@code qualifiedNameNormalized} (clause 3) keyword field. Returns {@code null} when
     * the analyzer drops the token entirely (pure punctuation / stopword) so it contributes NO clause —
     * preserving the pre-132 no-op contract (a punctuation-only required token is a no-op, not a
     * corpus-wipe). The wildcard substring mirrors feature 090's candidate generation on these fields.
     */
    private Query identifierTokenClause(String rawToken, String control) {
        List<String> analyzerTerms;
        try {
            analyzerTerms = tokens(rawToken);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to analyze filter token", ex);
        }
        if (analyzerTerms.isEmpty()) {
            return null;
        }
        BooleanQuery.Builder nested = new BooleanQuery.Builder();
        // Clause 1: every analyzer term present in searchableText (AND) — preserves pre-132 free-text
        // behavior, including multi-word tokens like "save patient".
        BooleanQuery.Builder textAnd = new BooleanQuery.Builder();
        for (String term : analyzerTerms) {
            textAnd.add(new TermQuery(new Term(LuceneIndexSchema.SEARCHABLE_TEXT, term)),
                    BooleanClause.Occur.MUST);
        }
        nested.add(textAnd.build(), BooleanClause.Occur.SHOULD);
        // Clauses 2/3: substring of the lowercased identifier keyword fields (the fields the probe ladder
        // matches). normalize() lowercases; escapeWildcard() makes user metacharacters literal.
        String wildcard = "*" + escapeWildcard(LuceneIndexSchema.normalize(rawToken)) + "*";
        try {
            nested.add(new WildcardQuery(new Term(LuceneIndexSchema.NAME_NORMALIZED, wildcard)),
                    BooleanClause.Occur.SHOULD);
            nested.add(new WildcardQuery(new Term(LuceneIndexSchema.QUALIFIED_NAME_NORMALIZED, wildcard)),
                    BooleanClause.Occur.SHOULD);
        } catch (TooComplexToDeterminizeException ex) {
            throw new SearchFilterComplexityException(control, ex);
        }
        return nested.build();
    }

    private List<String> matchedFields(boolean name, boolean qualifiedName) {
        List<String> fields = new ArrayList<>();
        if (name) {
            fields.add("name");
        }
        if (qualifiedName) {
            fields.add("qualifiedName");
        }
        return fields;
    }

    private List<String> tokens(String query) throws IOException {
        return analyzeWith(queryAnalyzer, LuceneIndexSchema.SEARCHABLE_TEXT, query);
    }

    /** Feature 480: {@link #tokens} for a functional caller; the analyzer reads a String, so I/O cannot fail. */
    private List<String> tokensUnchecked(String text) {
        try {
            return tokens(text);
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /**
     * Feature 351: analyze {@code text} as {@code field}. The field name is load-bearing, not
     * cosmetic — the query analyzer is a per-field wrapper, so {@code searchableText} resolves to the
     * stock analyzer while the three weighted fields resolve to the identifier chain. Passing the
     * wrong field name here would silently tokenize under the wrong vocabulary.
     */
    private static List<String> analyzeWith(Analyzer analyzer, String field, String text) throws IOException {
        List<String> tokens = new ArrayList<>();
        try (TokenStream stream = analyzer.tokenStream(field, new StringReader(text))) {
            CharTermAttribute term = stream.addAttribute(CharTermAttribute.class);
            stream.reset();
            while (stream.incrementToken()) {
                tokens.add(term.toString());
            }
            stream.end();
        }
        return tokens;
    }

    private List<Document> storedDocuments() throws IOException {
        storedDocumentsCalls++; // Feature 270 (T3 seam): the full-rebuild path must never call this.
        if (!hasIndex()) {
            return List.of();
        }
        IndexSearcher searcher = acquireSearcher();
        TopDocs docs = searcher.search(new MatchAllDocsQuery(),
                Math.max(1, searcher.getIndexReader().numDocs()));
        List<Document> documents = new ArrayList<>();
        for (ScoreDoc scoreDoc : docs.scoreDocs) {
            documents.add(searcher.storedFields().document(scoreDoc.doc));
        }
        return documents;
    }

    /**
     * Feature 157: the number of live (non-deleted) documents in the served index. Package-private for
     * the {@code deleteById} injectivity guard (T-3), which must prove a case-variant sibling SURVIVES
     * an eviction even though the case-insensitive {@code getById} cannot distinguish the two.
     */
    synchronized int documentCount() {
        if (!hasIndex()) {
            return 0;
        }
        try {
            return acquireSearcher().getIndexReader().numDocs();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to read Lucene artifact document count", ex);
        }
    }

    private boolean indexPresent() {
        try {
            return DirectoryReader.indexExists(directory);
        } catch (IOException ex) {
            return false;
        }
    }

    /**
     * Feature 196 (FR-009, D10 sibling): package-private TEST seam exposing the live served
     * {@link Directory} so the test-scope parity oracle ({@code MultiTokenParityOracle}) can run the
     * frozen pre-change algorithm against the SAME index this instance serves. No production caller.
     */
    synchronized Directory currentDirectory() {
        return directory;
    }

    private Confidence confidence(String value) {
        if (value == null || value.isBlank()) {
            return Confidence.HEURISTIC;
        }
        try {
            return Confidence.valueOf(value);
        } catch (IllegalArgumentException ex) {
            return Confidence.HEURISTIC;
        }
    }

    private String generationFrom(List<Artifact> artifacts) {
        if (artifacts == null || artifacts.isEmpty()) {
            return currentGenerationId().orElse(null);
        }
        return artifacts.getFirst().generationId();
    }

    private IndexWriter writer(IndexWriterConfig.OpenMode openMode) throws IOException {
        return writer(directory, openMode);
    }

    private IndexWriter writer(Directory target, IndexWriterConfig.OpenMode openMode) throws IOException {
        IndexWriterConfig config = new IndexWriterConfig(indexAnalyzer);
        config.setOpenMode(openMode);
        return new IndexWriter(target, config);
    }

    private Comparator<SearchPhaseResult> candidateOrder() {
        return Comparator
                .comparingInt((SearchPhaseResult candidate) -> phaseOrder(candidate.phase()))
                .thenComparing(SearchPhaseResult::normalizedScore, Comparator.reverseOrder())
                .thenComparingInt(candidate -> fieldOrder(candidate.matchedFields()))
                // Feature 146 (R1): DEFINES sorts before REFERENCES within the score-tied CONTENT tier.
                // Inserted AFTER fieldOrder, BEFORE the artifactId terminal tiebreak. A no-op for every
                // non-CONTENT phase and any CONTENT match without a role (roleOrder == 0), so non-CONTENT
                // output ordering is byte-identical to pre-146.
                .thenComparingInt(candidate -> roleOrder(candidate.contentMatch()))
                // Feature 148: source status breaks ties INSIDE the role group only. It is a no-op outside
                // CONTENT rows because non-CONTENT candidates have no contentMatch.
                .thenComparingInt(candidate -> sourceStatusOrder(candidate.contentMatch()))
                .thenComparing(SearchPhaseResult::artifactId);
    }

    /** Feature 146: DEFINES=0, REFERENCES=1, no content-match role=0 (no-op outside the CONTENT tier). */
    private int roleOrder(ContentMatchEvidence contentMatch) {
        return contentMatch != null && contentMatch.role() == ContentMatchRole.REFERENCES ? 1 : 0;
    }

    private int sourceStatusOrder(ContentMatchEvidence contentMatch) {
        if (contentMatch == null) {
            return 0;
        }
        return switch (contentMatch.sourceStatus()) {
            case PRIMARY -> 0;
            case UNSPECIFIED -> 1;
            case GENERATED -> 2;
        };
    }

    private static ContentSourceStatus contentSourceStatus(String value) {
        if (value == null || value.isBlank()) {
            return ContentSourceStatus.UNSPECIFIED;
        }
        try {
            return ContentSourceStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return ContentSourceStatus.UNSPECIFIED;
        }
    }

    private int phaseOrder(MatchPhase phase) {
        return switch (phase) {
            case EXACT -> 0;
            case PROBE -> 1;
            case CONTENT -> 2;
            case BM25 -> 3;
            case GRAPH -> 4;
        };
    }

    private int fieldOrder(List<String> fields) {
        if (fields.contains("id")) {
            return 0;
        }
        if (fields.contains("name")) {
            return 1;
        }
        if (fields.contains("qualifiedName")) {
            return 2;
        }
        if (fields.contains("contentToken")) {
            return 3;
        }
        return 4;
    }

    private static Path artifactIndexDirectory(Path workspace) {
        return workspace.resolve("lucene").resolve("artifacts");
    }

    private boolean isLegacyDatabaseTableId(String value) {
        String normalized = value == null ? "" : value.trim();
        return normalized.startsWith("db.table:") && !normalized.startsWith("db.table:catalog=");
    }
}
