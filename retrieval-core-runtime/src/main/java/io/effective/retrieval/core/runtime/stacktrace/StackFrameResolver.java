package io.effective.retrieval.core.runtime.stacktrace;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Feature 193 — the deterministic per-call frame resolver (FR-019..FR-024, research D1/D2). ONE
 * bounded linear pass over the pinned {@link GraphSnapshot#artifacts()} builds three transient
 * lookups, then every frame resolves via O(1) lookups + bounded candidate inspection:
 *
 * <ul>
 *   <li>{@code typeByFqn}: normalized dotted type FQN → Java TYPE artifact (all FIVE type kinds —
 *       adjudication addendum A1); duplicate FQNs keep the lexicographically smallest artifactId
 *       (deterministic regardless of insertion order).</li>
 *   <li>{@code membersByType}: {@code fields["containingType"]} (dotted typeFqn, exact-equality
 *       join key — spec-critique C2/M3, structurally no nested-type cross-match) → members
 *       ({@code java.method}/{@code java.constructor}) sorted ascending by artifactId.</li>
 *   <li>{@code ownedPackages}: the {@code packageName} FIELD values of type artifacts
 *       (spec-critique C1 — the true source package, NEVER derived by stripping the DOT-joined
 *       qualifiedName's final segment).</li>
 * </ul>
 *
 * <p>The ladder NEVER fabricates (FR-024): no nearest-line guessing, no fuzzy names, no partial
 * packages; ambiguity yields ALL candidates and no winner.
 */
public final class StackFrameResolver {

    private static final java.util.Set<String> TYPE_KINDS = java.util.Set.of(
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation");
    private static final String KIND_METHOD = "java.method";
    private static final String KIND_CONSTRUCTOR = "java.constructor";
    private static final String FIELD_CONTAINING_TYPE = "containingType";
    private static final String FIELD_PACKAGE_NAME = "packageName";

    /**
     * FR-022 pinned JDK namespaces. Blanket {@code javax.} is WRONG (spec-critique I1, verified on
     * both corpora): only the genuinely-JDK javax subset counts; entries are matched on a package
     * boundary (equal or followed by a dot) so e.g. {@code javax.sqlmap} never matches
     * {@code javax.sql}.
     */
    private static final List<String> JDK_PREFIXES = List.of("java", "jdk", "sun", "com.sun");
    private static final List<String> JDK_JAVAX_SUBSET = List.of(
            "javax.accessibility", "javax.annotation.processing", "javax.crypto", "javax.imageio",
            "javax.lang.model", "javax.management", "javax.naming", "javax.net", "javax.print",
            "javax.script", "javax.security", "javax.smartcardio", "javax.sound", "javax.sql",
            "javax.swing", "javax.tools", "javax.transaction.xa", "javax.xml");
    private static final List<String> JDK_JAVAX_EXCLUDED = List.of(
            "javax.xml.bind", "javax.xml.soap", "javax.xml.ws");

    private final Map<String, Artifact> typeByFqn = new TreeMap<>();
    private final Map<String, List<Artifact>> membersByType = new TreeMap<>();
    private final TreeSet<String> ownedPackages = new TreeSet<>();

    /** Builds the three per-call lookups in ONE {@code artifacts()} pass (D1). */
    public StackFrameResolver(GraphSnapshot snapshot) {
        for (Artifact artifact : snapshot.artifacts()) {
            String kind = artifact.kind();
            if (TYPE_KINDS.contains(kind)) {
                typeByFqn.merge(artifact.qualifiedName(), artifact,
                        (a, b) -> a.id().compareTo(b.id()) <= 0 ? a : b);
                Object pkg = artifact.fields().get(FIELD_PACKAGE_NAME);
                if (pkg instanceof String packageName) {
                    ownedPackages.add(packageName);
                }
            } else if (KIND_METHOD.equals(kind) || KIND_CONSTRUCTOR.equals(kind)) {
                Object containing = artifact.fields().get(FIELD_CONTAINING_TYPE);
                if (containing instanceof String typeFqn) {
                    membersByType.computeIfAbsent(typeFqn, k -> new ArrayList<>()).add(artifact);
                }
            }
        }
        for (List<Artifact> members : membersByType.values()) {
            members.sort(Comparator.comparing(Artifact::id)); // pinned deterministic candidate order.
        }
    }

    /** Resolves every frame in input order; result list is index-aligned with {@code frames}. */
    public List<FrameResolution> resolveAll(List<StackFrame> frames) {
        List<FrameResolution> out = new ArrayList<>(frames.size());
        for (StackFrame frame : frames) {
            out.add(resolve(frame));
        }
        return List.copyOf(out);
    }

    /** Whether {@code packageName} is project-owned per FR-023 (exact field-value membership). */
    public boolean ownsPackage(String packageName) {
        return packageName != null && ownedPackages.contains(packageName);
    }

    private FrameResolution resolve(StackFrame frame) {
        // Rung-4 case 1 short-circuit: a synthetic CLASS token never resolves (FR-011/FR-022).
        if (frame.syntheticClass()) {
            return unmapped(FrameResolution.REASON_SYNTHETIC);
        }
        String fqn = frame.normalizedClassFqn();
        Artifact type = typeByFqn.get(fqn);

        // PC6: a null resolutionMember (<clinit>, access$NNN, $deserializeLambda$) SKIPS rungs 1-2.
        if (frame.resolutionMember() != null) {
            List<Artifact> candidates = memberCandidates(frame, fqn);
            if (candidates.size() == 1) {
                return exact(candidates.get(0), primaryEvidence(candidates.get(0)));
            }
            if (candidates.size() > 1) {
                if (frame.line() != null) {
                    List<Artifact> inRange = new ArrayList<>();
                    Evidence matched = null;
                    for (Artifact candidate : candidates) {
                        Evidence containing = exactEvidenceContaining(candidate, frame.line());
                        if (containing != null) {
                            inRange.add(candidate);
                            matched = containing;
                        }
                    }
                    if (inRange.size() == 1) {
                        return exact(inRange.get(0), matched);
                    }
                }
                return ambiguous(candidates);
            }
            // zero member candidates → fall through to the class rung.
        }
        if (type != null) {
            // Rung 3 — class_only (also serves <clinit> + unresolvable synthetic members, FR-021).
            return new FrameResolution(FrameResolution.STATUS_CLASS_ONLY,
                    FrameResolution.CONFIDENCE_HEURISTIC, type.id(), type.qualifiedName(),
                    evidenceRef(primaryEvidence(type)), null, null);
        }
        return unmapped(unmappedReason(frame));
    }

    private List<Artifact> memberCandidates(StackFrame frame, String fqn) {
        List<Artifact> members = membersByType.get(fqn);
        if (members == null) {
            return List.of();
        }
        boolean constructor = frame.memberKind() == StackFrame.MemberKind.CONSTRUCTOR;
        List<Artifact> out = new ArrayList<>();
        for (Artifact member : members) {
            if (constructor) {
                if (KIND_CONSTRUCTOR.equals(member.kind())) {
                    out.add(member);
                }
            } else if (KIND_METHOD.equals(member.kind())
                    && member.name().equals(frame.resolutionMember())) {
                out.add(member);
            }
        }
        return out; // already artifactId-sorted (source list is).
    }

    /** The unmapped-reason ladder, evaluated in pinned order (FR-022). */
    private String unmappedReason(StackFrame frame) {
        // (1) synthetic was short-circuited above; (2) jdk:
        if (isJdkNamespace(frame.normalizedClassFqn())) {
            return FrameResolution.REASON_JDK;
        }
        // (3) not_indexed: the frame's package IS project-owned but the class artifact is absent.
        // The FRAME-side package is derived from the RAW (binary, $-nested) class token: the
        // package is everything before the last dot of the OUTERMOST class segment — the binary
        // name keeps $ for nesting, so this never fabricates a phantom package the way stripping
        // the DOT-joined artifact qualifiedName would (the C1 trap is on the ARTIFACT side).
        if (ownedPackages.contains(framePackage(frame.rawClassFqn()))) {
            return FrameResolution.REASON_NOT_INDEXED;
        }
        // (4) third_party.
        return FrameResolution.REASON_THIRD_PARTY;
    }

    static String framePackage(String rawClassFqn) {
        int dollar = rawClassFqn.indexOf('$');
        String outermost = dollar < 0 ? rawClassFqn : rawClassFqn.substring(0, dollar);
        int lastDot = outermost.lastIndexOf('.');
        return lastDot < 0 ? "" : outermost.substring(0, lastDot);
    }

    /** FR-022 rung-2 JDK test over the module-stripped, DOT-normalized FQN. */
    static boolean isJdkNamespace(String fqn) {
        for (String prefix : JDK_PREFIXES) {
            if (onBoundary(fqn, prefix)) {
                return true;
            }
        }
        if (!fqn.startsWith("javax.")) {
            return false;
        }
        for (String excluded : JDK_JAVAX_EXCLUDED) {
            if (onBoundary(fqn, excluded)) {
                return false;
            }
        }
        for (String included : JDK_JAVAX_SUBSET) {
            if (onBoundary(fqn, included)) {
                return true;
            }
        }
        return false;
    }

    private static boolean onBoundary(String fqn, String prefix) {
        return fqn.equals(prefix)
                || (fqn.startsWith(prefix) && fqn.length() > prefix.length()
                        && fqn.charAt(prefix.length()) == '.');
    }

    private static FrameResolution exact(Artifact artifact, Evidence evidence) {
        return new FrameResolution(FrameResolution.STATUS_EXACT, FrameResolution.CONFIDENCE_EXACT,
                artifact.id(), artifact.qualifiedName(), evidenceRef(evidence), null, null);
    }

    private static FrameResolution ambiguous(List<Artifact> candidates) {
        List<FrameResolution.Candidate> out = new ArrayList<>(candidates.size());
        for (Artifact candidate : candidates) {
            out.add(new FrameResolution.Candidate(candidate.id(), candidate.qualifiedName(),
                    evidenceRef(primaryEvidence(candidate))));
        }
        return new FrameResolution(FrameResolution.STATUS_AMBIGUOUS_OVERLOAD,
                FrameResolution.CONFIDENCE_HEURISTIC, null, null, null, List.copyOf(out), null);
    }

    private static FrameResolution unmapped(String reason) {
        return new FrameResolution(FrameResolution.STATUS_UNMAPPED,
                FrameResolution.CONFIDENCE_HEURISTIC, null, null, null, null, reason);
    }

    /** The artifact's primary (first) evidence entry — echoed verbatim. */
    private static Evidence primaryEvidence(Artifact artifact) {
        return artifact.evidence().isEmpty() ? null : artifact.evidence().get(0);
    }

    /** The first EXACT-confidence evidence whose inclusive range contains {@code line}, or null. */
    private static Evidence exactEvidenceContaining(Artifact artifact, int line) {
        for (Evidence evidence : artifact.evidence()) {
            if (evidence.confidence() == Confidence.EXACT
                    && evidence.lineStart() != null && evidence.lineEnd() != null
                    && evidence.lineStart() <= line && line <= evidence.lineEnd()) {
                return evidence;
            }
        }
        return null;
    }

    private static FrameResolution.EvidenceRef evidenceRef(Evidence evidence) {
        if (evidence == null) {
            return null;
        }
        return new FrameResolution.EvidenceRef(evidence.sourcePath(), evidence.lineStart(),
                evidence.lineEnd(), evidence.confidence().name());
    }
}
