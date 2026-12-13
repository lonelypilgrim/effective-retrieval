package io.effective.retrieval.core.runtime.negative.rules;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintRule;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.negative.RawConstraint;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 166 (FR-009/R5/C2) — DO_NOT_EDIT_GENERATED. Two derivations:
 *
 * <ul>
 *   <li><b>Annotation (EXACT)</b>: the subject's {@code annotations} field contains a token matching the
 *       TRAILING-SEGMENT predicate {@code token.equals("Generated") || token.endsWith(".Generated")} — covers
 *       the bare {@code Generated} AND the fully-qualified {@code javax.annotation.processing.Generated} /
 *       {@code jakarta.annotation.Generated} / {@code lombok.Generated} (names stored AS WRITTEN). A near-miss
 *       token that contains but does not trail on {@code .Generated} (e.g. {@code GeneratedValue}) does NOT
 *       match.</li>
 *   <li><b>Path heuristic (ADVISORY)</b>: the subject's source path matches a configured
 *       {@code generatedPathGlobs} entry. Never DO_NOT (a path is not a typed fact).</li>
 * </ul>
 *
 * <p>Applies to any artifact kind. When both fire, the EXACT annotation constraint and the ADVISORY path
 * constraint are distinct (different evidence); they share the same code but the read model orders DO_NOT
 * before ADVISORY.
 */
public final class DoNotEditGeneratedRule implements NegativeConstraintRule {

    static final String REASON_ANNOTATION =
            "This artifact is annotated @Generated; it is machine-generated and MUST NOT be hand-edited — "
                    + "edit the generator or template, not the output.";

    static final String REASON_PATH =
            "This artifact's source path matches a configured generated-sources glob; it is likely "
                    + "machine-generated — prefer editing the generator over the output.";

    private static final String GENERATED = "Generated";
    private static final String GENERATED_SUFFIX = ".Generated";

    @Override
    public String code() {
        return NegativeConstraintCodes.DO_NOT_EDIT_GENERATED;
    }

    @Override
    public boolean appliesTo(Artifact subject) {
        return true; // any indexed artifact (type/method) may carry @Generated or match a path glob.
    }

    @Override
    public List<RawConstraint> evaluate(GraphSnapshot snapshot, Artifact subject,
                                        NegativeConstraintsConfig config, List<String> diagnostics) {
        List<RawConstraint> out = new ArrayList<>();

        if (hasGeneratedAnnotation(subject)) {
            ConstraintEvidence evidence = RuleSupport.artifactEvidence(snapshot, subject.id(),
                    "annotation=@Generated");
            out.add(new RawConstraint(code(), Severity.DO_NOT, REASON_ANNOTATION,
                    List.of(new RawConstraint.Fact(evidence, Confidence.EXACT))));
        }

        String path = subjectPath(subject);
        if (path != null && matchesAnyGlob(path, config.generatedPathGlobs())) {
            ConstraintEvidence evidence = new ConstraintEvidence(subject.kind(), subject.id(), path, null,
                    "generatedPathGlob");
            // baseSeverity ADVISORY is never promoted; confidence HEURISTIC (a path is not a typed fact).
            out.add(new RawConstraint(code(), Severity.ADVISORY, REASON_PATH,
                    List.of(new RawConstraint.Fact(evidence, Confidence.HEURISTIC))));
        }
        return out;
    }

    private static boolean hasGeneratedAnnotation(Artifact subject) {
        Object raw = subject.fields().get(RuleSupport.FIELD_ANNOTATIONS);
        if (raw instanceof List<?> list) {
            for (Object token : list) {
                if (isGeneratedToken(token)) {
                    return true;
                }
            }
        } else if (raw != null) {
            // Defensive: a snapshot round-trip could surface a single scalar; treat a CSV/string defensively.
            for (String token : String.valueOf(raw).split("[,\\s]+")) {
                if (isGeneratedToken(token)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isGeneratedToken(Object token) {
        if (token == null) {
            return false;
        }
        String t = String.valueOf(token).trim();
        return t.equals(GENERATED) || t.endsWith(GENERATED_SUFFIX);
    }

    private static String subjectPath(Artifact subject) {
        for (Evidence evidence : subject.evidence()) {
            String path = evidence.sourcePath();
            if (path != null && !path.isBlank()) {
                return path;
            }
        }
        return null;
    }

    private static boolean matchesAnyGlob(String path, List<String> globs) {
        if (globs.isEmpty()) {
            return false;
        }
        Path candidate = Path.of(path);
        for (String glob : globs) {
            try {
                PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + glob);
                if (matcher.matches(candidate)) {
                    return true;
                }
            } catch (RuntimeException ex) {
                // a glob that passed config validation but fails at match time → skip (never throw).
            }
        }
        return false;
    }
}
