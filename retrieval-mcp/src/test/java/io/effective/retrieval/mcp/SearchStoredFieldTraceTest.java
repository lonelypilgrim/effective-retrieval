package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 452 (plan gate, agy Tests to add): {@link SearchStoredFieldTrace} attributes loads to the CALLING
 * thread only, and counts each overload once. A background thread loading stored documents throughout the
 * traced action must not move the count.
 */
@Isolated("JFR method tracing is JVM-wide")
class SearchStoredFieldTraceTest {

    @TempDir
    Path dir;

    @Test
    void countsOnlyTheCallingThreadsLoadsOncePerOverload() throws Exception {
        try (ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(new StandardAnalyzer()))) {
                for (int i = 0; i < 10; i++) {
                    Document doc = new Document();
                    doc.add(new StringField("id", "d" + i, Field.Store.YES));
                    doc.add(new StringField("other", "o" + i, Field.Store.YES));
                    writer.addDocument(doc);
                }
            }
            try (DirectoryReader reader = DirectoryReader.open(directory)) {
                AtomicBoolean stop = new AtomicBoolean();
                AtomicLong background = new AtomicLong();
                CountDownLatch running = new CountDownLatch(1);
                Thread noise = Thread.ofPlatform().start(() -> {
                    try {
                        while (!stop.get()) {
                            reader.storedFields().document(background.get() % 10 == 0 ? 0 : 1);
                            if (background.incrementAndGet() == 100) {
                                running.countDown();
                            }
                        }
                    } catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                });
                running.await();
                long[] window = new long[2];
                SearchStoredFieldTrace.Trace trace = SearchStoredFieldTrace.trace(dir, 3, () -> {
                    if (window[0] == 0) {
                        window[0] = background.get();
                    }
                    for (int i = 0; i < 4; i++) {
                        reader.storedFields().document(i);
                    }
                    reader.storedFields().document(5, java.util.Set.of("id"));
                    Thread.sleep(5);
                    window[1] = background.get();
                });
                stop.set(true);
                noise.join();
                assertThat(window[1] - window[0]).as("the background thread loaded documents INSIDE the traced window")
                        .isGreaterThan(1);
                assertThat(trace.loads()).isEqualTo(15);
                assertThat(trace.byDescriptor()).containsEntry("(I)Lorg/apache/lucene/document/Document;", 12L)
                        .containsEntry("(ILjava/util/Set;)Lorg/apache/lucene/document/Document;", 3L).hasSize(2);
                assertThat(trace.bySite()).containsOnlyKeys("SearchStoredFieldTraceTest.lambda$countsOnlyTheCallingThreadsLoadsOncePerOverload$1");
            }
        }
    }
}
