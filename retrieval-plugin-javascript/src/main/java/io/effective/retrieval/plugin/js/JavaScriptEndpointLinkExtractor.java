package io.effective.retrieval.plugin.js;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 057 US2 (B): emits {@code js.calls_endpoint} links from a {@code js.file}'s
 * {@code ajaxUrls} to any endpoint-bearing artifact, driven by the configurable
 * {@code pluginSettings.javascript.endpointKinds} map (artifact kind → request-path
 * field), default {@code {"struts.action":"path"}}. Generic by construction —
 * lights up for a future Spring-MVC/JAX-RS endpoint plugin without code change.
 *
 * <p>Matching (research R2): drop query/fragment, strip configured
 * {@code contextPathPrefixes}, then match at a {@code /}-segment boundary
 * (equals or endsWith {@code "/" + path}). Confidence INFERRED on Link and
 * Evidence (D10); producer {@code javascript} (D11).
 */
final class JavaScriptEndpointLinkExtractor {

    private static final String PRODUCER = "javascript";
    private static final String GENERATION_ID = "graph-1";
    private static final Map<String, String> DEFAULT_ENDPOINT_KINDS = Map.of("struts.action", "path");

    List<Link> extract(List<Artifact> jsFiles, List<Artifact> allArtifacts,
                       ProjectProfile profile, Consumer<Diagnostic> sink) {
        if (jsFiles.isEmpty()) return List.of();
        Map<String, Object> js = jsSettings(profile);
        Map<String, String> endpointKinds = readEndpointKinds(js, sink);
        List<String> contextPrefixes = readContextPrefixes(js, sink);
        if (endpointKinds.isEmpty()) return List.of();

        List<Artifact> endpoints = new ArrayList<>();
        for (Artifact a : allArtifacts) {
            if (endpointKinds.containsKey(a.kind())) endpoints.add(a);
        }
        if (endpoints.isEmpty()) return List.of();

        List<Link> links = new ArrayList<>();
        for (Artifact jsFile : jsFiles) {
            List<Map<String, Object>> ajaxUrls = ajaxUrls(jsFile);
            if (ajaxUrls.isEmpty()) continue;
            // FR-007: evidence is the FIRST (lowest-line) matching ajax call — sort defensively
            // so the result does not depend on the field's insertion order.
            ajaxUrls = new ArrayList<>(ajaxUrls);
            ajaxUrls.sort((x, y) -> Integer.compare(lineOf(x), lineOf(y)));
            Set<String> linkedEndpointIds = new LinkedHashSet<>();
            for (Map<String, Object> ajax : ajaxUrls) {
                String rawUrl = asString(ajax.get("url"));
                if (rawUrl == null) continue;
                String url = normalizeUrl(rawUrl, contextPrefixes);
                if (url.isBlank() || url.equals("/")) continue;
                int line = ajax.get("line") instanceof Integer i ? i : 1;
                for (Artifact endpoint : endpoints) {
                    String field = endpointKinds.get(endpoint.kind());
                    String endpointPath = asString(endpoint.fields().get(field));
                    if (endpointPath == null) continue; // absent or non-string path field
                    String p = endpointPath.startsWith("/") ? endpointPath.substring(1) : endpointPath;
                    if (p.isBlank()) continue; // empty or "/" endpoint
                    boolean match = url.equals("/" + p) || url.equals(p) || url.endsWith("/" + p);
                    if (!match) continue;
                    if (!linkedEndpointIds.add(endpoint.id())) continue; // one link per (js, endpoint)
                    links.add(buildLink(jsFile, endpoint, url, endpointPath, line));
                }
            }
        }
        return links;
    }

    private static Link buildLink(Artifact jsFile, Artifact endpoint, String url,
                                  String endpointPath, int line) {
        Evidence ev = new Evidence(PRODUCER, jsFile.sourceLocation(), line, line, "",
                "JS " + jsFile.id() + " calls endpoint " + endpointPath, Confidence.INFERRED,
                EvidencePrecision.EXACT_LINE);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("url", url);
        details.put("endpointPath", endpointPath);
        details.put("endpointKind", endpoint.kind());
        String linkId = jsFile.id() + ":" + JavaScriptRetrievalPlugin.LINK_CALLS_ENDPOINT + ":" + endpoint.id();
        return new Link(linkId, jsFile.id(), endpoint.id(),
                JavaScriptRetrievalPlugin.LINK_CALLS_ENDPOINT, Confidence.INFERRED,
                "JS calls endpoint " + url, details, PRODUCER, GENERATION_ID, List.of(ev));
    }

    private static String normalizeUrl(String raw, List<String> prefixes) {
        String u = raw;
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        int h = u.indexOf('#');
        if (h >= 0) u = u.substring(0, h);
        for (String pre : prefixes) {
            if (!pre.isBlank() && u.startsWith(pre)) {
                u = u.substring(pre.length());
                break;
            }
        }
        return u;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsSettings(ProjectProfile profile) {
        if (profile == null || profile.pluginSettings() == null) return Map.of();
        Object o = profile.pluginSettings().get(JavaScriptRetrievalPlugin.PLUGIN_ID);
        return o instanceof Map<?, ?> ? (Map<String, Object>) o : Map.of();
    }

    private static Map<String, String> readEndpointKinds(Map<String, Object> js, Consumer<Diagnostic> sink) {
        Object raw = js.get("endpointKinds");
        if (raw == null) return DEFAULT_ENDPOINT_KINDS;
        if (!(raw instanceof Map<?, ?> m)) {
            sink.accept(malformed("endpointKinds", raw));
            return DEFAULT_ENDPOINT_KINDS;
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            if (e.getKey() instanceof String k && e.getValue() instanceof String v
                    && !k.isBlank() && !v.isBlank()) {
                out.put(k, v);
            }
        }
        if (out.isEmpty()) {
            sink.accept(malformed("endpointKinds", raw));
            return DEFAULT_ENDPOINT_KINDS;
        }
        return out;
    }

    private static List<String> readContextPrefixes(Map<String, Object> js, Consumer<Diagnostic> sink) {
        Object raw = js.get("contextPathPrefixes");
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> l)) {
            sink.accept(malformed("contextPathPrefixes", raw));
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object o : l) {
            if (o instanceof String s && !s.isBlank()) out.add(s);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> ajaxUrls(Artifact jsFile) {
        Object o = jsFile.fields().get("ajaxUrls");
        return o instanceof List<?> ? (List<Map<String, Object>>) o : List.of();
    }

    private static String asString(Object o) {
        return o instanceof String s ? s : null;
    }

    private static int lineOf(Map<String, Object> ajax) {
        return ajax.get("line") instanceof Integer i ? i : 1;
    }

    private static Diagnostic malformed(String key, Object value) {
        return new Diagnostic("javascript.malformed_settings", DiagnosticSeverity.WARN,
                "javascript." + key + " is malformed: " + value + " — using default",
                List.of(), "retrieval-profile.yml", List.of(),
                "Set javascript." + key + " to the documented type.",
                GENERATION_ID, PRODUCER, Map.of("rejectedValue", String.valueOf(value)));
    }
}
