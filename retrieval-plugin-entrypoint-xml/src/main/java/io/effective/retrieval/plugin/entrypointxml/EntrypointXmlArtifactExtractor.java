package io.effective.retrieval.plugin.entrypointxml;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import io.effective.retrieval.core.api.plugin.skip.SkipReceiptRules;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.AntPathMatcher;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import javax.xml.stream.XMLStreamException;

/**
 * Feature 261 (D-1a-i, FR-001/FR-002/FR-015/FR-017) — mints {@code entrypoint.profile} artifacts from XML
 * config elements matched by profile-declared rules. The minted artifact's kind is ALWAYS the literal
 * {@code entrypoint.profile} (a rule's optional {@code name} only labels the reason). The id is the FR-015
 * formula {@code entrypoint.profile:<fileRelPath>#<idVals joined by '+'>} with an absent attribute encoded as
 * the ASCII sentinel {@code ~none~}; a same-file id collision is resolved first-wins (rule-order then
 * document-order) with an {@code entrypoint.profile.duplicate_id} WARN. The artifact carries
 * {@code architecturalRole=role.entry}, optional {@code urlPatterns} from {@code urlAttribute}, the resolved
 * handler FQCN/method in {@code handlerType}/{@code handlerMethod} (consumed by the link extractor), and
 * INFERRED element-site evidence (1-based line) with a reason naming the matched element + rule. Per-file
 * malformed/blocked XML yields an {@code entrypoint.profile.parse_error} WARN while other files still process.
 */
public final class EntrypointXmlArtifactExtractor {

    static final String KIND = "entrypoint.profile";
    // Feature 262 (D-1a-ii) — the two new fixed kinds (declared statically in entrypointKinds()).
    static final String SERVICE_KIND = "entrypoint.profile.service";
    static final String SERVICE_ROUTE_KIND = "entrypoint.profile.service_route";
    static final String PRODUCER = "entrypoint-xml";
    static final String DEFAULT_GENERATION = "artifacts-1";
    static final String NONE_SENTINEL = "~none~";
    static final String PARSE_ERROR_CODE = "entrypoint.profile.parse_error";
    static final String DUPLICATE_ID_CODE = "entrypoint.profile.duplicate_id";
    static final long MAX_FILE_SIZE_BYTES = 10L * 1024L * 1024L;

    private final XmlSelectorMatcher matcher = new XmlSelectorMatcher();

    public List<Artifact> extract(Path projectRoot, ProjectProfile profile, Predicate<String> accept,
            Consumer<Diagnostic> sink) {
        EntrypointXmlConfig config = EntrypointXmlConfig.fromSettings(
                profile == null ? Map.of() : profile.pluginSettings(), sink);
        if (config.isEmpty()) {
            return List.of(); // FR-012: unconfigured → mint nothing, no error.
        }
        String generationId = generationId(profile);
        // file-scoped id → surviving artifact (first-wins across rule-order then doc-order).
        Map<String, Artifact> byId = new LinkedHashMap<>();
        Set<String> filesParsed = new LinkedHashSet<>();
        Set<String> filesFailed = new LinkedHashSet<>();

        for (EntrypointXmlRule rule : config.rules()) {
            for (Path file : matchingFiles(projectRoot, rule, accept)) {
                String relative = relativize(projectRoot, file);
                if (filesFailed.contains(relative)) {
                    continue; // already reported a parse error for this file.
                }
                List<XmlSelectorMatcher.Match> ruleMatches;
                try {
                    byte[] content = readBounded(file, relative, sink);
                    if (content == null) {
                        filesFailed.add(relative); // over-cap: do not retry under another rule.
                        continue;
                    }
                    ruleMatches = matcher.match(content, rule);
                    filesParsed.add(relative);
                } catch (XMLStreamException | IOException ex) {
                    sink.accept(parseErrorDiagnostic(relative, ex.getMessage(), generationId));
                    filesFailed.add(relative);
                    continue;
                }
                for (XmlSelectorMatcher.Match match : ruleMatches) {
                    // FR-003a: when a rule's handler OR join descriptor specifies a `childElement`, the route
                    // artifact is minted ONLY when a matching child element was actually found (the same
                    // predicate that resolves the handler/join). A rule whose handler `where` is on the
                    // matched element itself (NO childElement — the service-def shape) mints unconditionally:
                    // the engine `where` gates only the handler LINK, never the mint, so non-java services
                    // still mint for the typed terminal.
                    if (requiresChildElement(rule) && !match.childElementMatched()) {
                        continue; // no matching child → no route artifact (not even view-only request-maps).
                    }
                    mint(rule, relative, match, generationId, byId, sink);
                }
            }
        }
        return byId.values().stream().sorted(Comparator.comparing(Artifact::id)).toList();
    }

    /**
     * FR-003a — true iff the rule navigates ONE level to a child element (a join rule, or a handler rule with
     * a non-null {@code childElement}). For such rules the route artifact is gated on a matching child being
     * found; a no-{@code childElement} direct-handler rule (the service-def shape) mints unconditionally.
     */
    private static boolean requiresChildElement(EntrypointXmlRule rule) {
        return rule.isJoinRule() || rule.handler().childElement() != null;
    }

    private void mint(EntrypointXmlRule rule, String relativePath, XmlSelectorMatcher.Match match,
            String generationId, Map<String, Artifact> byId, Consumer<Diagnostic> sink) {
        String kind = rule.kind();
        String id = composeId(kind, relativePath, match.idValues());
        if (byId.containsKey(id)) {
            sink.accept(duplicateIdDiagnostic(id, relativePath, match.elementLine(), generationId));
            return; // first-wins.
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
        List<String> urlPatterns = List.of();
        if (match.urlValue() != null && !match.urlValue().isBlank()) {
            urlPatterns = List.of(match.urlValue());
            fields.put("urlPatterns", urlPatterns);
        }
        if (match.handler() != null) {
            fields.put("handlerType", match.handler().fqcn());
            if (match.handler().methodName() != null) {
                fields.put("handlerMethod", match.handler().methodName());
            }
            // Carry the handler element's TRUE line range so the link extractor records accurate evidence
            // for the handler element (the request-map evidence below spans the matched element instead).
            fields.put("handlerLineStart", match.handler().handlerLine());
            fields.put("handlerLineEnd", match.handler().handlerEndLine());
        }
        // Feature 262: the service-route shape persists the joined service name (read by the join extractor);
        // the service shape persists engine + declaredTarget (read by the typed terminal). The composite id's
        // last id-attr is the service name for the service kind, so `name` is also that join key.
        if (match.serviceName() != null) {
            fields.put("serviceName", match.serviceName());
        }
        if (match.engine() != null) {
            fields.put("engine", match.engine());
        }
        if (match.declaredTarget() != null) {
            fields.put("declaredTarget", match.declaredTarget());
        }
        String label = rule.name() == null || rule.name().isBlank() ? rule.element() : rule.name();
        String reason = "matched " + rule.element() + " via rule " + label;
        // FR-017 / constitution III: record the matched element's TRUE start..end range (never fabricate an
        // end line); for a single-line element the StAX end line equals the start line.
        Evidence evidence = new Evidence(PRODUCER, relativePath, match.elementLine(), match.elementEndLine(),
                "", reason, Confidence.INFERRED, EvidencePrecision.EXACT_RANGE);
        String name = urlPatterns.isEmpty() ? composeName(match.idValues()) : urlPatterns.get(0);
        String qualifiedName = relativePath + "#" + name;
        // Feature 511 (FR-001/FR-002): the handler's class value is in the text and the summary whenever there is
        // a handler (readHandler only returns one with a non-blank, trimmed class). A class-only handler leaves
        // the method slot empty and its summary has no '#'; a full or absent handler gives the 510 bytes.
        XmlSelectorMatcher.HandlerMatch handler = match.handler();
        String handlerClass = handler == null ? "" : handler.fqcn();
        String handlerMethod = handler == null || handler.methodName() == null ? "" : handler.methodName();
        String searchable = String.join(" ", id, name, String.join(" ", urlPatterns), handlerClass, handlerMethod,
                match.serviceName() == null ? "" : match.serviceName());
        String summary = "XML-config entrypoint " + name + (handler == null ? ""
                : " → " + handlerClass + (handler.methodName() == null ? "" : "#" + handlerMethod))
                + (match.serviceName() == null ? "" : " invokes service " + match.serviceName());
        byId.put(id, new Artifact(id, kind, "root", name, qualifiedName, summary, searchable,
                relativePath + ":L" + match.elementLine(), fields, PRODUCER, generationId,
                List.of(evidence)));
    }

    private static String composeId(String kind, String relativePath, List<String> idValues) {
        List<String> encoded = new ArrayList<>(idValues.size());
        for (String value : idValues) {
            encoded.add(value == null || value.isEmpty() ? NONE_SENTINEL : value);
        }
        return kind + ":" + relativePath + "#" + String.join("+", encoded);
    }

    private static String composeName(List<String> idValues) {
        List<String> encoded = new ArrayList<>(idValues.size());
        for (String value : idValues) {
            encoded.add(value == null || value.isEmpty() ? NONE_SENTINEL : value);
        }
        return String.join("+", encoded);
    }

    private List<Path> matchingFiles(Path projectRoot, EntrypointXmlRule rule, Predicate<String> accept) {
        List<AntPathMatcher> globs = rule.files().stream().map(AntPathMatcher::new).toList();
        if (globs.isEmpty() || !Files.exists(projectRoot)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(projectRoot)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> {
                        String rel = relativize(projectRoot, p);
                        return globs.stream().anyMatch(g -> g.matches(rel))
                                && (accept == null || accept.test(rel));
                    })
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private byte[] readBounded(Path file, String relativePath, Consumer<Diagnostic> sink)
            throws IOException {
        long size = Files.size(file);
        if (size > MAX_FILE_SIZE_BYTES) {
            sink.accept(new Diagnostic(PARSE_ERROR_CODE, DiagnosticSeverity.WARN,
                    "Skipped XML config " + relativePath + ": size " + size + " exceeds cap "
                            + MAX_FILE_SIZE_BYTES, List.of(), relativePath, List.of(),
                    "Reduce file size or relocate; this file was not parsed.", DEFAULT_GENERATION, PRODUCER,
                    // Feature 533 (T020): the code is the parse-error one, so skipReason says what the skip was.
                    Map.of("path", relativePath, "observedSize", size, "cap", MAX_FILE_SIZE_BYTES,
                            SkipReceiptRules.SKIP_REASON, SkipCategory.TOO_LARGE.wire())));
            return null;
        }
        return Files.readAllBytes(file);
    }

    private static Diagnostic parseErrorDiagnostic(String relativePath, String reason, String generationId) {
        return new Diagnostic(PARSE_ERROR_CODE, DiagnosticSeverity.WARN,
                "Failed to parse XML config " + relativePath + ": " + reason, List.of(), relativePath,
                List.of(), "Verify the file is well-formed XML (DTDs/external entities are disabled) and "
                        + "readable; skipping this file.", generationId, PRODUCER,
                Map.of("path", relativePath));
    }

    private static Diagnostic duplicateIdDiagnostic(String id, String relativePath, int line,
            String generationId) {
        return new Diagnostic(DUPLICATE_ID_CODE, DiagnosticSeverity.WARN,
                "Duplicate entrypoint id " + id + " at " + relativePath + " line " + line
                        + "; the first (rule-order, document-order) match wins and this one is dropped.",
                List.of(id), relativePath, List.of(),
                "Add a disambiguating attribute to idAttributes or remove the duplicate config element.",
                generationId, PRODUCER, Map.of("id", id, "path", relativePath, "line", line));
    }

    private static String relativize(Path projectRoot, Path file) {
        try {
            return projectRoot.toAbsolutePath().normalize()
                    .relativize(file.toAbsolutePath().normalize())
                    .toString().replace('\\', '/');
        } catch (IllegalArgumentException ex) {
            return file.toString().replace('\\', '/');
        }
    }

    private static String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
    }
}
