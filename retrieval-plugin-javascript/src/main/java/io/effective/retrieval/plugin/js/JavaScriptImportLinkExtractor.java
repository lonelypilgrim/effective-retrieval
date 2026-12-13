package io.effective.retrieval.plugin.js;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 057 US4 (D): emits {@code js.imports} links (js.file → js.file) by resolving
 * RELATIVE module specifiers captured in {@code moduleImports} (es6/require/dynamic)
 * against existing {@code js.file} artifacts. Bare specifiers stay metadata;
 * non-JS-family asset specifiers ({@code .css}/{@code .svg}/{@code .json}/…) are
 * skipped silently; unresolved JS/TS-family relatives emit
 * {@code javascript.import_unresolved} (INFO). Confidence INFERRED (research R3/R4).
 */
final class JavaScriptImportLinkExtractor {

    private static final String PRODUCER = "javascript";
    private static final String GENERATION_ID = "graph-1";
    /** Candidate suffixes for module resolution (research R3). */
    private static final List<String> FAMILY = List.of(".js", ".mjs", ".cjs", ".jsx", ".ts", ".tsx");
    private static final Set<String> FAMILY_SET = Set.copyOf(FAMILY);

    List<Link> extract(List<Artifact> jsFiles, Consumer<Diagnostic> sink) {
        if (jsFiles.isEmpty()) return List.of();
        Set<String> existing = new HashSet<>();
        Map<String, Artifact> byLocation = new HashMap<>();
        for (Artifact a : jsFiles) {
            if (a.sourceLocation() != null) {
                existing.add(a.sourceLocation());
                byLocation.put(a.sourceLocation(), a);
            }
        }

        List<Link> links = new ArrayList<>();
        for (Artifact importer : jsFiles) {
            List<Map<String, Object>> mods = moduleImports(importer);
            if (mods.isEmpty()) continue;
            Set<String> seenSpecs = new HashSet<>();
            Set<String> linkedTargets = new HashSet<>();
            for (Map<String, Object> mod : mods) {
                String spec = asString(mod.get("specifier"));
                if (spec == null) continue;
                if (!(spec.startsWith("./") || spec.startsWith("../"))) continue; // bare → metadata only
                if (!isJsTsFamilyOrExtensionless(spec)) continue;                   // asset → skip silently
                if (!seenSpecs.add(spec)) continue;                                  // dedup per (importer, specifier)
                int line = mod.get("line") instanceof Integer i ? i : 1;
                String resolved = resolve(importer.sourceLocation(), spec, existing);
                if (resolved == null) {
                    sink.accept(importUnresolved(importer.sourceLocation(), spec));
                    continue;
                }
                if (resolved.equals(importer.sourceLocation())) continue; // self-import
                Artifact target = byLocation.get(resolved);
                if (target == null || !linkedTargets.add(target.id())) continue;
                links.add(buildLink(importer, target, spec, resolved, line));
            }
        }
        return links;
    }

    private static Link buildLink(Artifact importer, Artifact target, String spec, String resolved, int line) {
        Evidence ev = new Evidence(PRODUCER, importer.sourceLocation(), line, line, "",
                "JS " + importer.id() + " imports " + spec, Confidence.INFERRED,
                EvidencePrecision.EXACT_LINE);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("specifier", spec);
        details.put("resolved", resolved);
        String linkId = importer.id() + ":" + JavaScriptRetrievalPlugin.LINK_IMPORTS + ":" + target.id();
        return new Link(linkId, importer.id(), target.id(),
                JavaScriptRetrievalPlugin.LINK_IMPORTS, Confidence.INFERRED,
                "JS imports " + spec, details, PRODUCER, GENERATION_ID, List.of(ev));
    }

    /** Resolves a relative specifier against the importer's project-root-relative directory. */
    private static String resolve(String importerLocation, String spec, Set<String> existing) {
        if (importerLocation == null) return null;
        String dir = importerLocation.contains("/")
                ? importerLocation.substring(0, importerLocation.lastIndexOf('/')) : "";
        String combined = normalizePath(dir, spec);
        if (existing.contains(combined)) return combined;
        for (String ext : FAMILY) {
            if (existing.contains(combined + ext)) return combined + ext;
        }
        for (String ext : FAMILY) {
            if (existing.contains(combined + "/index" + ext)) return combined + "/index" + ext;
        }
        return null;
    }

    private static String normalizePath(String dir, String spec) {
        String joined = dir.isEmpty() ? spec : dir + "/" + spec;
        Deque<String> stack = new ArrayDeque<>();
        for (String seg : joined.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) continue;
            if (seg.equals("..")) {
                if (!stack.isEmpty()) stack.pollLast();
            } else {
                stack.addLast(seg);
            }
        }
        return String.join("/", stack);
    }

    private static boolean isJsTsFamilyOrExtensionless(String spec) {
        int slash = spec.lastIndexOf('/');
        String name = slash >= 0 ? spec.substring(slash + 1) : spec;
        int dot = name.lastIndexOf('.');
        if (dot <= 0) return true; // extensionless (leading dot of "." handled by slash logic)
        return FAMILY_SET.contains(name.substring(dot).toLowerCase(Locale.ROOT));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> moduleImports(Artifact importer) {
        Object o = importer.fields().get("moduleImports");
        return o instanceof List<?> ? (List<Map<String, Object>>) o : List.of();
    }

    private static String asString(Object o) {
        return o instanceof String s ? s : null;
    }

    private static Diagnostic importUnresolved(String importerLocation, String spec) {
        return new Diagnostic("javascript.import_unresolved", DiagnosticSeverity.INFO,
                "Unresolved relative import '" + spec + "' in " + importerLocation,
                List.of(), importerLocation, List.of(),
                "Verify the imported module exists under a scanned root, or add its extension to javascript.extensions.",
                GENERATION_ID, PRODUCER,
                Map.of("path", String.valueOf(importerLocation), "specifier", spec));
    }
}
