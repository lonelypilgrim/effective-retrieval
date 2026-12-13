package io.effective.retrieval.index.lucene;

import java.io.IOException;
import org.apache.lucene.index.IndexNotFoundException;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FilterDirectory;
import org.apache.lucene.store.FilterIndexInput;
import org.apache.lucene.store.IOContext;
import org.apache.lucene.store.IndexInput;

/**
 * Feature 196 test helper: a {@link FilterDirectory} with togglable failure modes for the FR-017
 * refresh-failure and FR-003 close-failure simulations.
 *
 * <ul>
 *   <li>{@link #failNextSegmentsOpens} — the next N {@code openInput} calls for a
 *       {@code segments_*} file throw a plain {@link IOException} (fails the revalidation
 *       {@code SegmentInfos.readLatestCommit} read but lets the subsequent
 *       {@code DirectoryReader.open} fallback succeed when N==1);</li>
 *   <li>{@link #failAllSegmentsOpens} — EVERY {@code segments_*} open throws (revalidation AND the
 *       per-call-open fallback fail — today's {@code IllegalStateException} contract);</li>
 *   <li>{@link #racedEmptySegmentsOpens} — {@code segments_*} opens throw
 *       {@link IndexNotFoundException} (the raced-empty window: {@code hasIndex()} saw the file
 *       via {@code listAll}, the commit read finds it gone);</li>
 *   <li>{@link #throwOnInputClose} — every {@link IndexInput} returned while reading throws on
 *       {@code close()} AFTER closing its delegate (simulates a superseded reader whose close
 *       fails, FR-003).</li>
 * </ul>
 */
final class FailureInjectingDirectory extends FilterDirectory {

    volatile int failNextSegmentsOpens;
    volatile boolean failAllSegmentsOpens;
    volatile boolean racedEmptySegmentsOpens;
    volatile boolean throwOnInputClose;

    FailureInjectingDirectory(Directory delegate) {
        super(delegate);
    }

    @Override
    public IndexInput openInput(String name, IOContext context) throws IOException {
        if (name.startsWith("segments")) {
            if (racedEmptySegmentsOpens) {
                throw new IndexNotFoundException("injected raced-empty segments read");
            }
            if (failAllSegmentsOpens) {
                throw new IOException("injected segments read failure");
            }
            if (failNextSegmentsOpens > 0) {
                failNextSegmentsOpens--;
                throw new IOException("injected segments read failure");
            }
        }
        return new CloseFailingIndexInput(name, super.openInput(name, context), this);
    }

    /**
     * Throws on {@code close()} when the owning directory is armed; clones escape the wrapper
     * (Lucene never closes clones, and the inherited shallow clone would corrupt positions).
     */
    private static final class CloseFailingIndexInput extends FilterIndexInput {
        private final FailureInjectingDirectory owner;

        CloseFailingIndexInput(String name, IndexInput in, FailureInjectingDirectory owner) {
            super("closeFailing(" + name + ")", in);
            this.owner = owner;
        }

        @Override
        public IndexInput clone() {
            return getDelegate().clone();
        }

        @Override
        public void close() throws IOException {
            getDelegate().close();
            if (owner.throwOnInputClose) {
                throw new IOException("injected reader close failure");
            }
        }
    }
}
