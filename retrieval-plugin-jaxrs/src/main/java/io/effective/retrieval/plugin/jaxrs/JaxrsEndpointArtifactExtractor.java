package io.effective.retrieval.plugin.jaxrs;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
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

/**
 * Feature 350 — mints {@code jaxrs.endpoint}.
 *
 * <p><b>This class CONSUMES {@link JaxrsQualification} and restates none of its rules.</b> Which
 * types are roots, which methods are designator methods, which are locators, how a template
 * composes, whether a value is derivable, and how inheritance resolves are all decided there. What
 * lives here is mint-time behaviour only: artifact construction, the field set, evidence, the
 * diagnostics, and the parse gate.
 *
 * <p>That division is load-bearing rather than tidy. The census calls the same qualification class,
 * so a rule restated here would make FR-001a either <em>false-pass</em> (census and mint both wrong,
 * agreeing with each other) or <em>false-fail</em> (both right, disagreeing on an artifact of the
 * duplication). Feature 349 shipped ten vacuous guards to exactly this shape.
 */
public class JaxrsEndpointArtifactExtractor {

    static final String KIND = "jaxrs.endpoint";
    static final String PRODUCER = "jaxrs";
    static final String DEFAULT_GENERATION = "artifacts-1";

    /**
     * FR-022 — byte-scan needles are <b>bare identifiers</b>, not {@code @Annotation} spellings.
     * A fully-qualified usage ({@code @jakarta.ws.rs.GET}) contains no {@code @GET} substring, and
     * the legal {@code @ GET} whitespace form contains none either, so a needle set spelled with the
     * {@code @} would drop those files silently. Bare identifiers also match the import line. A false
     * positive costs one parse and changes no output — feature 347's FR-025a.
     */
    static final String[] PARSE_NEEDLES = {
            "Path", "GET", "POST", "PUT", "DELETE", "HEAD", "OPTIONS", "PATCH"
    };

    private final ParserConfiguration parserConfiguration;

    public JaxrsEndpointArtifactExtractor() {
        this(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
    }

    JaxrsEndpointArtifactExtractor(ParserConfiguration parserConfiguration) {
        this.parserConfiguration = parserConfiguration;
    }

    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        context.budgetDiagnostics(JaxrsDiagnostics.PATH_UNRESOLVED, JaxrsDiagnostics.SAMPLE_LIMIT);
        context.budgetDiagnostics(JaxrsDiagnostics.SUBRESOURCE_LOCATOR, JaxrsDiagnostics.SAMPLE_LIMIT);
        context.budgetDiagnostics(JaxrsDiagnostics.ROOT_INTERFACE_DECLARED, JaxrsDiagnostics.SAMPLE_LIMIT);
        context.budgetDiagnostics(JaxrsDiagnostics.FILE_TOO_LARGE, JaxrsDiagnostics.SAMPLE_LIMIT);
        String generationId = generationId(context.projectProfile());
        ParseService parseService = ParseService.forRun(context);
        // Feature 517: @Path values fold through the run's shared constant table.
        JavaConstantTable.Folder constants = JavaConstantTable.folder(projectRoot, context);
        List<Artifact> endpoints = new ArrayList<>();
        // A file reachable from two overlapping resolved source roots would otherwise be extracted —
        // and diagnosed — twice.
        //
        // An earlier version of this comment justified the de-duplication with "15 oversized
        // candidates produced 32 refusal diagnostics on NiFi". **That attribution was false and is
        // withdrawn.** NiFi's walk yields 8,786 files with ZERO duplicates and its 620 resolved roots
        // contain no nested pair, so overlapping roots cannot have doubled anything there. What DID
        // produce 32 is unexplained and is left that way: "the manifest records each sampled
        // diagnostic in two places" was offered as a replacement mechanism, but 15 doubled is 30,
        // not 32, so it does not derive the number either and is withdrawn in turn. The
        // de-duplication is still correct — nested roots ARE expressible in a hand-written
        // `retrieval-profile.yml` — but it was never the cause of that number.
        java.util.Set<Path> seen = new java.util.LinkedHashSet<>();
        for (Path file : JaxrsSourceFiles.resolve(projectRoot, context)) {
            if (!seen.add(file.toAbsolutePath().normalize())) {
                continue;
            }
            endpoints.addAll(extractFile(projectRoot, file, generationId, parseService, context,
                    expression -> constants.fold(expression, file)));
        }
        // The budget bounds SAMPLES; the summary carries the TOTAL. Without this flush the samples
        // are capped at 20 per code and the true count is lost — which would make SC-006
        // unpublishable, since the whole point of counting `jaxrs.path.unresolved` is to state what
        // ROADMAP #189 is worth. Killbill emits 281 of them; a reader must see 281, not "20".
        context.flushDiagnosticBudgets();
        return endpoints.stream().sorted(Comparator.comparing(Artifact::id)).toList();
    }

    /** Test seam: extract one already-parsed unit, with no filesystem or context involved. */
    List<Artifact> extractUnit(CompilationUnit unit, String relativePath, String generationId,
            List<io.effective.retrieval.core.api.model.Diagnostic> diagnosticSink) {
        return extractUnit(unit, relativePath, generationId, diagnosticSink, JaxrsPathValue.Folder.withoutTable());
    }

    List<Artifact> extractUnit(CompilationUnit unit, String relativePath, String generationId,
            List<io.effective.retrieval.core.api.model.Diagnostic> diagnosticSink, JaxrsPathValue.Folder folder) {
        JaxrsQualification.Qualified qualified = JaxrsQualification.qualify(unit, folder);
        List<Artifact> endpoints = new ArrayList<>();

        for (JaxrsRoot root : qualified.roots()) {
            if (root.interfaceDeclared()) {
                // FR-008: ONE diagnostic per interface ROOT, not per designator method. Syncope has
                // 61 such interfaces carrying 325 methods between them; per-method emission would put
                // several hundred identical entries into a budget meant to carry signal.
                diagnosticSink.add(JaxrsDiagnostics.of(JaxrsDiagnostics.ROOT_INTERFACE_DECLARED,
                        "Root resource " + root.declaringTypeFqn() + " is declared on an INTERFACE. "
                                + "JAX-RS 3.6 does not make interface annotations portable; this fact "
                                + "rests on the deployed runtime binding them (CXF does).",
                        relativePath, generationId,
                        Map.of("rootType", root.declaringTypeFqn(), "rootDeclaration", "interface")));
            }
            for (JaxrsDesignatorMethod method : root.methods()) {
                endpoints.add(endpoint(root, method, relativePath, generationId, diagnosticSink));
            }
        }
        for (JaxrsQualification.Locator locator : qualified.locators()) {
            // FR-015: a sub-resource locator is not an endpoint in v1. The static return type may be
            // a lie — JAX-RS 3.4.1 dispatches on the DYNAMIC class — so any future recursion is
            // INFERRED at best, and the census publishes the frequency so that call is made on data.
            diagnosticSink.add(JaxrsDiagnostics.of(JaxrsDiagnostics.SUBRESOURCE_LOCATOR,
                    "Sub-resource locator " + locator.declaringTypeFqn() + "#"
                            + locator.methodSignature() + " is not minted as an endpoint in v1.",
                    relativePath, generationId,
                    Map.of("declaringType", locator.declaringTypeFqn(),
                            "method", locator.methodSignature())));
        }
        for (JaxrsInheritance.Conflict conflict : qualified.conflicts()) {
            // RC-006: the implementing type is a machine-readable FIELD, not just prose. A message
            // beginning "Method read()" is not locatable in a file that declares several types, and
            // an agent filtering diagnostics by type has nothing to filter on.
            diagnosticSink.add(JaxrsDiagnostics.of(JaxrsDiagnostics.METHOD_AMBIGUOUS_INHERITANCE,
                    conflict.implementingTypeFqn() + "#" + conflict.methodSignature()
                            + " inherits conflicting JAX-RS annotations from "
                            + String.join(", ", conflict.declaringTypeNames())
                            + "; JAX-RS 3.6 makes this implementation-specific, so no endpoint is minted.",
                    relativePath, generationId,
                    Map.of("implementingType", conflict.implementingTypeFqn(),
                            "method", conflict.methodSignature(),
                            "declaringTypes", conflict.declaringTypeNames())));
        }
        for (String method : qualified.multiDesignatorMethods()) {
            diagnosticSink.add(JaxrsDiagnostics.of(JaxrsDiagnostics.METHOD_MULTIPLE_DESIGNATORS,
                    "Method " + method + " carries two or more HTTP method designators, which is a "
                            + "JAX-RS specification error. Every designator is listed as written; "
                            + "none is chosen.",
                    relativePath, generationId, Map.of("method", method)));
        }
        return endpoints;
    }

    private Artifact endpoint(JaxrsRoot root, JaxrsDesignatorMethod method, String relativePath,
            String generationId, List<io.effective.retrieval.core.api.model.Diagnostic> diagnosticSink) {
        List<String> urlPatterns = JaxrsPathComposition.compose(root.pathValue(), method.pathValue());
        if (urlPatterns.isEmpty()) {
            // FR-014: the artifact is STILL minted — the handler fact is certain even when the
            // template is not — with an EMPTY urlPatterns and a diagnostic quoting the offending
            // expression verbatim. This is what makes Killbill's 243 unresolved templates a
            // countable, actionable gap rather than 243 silently missing routes, and the diagnostic
            // set is ROADMAP #189's work-list.
            JaxrsPathValue.NotDerivable unresolved = firstUnresolved(root, method);
            if (unresolved != null) {
                diagnosticSink.add(JaxrsDiagnostics.of(JaxrsDiagnostics.PATH_UNRESOLVED,
                        "Template for " + root.declaringTypeFqn() + "#" + method.signature()
                                + " is not derivable from the source as written: " + unresolved.asWritten()
                                + " (" + unresolved.reason() + ": " + unresolved.operand() + ")",
                        relativePath, generationId,
                        withRefusal(Map.of("declaringType", root.declaringTypeFqn(),
                                "method", method.signature(),
                                "expression", unresolved.asWritten()), unresolved)));
            }
        }
        // FR-010b: identity belongs to the VISITED root, so an interface method inherited by three
        // implementations yields three distinct endpoints rather than one merged id.
        String id = KIND + ":" + root.declaringTypeFqn() + "#" + method.signature();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("httpMethods", method.verbs());
        fields.put("urlPatterns", urlPatterns);
        // FR-012: HEAD is derivable from GET by JAX-RS 3.3.5 and is published in a DISTINCT field, so
        // the graph never claims a verb the source wrote. FR-012a: OPTIONS is deliberately absent —
        // it is a property of the URI served from every method sharing the template, so attaching it
        // to one handler would assert a relationship that does not exist.
        fields.put("derivedHttpMethods", method.verbs().contains("GET") ? List.of("HEAD") : List.of());
        fields.put("classLevelPath", classLevelPath(root));
        fields.put("handlerType", root.declaringTypeFqn());
        fields.put("handlerMethod", method.name());
        fields.put("rootDeclaration", root.declaration().fieldValue());
        fields.put("inheritedFrom", method.inheritedFrom());
        fields.put(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);

        String name = urlPatterns.isEmpty()
                ? root.declaringTypeFqn() + "#" + method.name()
                : String.join(",", urlPatterns);
        String searchable = String.join(" ", id, name, String.join(" ", urlPatterns),
                String.join(" ", method.verbs()), root.declaringTypeFqn(), method.name());
        return new Artifact(id, KIND, "root", name,
                root.declaringTypeFqn() + "#" + method.signature(),
                "JAX-RS endpoint " + (method.verbs().isEmpty() ? "ALL" : String.join("|", method.verbs()))
                        + " " + name,
                searchable, relativePath, fields, PRODUCER, generationId,
                List.of(evidence(root, method, relativePath)));
    }

    /** The expression that blocked composition — the class template's, else the method's. */
    static Map<String, Object> withRefusal(Map<String, Object> details, JaxrsPathValue.NotDerivable refusal) {
        Map<String, Object> all = new LinkedHashMap<>(details);
        all.putAll(refusal.details());
        return all;
    }

    private static JaxrsPathValue.NotDerivable firstUnresolved(JaxrsRoot root, JaxrsDesignatorMethod method) {
        if (root.pathValue() instanceof JaxrsPathValue.NotDerivable notDerivable) {
            return notDerivable;
        }
        if (method.pathValue() instanceof JaxrsPathValue.NotDerivable notDerivable) {
            return notDerivable;
        }
        return null;
    }

    private static String classLevelPath(JaxrsRoot root) {
        return root.pathValue() instanceof JaxrsPathValue.Literal literal
                ? String.join(",", literal.templates()) : "";
    }

    /**
     * Evidence points at the DECLARING (annotated) method, which is where the fact is written, while
     * the artifact id belongs to the visited root (FR-010b). Confidence is EXACT for a class root and
     * INFERRED for an interface root — the binding that makes an interface a resource is not the
     * specification's, it is the runtime's.
     *
     * <p>An endpoint minted under FR-014 keeps EXACT method evidence: the confidence describes the
     * HANDLER fact, which is certain, and the missing template is carried by the diagnostic. A
     * downgrade there would misreport a certain fact as an uncertain one.
     */
    private static Evidence evidence(JaxrsRoot root, JaxrsDesignatorMethod method, String relativePath) {
        Confidence confidence = root.interfaceDeclared() ? Confidence.INFERRED : Confidence.EXACT;
        if (method.beginLine() == null) {
            return new Evidence(PRODUCER, relativePath, null, null, "",
                    "JAX-RS designator method", confidence, EvidencePrecision.FILE_LEVEL);
        }
        return new Evidence(PRODUCER, relativePath, method.beginLine(), method.endLine(), "",
                "JAX-RS designator method", confidence, EvidencePrecision.EXACT_RANGE);
    }

    private List<Artifact> extractFile(Path projectRoot, Path file, String generationId,
            ParseService parseService, ExtractionContext context, JaxrsPathValue.Folder folder) {
        try {
            CompilationUnit unit;
            if (parseService != null) {
                if (!io.effective.retrieval.javaparse.SourceNeedles.containsAny(
                        file, parseService.parseMaxFileBytes(), PARSE_NEEDLES)) {
                    return List.of();
                }
                var parsed = parseService.parse(file);
                if (parsed.skippedTooLarge()) {
                    // FR-025: a size refusal is NOT an absence of routes. Measured on NiFi, four
                    // files over the then-default 128 KiB cap carry 194 of its 481 endpoints — 40.3% — and before
                    // this branch existed they vanished with no artifact, no link and no diagnostic.
                    //
                    // The refusal is reported only for a file that is PLAUSIBLY a JAX-RS resource.
                    // The parse needles are deliberately broad bare identifiers ("Path", "GET"), so
                    // reporting every oversized file that matches them named 15 NiFi files, most of
                    // which have nothing to do with JAX-RS — a diagnostic that cries wolf is worse
                    // than none, because it trains the reader to ignore the channel. Requiring the
                    // `ws.rs` package fragment (present in any import of the API, in either the
                    // jakarta or javax spelling) narrows 15 to 6, and the additional `Path`
                    // requirement lands on exactly the FOUR files that really carry routes.
                    //
                    // The second needle is a DISJUNCTION, and both halves are load-bearing. Two
                    // earlier spellings each failed in one direction, measured across all 34 local
                    // corpora over every file above the parse cap that contains `ws.rs`:
                    //
                    //   `@Path` alone      — SILENT LOSS. Drops a resource written
                    //                        `@jakarta.ws.rs.Path`, which is the exact at-sign
                    //                        failure FR-022 forbids of the parse gate, reintroduced
                    //                        inside the diagnostic that exists to end silent loss.
                    //   bare `Path` alone  — NOISE. 33 files instead of 7: liferay-portal goes 0→21
                    //                        and pulsar 2→7 on `PathSegment`, `getPath()` and
                    //                        `tlsCertificateFilePath`. A diagnostic that cries wolf
                    //                        trains the reader to ignore the channel.
                    //   `@Path` OR `ws.rs.Path` — 7 files, the same set `@Path` alone finds, with
                    //                        the fully-qualified form covered. Both properties.
                    //
                    // `ws.rs.Path` is a substring of both `import jakarta.ws.rs.Path;` and
                    // `@jakarta.ws.rs.Path`, so a wildcard import plus `@Path` is caught by the
                    // first half and a fully-qualified usage by the second.
                    if (!io.effective.retrieval.javaparse.SourceNeedles.containsAny(file, 0, "ws.rs")
                            || !io.effective.retrieval.javaparse.SourceNeedles.containsAny(
                                    file, 0, "@Path", "ws.rs.Path")) {
                        return List.of();
                    }
                    context.emitBudgeted(JaxrsDiagnostics.of(JaxrsDiagnostics.FILE_TOO_LARGE,
                            "Resource file " + JaxrsSourceFiles.relativize(projectRoot, file)
                                    + " was refused by the shared parse seam for exceeding "
                                    + "java-parse.parseMaxFileBytes; any JAX-RS routes it declares are "
                                    + "NOT in the index.",
                            JaxrsSourceFiles.relativize(projectRoot, file), generationId,
                            Map.of("file", JaxrsSourceFiles.relativize(projectRoot, file),
                                    "sizeBytes", java.nio.file.Files.size(file))));
                    return List.of();
                }
                if (!parsed.success() || parsed.compilationUnit().isEmpty()) {
                    return List.of();
                }
                unit = parsed.compilationUnit().orElseThrow();
            } else {
                ParseResult<CompilationUnit> result = new JavaParser(parserConfiguration).parse(file);
                if (!result.isSuccessful() || result.getResult().isEmpty()) {
                    return List.of();
                }
                unit = result.getResult().orElseThrow();
            }
            List<io.effective.retrieval.core.api.model.Diagnostic> diagnostics = new ArrayList<>();
            List<Artifact> endpoints =
                    extractUnit(unit, JaxrsSourceFiles.relativize(projectRoot, file), generationId, diagnostics,
                            folder);
            diagnostics.forEach(context::emitBudgeted);
            return endpoints;
        } catch (IOException | RuntimeException ex) {
            // FR-023: never crash extraction. Per-TYPE containment already lives inside
            // JaxrsQualification, so this catch only covers a whole-file parse or IO failure.
            return List.of();
        }
    }

    static String generationId(ProjectProfile profile) {
        return profile == null || profile.profileHash() == null || profile.profileHash().isBlank()
                ? DEFAULT_GENERATION : profile.profileHash();
    }
}
