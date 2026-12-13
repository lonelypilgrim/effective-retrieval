package io.effective.retrieval.index.lucene;

import io.effective.retrieval.cluster.api.ClusterRecord;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.SegmentInfos;
import org.apache.lucene.index.StandardDirectoryReader;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

/**
 * Feature 196 (FR-006, plan D8 rider): cluster search reads are served from a cached
 * reader/searcher revalidated per call against the on-disk latest commit's unique id — the same
 * pattern as {@code LuceneArtifactSearch} (owner identity + commit-id compare, write-side
 * invalidation in {@code index(...)} post-commit and in {@code load(...)} BEFORE the prior
 * directory closes). HONEST expectation: the measurable win here is ~0 — the default directory is
 * an in-memory {@link ByteBuffersDirectory} where a reader open is far below 1 ms; the rider is for
 * uniformity of the reopen pattern and future-proofing, not a claimed win.
 */
public class LuceneClusterIndex {

    private static final String FIELD_ID = "id";
    private static final String FIELD_NAME = "name";
    private static final String FIELD_SEARCHABLE_TEXT = "searchableText";
    private static final String FIELD_KIND = "kind";
    private static final String KIND_VALUE = "cluster";
    private static final String CLUSTER_INDEX_SUBDIR = "cluster-index";

    private final StandardAnalyzer analyzer = new StandardAnalyzer();
    private Directory directory = new ByteBuffersDirectory();

    /** Feature 196 (D8): cached reader state — same shape as the artifact-search D1 record. */
    private record CachedReaderState(Directory owner, DirectoryReader reader, IndexSearcher searcher,
                                     byte[] commitId) {
    }

    private CachedReaderState cachedReader;

    public synchronized void index(List<ClusterRecord> clusters, String generationId) {
        try (IndexWriter writer = new IndexWriter(directory,
                new IndexWriterConfig(analyzer).setOpenMode(IndexWriterConfig.OpenMode.CREATE))) {
            for (ClusterRecord cluster : clusters) {
                writer.addDocument(toDocument(cluster));
            }
            writer.commit();
        } catch (IOException ex) {
            throw new RuntimeException("Failed to index clusters", ex);
        } finally {
            // Feature 196 (D8): write-side invalidation hook — the commit supersedes the cache.
            invalidateCachedReader();
        }
    }

    public synchronized List<String> search(String query, int maxResults) {
        if (maxResults <= 0 || !hasIndex()) {
            return List.of();
        }
        try {
            IndexSearcher searcher = acquireSearcher();
            BooleanQuery.Builder bq = new BooleanQuery.Builder();
            QueryParser nameParser = new QueryParser(FIELD_NAME, analyzer);
            QueryParser textParser = new QueryParser(FIELD_SEARCHABLE_TEXT, analyzer);
            try {
                bq.add(nameParser.parse(query), BooleanClause.Occur.SHOULD);
                bq.add(textParser.parse(query), BooleanClause.Occur.SHOULD);
            } catch (org.apache.lucene.queryparser.classic.ParseException e) {
                return List.of();
            }
            TopDocs topDocs = searcher.search(bq.build(), maxResults);
            List<String> results = new ArrayList<>();
            for (ScoreDoc scoreDoc : topDocs.scoreDocs) {
                Document doc = searcher.storedFields().document(scoreDoc.doc);
                results.add(doc.get(FIELD_ID));
            }
            return List.copyOf(results);
        } catch (IOException ex) {
            throw new RuntimeException("Failed to search clusters", ex);
        }
    }

    public synchronized void save(Path workspaceDir) {
        Path indexDirectory = workspaceDir.resolve(CLUSTER_INDEX_SUBDIR);
        try {
            Files.createDirectories(indexDirectory);
            try (Directory target = FSDirectory.open(indexDirectory);
                    IndexWriter writer = new IndexWriter(target,
                            new IndexWriterConfig(analyzer).setOpenMode(IndexWriterConfig.OpenMode.CREATE))) {
                if (hasIndex()) {
                    writer.addIndexes(directory);
                }
                writer.commit();
            }
        } catch (IOException ex) {
            throw new RuntimeException("Failed to save cluster index to " + workspaceDir, ex);
        }
    }

    public synchronized void load(Path workspaceDir) {
        Path indexDirectory = workspaceDir.resolve(CLUSTER_INDEX_SUBDIR);
        if (!Files.exists(indexDirectory)) {
            return;
        }
        try {
            Directory loaded = FSDirectory.open(indexDirectory);
            if (!DirectoryReader.indexExists(loaded)) {
                loaded.close();
                return;
            }
            // Feature 196 (D8/D3 ordering): close the cached READER before the directory it reads
            // from — the pre-196 `directory.close()` below would otherwise close under a live
            // cached reader (FR-003).
            invalidateCachedReader();
            directory.close();
            directory = loaded;
        } catch (IOException ex) {
            throw new RuntimeException("Failed to load cluster index from " + workspaceDir, ex);
        }
    }

    /**
     * Feature 196 (D8/Q4): cached-reader acquisition with owner-identity + unique-commit-id
     * revalidation; on a revalidation/open failure the stale state is discarded, one fresh per-call
     * open is attempted (cached on success), and the next call retries from null (the FR-017
     * discipline, applied to the rider for uniformity).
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

    private IndexSearcher openAndCacheReader() throws IOException {
        DirectoryReader reader = DirectoryReader.open(directory);
        byte[] commitId = ((StandardDirectoryReader) reader).getSegmentInfos().getId();
        cachedReader = new CachedReaderState(directory, reader, new IndexSearcher(reader), commitId);
        return cachedReader.searcher();
    }

    private void invalidateCachedReader() {
        CachedReaderState state = cachedReader;
        cachedReader = null;
        if (state != null) {
            try {
                state.reader().close();
            } catch (IOException ignored) {
                // FR-003: best-effort close; the replacement reader serves regardless.
            }
        }
    }

    /** Feature 196 (D10 sibling): package-private leak/close observability TEST seam. */
    synchronized DirectoryReader peekCachedReader() {
        return cachedReader == null ? null : cachedReader.reader();
    }

    private boolean hasIndex() {
        try {
            return DirectoryReader.indexExists(directory);
        } catch (IOException ex) {
            return false;
        }
    }

    private Document toDocument(ClusterRecord cluster) {
        Document doc = new Document();
        doc.add(new StringField(FIELD_ID, cluster.id(), Field.Store.YES));
        doc.add(new StringField(FIELD_KIND, KIND_VALUE, Field.Store.YES));
        if (cluster.primaryName() != null) {
            doc.add(new TextField(FIELD_NAME, cluster.primaryName(), Field.Store.YES));
        }
        String searchableText = buildSearchableText(cluster);
        if (!searchableText.isBlank()) {
            doc.add(new TextField(FIELD_SEARCHABLE_TEXT, searchableText, Field.Store.NO));
        }
        return doc;
    }

    private String buildSearchableText(ClusterRecord cluster) {
        List<String> parts = new ArrayList<>();
        parts.addAll(cluster.topTerms());
        parts.addAll(cluster.tableNames());
        parts.addAll(cluster.urlPatterns());
        return String.join(" ", parts);
    }
}
