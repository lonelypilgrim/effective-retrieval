package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Feature 161 (FR-007..011) — resolves the inline backtick spans of each {@code doc.section} into
 * INFERRED, validated, bounded, id-sorted {@code doc.references} links via {@link MarkdownArtifactIndex}.
 * Three v1 forms: dotted FQN → java.class/java.method; {@code name()} → unique java.method; snake_case
 * → unique db.table. Bare simple names yield NO link (FR-007b deferred). Unresolved/ambiguous → no link
 * + a budget-sampled diagnostic; per-section overflow → one {@code markdown.references_truncated}.
 */
final class MarkdownReferenceResolver {

    private static final Pattern SNAKE_CASE = Pattern.compile("^[a-z][a-z0-9]*(_[a-z0-9]+)+$");
    private static final Pattern DOTTED_IDENT =
            Pattern.compile("^[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+$");
    private static final Pattern SIMPLE_IDENT = Pattern.compile("^[A-Za-z_$][A-Za-z0-9_$]*$");

    private final int referenceCap;

    MarkdownReferenceResolver(int referenceCap) {
        this.referenceCap = referenceCap;
    }

    List<Link> extract(List<Artifact> artifacts, Consumer<Diagnostic> budgetedSink) {
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(artifacts);
        List<Link> links = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            if (MarkdownNames.KIND_SECTION.equals(artifact.kind())) {
                resolveSection(artifact, index, links, budgetedSink);
            }
        }
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    @SuppressWarnings("unchecked")
    private void resolveSection(Artifact section, MarkdownArtifactIndex index, List<Link> links,
            Consumer<Diagnostic> sink) {
        Object raw = section.fields().get("codeRefs");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return;
        }
        // Resolve each span to a target id (de-dup spans first — codeRefs is already de-duped).
        LinkedHashSet<String> resolvedTargetIds = new LinkedHashSet<>();
        for (Object o : list) {
            String span = String.valueOf(o).trim();
            if (span.isEmpty()) {
                continue;
            }
            Resolution r = resolve(span, index);
            switch (r.outcome) {
                case RESOLVED -> resolvedTargetIds.add(r.targetId);
                case UNRESOLVED -> sink.accept(referenceUnresolved(section, span));
                case AMBIGUOUS -> sink.accept(referenceAmbiguous(section, span, r.candidateCount));
                case NO_FORM -> {
                    // A bare simple name or non-matching span: no link, no diagnostic (FR-007b).
                }
            }
        }
        // id-sorted retained set, bounded by the cap; overflow dropped deterministically.
        List<String> sortedTargets = new ArrayList<>(resolvedTargetIds);
        sortedTargets.sort(Comparator.naturalOrder());
        int overflow = 0;
        int minted = 0;
        for (String targetId : sortedTargets) {
            if (targetId.equals(section.id())) {
                continue;
            }
            if (minted >= referenceCap) {
                overflow++;
                continue;
            }
            links.add(referencesLink(section, targetId, span(targetId)));
            minted++;
        }
        if (overflow > 0) {
            sink.accept(referencesTruncated(section, overflow));
        }
    }

    private enum Outcome { RESOLVED, UNRESOLVED, AMBIGUOUS, NO_FORM }

    private record Resolution(Outcome outcome, String targetId, int candidateCount) {
        static Resolution resolved(String id) {
            return new Resolution(Outcome.RESOLVED, id, 1);
        }

        static Resolution unresolved() {
            return new Resolution(Outcome.UNRESOLVED, null, 0);
        }

        static Resolution ambiguous(int count) {
            return new Resolution(Outcome.AMBIGUOUS, null, count);
        }

        static Resolution noForm() {
            return new Resolution(Outcome.NO_FORM, null, 0);
        }
    }

    private Resolution resolve(String span, MarkdownArtifactIndex index) {
        boolean endsWithParens = span.endsWith("()");
        String core = endsWithParens ? span.substring(0, span.length() - 2).trim() : span;

        // Form (d): snake_case → db.table.
        if (!endsWithParens && SNAKE_CASE.matcher(core).matches()) {
            List<Artifact> tables = index.tablesFor(core);
            return pick(tables);
        }

        // Form (a): dotted FQN → class or method.
        if (DOTTED_IDENT.matcher(core).matches()) {
            // Try a type first.
            List<Artifact> types = index.typesFor(core);
            if (types.size() == 1) {
                return Resolution.resolved(types.get(0).id());
            }
            if (types.size() >= 2) {
                return Resolution.ambiguous(types.size());
            }
            // Then a dotted method: last '.' separates FQCN from method name.
            int lastDot = core.lastIndexOf('.');
            String fqcn = core.substring(0, lastDot);
            String methodName = core.substring(lastDot + 1);
            List<Artifact> methods = index.methodsByFqn(fqcn + "#" + methodName);
            return pick(methods);
        }

        // Form (c): name() → unique java.method by simple name.
        if (endsWithParens && SIMPLE_IDENT.matcher(core).matches()) {
            List<Artifact> methods = index.methodsBySimpleName(core);
            return pick(methods);
        }

        // Bare simple name (no parens, no dot, not snake_case) → deferred (FR-007b): no link, no diagnostic.
        return Resolution.noForm();
    }

    private Resolution pick(List<Artifact> candidates) {
        if (candidates.size() == 1) {
            return Resolution.resolved(candidates.get(0).id());
        }
        if (candidates.size() >= 2) {
            return Resolution.ambiguous(candidates.size());
        }
        return Resolution.unresolved();
    }

    private static String span(String targetId) {
        return targetId;
    }

    private Link referencesLink(Artifact source, String targetId, String reasonTarget) {
        int line = firstLine(source);
        String reason = "Markdown inline reference to " + reasonTarget;
        Evidence evidence = new Evidence(MarkdownNames.PRODUCER, source.sourceLocation(), line, line, "",
                reason, Confidence.INFERRED, EvidencePrecision.EXACT_LINE);
        String id = source.id() + ":" + MarkdownNames.LINK_REFERENCES + ":" + targetId;
        return new Link(id, source.id(), targetId, MarkdownNames.LINK_REFERENCES, Confidence.INFERRED,
                reason, Map.of(), MarkdownNames.PRODUCER, MarkdownNames.LINK_GENERATION_ID,
                List.of(evidence));
    }

    private Diagnostic referenceUnresolved(Artifact source, String span) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceId", source.id());
        details.put("span", span);
        return new Diagnostic(MarkdownDiagnosticCodes.REFERENCE_UNRESOLVED, DiagnosticSeverity.INFO,
                "Inline reference `" + span + "` from " + source.id() + " is not in the index; no link.",
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Index the referenced type/method/table, or ignore for external references.",
                MarkdownNames.LINK_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER, details);
    }

    private Diagnostic referenceAmbiguous(Artifact source, String span, int candidateCount) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceId", source.id());
        details.put("span", span);
        details.put("candidateCount", candidateCount);
        return new Diagnostic(MarkdownDiagnosticCodes.REFERENCE_AMBIGUOUS, DiagnosticSeverity.INFO,
                candidateCount + " candidates match the inline reference `" + span + "` from "
                        + source.id() + "; no link minted (honesty over coverage).",
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Use a dotted fully-qualified name to disambiguate.",
                MarkdownNames.LINK_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER, details);
    }

    private Diagnostic referencesTruncated(Artifact source, int overflow) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourceId", source.id());
        details.put("overflow", overflow);
        details.put("cap", referenceCap);
        return new Diagnostic(MarkdownDiagnosticCodes.REFERENCES_TRUNCATED, DiagnosticSeverity.INFO,
                source.id() + " has more references than the cap " + referenceCap + "; " + overflow
                        + " dropped (retained set is deterministic).",
                List.of(source.id()), source.sourceLocation(), List.of(),
                "Increase pluginSettings.markdown.referenceCap if more references are needed.",
                MarkdownNames.LINK_GENERATION_ID, MarkdownDiagnosticCodes.PRODUCER, details);
    }

    private static int firstLine(Artifact a) {
        if (a.evidence().isEmpty() || a.evidence().get(0).lineStart() == null) {
            return 1;
        }
        return a.evidence().get(0).lineStart();
    }
}
