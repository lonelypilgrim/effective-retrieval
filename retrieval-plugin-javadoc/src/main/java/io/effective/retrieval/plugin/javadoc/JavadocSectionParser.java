package io.effective.retrieval.plugin.javadoc;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/**
 * Feature 160 (research R2, FR-005/FR-019) — Jsoup-selector parsing of a single JDK-11+ Javadoc
 * class page into a {@link ParsedPage}: is-a-Javadoc-page detection, documented FQN, the class
 * description block, per-{@code section.detail[id]} method sections (params/returns/throws notes +
 * raw same-root reference targets), and the anchor-id parse (with {@code <init>} skip + best-effort
 * unparseable capture). Pure structure extraction — NO artifact/id/normalization logic lives here.
 */
final class JavadocSectionParser {

    private JavadocSectionParser() {
    }

    /** A parsed class page (only produced when the page is recognized as a Javadoc class page). */
    record ParsedPage(
            String fqn,
            String simpleName,
            String classBody,
            boolean classBodyMissing,
            Integer classLine,
            boolean classLineExact,
            List<MethodSection> methods,
            List<String> classReferences) {
    }

    /** A parsed method section. */
    record MethodSection(
            String anchorId,
            String methodName,
            List<String> rawParamTypes,
            boolean parseable,
            String body,
            String params,
            String returns,
            String throwsDoc,
            Integer line,
            boolean lineExact,
            List<String> references) {
    }

    /** Outcome of attempting to parse a document. */
    record Outcome(ParsedPage page, Status status) {
    }

    enum Status {
        OK,
        MISSING_CLASS_SECTION,
        NON_JAVADOC_HTML,
        UNRECOGNIZED_LAYOUT
    }

    static Outcome parse(Document doc) {
        boolean javadocGenerator = isJavadocGenerator(doc);
        Element classDescription = doc.selectFirst("section.class-description");
        Elements detailSections = doc.select("section.detail[id]");

        if (!javadocGenerator) {
            // No javadoc generator meta → either an old/unknown DOC layout, or a plain non-doc page.
            // The modern selectors (class-description/section.detail) are absent here by definition; a
            // pre-JDK-11 page is recognizable as documentation by its legacy method-summary table or a
            // frameset. A plain page with none of those is just non-javadoc HTML.
            if (looksLikeLegacyDocLayout(doc)) {
                return new Outcome(null, Status.UNRECOGNIZED_LAYOUT);
            }
            return new Outcome(null, Status.NON_JAVADOC_HTML);
        }
        // Generator IS javadoc. A genuine class page has either a class-description OR method detail
        // sections. A javadoc-generated NON-class page (index/allclasses/help/search) has neither.
        if (classDescription == null && detailSections.isEmpty()) {
            return new Outcome(null, Status.NON_JAVADOC_HTML);
        }

        String fqn = deriveFqn(doc);
        if (fqn == null || fqn.isBlank()) {
            // Could not establish the documented type — not a usable class page.
            return new Outcome(null, Status.UNRECOGNIZED_LAYOUT);
        }
        String simpleName = simpleName(fqn);

        boolean classBodyMissing = classDescription == null;
        String classBody = classDescription == null ? "" : blockText(classDescription.selectFirst("div.block"));
        Element classLineElement = classDescription == null ? doc.body() : classDescription;
        Integer classLine = lineOf(classLineElement);
        boolean classLineExact = lineIsExact(classLineElement);
        List<String> classRefs = classDescription == null
                ? List.of()
                : sameRootReferences(classDescription);

        List<MethodSection> methods = new ArrayList<>();
        for (Element section : detailSections) {
            MethodSection method = parseMethod(section);
            if (method != null) {
                methods.add(method);
            }
        }
        Status status = classBodyMissing ? Status.MISSING_CLASS_SECTION : Status.OK;
        return new Outcome(
                new ParsedPage(fqn, simpleName, classBody, classBodyMissing, classLine, classLineExact,
                        methods, classRefs),
                status);
    }

    private static MethodSection parseMethod(Element section) {
        String anchorId = section.id();
        if (anchorId == null || anchorId.isBlank()) {
            return null;
        }
        // Constructors (<init>) are out of v1 method scope — skip with NO diagnostic.
        String unescapedName = beforeParen(anchorId);
        if (unescapedName.equals("<init>")) {
            return null;
        }
        Element block = section.selectFirst("div.block");
        String body = blockText(block);
        Element notes = section.selectFirst("dl.notes");
        String params = noteText(notes, "Parameters:");
        String returns = noteText(notes, "Returns:");
        String throwsDoc = noteText(notes, "Throws:");
        Integer line = lineOf(section);
        boolean lineExact = lineIsExact(section);
        List<String> refs = sameRootReferences(section);

        int paren = anchorId.indexOf('(');
        if (paren < 0 || !anchorId.endsWith(")")) {
            // Unparseable anchor: best-effort capture, no fabricated (...).
            return new MethodSection(anchorId, unescapedName, List.of(), false,
                    body, params, returns, throwsDoc, line, lineExact, refs);
        }
        String name = unescapedName;
        String inside = anchorId.substring(paren + 1, anchorId.length() - 1).trim();
        List<String> rawParams = inside.isEmpty()
                ? List.of()
                : splitTopLevel(inside);
        return new MethodSection(anchorId, name, rawParams, true,
                body, params, returns, throwsDoc, line, lineExact, refs);
    }

    /** Split a comma-separated param list at top level (no generic depth in javadoc anchors, but safe). */
    private static List<String> splitTopLevel(String inside) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < inside.length(); i++) {
            char c = inside.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            }
            if (c == ',' && depth == 0) {
                parts.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            parts.add(cur.toString().trim());
        }
        return parts;
    }

    private static String beforeParen(String anchorId) {
        int paren = anchorId.indexOf('(');
        String name = paren < 0 ? anchorId : anchorId.substring(0, paren);
        // Jsoup already HTML-unescapes attribute values, so &lt;init&gt; arrives as <init>.
        return name.trim();
    }

    /** A pre-JDK-11 / unknown javadoc layout: a legacy method-summary table or a frameset. */
    private static boolean looksLikeLegacyDocLayout(Document doc) {
        if (!doc.select("frameset, frame").isEmpty()) {
            return true;
        }
        for (Element caption : doc.select("table caption, table th, table .caption")) {
            if (caption.text().toLowerCase(java.util.Locale.ROOT).contains("method summary")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isJavadocGenerator(Document doc) {
        Element meta = doc.selectFirst("meta[name=generator]");
        if (meta == null) {
            return false;
        }
        String content = meta.attr("content");
        return content != null && content.toLowerCase(java.util.Locale.ROOT).startsWith("javadoc");
    }

    private static String deriveFqn(Document doc) {
        // simple name from the type-name-label (handles nested Outer.Inner), fallback to <title>.
        Element label = doc.selectFirst(".type-name-label");
        String typeName = label != null ? label.text().trim() : null;
        if (typeName == null || typeName.isBlank()) {
            Element title = doc.selectFirst("title");
            typeName = title != null ? title.text().trim() : null;
        }
        if (typeName == null || typeName.isBlank()) {
            return null;
        }
        // package from the breadcrumb anchor to package-summary.html.
        String pkg = "";
        Element pkgAnchor = doc.selectFirst("a[href$=package-summary.html]");
        if (pkgAnchor != null) {
            pkg = pkgAnchor.text().trim();
        }
        // type-name-label already renders nested types dotted (Outer.Inner).
        return pkg.isBlank() ? typeName : pkg + "." + typeName;
    }

    private static String simpleName(String fqn) {
        int lastDot = fqn.lastIndexOf('.');
        return lastDot < 0 ? fqn : fqn.substring(lastDot + 1);
    }

    private static String blockText(Element block) {
        return block == null ? "" : block.text();
    }

    /**
     * Text of the {@code dd} following the {@code dt} whose label matches (Parameters:/Returns:/Throws:).
     * Joins multiple {@code dd}s (e.g. one per parameter) with "; ".
     */
    private static String noteText(Element notes, String label) {
        if (notes == null) {
            return "";
        }
        List<String> values = new ArrayList<>();
        Elements dts = notes.select("dt");
        for (Element dt : dts) {
            if (label.equalsIgnoreCase(dt.text().trim())) {
                Element sib = dt.nextElementSibling();
                while (sib != null && "dd".equalsIgnoreCase(sib.tagName())) {
                    String text = sib.text().trim();
                    if (!text.isEmpty()) {
                        values.add(text);
                    }
                    sib = sib.nextElementSibling();
                }
            }
        }
        return String.join("; ", values);
    }

    /**
     * Raw same-root reference targets (the {@code .html} file name of each non-external anchor inside
     * the element). External (absolute http(s) / {@code class=external-link}) anchors are ignored.
     * De-duplicated, insertion-ordered.
     */
    private static List<String> sameRootReferences(Element scope) {
        Set<String> targets = new LinkedHashSet<>();
        for (Element a : scope.select("a[href]")) {
            String href = a.attr("href");
            if (href == null || href.isBlank()) {
                continue;
            }
            if (a.hasClass("external-link")) {
                continue;
            }
            String lower = href.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("http://") || lower.startsWith("https://") || href.startsWith("//")) {
                continue;
            }
            // Only same-root class references end in .html (strip any #anchor / query).
            String path = href;
            int hash = path.indexOf('#');
            if (hash >= 0) {
                path = path.substring(0, hash);
            }
            if (!path.toLowerCase(java.util.Locale.ROOT).endsWith(".html")) {
                continue;
            }
            // Skip structural anchors (package-summary, package-tree, etc.) — only type pages.
            String fileName = path.substring(path.lastIndexOf('/') + 1);
            if (fileName.startsWith("package-") || fileName.equals("index.html")
                    || fileName.startsWith("allclasses") || fileName.startsWith("allpackages")
                    || fileName.equals("overview-summary.html") || fileName.equals("overview-tree.html")
                    || fileName.equals("help-doc.html") || fileName.equals("search.html")) {
                continue;
            }
            targets.add(path);
        }
        return new ArrayList<>(targets);
    }

    private static Integer lineOf(Element element) {
        if (element == null) {
            return null;
        }
        if (element.sourceRange() != null && element.sourceRange().isTracked()) {
            return element.sourceRange().start().lineNumber();
        }
        // Nearest tracked ancestor.
        Element parent = element.parent();
        while (parent != null) {
            if (parent.sourceRange() != null && parent.sourceRange().isTracked()) {
                return parent.sourceRange().start().lineNumber();
            }
            parent = parent.parent();
        }
        return null;
    }

    /** Whether the line for {@code element} came from the element itself (tracked) vs an ancestor/absent. */
    private static boolean lineIsExact(Element element) {
        return element != null && element.sourceRange() != null && element.sourceRange().isTracked();
    }

    /** Resolve a same-root anchor target (file path) to a candidate dotted FQN given the source FQN. */
    static String resolveReferenceFqn(String hrefPath, String sourceFqn) {
        // hrefPath is relative to the source page's directory. The package prefix is the source FQN's
        // package; a "../" climbs a package level. Build the target FQN from the resolved relative path.
        String sourcePackage = packageOf(sourceFqn);
        List<String> pkgSegments = sourcePackage.isEmpty()
                ? new ArrayList<>()
                : new ArrayList<>(List.of(sourcePackage.split("\\.")));
        String path = hrefPath;
        while (path.startsWith("../")) {
            if (!pkgSegments.isEmpty()) {
                pkgSegments.remove(pkgSegments.size() - 1);
            }
            path = path.substring(3);
        }
        // Remaining path may contain pkg dirs then the file name.
        String[] segs = path.split("/");
        for (int i = 0; i < segs.length - 1; i++) {
            if (!segs[i].isEmpty()) {
                pkgSegments.add(segs[i]);
            }
        }
        String fileName = segs[segs.length - 1];
        if (fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".html")) {
            fileName = fileName.substring(0, fileName.length() - 5);
        }
        // The file name already renders nested types dotted (Outer.Inner.html → Outer.Inner).
        StringBuilder fqn = new StringBuilder();
        for (String seg : pkgSegments) {
            fqn.append(seg).append('.');
        }
        fqn.append(fileName);
        return fqn.toString();
    }

    private static String packageOf(String fqn) {
        // The package is the leading lowercase-segment run; but we cannot reliably split a dotted FQN
        // with nested types by case alone. Since the source FQN was built as pkg + "." + typeName and
        // typeName may itself be dotted (Outer.Inner), use the documented-type derivation: everything
        // up to the first Uppercase-initial segment is the package.
        String[] segs = fqn.split("\\.");
        StringBuilder pkg = new StringBuilder();
        for (String seg : segs) {
            if (!seg.isEmpty() && Character.isUpperCase(seg.charAt(0))) {
                break;
            }
            if (pkg.length() > 0) {
                pkg.append('.');
            }
            pkg.append(seg);
        }
        return pkg.toString();
    }
}
