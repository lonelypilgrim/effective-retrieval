package io.effective.retrieval.plugin.javadoc;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Consumer;

/**
 * Feature 160 (research R4/R5/R9, FR-002/FR-005/FR-006) — builds {@code javadoc.class}/
 * {@code javadoc.method} {@link Artifact}s from a {@link JavadocSectionParser.ParsedPage}:
 * erased-simple ids via {@link JavadocParamNormalizer}, bounded bodies via
 * {@link JavadocContentBounds}, the doc-trust trio + Block-2 fields, insertion-ordered {@code fields}
 * + deterministic {@code searchableText}, and evidence with the tracked-line → ancestor →
 * approximate fallback ladder.
 */
final class JavadocArtifactFactory {

    static final String KIND_CLASS = "javadoc.class";
    static final String KIND_METHOD = "javadoc.method";
    static final String PRODUCER = "javadoc";
    static final String GENERATION_ID = "artifacts-1";
    /** In-run-only field carrying resolved reference target FQNs (NOT Lucene-served). */
    static final String REFERENCE_FQNS = "referenceFqns";

    private final int classBodyCharCap;
    private final int methodBodyCharCap;

    JavadocArtifactFactory(int classBodyCharCap, int methodBodyCharCap) {
        this.classBodyCharCap = classBodyCharCap;
        this.methodBodyCharCap = methodBodyCharCap;
    }

    List<Artifact> build(JavadocSectionParser.ParsedPage page, String relativePath, Consumer<Diagnostic> sink) {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(classArtifact(page, relativePath, sink));
        // First-wins de-dup by the FINAL javadoc.method id: two method sections that collapse to the
        // SAME erased-simple id (a duplicate anchor, OR two overloads sharing a final-segment param —
        // foo(Outer.Inner) vs foo(Other.Inner) both → foo(Inner)) keep only the first + a
        // javadoc.duplicate_section WARN. The artifact set stays collision-free; the ambiguity surfaces
        // honestly on the LINK side (the surviving id resolves against ≥2 java.method candidates →
        // javadoc.documents_ambiguous).
        java.util.Set<String> seenIds = new java.util.LinkedHashSet<>();
        for (JavadocSectionParser.MethodSection method : page.methods()) {
            Artifact methodArtifact = methodArtifact(page, method, relativePath, sink);
            if (seenIds.add(methodArtifact.id())) {
                artifacts.add(methodArtifact);
            } else {
                sink.accept(duplicateSection(methodArtifact.id(), relativePath, method.anchorId()));
            }
        }
        return artifacts;
    }

    private Artifact classArtifact(JavadocSectionParser.ParsedPage page, String relativePath,
            Consumer<Diagnostic> sink) {
        String fqn = page.fqn();
        String id = KIND_CLASS + ":" + fqn;
        JavadocContentBounds.Bounded body = JavadocContentBounds.bound(page.classBody(), classBodyCharCap);
        if (body.truncated()) {
            sink.accept(contentTruncated(id, relativePath, classBodyCharCap));
        }
        // Approximate unless the line came from the class element ITSELF (tracked). An ancestor-fallback
        // or whole-doc-untracked line-1 is honestly flagged approximate (Evidence principle).
        boolean lineApproximate = !page.classLineExact();
        int line = page.classLine() == null ? 1 : page.classLine();

        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(DocTrustFields.DOC_KIND, DocTrustFields.DOC_KIND_VALUE);
        fields.put(DocTrustFields.DOC_STATUS, DocTrustFields.DOC_STATUS_VALUE);
        fields.put(DocTrustFields.DOC_TRUST, DocTrustFields.DOC_TRUST_VALUE);
        fields.put("docBody", body.text());
        fields.put("contentTruncated", body.truncated());
        fields.put("lineApproximate", lineApproximate);
        // Reference target FQNs (resolved from same-root anchor hrefs) — used by the link resolver only
        // (NOT a Lucene-served field; the link phase reads the in-memory artifact snapshot).
        fields.put(REFERENCE_FQNS, referenceFqns(page.classReferences(), fqn));

        StringJoiner searchable = new StringJoiner(" ");
        searchable.add(id).add(KIND_CLASS).add(page.simpleName()).add(fqn).add(body.text());

        // Feature 338: the recorded line is a starting/nearest guess (see the lineApproximate field
        // above — an ancestor fallback or an untracked line 1), so it does not bound the class page.
        Evidence evidence = new Evidence(PRODUCER, relativePath, line, line, "",
                "Javadoc class page for " + fqn, Confidence.EXACT, EvidencePrecision.PARTIAL_LINE);
        String summary = "Javadoc class " + fqn + firstSentence(body.text());
        return new Artifact(id, KIND_CLASS, "root", page.simpleName(), fqn, summary,
                searchable.toString(), relativePath, fields, PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private Artifact methodArtifact(JavadocSectionParser.ParsedPage page,
            JavadocSectionParser.MethodSection method, String relativePath, Consumer<Diagnostic> sink) {
        String fqn = page.fqn();
        List<String> normalizedParams = new ArrayList<>();
        for (String raw : method.rawParamTypes()) {
            normalizedParams.add(JavadocParamNormalizer.normalize(raw));
        }
        String paramCsv = String.join(",", normalizedParams);
        String qualifiedName = fqn + "#" + method.methodName() + "(" + paramCsv + ")";
        String id = KIND_METHOD + ":" + qualifiedName;

        JavadocContentBounds.Bounded body = JavadocContentBounds.bound(method.body(), methodBodyCharCap);
        if (body.truncated()) {
            sink.accept(contentTruncated(id, relativePath, methodBodyCharCap));
        }
        // Approximate unless the line came from the section element ITSELF (tracked).
        boolean lineApproximate = !method.lineExact();
        int line = method.line() == null ? 1 : method.line();
        Confidence confidence = method.parseable() ? Confidence.EXACT : Confidence.HEURISTIC;

        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(DocTrustFields.DOC_KIND, DocTrustFields.DOC_KIND_VALUE);
        fields.put(DocTrustFields.DOC_STATUS, DocTrustFields.DOC_STATUS_VALUE);
        fields.put(DocTrustFields.DOC_TRUST, DocTrustFields.DOC_TRUST_VALUE);
        fields.put("docBody", body.text());
        fields.put("contentTruncated", body.truncated());
        fields.put("lineApproximate", lineApproximate);
        fields.put("params", method.params());
        fields.put("returns", method.returns());
        fields.put("throwsDoc", method.throwsDoc());
        fields.put("anchorId", method.anchorId());
        fields.put(REFERENCE_FQNS, referenceFqns(method.references(), fqn));

        StringJoiner searchable = new StringJoiner(" ");
        searchable.add(id).add(KIND_METHOD).add(method.methodName()).add(qualifiedName)
                .add(body.text()).add(method.params()).add(method.returns()).add(method.throwsDoc());

        String reason = method.parseable()
                ? "Javadoc method section " + method.anchorId()
                : "Javadoc method section (anchor not fully parseable) " + method.anchorId();
        // Feature 338: same as the class page — the line is approximate (lineApproximate above).
        Evidence evidence = new Evidence(PRODUCER, relativePath, line, line, "", reason, confidence,
                EvidencePrecision.PARTIAL_LINE);
        String summary = "Javadoc method " + qualifiedName + firstSentence(body.text());
        return new Artifact(id, KIND_METHOD, "root", method.methodName(), qualifiedName, summary,
                searchable.toString(), relativePath, fields, PRODUCER, GENERATION_ID, List.of(evidence));
    }

    /** Resolve same-root anchor href paths to dotted candidate FQNs (de-duped, no self-ref, ordered). */
    private static List<String> referenceFqns(List<String> hrefPaths, String sourceFqn) {
        List<String> result = new ArrayList<>();
        for (String href : hrefPaths) {
            String fqn = JavadocSectionParser.resolveReferenceFqn(href, sourceFqn);
            if (fqn != null && !fqn.isBlank() && !fqn.equals(sourceFqn) && !result.contains(fqn)) {
                result.add(fqn);
            }
        }
        return result;
    }

    private static String firstSentence(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        int dot = body.indexOf('.');
        String sentence = dot >= 0 ? body.substring(0, dot + 1) : body;
        if (sentence.length() > 200) {
            sentence = sentence.substring(0, 200);
        }
        return " — " + sentence.trim();
    }

    private static Diagnostic duplicateSection(String artifactId, String relativePath, String anchorId) {
        return new Diagnostic(JavadocDiagnosticCodes.DUPLICATE_SECTION, DiagnosticSeverity.WARN,
                "Method section '" + anchorId + "' in " + relativePath
                        + " collapses to an already-emitted id " + artifactId + " (first wins).",
                List.of(artifactId), relativePath, List.of(),
                "Two overloads share the erased-simple id; the link side reports documents_ambiguous.",
                GENERATION_ID, PRODUCER, Map.of("artifactId", artifactId, "anchorId", anchorId));
    }

    private static Diagnostic contentTruncated(String artifactId, String relativePath, int cap) {
        return new Diagnostic(JavadocDiagnosticCodes.CONTENT_TRUNCATED, DiagnosticSeverity.INFO,
                "Doc body for " + artifactId + " exceeded the " + cap + "-char cap; truncated.",
                List.of(artifactId), relativePath, List.of(),
                "Increase pluginSettings.javadoc.classBodyCharCap/methodBodyCharCap if more context is needed.",
                GENERATION_ID, PRODUCER,
                Map.of("artifactId", artifactId, "cap", cap));
    }
}
