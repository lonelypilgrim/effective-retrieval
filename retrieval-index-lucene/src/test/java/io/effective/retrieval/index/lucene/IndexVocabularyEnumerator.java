package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.SegmentInfos;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.Bits;

/**
 * Feature 369 (research D-2) — a read-only walk of the <strong>served</strong> Lucene index, producing
 * the artifact vocabulary the C-B predicate is evaluated against, together with the
 * {@code generationId} that vocabulary belongs to.
 *
 * <p><strong>Why a walk and not a term lookup.</strong> {@code RetrievalService}'s in-memory artifact
 * list is empty in a wired deployment (the search path short-circuits to Lucene at
 * {@code RetrievalService.java:1025-1027}), and {@code LuceneArtifactSearch} exposes {@code getById}
 * and {@code currentGenerationId} but no enumerate-all. Reading the predicate off the
 * {@code *_NORMALIZED} fields instead would silently measure a different predicate: those are built
 * with {@code trim().toLowerCase(Locale.ROOT)} ({@code LuceneIndexSchema.java:255-257}) while the
 * pinned predicate uses the default-locale, un-trimmed {@code String.toLowerCase()} of
 * {@code RetrievalService.match} (line numbers deliberately omitted — feature 369's own ship moved
 * that method eleven lines and the transcribed citations went stale).
 *
 * <p><strong>The warning above applies to the SHIP, and it has been discharged.</strong>
 * {@code LuceneArtifactSearch.identifierPresent} — the shipped resolver — reads exactly the
 * {@code *_NORMALIZED} fields this paragraph calls "a different predicate". That is not a
 * contradiction but it was, until the final review, an unproved assumption:
 * {@code QueryGroundingShippedResolverOracleTest} now asserts
 * {@code identifierPresent(t) == QueryGroundingEvaluator.resolves(t) == (∃a: match(a,t) ∈ {EXACT, PROBE@1.0})}
 * over a fixture index, and pins the ONE reachable divergence — a {@code qualifiedName} carrying
 * surrounding whitespace, the only identifier field {@code Artifact}'s compact constructor does not
 * trim — together with its direction, which can only SILENCE the signal.
 *
 * <p><strong>Why this package.</strong> {@link ArtifactSearchDocument#toArtifact(org.apache.lucene.document.Document)}
 * and every {@link LuceneIndexSchema} field constant are package-private. The class is test-scope so
 * that SC-010's zero-production-diff assertion under D2/D3 stays mechanical.
 *
 * <p><strong>{@link #openOnce(Path)} memoizes for the JVM.</strong> The deciding differential oracle
 * and the C-B batch emitter are two classes in one Surefire fork, and Surefire does not order them.
 * Both call {@code openOnce}; the memo is what makes "the same vocabulary object" a guarantee rather
 * than an assumption about which class ran first. A second call naming a <em>different</em> directory
 * throws rather than silently returning the first one — two populations under one name is the defect
 * this whole feature exists to price.
 */
public final class IndexVocabularyEnumerator {

    private static final Map<Path, IndexVocabularyEnumerator> MEMO = new HashMap<>();

    private final Path directory;
    private final String generationId;
    private final List<Artifact> artifacts;

    private IndexVocabularyEnumerator(Path directory, String generationId, List<Artifact> artifacts) {
        this.directory = directory;
        this.generationId = generationId;
        this.artifacts = List.copyOf(artifacts);
    }

    /**
     * The one vocabulary of this JVM. Idempotent for one directory; a different one throws.
     *
     * @throws IllegalStateException if a different directory was already opened in this JVM
     */
    public static synchronized IndexVocabularyEnumerator openOnce(Path indexDirectory) {
        Path key = Objects.requireNonNull(indexDirectory, "indexDirectory").toAbsolutePath()
                .normalize();
        if (!MEMO.isEmpty() && !MEMO.containsKey(key)) {
            throw new IllegalStateException(
                    "vocabulary-directory-conflict: this JVM already enumerated " + MEMO.keySet()
                            + " and was asked for " + key
                            + ". Two populations under one name is exactly the defect the "
                            + "single-generation pin exists to prevent.");
        }
        return MEMO.computeIfAbsent(key, IndexVocabularyEnumerator::enumerate);
    }

    /** Test-only: forget the memo so a cell can assert the conflict path. Never called in a run. */
    static synchronized void resetForTest() {
        MEMO.clear();
    }

    private static IndexVocabularyEnumerator enumerate(Path directory) {
        try (FSDirectory fsDirectory = FSDirectory.open(directory);
                DirectoryReader reader = DirectoryReader.open(fsDirectory)) {
            String generation = SegmentInfos.readLatestCommit(fsDirectory).getUserData()
                    .get(LuceneIndexSchema.COMMIT_GENERATION_ID);
            if (generation == null || generation.isBlank()) {
                throw new IllegalStateException(
                        "generation-absent: the index at " + directory + " carries no "
                                + LuceneIndexSchema.COMMIT_GENERATION_ID + " in its commit user "
                                + "data, so nothing read from it can be scoped to a named "
                                + "generation (FR-002, RC-002).");
            }
            List<Artifact> artifacts = new ArrayList<>(reader.numDocs());
            // LIVE docs only, per leaf -- `getLiveDocs` is a LeafReader concept. `docFreq` would
            // count documents pending deletion; the shipped resolver is pinned to
            // `IndexSearcher.count(TermQuery)` for the same reason, so the two never import
            // different deletion semantics and a 476/476 disagreement can never be a mystery
            // about which documents each side saw (research D-7).
            for (LeafReaderContext leaf : reader.leaves()) {
                LeafReader leafReader = leaf.reader();
                Bits liveDocs = leafReader.getLiveDocs();
                StoredFields storedFields = leafReader.storedFields();
                for (int doc = 0; doc < leafReader.maxDoc(); doc++) {
                    if (liveDocs != null && !liveDocs.get(doc)) {
                        continue;
                    }
                    artifacts.add(ArtifactSearchDocument.toArtifact(storedFields.document(doc)));
                }
            }
            return new IndexVocabularyEnumerator(directory, generation, artifacts);
        } catch (IOException ex) {
            throw new UncheckedIOException("index-unusable: " + directory, ex);
        }
    }

    /**
     * FR-006(b) / FR-024: refuse unless the enumerated generation is the one the probes are stamped
     * with. The population guard, distinct from the oracle's predicate guard — two failure modes,
     * two checks.
     */
    public IndexVocabularyEnumerator requireGeneration(String expected) {
        if (expected != null && !expected.isBlank() && !expected.equals(generationId)) {
            throw new IllegalStateException("generation-split: the index at " + directory
                    + " is at generation " + generationId + " but the run expects " + expected
                    + ". A mid-run republish lands back on freshness CURRENT and is invisible to "
                    + "the freshness gate, so this pin is the only check that sees it; it is never "
                    + "repaired by re-serving the differing cells.");
        }
        return this;
    }

    public String generationId() {
        return generationId;
    }

    public Path directory() {
        return directory;
    }

    public List<Artifact> artifacts() {
        return artifacts;
    }

    public int size() {
        return artifacts.size();
    }
}
