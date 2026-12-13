package io.effective.retrieval.javaparse;

import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.comments.Comment;
import java.util.ArrayList;

/**
 * Releases JavaParser's per-file token linked-list after parse, while keeping the independent
 * {@link Range} already copied onto each node.
 *
 * <p>JavaParser 3.28.2 stores tokens by default ({@code storeTokens=true}). {@code Node.getRange()}
 * is a separate field populated from the token range at construction, but {@code Comment} nodes are
 * not visited by {@link CompilationUnit#walk} and keep their own {@code TokenRange}. Those comment
 * ranges pin the <em>entire</em> doubly-linked {@code JavaToken} chain for the file. On a 26k-file
 * corpus that retained cache is ~9 GiB; dropping token ranges (including comments') cuts it to
 * ~3.7 GiB without changing evidence line numbers.
 *
 * <p>{@code setStoreTokens(false)} cannot be used instead: ranges are then never populated, and
 * production evidence construction requires {@code getRange()} (see
 * {@code SpringHttpInvokesLinkExtractor}).
 */
final class LexerStateReleaser {

    private LexerStateReleaser() {
    }

    static void release(CompilationUnit unit) {
        release(unit, AstCompaction.NONE);
    }

    /**
     * Feature 486 (FR-001, research R1): the same traversal also compacts each node's empty lists, so
     * a cached tree is visited once. {@link AstCompaction#NONE} compacts nothing.
     */
    static void release(CompilationUnit unit, AstCompaction compaction) {
        if (unit == null) {
            return;
        }
        unit.walk(node -> releaseNode(node, compaction));
        for (Comment comment : new ArrayList<>(unit.getAllComments())) {
            releaseNode(comment, compaction);
        }
    }

    private static void releaseNode(Node node, AstCompaction compaction) {
        Range range = node.getRange().orElse(null);
        node.setTokenRange(null);
        if (range != null) {
            node.setRange(range);
        }
        compaction.compact(node);
    }
}
