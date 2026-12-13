package io.effective.retrieval.plugin.xmlfallback;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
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
 * Feature 294 — glob walk + per-file orchestration for {@code xml.element} artifacts.
 */
public final class XmlFallbackArtifactExtractor {

    static final String KIND = "xml.element";
    static final String PRODUCER = "xml-fallback";
    static final String DEFAULT_GENERATION = "artifacts-1";
    static final String PARSE_ERROR_CODE = "xml-fallback.parse_error";
    static final String FILE_TOO_LARGE_CODE = "xml-fallback.file_too_large";
    static final String ELEMENT_CAP_CODE = "xml-fallback.element_cap";
    static final long MAX_FILE_SIZE_BYTES = 10L * 1024L * 1024L;

    private final XmlFallbackElementReader elementReader = new XmlFallbackElementReader();

    public List<Artifact> extract(Path projectRoot, ProjectProfile profile, Predicate<String> accept,
            Consumer<Diagnostic> sink) {
        XmlFallbackConfig config = XmlFallbackConfig.fromSettings(
                profile == null ? Map.of() : profile.pluginSettings(), sink);
        if (!config.isActive()) {
            return List.of();
        }
        String generationId = generationId(profile);
        Map<String, Artifact> byId = new LinkedHashMap<>();
        Set<String> filesParsed = new LinkedHashSet<>();
        for (Path file : matchingFiles(projectRoot, config.files(), accept)) {
            String relative = relativize(projectRoot, file);
            if (filesParsed.contains(relative)) {
                continue;
            }
            filesParsed.add(relative);
            try {
                byte[] content = readBounded(file, relative, sink, generationId);
                if (content == null) {
                    continue;
                }
                XmlFallbackElementReader.ParseOutcome outcome = elementReader.parse(
                        content, config.maxElementsPerFile(), config.redactPatterns());
                for (XmlFallbackElementReader.ElementRecord record : outcome.minted()) {
                    Artifact artifact = toArtifact(relative, record, generationId);
                    byId.putIfAbsent(artifact.id(), artifact);
                }
                if (outcome.capReached()) {
                    sink.accept(elementCapDiagnostic(relative, config.maxElementsPerFile(), generationId));
                }
            } catch (XMLStreamException ex) {
                sink.accept(parseErrorDiagnostic(relative, ex.getMessage(), generationId));
            } catch (IOException ex) {
                sink.accept(parseErrorDiagnostic(relative, ex.getMessage(), generationId));
            }
        }
        return byId.values().stream().sorted(Comparator.comparing(Artifact::id)).toList();
    }

    private Artifact toArtifact(String relativePath, XmlFallbackElementReader.ElementRecord record,
            String generationId) {
        String id = KIND + ":" + relativePath + "#" + record.path() + "[" + record.ordinal() + "]";
        String qualifiedName = relativePath + "#" + record.path() + "[" + record.ordinal() + "]";
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("tag", record.tag());
        fields.put("path", record.path());
        fields.put("attributeNames", record.attributeNames());
        fields.put("attributes", new LinkedHashMap<>(record.attributes()));
        fields.put("text", record.text());
        String searchable = buildSearchableText(record);
        String summary = "XML element <" + record.tag() + "> at " + record.path();
        String reason = "generic XML fallback element <" + record.tag() + "> at " + record.path();
        Evidence evidence = new Evidence(PRODUCER, relativePath, record.startLine(), record.endLine(),
                "", reason, Confidence.HEURISTIC, EvidencePrecision.EXACT_RANGE);
        return new Artifact(id, KIND, "root", record.tag(), qualifiedName, summary, searchable,
                relativePath + ":L" + record.startLine(), fields, PRODUCER, generationId, List.of(evidence));
    }

    static String buildSearchableText(XmlFallbackElementReader.ElementRecord record) {
        List<String> parts = new ArrayList<>();
        parts.add(record.tag());
        parts.addAll(record.attributeNames());
        parts.addAll(record.attributes().values());
        if (!record.text().isBlank()) {
            parts.add(record.text());
        }
        return String.join(" ", parts);
    }

    private List<Path> matchingFiles(Path projectRoot, List<String> globs, Predicate<String> accept) {
        List<AntPathMatcher> matchers = globs.stream().map(AntPathMatcher::new).toList();
        if (matchers.isEmpty() || !Files.isDirectory(projectRoot)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(projectRoot)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> {
                        String rel = relativize(projectRoot, p);
                        return matchers.stream().anyMatch(m -> m.matches(rel))
                                && (accept == null || accept.test(rel));
                    })
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    private byte[] readBounded(Path file, String relativePath, Consumer<Diagnostic> sink, String generationId)
            throws IOException {
        long size = Files.size(file);
        if (size > MAX_FILE_SIZE_BYTES) {
            sink.accept(new Diagnostic(FILE_TOO_LARGE_CODE, DiagnosticSeverity.WARN,
                    "Skipped XML file " + relativePath + ": size " + size + " exceeds cap "
                            + MAX_FILE_SIZE_BYTES,
                    List.of(), relativePath, List.of(),
                    "Reduce file size or narrow globs; this file was not parsed.",
                    generationId, PRODUCER,
                    Map.of("path", relativePath, "observedSize", size, "cap", MAX_FILE_SIZE_BYTES)));
            return null;
        }
        return Files.readAllBytes(file);
    }

    private static Diagnostic parseErrorDiagnostic(String relativePath, String reason, String generationId) {
        return new Diagnostic(PARSE_ERROR_CODE, DiagnosticSeverity.WARN,
                "Failed to parse XML file " + relativePath + ": " + reason,
                List.of(), relativePath, List.of(),
                "Verify the file is well-formed XML (DTDs/external entities are disabled) and readable.",
                generationId, PRODUCER, Map.of("path", relativePath));
    }

    private static Diagnostic elementCapDiagnostic(String relativePath, int cap, String generationId) {
        return new Diagnostic(ELEMENT_CAP_CODE, DiagnosticSeverity.WARN,
                "Element cap reached for " + relativePath + ": minted " + cap + " of " + cap,
                List.of(), relativePath, List.of(),
                "Raise pluginSettings.xml-fallback.maxElementsPerFile or narrow globs.",
                generationId, PRODUCER,
                Map.of("path", relativePath, "minted", cap, "cap", cap));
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
