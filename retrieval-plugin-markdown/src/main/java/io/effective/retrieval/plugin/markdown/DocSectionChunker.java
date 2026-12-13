package io.effective.retrieval.plugin.markdown;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Feature 161 (FR-003/FR-005/FR-021) — groups parsed {@link MarkdownDocumentParser.Block}s into
 * {@link Section}s at H1..maxHeadingDepth boundaries, maintaining the heading-path ancestor stack.
 * Content before the first in-scope heading → a {@code _preamble} section; a file with no in-scope
 * heading → one {@code _root} whole-file section. Deeper headings (H4+) fold into the nearest enclosing
 * in-scope section body (not their own artifact).
 */
final class DocSectionChunker {

    /**
     * One chunked section.
     *
     * @param slug the unique per-file slug ({@code _root}/{@code _preamble}/normalized heading slug)
     * @param heading the bare heading text (empty for {@code _root}/{@code _preamble})
     * @param headingPath the {@code >}-joined ancestor chain incl. this heading (empty for reserved)
     * @param body the section body text (raw, pre-bound)
     * @param line the 1-based heading line (or 1, approximate, for reserved sections)
     * @param lineApproximate true for {@code _root}/{@code _preamble}
     * @param inlineCodeSpans inline backtick spans in the section body (document-ordered, raw)
     */
    record Section(String slug, String heading, String headingPath, String body, int line,
            boolean lineApproximate, List<String> inlineCodeSpans) {
    }

    private DocSectionChunker() {
    }

    /**
     * @param blocks parsed top-level blocks in document order
     * @param maxHeadingDepth headings of level ≤ this start a new section (default 3)
     * @param slugger the per-file slugger (owns the collision counter)
     * @param onSlugCollision callback per duplicate-slug collision (records the base slug)
     */
    static List<Section> chunk(List<MarkdownDocumentParser.Block> blocks, int maxHeadingDepth,
            HeadingSlugger slugger, Consumer<String> onSlugCollision) {
        List<Section> sections = new ArrayList<>();
        // Heading-path stack of (level, text).
        List<int[]> levels = new ArrayList<>();
        List<String> texts = new ArrayList<>();

        boolean sawInScopeHeading = false;
        StringBuilder preamble = new StringBuilder();
        List<String> preambleSpans = new ArrayList<>();

        // Current open in-scope section accumulation.
        boolean open = false;
        String curSlug = null;
        String curHeading = null;
        String curHeadingPath = null;
        int curLine = 1;
        StringBuilder curBody = new StringBuilder();
        List<String> curSpans = new ArrayList<>();

        for (MarkdownDocumentParser.Block block : blocks) {
            boolean inScopeHeading = block.isHeading() && block.level() <= maxHeadingDepth;
            if (inScopeHeading) {
                // Close any open section.
                if (open) {
                    sections.add(new Section(curSlug, curHeading, curHeadingPath,
                            curBody.toString(), curLine, false, new ArrayList<>(curSpans)));
                } else if (!sawInScopeHeading && preamble.length() > 0) {
                    // Flush a preamble section.
                    sections.add(new Section(HeadingSlugger.PREAMBLE, "", "", preamble.toString(),
                            1, true, new ArrayList<>(preambleSpans)));
                }
                sawInScopeHeading = true;
                // Update heading-path stack: pop entries with level >= this level.
                while (!levels.isEmpty() && levels.get(levels.size() - 1)[0] >= block.level()) {
                    levels.remove(levels.size() - 1);
                    texts.remove(texts.size() - 1);
                }
                levels.add(new int[] {block.level()});
                texts.add(block.headingText());

                curSlug = slugger.slug(block.headingText(), onSlugCollision);
                curHeading = block.headingText();
                curHeadingPath = String.join(" > ", texts);
                curLine = block.line();
                curBody = new StringBuilder();
                curSpans = new ArrayList<>();
                open = true;
            } else {
                // Body content (paragraph/list/code/table, or an H4+ heading folded in).
                String text = block.isHeading()
                        ? renderFoldedHeading(block)
                        : block.text();
                if (open) {
                    appendBody(curBody, text);
                    curSpans.addAll(block.inlineCodeSpans());
                } else {
                    appendBody(preamble, text);
                    preambleSpans.addAll(block.inlineCodeSpans());
                }
            }
        }

        if (open) {
            sections.add(new Section(curSlug, curHeading, curHeadingPath, curBody.toString(),
                    curLine, false, new ArrayList<>(curSpans)));
        } else if (!sawInScopeHeading) {
            // No in-scope headings at all → one whole-file _root section.
            sections.add(new Section(HeadingSlugger.ROOT, "", "", preamble.toString(), 1, true,
                    new ArrayList<>(preambleSpans)));
        } else if (preamble.length() > 0) {
            // Shouldn't happen (preamble flushed before first heading) — defensive.
            sections.add(new Section(HeadingSlugger.PREAMBLE, "", "", preamble.toString(), 1, true,
                    new ArrayList<>(preambleSpans)));
        }
        return sections;
    }

    private static String renderFoldedHeading(MarkdownDocumentParser.Block block) {
        // H4+ heading text contributes to the body as plain text.
        return block.headingText();
    }

    private static void appendBody(StringBuilder body, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (body.length() > 0) {
            body.append('\n');
        }
        body.append(text.strip());
    }
}
