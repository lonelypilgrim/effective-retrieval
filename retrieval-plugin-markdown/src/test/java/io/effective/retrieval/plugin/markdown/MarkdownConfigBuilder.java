package io.effective.retrieval.plugin.markdown;

import java.util.List;

/** A small fluent builder over {@link MarkdownConfig#forTests} for the markdown plugin tests. */
final class MarkdownConfigBuilder {

    private List<String> docsRoots = MarkdownConfig.DEFAULT_DOCS_ROOTS;
    private List<String> filePatterns = MarkdownConfig.DEFAULT_FILE_PATTERNS;
    private int maxHeadingDepth = MarkdownConfig.DEFAULT_MAX_HEADING_DEPTH;
    private int sectionCap = MarkdownConfig.DEFAULT_SECTION_BODY_CAP;
    private int fileCap = MarkdownConfig.DEFAULT_FILE_BODY_CAP;
    private long byteCap = MarkdownConfig.DEFAULT_FILE_BYTE_CAP;
    private int referenceCap = MarkdownConfig.DEFAULT_REFERENCE_CAP;
    private DocKind defaultKind = DocKind.UNKNOWN;
    private DocStatus defaultStatus = DocStatus.ACTIVE;
    private boolean includeArchived = false;
    private boolean includeRejected = false;
    private List<DocRule> rules = List.of();

    MarkdownConfigBuilder docsRoots(List<String> v) {
        this.docsRoots = v;
        return this;
    }

    MarkdownConfigBuilder maxHeadingDepth(int v) {
        this.maxHeadingDepth = v;
        return this;
    }

    MarkdownConfigBuilder sectionCap(int v) {
        this.sectionCap = v;
        return this;
    }

    MarkdownConfigBuilder fileCap(int v) {
        this.fileCap = v;
        return this;
    }

    MarkdownConfigBuilder byteCap(long v) {
        this.byteCap = v;
        return this;
    }

    MarkdownConfigBuilder referenceCap(int v) {
        this.referenceCap = v;
        return this;
    }

    MarkdownConfigBuilder includeArchived(boolean v) {
        this.includeArchived = v;
        return this;
    }

    MarkdownConfigBuilder includeRejected(boolean v) {
        this.includeRejected = v;
        return this;
    }

    MarkdownConfigBuilder rules(List<DocRule> v) {
        this.rules = v;
        return this;
    }

    MarkdownConfig build() {
        return MarkdownConfig.forTests(docsRoots, filePatterns, maxHeadingDepth, sectionCap, fileCap,
                byteCap, referenceCap, defaultKind, defaultStatus, includeArchived, includeRejected,
                rules);
    }
}
