package io.effective.retrieval.plugin.javadoc;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 160 — the Javadoc HTML plugin. Parses generated Javadoc HTML (Jsoup) into
 * {@code javadoc.class}/{@code javadoc.method} artifacts, bridges them to {@code java.*} via the EXACT
 * {@code documents} link (normalized erased-key lookup over the snapshot — NO runtime dep on
 * java-source), captures {@code @see}/{@code @link} as INFERRED {@code javadoc.references} links, and
 * stamps the minimal doc-trust substrate ({@code docKind/docStatus/docTrust}). Core MUST NOT depend on
 * this plugin.
 */
public class JavadocRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "javadoc";

    // Config keys + data-model defaults.
    static final String CFG_FILE_PATTERNS = "filePatterns";
    static final String CFG_ROOTS = "roots";
    static final String CFG_CLASS_BODY_CAP = "classBodyCharCap";
    static final String CFG_METHOD_BODY_CAP = "methodBodyCharCap";
    static final String CFG_FILE_BYTE_CAP = "fileByteCap";
    static final String CFG_REFERENCE_CAP = "referenceCap";

    static final int DEFAULT_CLASS_BODY_CAP = 5000;
    static final int DEFAULT_METHOD_BODY_CAP = 2000;
    static final long DEFAULT_FILE_BYTE_CAP = 2_000_000L;
    static final int DEFAULT_REFERENCE_CAP = 50;

    private static final Set<String> KNOWN_SETTINGS = Set.of(
            CFG_FILE_PATTERNS, CFG_ROOTS, CFG_CLASS_BODY_CAP, CFG_METHOD_BODY_CAP,
            CFG_FILE_BYTE_CAP, CFG_REFERENCE_CAP);

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, "0.1.0",
            List.of(), List.of(),
            List.of(JavadocArtifactFactory.KIND_CLASS, JavadocArtifactFactory.KIND_METHOD),
            List.of(JavadocLinkResolver.LINK_DOCUMENTS, JavadocLinkResolver.LINK_REFERENCES),
            JavadocDiagnosticCodes.all(),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of("javadoc.html-docs"),
            List.of(
                    new PluginConfigKey(CFG_FILE_PATTERNS, "list<string>", List.of("*.html"),
                            "File NAME glob patterns for Javadoc HTML pages (default: *.html)."),
                    new PluginConfigKey(CFG_ROOTS, "list<string>",
                            JavadocHtmlExtractor.DEFAULT_ROOTS,
                            "Javadoc root paths/dir-names to scan (default auto-detect: "
                                    + "target/site/apidocs, apidocs, javadoc)."),
                    new PluginConfigKey(CFG_CLASS_BODY_CAP, "number", DEFAULT_CLASS_BODY_CAP,
                            "Max chars of a class doc body before truncation (default 5000)."),
                    new PluginConfigKey(CFG_METHOD_BODY_CAP, "number", DEFAULT_METHOD_BODY_CAP,
                            "Max chars of a method doc body before truncation (default 2000)."),
                    new PluginConfigKey(CFG_FILE_BYTE_CAP, "number", DEFAULT_FILE_BYTE_CAP,
                            "Max bytes of a Javadoc HTML file before skip (default 2000000)."),
                    new PluginConfigKey(CFG_REFERENCE_CAP, "number", DEFAULT_REFERENCE_CAP,
                            "Max javadoc.references links per source artifact (default 50).")));

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> extract(projectRoot, context));
    }

    private List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        Config config = readConfig(context);
        JavadocHtmlExtractor extractor = new JavadocHtmlExtractor(
                config.roots, config.classBodyCharCap, config.methodBodyCharCap, config.fileByteCap);
        return extractor.extract(projectRoot, context::emit, context.pathAwareAcceptor(projectRoot));
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            context.budgetDiagnostics(JavadocDiagnosticCodes.DOCUMENTS_UNRESOLVED,
                    JavadocDiagnosticCodes.SAMPLE_LIMIT);
            context.budgetDiagnostics(JavadocDiagnosticCodes.DOCUMENTS_AMBIGUOUS,
                    JavadocDiagnosticCodes.SAMPLE_LIMIT);
            context.budgetDiagnostics(JavadocDiagnosticCodes.REFERENCE_UNRESOLVED,
                    JavadocDiagnosticCodes.SAMPLE_LIMIT);
            Config config = readConfig(context);
            JavadocLinkResolver resolver = new JavadocLinkResolver(config.referenceCap);
            return resolver.extract(context.artifacts(), context::emitBudgeted);
        });
    }

    @Override
    public String summarize(Artifact artifact) {
        return switch (artifact.kind()) {
            case JavadocArtifactFactory.KIND_CLASS -> "Javadoc class " + artifact.qualifiedName()
                    + firstSentence(artifact);
            case JavadocArtifactFactory.KIND_METHOD -> "Javadoc method " + artifact.qualifiedName()
                    + firstSentence(artifact);
            default -> artifact.summary();
        };
    }

    private static String firstSentence(Artifact artifact) {
        Object body = artifact.fields().get("docBody");
        if (!(body instanceof String s) || s.isBlank()) {
            return "";
        }
        int dot = s.indexOf('.');
        String sentence = dot >= 0 ? s.substring(0, dot + 1) : s;
        if (sentence.length() > 200) {
            sentence = sentence.substring(0, 200);
        }
        return " — " + sentence.trim();
    }

    private record Config(List<String> roots, int classBodyCharCap, int methodBodyCharCap,
            long fileByteCap, int referenceCap) {
    }

    @SuppressWarnings("unchecked")
    private Config readConfig(ExtractionContext context) {
        ProjectProfile profile = context.projectProfile();
        Map<String, Object> settings = Map.of();
        if (profile != null && profile.pluginSettings() != null) {
            Object scoped = profile.pluginSettings().get(PLUGIN_ID);
            if (scoped instanceof Map<?, ?> map) {
                settings = (Map<String, Object>) map;
            }
        }
        for (String key : settings.keySet()) {
            if (!KNOWN_SETTINGS.contains(key)) {
                context.emit(unknownSetting(key));
            }
        }
        List<String> roots = stringList(settings.get(CFG_ROOTS), JavadocHtmlExtractor.DEFAULT_ROOTS);
        int classCap = intOf(settings.get(CFG_CLASS_BODY_CAP), DEFAULT_CLASS_BODY_CAP);
        int methodCap = intOf(settings.get(CFG_METHOD_BODY_CAP), DEFAULT_METHOD_BODY_CAP);
        long byteCap = longOf(settings.get(CFG_FILE_BYTE_CAP), DEFAULT_FILE_BYTE_CAP);
        int refCap = intOf(settings.get(CFG_REFERENCE_CAP), DEFAULT_REFERENCE_CAP);
        return new Config(roots, classCap, methodCap, byteCap, refCap);
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringList(Object value, List<String> fallback) {
        if (value instanceof List<?> list && !list.isEmpty()) {
            return list.stream().map(String::valueOf).toList();
        }
        return fallback;
    }

    private static int intOf(Object value, int fallback) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }
        return fallback;
    }

    private static long longOf(Object value, long fallback) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }
        return fallback;
    }

    private static Diagnostic unknownSetting(String key) {
        return new Diagnostic(JavadocDiagnosticCodes.UNKNOWN_SETTING, DiagnosticSeverity.WARN,
                "Unknown pluginSettings.javadoc." + key + " key; ignored.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Remove or correct the key; supported keys: " + KNOWN_SETTINGS,
                "artifacts-1", JavadocDiagnosticCodes.PRODUCER, Map.of("key", key));
    }
}
