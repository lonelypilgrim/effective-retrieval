package io.effective.retrieval.plugin.jaxrs;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.ParseService;
import io.effective.retrieval.javaparse.constant.JavaConstantTable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 350 (FR-011) — mints one {@code jaxrs.application} per {@code @ApplicationPath} type.
 *
 * <p><b>Why the deployment prefix is a separate ARTIFACT and not a field on the endpoint.</b> A
 * prefix field would derive the endpoint's artifact in file X from the {@code @ApplicationPath} type
 * in file Y, which is exactly what {@code IncrementalCapabilities.PER_FILE_SAFE} forbids: X's cached
 * artifact would go stale whenever Y changed, silently, with nothing failing. Forfeiting the token
 * instead would force a full rebuild on every incremental re-index of every project — including
 * projects with no JAX-RS at all. Making it a separate artifact keeps both extractors per-file-safe
 * and turns the association into a LINK, and links are recomputed project-wide on every run, so they
 * cannot go stale. This is the shipped {@code db.table} shape: {@code MyBatisRetrievalPlugin} keeps
 * {@code PER_FILE_SAFE} for the same reason.
 *
 * <p>Feature 517 adds one sanctioned cross-file read: a path value written as a constant declared in
 * another file folds through the run's constant table. The token stays declared; a generation that
 * folds such a value records it, and the coordinator re-extracts the plugin over every file on the
 * next run until a generation reads no other file (FR-011, conditional per-file safety).
 *
 * <p>Measured, this costs little and buys little: Killbill and Syncope declare ZERO
 * {@code @ApplicationPath} types, Fineract one, CXF 29. It is kept because it is cheap and because a
 * consumer must be able to tell "mounted at the root" from "no declaration found".
 */
public class JaxrsApplicationArtifactExtractor {

    static final String KIND = "jaxrs.application";
    static final String PRODUCER = "jaxrs";

    /** FR-022: a BARE identifier, so a fully-qualified usage is not silently skipped. */
    static final String[] PARSE_NEEDLES = {"ApplicationPath"};

    private final ParserConfiguration parserConfiguration;

    public JaxrsApplicationArtifactExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    JaxrsApplicationArtifactExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        context.budgetDiagnostics(JaxrsDiagnostics.PATH_UNRESOLVED, JaxrsDiagnostics.SAMPLE_LIMIT);
        String generationId = JaxrsEndpointArtifactExtractor.generationId(context.projectProfile());
        ParseService parseService = ParseService.forRun(context);
        JavaConstantTable.Folder constants = JavaConstantTable.folder(projectRoot, context);
        List<Artifact> applications = new ArrayList<>();
        // FR-025c: a file reachable from two overlapping resolved source roots must be extracted
        // once. The endpoint extractor de-duplicates for the same reason; omitting it here would
        // mint the same jaxrs.application twice and let the coordinator merge duplicate ids.
        // (No corpus exhibits this: it needs nested source roots, which auto-detection refuses and
        // only a hand-written `retrieval-profile.yml` can express. JaxrsSourceFilesTest builds one.)
        java.util.Set<Path> seen = new java.util.LinkedHashSet<>();
        for (Path file : JaxrsSourceFiles.resolve(projectRoot, context)) {
            if (!seen.add(file.toAbsolutePath().normalize())) {
                continue;
            }
            String relativePath = JaxrsSourceFiles.relativize(projectRoot, file);
            try {
                CompilationUnit unit;
                if (parseService != null) {
                    if (!io.effective.retrieval.javaparse.SourceNeedles.containsAny(
                            file, parseService.parseMaxFileBytes(), PARSE_NEEDLES)) {
                        continue;
                    }
                    var parsed = parseService.parse(file);
                    if (parsed.skippedTooLarge()) {
                        // FR-025, symmetrically with the endpoint extractor. Folding a SIZE refusal
                        // into the same silent `continue` as a parse failure is the asymmetry that
                        // let 194 NiFi endpoints vanish; an oversized @ApplicationPath file would
                        // have been invisible in exactly the same way, and the endpoint extractor's
                        // own size diagnostic cannot cover it because that one requires an @Path
                        // needle.
                        // FR-025a applies here too: report only a file that is plausibly a JAX-RS
                        // APPLICATION. Without the narrowing this fires for every oversized file the
                        // broad needle set matches — the same noise the endpoint side already
                        // rejected — and, worse, it masked the endpoint side's own guard: a test
                        // collecting diagnostics from both extractors still saw the code with the
                        // endpoint emission deleted.
                        if (!io.effective.retrieval.javaparse.SourceNeedles.containsAny(file, 0, "ws.rs")
                                || !io.effective.retrieval.javaparse.SourceNeedles.containsAny(
                                        file, 0, "ApplicationPath")) {
                            continue;
                        }
                        context.budgetDiagnostics(JaxrsDiagnostics.FILE_TOO_LARGE,
                                JaxrsDiagnostics.SAMPLE_LIMIT);
                        context.emitBudgeted(JaxrsDiagnostics.of(JaxrsDiagnostics.FILE_TOO_LARGE,
                                "Application file " + relativePath + " was refused by the shared parse "
                                        + "seam for exceeding java-parse.parseMaxFileBytes; any "
                                        + "@ApplicationPath it declares is NOT in the index.",
                                relativePath, generationId,
                                Map.of("file", relativePath, "sizeBytes", java.nio.file.Files.size(file))));
                        continue;
                    }
                    if (!parsed.success() || parsed.compilationUnit().isEmpty()) {
                        continue;
                    }
                    unit = parsed.compilationUnit().orElseThrow();
                } else {
                    var result = new JavaParser(parserConfiguration).parse(file);
                    if (!result.isSuccessful() || result.getResult().isEmpty()) {
                        continue;
                    }
                    unit = result.getResult().orElseThrow();
                }
                List<Diagnostic> diagnostics = new ArrayList<>();
                applications.addAll(extractUnit(unit, relativePath, generationId, diagnostics,
                        expression -> constants.fold(expression, file)));
                diagnostics.forEach(context::emitBudgeted);
            } catch (IOException | RuntimeException ex) {
                // FR-023: never crash extraction.
            }
        }
        context.flushDiagnosticBudgets();
        return applications.stream().sorted(Comparator.comparing(Artifact::id)).toList();
    }

    /** Test seam: extract one already-parsed unit. */
    List<Artifact> extractUnit(CompilationUnit unit, String relativePath, String generationId,
            List<Diagnostic> diagnosticSink) {
        return extractUnit(unit, relativePath, generationId, diagnosticSink, JaxrsPathValue.Folder.withoutTable());
    }

    List<Artifact> extractUnit(CompilationUnit unit, String relativePath, String generationId,
            List<Diagnostic> diagnosticSink, JaxrsPathValue.Folder folder) {
        String packageName = unit.getPackageDeclaration().map(d -> d.getName().asString()).orElse("");
        List<Artifact> applications = new ArrayList<>();
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            Optional<AnnotationExpr> annotation =
                    JaxrsAnnotations.find(type, JaxrsAnnotations.APPLICATION_PATH);
            if (annotation.isEmpty()) {
                continue;
            }
            String typeFqn = JaxrsQualification.qualifiedName(type, packageName);
            JaxrsPathValue value = JaxrsAnnotations.valueOf(annotation.get(), folder);
            if (!(value instanceof JaxrsPathValue.Literal literal) || literal.templates().isEmpty()) {
                // FR-011a: a non-derivable value mints NOTHING. The refusal lives here rather than in
                // the link extractor, which never sees an artifact that was not minted — if this
                // class assumed the linker emitted it, the diagnostic would be silently dropped.
                // It reuses jaxrs.path.unresolved rather than taking a code of its own; only that
                // code counts toward SC-006, and its semantics ("a template ER could not derive")
                // are exactly right here.
                if (value instanceof JaxrsPathValue.NotDerivable notDerivable && !notDerivable.asWritten().isEmpty()) {
                    diagnosticSink.add(JaxrsDiagnostics.of(JaxrsDiagnostics.PATH_UNRESOLVED,
                            "Application path for " + typeFqn
                                    + " is not derivable from the source as written: " + notDerivable.asWritten()
                                    + " (" + notDerivable.reason() + ": " + notDerivable.operand() + ")",
                            relativePath, generationId,
                            JaxrsEndpointArtifactExtractor.withRefusal(Map.of("applicationType", typeFqn,
                                    "expression", notDerivable.asWritten()), notDerivable)));
                }
                continue;
            }
            String prefix = JaxrsPathComposition.normalize(literal.templates().getFirst());
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("applicationPath", prefix);
            fields.put("applicationType", typeFqn);
            fields.put("applicationPackage", packageName);
            String id = KIND + ":" + typeFqn;
            applications.add(new Artifact(id, KIND, "root", prefix, typeFqn,
                    "JAX-RS application " + prefix + " (" + typeFqn + ")",
                    String.join(" ", id, prefix, typeFqn), relativePath, fields, PRODUCER,
                    generationId, List.of(evidence(type, relativePath))));
        }
        return applications;
    }

    private static Evidence evidence(ClassOrInterfaceDeclaration type, String relativePath) {
        var range = type.getRange();
        if (range.isEmpty()) {
            return new Evidence(PRODUCER, relativePath, null, null, "",
                    "JAX-RS @ApplicationPath declaration", Confidence.EXACT, EvidencePrecision.FILE_LEVEL);
        }
        return new Evidence(PRODUCER, relativePath, range.get().begin.line, range.get().end.line, "",
                "JAX-RS @ApplicationPath declaration", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
    }
}
