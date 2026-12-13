package io.effective.retrieval.javaparse.constant;

import com.github.javaparser.ast.Node;
import io.effective.retrieval.core.api.model.EvidencePrecision;

/** Where a folded text part was written: the project-relative path and the node's line range. */
public record SourceOrigin(String path, int startLine, int endLine, EvidencePrecision precision) {
    public static SourceOrigin of(String path, Node node) {
        return node.getRange().map(range -> new SourceOrigin(path, range.begin.line, range.end.line,
                range.begin.line == range.end.line ? EvidencePrecision.EXACT_LINE : EvidencePrecision.EXACT_RANGE))
                .orElseGet(() -> new SourceOrigin(path, 1, 1, EvidencePrecision.FILE_LEVEL));
    }
}
