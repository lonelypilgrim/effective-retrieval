package io.effective.retrieval.plugin.freemarker;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Emits {@code template.loads_js} links from {@code ftl.template} artifacts to
 * {@code js.file} artifacts referenced by their {@code <script src="...">} tags
 * (D13 follow-up to feature 049 — bundled with 045's JavaScript plugin so the
 * link extractor can match against real js.file artifacts).
 *
 * <p>Per D11: evidence sourcePath/lineStart point at the template's {@code <script>}
 * tag line; producer is "freemarker" (template owner per D2).
 *
 * <p>Matching mirrors {@link FreeMarkerReverseLinkExtractor}'s endsWith strategy
 * against the template's existing {@code fields["scriptRefs"]} field (populated
 * by {@link FreeMarkerTemplateExtractor}).
 */
final class FreeMarkerJsLinkExtractor {

    private static final String PRODUCER = "freemarker";
    private static final String GENERATION_ID = "graph-1";
    static final String LINK_TEMPLATE_LOADS_JS = "template.loads_js";

    /** FreeMarker interpolation/directive forms that can prefix a {@code <script src>} value. */
    private static final List<Pattern> BUILTIN_INTERPOLATION = List.of(
            Pattern.compile("^\\$\\{.*?\\}"),   // ${...}
            Pattern.compile("^#\\{.*?\\}"),     // #{...}
            Pattern.compile("^<#.*?>"),         // <#...> directive
            Pattern.compile("^<@.*?>"));        // <@...> user-directive

    List<Link> extract(List<Artifact> templates, List<Artifact> jsFiles) {
        return extract(templates, jsFiles, List.of());
    }

    @SuppressWarnings("unchecked")
    List<Link> extract(List<Artifact> templates, List<Artifact> jsFiles,
                       List<String> extraInterpolationPrefixes) {
        if (templates.isEmpty() || jsFiles.isEmpty()) {
            return List.of();
        }
        List<Pattern> interpolation = compilePatterns(extraInterpolationPrefixes);
        List<Link> links = new ArrayList<>();
        for (Artifact template : templates) {
            Object scriptRefsRaw = template.fields().get("scriptRefs");
            if (!(scriptRefsRaw instanceof List<?> refs)) continue;
            Set<String> emitted = new LinkedHashSet<>();
            for (Object refRaw : refs) {
                if (!(refRaw instanceof Map<?, ?> ref)) continue;
                Object srcObj = ref.get("src");
                if (srcObj == null) continue;
                String src = String.valueOf(srcObj);
                if (src.isBlank() || src.startsWith("http://") || src.startsWith("https://")
                        || src.startsWith("//")) {
                    continue; // External URL — not a local js.file artifact.
                }
                String normalized = stripInterpolationPrefix(src, interpolation);
                if (normalized.isBlank() || normalized.endsWith("/")) {
                    // Empty-remainder guard: e.g. <@spring.url '/js/x.js'/> (path inside
                    // the expression) strips to empty — do NOT let "" endsWith-match every js.file.
                    continue;
                }
                Object lineObj = ref.get("line");
                int line = lineObj instanceof Integer i ? i : 1;
                for (Artifact jsFile : jsFiles) {
                    String loc = jsFile.sourceLocation();
                    if (loc == null) continue;
                    if (!loc.endsWith(normalized)) continue;
                    if (!emitted.add(jsFile.id())) continue;
                    Evidence evidence = new Evidence(PRODUCER, template.sourceLocation(),
                            line, line, "",
                            "Template " + template.sourceLocation() + " loads " + jsFile.id(),
                            Confidence.INFERRED, EvidencePrecision.EXACT_LINE);
                    String linkId = template.id() + ":" + LINK_TEMPLATE_LOADS_JS + ":" + jsFile.id();
                    links.add(new Link(linkId, template.id(), jsFile.id(),
                            LINK_TEMPLATE_LOADS_JS, Confidence.INFERRED,
                            "Template loads JS " + src,
                            Map.of("scriptSrc", src),
                            PRODUCER, GENERATION_ID, List.of(evidence)));
                }
            }
        }
        return links;
    }

    private static List<Pattern> compilePatterns(List<String> extra) {
        if (extra == null || extra.isEmpty()) {
            return BUILTIN_INTERPOLATION;
        }
        List<Pattern> all = new ArrayList<>(BUILTIN_INTERPOLATION);
        for (String p : extra) {
            if (p == null || p.isBlank()) continue;
            try {
                all.add(Pattern.compile(p));
            } catch (RuntimeException ignored) {
                // Invalid operator-supplied pattern: skip it; built-ins still apply.
            }
        }
        return all;
    }

    /**
     * Deterministically strips leading interpolation expressions (FreeMarker built-ins
     * plus operator patterns) and one leading slash from a {@code <script src>} value,
     * so interpolated paths like {@code ${ctxPath}/js/app.js} reduce to {@code js/app.js}
     * before suffix matching. See specs/057-javascript-graph-connectivity research R1.
     */
    static String stripInterpolationPrefix(String src, List<Pattern> patterns) {
        String s = src;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Pattern p : patterns) {
                Matcher m = p.matcher(s);
                if (m.lookingAt()) {
                    s = s.substring(m.end());
                    if (s.startsWith("/")) s = s.substring(1);
                    changed = true;
                    break;
                }
            }
        }
        if (s.startsWith("/")) s = s.substring(1);
        return s;
    }
}
