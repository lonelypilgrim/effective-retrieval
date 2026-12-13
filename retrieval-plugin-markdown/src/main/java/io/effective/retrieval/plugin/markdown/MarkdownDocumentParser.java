package io.effective.retrieval.plugin.markdown;

import com.vladsch.flexmark.ast.Code;
import com.vladsch.flexmark.ast.FencedCodeBlock;
import com.vladsch.flexmark.ast.Heading;
import com.vladsch.flexmark.ext.tables.TablesExtension;
import com.vladsch.flexmark.ext.yaml.front.matter.AbstractYamlFrontMatterVisitor;
import com.vladsch.flexmark.ext.yaml.front.matter.YamlFrontMatterBlock;
import com.vladsch.flexmark.ext.yaml.front.matter.YamlFrontMatterExtension;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.ast.Document;
import com.vladsch.flexmark.util.ast.Node;
import com.vladsch.flexmark.util.data.MutableDataSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 161 (FR-001/FR-030) — flexmark CommonMark parse of one VERBATIM (un-normalized) Markdown
 * String into: the frontmatter map, the ordered list of top-level headings (with 1-based source lines),
 * and the inline backtick code spans per top-level block region. Heading line numbers come from a
 * prefix-sum offset→line map over the IDENTICAL source String handed to flexmark, so a heading at
 * source line N → {@code line=N} under both LF and CRLF.
 */
final class MarkdownDocumentParser {

    private static final Parser PARSER = buildParser();

    private static Parser buildParser() {
        MutableDataSet options = new MutableDataSet();
        options.set(Parser.EXTENSIONS, List.of(
                YamlFrontMatterExtension.create(),
                TablesExtension.create()));
        return Parser.builder(options).build();
    }

    /** One top-level AST node with its 1-based source line and contributed text/backtick spans. */
    record Block(int level, String headingText, int line, boolean isHeading, String text,
            List<String> inlineCodeSpans) {
    }

    record ParsedDocument(Map<String, String> frontmatter, boolean frontmatterMalformed,
            List<Block> blocks, boolean hasFrontmatterNode) {
    }

    private MarkdownDocumentParser() {
    }

    static ParsedDocument parse(String source) {
        String src = source == null ? "" : source;
        Document document = PARSER.parse(src);
        int[] lineStarts = lineStartOffsets(src);

        // Frontmatter.
        AbstractYamlFrontMatterVisitor fmVisitor = new AbstractYamlFrontMatterVisitor();
        fmVisitor.visit(document);
        Map<String, List<String>> rawFm = fmVisitor.getData();
        boolean hasFrontmatterNode = hasFrontmatterNode(document);
        Map<String, String> frontmatter = flattenFrontmatter(rawFm);
        // Malformed: a frontmatter block exists but yielded no usable keys (unterminated/non-map/empty).
        boolean malformed = hasFrontmatterNode && frontmatter.isEmpty();

        List<Block> blocks = new ArrayList<>();
        for (Node child : document.getChildren()) {
            if (child instanceof YamlFrontMatterBlock) {
                continue; // frontmatter is not prose.
            }
            int line = lineOf(child.getStartOffset(), lineStarts);
            if (child instanceof Heading heading) {
                blocks.add(new Block(heading.getLevel(), heading.getText().toString().trim(), line,
                        true, "", List.of()));
            } else {
                String text = child.getChars().toString();
                List<String> spans = collectInlineCode(child);
                blocks.add(new Block(0, "", line, false, text, spans));
            }
        }
        return new ParsedDocument(frontmatter, malformed, blocks, hasFrontmatterNode);
    }

    private static boolean hasFrontmatterNode(Document document) {
        for (Node child : document.getChildren()) {
            if (child instanceof YamlFrontMatterBlock) {
                return true;
            }
        }
        return false;
    }

    /** flatten a multi-valued frontmatter map to single strings (first value; tags joined). */
    private static Map<String, String> flattenFrontmatter(Map<String, List<String>> raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null) {
            return out;
        }
        for (Map.Entry<String, List<String>> e : raw.entrySet()) {
            String key = e.getKey();
            List<String> values = e.getValue();
            if (values == null || values.isEmpty()) {
                continue;
            }
            if ("tags".equals(key) && values.size() > 1) {
                out.put(key, String.join(",", values));
            } else {
                out.put(key, values.get(0));
            }
        }
        return out;
    }

    /** Collect inline backtick {@link Code} spans within a node, EXCLUDING fenced code blocks. */
    private static List<String> collectInlineCode(Node root) {
        List<String> spans = new ArrayList<>();
        collectInlineCode(root, spans);
        return spans;
    }

    private static void collectInlineCode(Node node, List<String> spans) {
        for (Node child : node.getChildren()) {
            if (child instanceof FencedCodeBlock) {
                continue; // fenced blocks feed nothing (v1).
            }
            if (child instanceof Code code) {
                spans.add(code.getText().toString());
            }
            collectInlineCode(child, spans);
        }
    }

    /** Prefix-sum of line-start char offsets: lineStarts[i] = offset of the (i+1)-th line start. */
    private static int[] lineStartOffsets(String src) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 0; i < src.length(); i++) {
            if (src.charAt(i) == '\n') {
                starts.add(i + 1);
            }
        }
        int[] arr = new int[starts.size()];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = starts.get(i);
        }
        return arr;
    }

    /** 1-based line for a 0-based char offset via binary search over line starts. */
    private static int lineOf(int offset, int[] lineStarts) {
        int lo = 0;
        int hi = lineStarts.length - 1;
        int result = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lineStarts[mid] <= offset) {
                result = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return result + 1;
    }
}
