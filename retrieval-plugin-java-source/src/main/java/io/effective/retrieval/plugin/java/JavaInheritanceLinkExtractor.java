package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 273 (CG1) — emits the three first-class Java inheritance link types from already-parsed
 * artifact fields (NOT a parsing change): {@code extends} (class→superclass, interface→super-interface),
 * {@code implements} (class→interface), and {@code overrides} (method→overridden super method).
 *
 * <p>Strictly additive: it reads the stored {@code superclass}/{@code interfaces} type fields and the
 * method {@code parameterTypes}/{@code visibility}/{@code modifiers}/{@code annotations}/{@code packageName}
 * fields, resolves names to project-local artifacts (reusing the same package/imports/normalize resolution
 * {@link JavaCallProjectIndex} uses), and OPTIONALLY confirms a source-unresolvable supertype via the
 * ASM-derived {@code enrichedSuperType}/{@code enrichedInterfaces} fields the artifact extractor already
 * stored (when ASM is active). Source-derived edges are {@link Confidence#EXACT}; bytecode-confirmed
 * edges are {@link Confidence#INFERRED}. Provenance ({@code source-derived} vs {@code bytecode-confirmed})
 * is recorded ORTHOGONALLY in {@link Link#fields()} under {@code provenance}.
 *
 * <p>Honesty over fabrication: an unresolvable supertype/interface/super-method produces ZERO edges
 * (never a dangling target) and a sampled honest {@link Diagnostic}. ASM is topology-invariant (it mints
 * no artifact for a bytecode-only type), so a genuinely-external supertype always takes the honesty path —
 * the bytecode path mints an edge ONLY when an enriched FQN disambiguates to a PROJECT artifact.
 */
public final class JavaInheritanceLinkExtractor implements LinkExtractor {

    public static final String EXTENDS = "extends";
    public static final String IMPLEMENTS = "implements";
    public static final String OVERRIDES = "overrides";

    static final String SUPERTYPE_UNRESOLVED = "inheritance.supertype-unresolved";
    static final String OVERRIDE_TARGET_UNRESOLVED = "inheritance.override-target-unresolved";

    static final String PROVENANCE = "provenance";
    static final String SOURCE_DERIVED = "source-derived";
    static final String BYTECODE_CONFIRMED = "bytecode-confirmed";
    /**
     * Feature 348: the provenance of an edge whose target is an external boundary record. The
     * qualification arm is appended, so the edge records HOW the name was qualified — a reason that
     * says only "external" cannot be checked against the census.
     */
    static final String EXTERNAL_BOUNDARY_PROVENANCE = "external-boundary";

    private static final String PRODUCER = "java-source";
    private static final String GENERATION_ID = "graph-1";
    /** The pre-338 placeholder emitted when no line was ever located. Kept so no served span moves. */
    private static final int PLACEHOLDER_LINE = 1;
    private static final int DIAGNOSTIC_SAMPLE_LIMIT = 10;
    private static final int MAX_ANCESTRY_WALK = 50;

    private static final Set<String> TYPE_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation");

    @Override
    public List<Link> extract(LinkContext context) {
        List<Artifact> artifacts = context.artifacts();
        if (artifacts == null || artifacts.isEmpty()) {
            return List.of();
        }
        context.budgetDiagnostics(SUPERTYPE_UNRESOLVED, DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(OVERRIDE_TARGET_UNRESOLVED, DIAGNOSTIC_SAMPLE_LIMIT);

        // ONE shared project index + resolver per extract(), used by BOTH type-edge minting (D2) and the
        // override ancestry re-resolution (D3) so they cannot diverge (plan D2/D3, T004/T023).
        JavaCallProjectIndex index = JavaCallProjectIndex.from(artifacts);
        TypeResolver resolver = new TypeResolver(index);
        MethodTable methodTable = MethodTable.from(artifacts);
        // Feature 348: the boundary records this run's artifact extraction produced. A name that the
        // resolver refuses may still qualify to an external FQN — but an edge is minted ONLY when the
        // record for it actually exists, so no target can dangle.
        // Feature 348: a boundary record that names something this repository DOES declare is
        // removed from the union by the platform's shadowing rule. Applying the SAME rule here means
        // no edge is ever minted toward a target the graph will not keep — the alternative is a
        // correct graph reported through a `dangling_link_dropped` diagnostic per dropped LINK — not
        // per name, which understates it — and that reads like a defect while not being one.
        java.util.Map<String, java.util.Set<String>> declaredNames =
                io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing.declaredNames(artifacts);
        Set<String> boundaryIds = artifacts.stream()
                .filter(artifact -> JavaExternalBoundaryFields.KIND.equals(artifact.kind()))
                .filter(artifact -> !io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing
                        .isShadowed(artifact, declaredNames))
                .map(Artifact::id)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());

        List<Link> links = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            if (TYPE_KINDS.contains(artifact.kind()) && artifact.qualifiedName() != null) {
                mintTypeEdges(artifact, resolver, boundaryIds, links, context);
            } else if ("java.method".equals(artifact.kind())) {
                mintOverrideEdge(artifact, resolver, methodTable, links, context);
            }
        }
        return links;
    }

    // ---- D2: extends / implements ------------------------------------------------------------------

    private void mintTypeEdges(Artifact subtype, TypeResolver resolver,
            Set<String> boundaryIds, List<Link> links, LinkContext context) {
        // Superclass: source-written `extends` clause on a class (interfaces/enums/records carry "" here).
        String superclass = stringField(subtype, JavaArtifactFields.SUPERCLASS);
        if (!superclass.isBlank()) {
            // An interface NEVER has a class superclass field; for a class the superclass clause is an
            // `extends`, resolved to a class artifact.
            resolveAndMint(subtype, superclass, EXTENDS, resolver, boundaryIds, links, context);
        }
        // INTERFACES holds: an interface's extended interfaces (emit `extends`) OR a class/enum/record's
        // implemented interfaces (emit `implements`). The clause-type is derived from the SUBTYPE kind.
        boolean subtypeIsInterface = "java.interface".equals(subtype.kind());
        String clauseType = subtypeIsInterface ? EXTENDS : IMPLEMENTS;
        for (String name : interfaceNames(subtype)) {
            resolveAndMint(subtype, name, clauseType, resolver, boundaryIds, links, context);
        }
    }

    /**
     * Resolve {@code writtenName} (a source-written supertype/interface name) to a project artifact and
     * mint the {@code clauseType} edge — or take the honesty path (no edge + diagnostic). The minted edge's
     * target KIND must match the clause: {@code extends}→class-or-interface; {@code implements}→interface.
     */
    private void resolveAndMint(Artifact subtype, String writtenName, String clauseType,
            TypeResolver resolver, Set<String> boundaryIds, List<Link> links, LinkContext context) {
        TypeResolver.Resolution resolution = resolver.resolve(subtype, writtenName);
        if (resolution == null) {
            // Feature 348 (FR-006): the resolver found no PROJECT type, which is exactly the input
            // condition for external qualification. The clause fixes the edge type, so no target-kind
            // agreement check is needed — and the boundary record carries no declared kind to
            // disagree with.
            ExternalTypeQualifier.Outcome outcome = ExternalTypeQualifier.qualify(writtenName,
                    ExternalTypeReferences.scopeFor(subtype));
            String reportedOutcome = outcome.token();
            if (outcome.mints()) {
                String targetId = JavaExternalBoundaryFields.idOf(outcome.fullyQualifiedName());
                if (boundaryIds.contains(targetId)) {
                    links.add(buildLink(subtype.id(), targetId, clauseType, locatedLineOf(subtype),
                            subtype.sourceLocation(), Confidence.INFERRED,
                            EXTERNAL_BOUNDARY_PROVENANCE + ":" + outcome.token()));
                    return;
                }
                // The name qualified and the union rule removed it — this repository declares it, or
                // declares a type it is nested in. Reporting the minting arm here would say the
                // reference both did and did not produce a boundary record (FR-010), so the payload
                // names the verdict that actually applied.
                reportedOutcome = JavaExternalBoundaryFields.SHADOWED_BY_IN_TREE_DECLARATION;
            }
            emitSupertypeDiagnostic(subtype, writtenName, clauseType, context, resolver,
                    resolver.explainRefusal(subtype, writtenName), reportedOutcome);
            return;
        }
        Artifact target = resolution.target();
        if (!clauseMatchesTargetKind(clauseType, subtype.kind(), target.kind())) {
            // Malformed: e.g. `implements <Class>` or `extends <Interface>` for a class — never an edge.
            // Feature 346: this is a DIFFERENT fact from a scope refusal — the name resolved and the
            // clause rejected the target — so it carries its own reason rather than sharing the
            // absent-key case with "no project candidate". One code may carry several facts only when
            // the payload says which one.
            emitSupertypeDiagnostic(subtype, writtenName, clauseType, context, resolver,
                    new JavaTypeScope.Refusal(CLAUSE_KIND_MISMATCH, List.of(target.id())), null);
            return;
        }
        Confidence confidence = resolution.bytecodeConfirmed() ? Confidence.INFERRED : Confidence.EXACT;
        String provenance = resolution.bytecodeConfirmed() ? BYTECODE_CONFIRMED : SOURCE_DERIVED;
        links.add(buildLink(subtype.id(), target.id(), clauseType, locatedLineOf(subtype), subtype.sourceLocation(),
                confidence, provenance));
    }

    private static boolean clauseMatchesTargetKind(String clauseType, String subtypeKind, String targetKind) {
        if (EXTENDS.equals(clauseType)) {
            if ("java.interface".equals(subtypeKind)) {
                // interface extends interface
                return "java.interface".equals(targetKind);
            }
            // class extends class
            return "java.class".equals(targetKind);
        }
        // implements → the target must be an interface
        return "java.interface".equals(targetKind);
    }

    // ---- D3: overrides -----------------------------------------------------------------------------

    private void mintOverrideEdge(Artifact method, TypeResolver resolver, MethodTable methodTable,
            List<Link> links, LinkContext context) {
        MethodTable.Entry m = methodTable.entryById(method.id());
        if (m == null) {
            return;
        }
        // Subtype-side gating: a private OR static method overrides nothing in Java even with a matching
        // name+signature (private = subtype-side, static = both-side hiding).
        if (m.isPrivate() || m.isStatic()) {
            return;
        }
        Artifact declaringType = resolver.type(m.declaringFqn());
        if (declaringType == null) {
            return;
        }
        MethodTable.Entry superMethod = findNearestOverriddenSuper(declaringType, m, resolver, methodTable);
        if (superMethod != null) {
            links.add(buildLink(method.id(), superMethod.methodId(), OVERRIDES, locatedLineOf(method),
                    method.sourceLocation(), Confidence.EXACT, SOURCE_DERIVED));
            return;
        }
        // FR-018: emit the honest diagnostic only when there is a concrete signal an override was intended:
        // the @Override annotation (the always-available oracle). A plain non-override stays silent.
        if (m.hasOverrideAnnotation()) {
            emitOverrideDiagnostic(method, declaringType, context);
        }
    }

    /**
     * Walk {@code declaringType}'s resolved transitive ancestry — superclass-before-interfaces, BFS by
     * hierarchy distance, declared order — re-resolving each ancestor's own {@code superclass}/{@code
     * interfaces} through the SAME resolver, stopping at the FIRST ancestor that declares a VISIBLE
     * method matching {@code (name, normalizedParamTypes)}. Cycle-guarded by visited FQN.
     */
    private MethodTable.Entry findNearestOverriddenSuper(Artifact declaringType, MethodTable.Entry m,
            TypeResolver resolver, MethodTable methodTable) {
        Set<String> visited = new LinkedHashSet<>();
        visited.add(declaringType.qualifiedName());
        Deque<Artifact> frontier = new ArrayDeque<>();
        enqueueAncestors(declaringType, resolver, visited, frontier);
        int walked = 0;
        while (!frontier.isEmpty() && walked < MAX_ANCESTRY_WALK) {
            walked++;
            Artifact ancestor = frontier.poll();
            MethodTable.Entry candidate = methodTable.lookup(ancestor.qualifiedName(), m.name(), m.normParams());
            if (candidate != null && overridesSuper(m, candidate)) {
                return candidate;
            }
            enqueueAncestors(ancestor, resolver, visited, frontier);
        }
        return null;
    }

    /** Super-side gating: a private/static super method is never overridden; cross-package package-private
     *  is invisible. The subtype method {@code m} is already gated (non-private, non-static). */
    private static boolean overridesSuper(MethodTable.Entry m, MethodTable.Entry superMethod) {
        if (superMethod.isPrivate() || superMethod.isStatic()) {
            return false;
        }
        if (superMethod.isPackagePrivate() && !superMethod.packageName().equals(m.packageName())) {
            return false;
        }
        return true;
    }

    /** Enqueue {@code type}'s directly-resolved ancestors: superclass first (absolute precedence), then
     *  declared interfaces in order. Re-resolves through the shared resolver (NOT minted edges). */
    private void enqueueAncestors(Artifact type, TypeResolver resolver, Set<String> visited,
            Deque<Artifact> frontier) {
        String superclass = stringField(type, JavaArtifactFields.SUPERCLASS);
        if (!superclass.isBlank()) {
            TypeResolver.Resolution r = resolver.resolve(type, superclass);
            if (r != null && visited.add(r.target().qualifiedName())) {
                frontier.add(r.target());
            }
        }
        for (String name : interfaceNames(type)) {
            TypeResolver.Resolution r = resolver.resolve(type, name);
            if (r != null && visited.add(r.target().qualifiedName())) {
                frontier.add(r.target());
            }
        }
    }

    // ---- diagnostics -------------------------------------------------------------------------------

    /**
     * Feature 346 (User Story 3): the target resolved but the clause rejected its kind. Not a scope
     * refusal, and not "no project candidate" — its own reason so a reader can tell the three apart.
     */
    static final String CLAUSE_KIND_MISMATCH = "clause-kind-mismatch";

    private void emitSupertypeDiagnostic(Artifact subtype, String writtenName, String clauseType,
            LinkContext context, TypeResolver resolver, JavaTypeScope.Refusal refusal,
            String qualificationOutcome) {
        // INFO when the name looks external (no project-local simple-name candidate at all); WARN when it is
        // an ambiguous/malformed project-local reference (an actionable "why-not" hint).
        // Feature 494: answered from this call's index, not a scan of every artifact per diagnostic.
        boolean projectLocalCandidate = !context.artifacts().isEmpty()
                && resolver.hasProjectTypeWithSimpleName(writtenName);
        DiagnosticSeverity severity = projectLocalCandidate ? DiagnosticSeverity.WARN : DiagnosticSeverity.INFO;
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("type", clauseType);
        // Feature 346 (FR-015, RC-003): a stable, machine-readable reason drawn from a closed set, plus
        // the candidates involved. Both keys are ABSENT when no project type carries the simple name —
        // absence is itself the third reason, so that path's payload is byte-identical to before.
        if (refusal != null) {
            details.put("refusalReason", refusal.reason());
            // Omitted rather than empty: a `candidates` key with nothing in it invites a reader to
            // conclude "none were found" when the reason is one where candidates are not the point.
            if (!refusal.candidateIds().isEmpty()) {
                details.put("candidates", refusal.candidateIds());
            }
        }
        // Feature 348 (FR-010): the external-qualification outcome, from a closed vocabulary shared
        // with the census. Absent for a clause-kind mismatch, which never reached qualification.
        if (qualificationOutcome != null) {
            details.put(JavaExternalBoundaryFields.QUALIFICATION_OUTCOME, qualificationOutcome);
        }
        details.put("unresolvedName", JavaCallProjectIndex.eraseGenericArguments(
                JavaCallProjectIndex.normalizeType(writtenName)));
        details.put("declaringArtifact", subtype.id());
        // Feature 338: located → PARTIAL_LINE (a real starting line, not a bound on the clause);
        // unlocated → the pre-338 placeholder with FILE_LEVEL, since nothing was localised at all.
        Integer line = locatedLineOf(subtype);
        Evidence evidence = line != null
                ? new Evidence(PRODUCER, subtype.sourceLocation(), line, line, "",
                        "inheritance supertype unresolved", Confidence.HEURISTIC,
                        EvidencePrecision.PARTIAL_LINE)
                : new Evidence(PRODUCER, subtype.sourceLocation(), PLACEHOLDER_LINE, PLACEHOLDER_LINE,
                        "", "inheritance supertype unresolved", Confidence.HEURISTIC,
                        EvidencePrecision.FILE_LEVEL);
        // Feature 346: the message must not contradict the payload. The old wording asserted "no project
        // artifact" unconditionally, which is factually false alongside `clause-kind-mismatch` (the name
        // DID resolve to a project artifact) and alongside `unreachable-scope` / `ambiguous` (candidates
        // exist and are named). One diagnostic must not say one thing in prose and another in data.
        // Feature 348: the message must agree with the payload, and the payload now carries two
        // different facts. The scope refusal explains why no PROJECT type was chosen; the
        // qualification outcome explains why no EXTERNAL boundary was minted either. Reporting only
        // the first would leave the message asserting "no project artifact" for a name that was
        // refused because a star import made it undecidable — true but not the operative reason.
        String scopeReason = refusal == null ? "no project artifact, no bytecode" : refusal.reason();
        String why = qualificationOutcome == null
                ? scopeReason
                : scopeReason + "; external qualification: " + qualificationOutcome;
        context.emitBudgeted(new Diagnostic(SUPERTYPE_UNRESOLVED, severity,
                subtype.qualifiedName() + " " + clauseType + " " + writtenName
                        + " — unresolved (" + why + ")",
                List.of(subtype.id()), subtype.sourceLocation(), List.of(evidence),
                "Verify the supertype is a project type or an indexed dependency.", GENERATION_ID, PRODUCER,
                details));
    }

    private void emitOverrideDiagnostic(Artifact method, Artifact declaringType, LinkContext context) {
        // Name the declaring type's WRITTEN supertypes/interfaces (the actionable "where the overridden
        // method should live"), not the subtype itself — RC-006 why-not actionability. May be empty when the
        // @Override sits on a type with only an implicit Object supertype.
        List<String> candidateSupertypes = new ArrayList<>();
        String superclass = stringField(declaringType, JavaArtifactFields.SUPERCLASS);
        if (!superclass.isBlank()) {
            candidateSupertypes.add(superclass);
        }
        candidateSupertypes.addAll(interfaceNames(declaringType));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("method", method.id());
        details.put("declaringArtifact", declaringType.id());
        details.put("candidateSupertypes", List.copyOf(candidateSupertypes));
        // Feature 338: located → PARTIAL_LINE (the method's starting line; its body extends beyond);
        // unlocated → the pre-338 placeholder with FILE_LEVEL.
        Integer line = locatedLineOf(method);
        Evidence evidence = line != null
                ? new Evidence(PRODUCER, method.sourceLocation(), line, line, "",
                        "inheritance override target unresolved", Confidence.HEURISTIC,
                        EvidencePrecision.PARTIAL_LINE)
                : new Evidence(PRODUCER, method.sourceLocation(), PLACEHOLDER_LINE, PLACEHOLDER_LINE,
                        "", "inheritance override target unresolved", Confidence.HEURISTIC,
                        EvidencePrecision.FILE_LEVEL);
        context.emitBudgeted(new Diagnostic(OVERRIDE_TARGET_UNRESOLVED, DiagnosticSeverity.INFO,
                method.qualifiedName() + " appears to override but no resolvable super method",
                List.of(method.id()), method.sourceLocation(), List.of(evidence),
                "Index the supertype's source so its method table is materialized.", GENERATION_ID, PRODUCER,
                details));
    }

    // ---- link construction + small field helpers ---------------------------------------------------

    private static Link buildLink(String sourceId, String targetId, String type, Integer line,
            String sourcePath, Confidence confidence, String provenance) {
        // Feature 338: two constructions. A located line is the declaring artifact's STARTING line —
        // real, but not a bound on the inheritance clause, so PARTIAL_LINE. An unlocated one falls
        // back to the pre-338 placeholder, emitted unchanged, and declares FILE_LEVEL: there is no
        // nearest line to be partial about.
        String reasonText = sourceId + " " + type + " " + targetId;
        Evidence evidence = line != null
                ? new Evidence(PRODUCER, sourcePath, line, line, "", reasonText, confidence,
                        EvidencePrecision.PARTIAL_LINE)
                : new Evidence(PRODUCER, sourcePath, PLACEHOLDER_LINE, PLACEHOLDER_LINE, "", reasonText,
                        confidence, EvidencePrecision.FILE_LEVEL);
        String linkId = sourceId + ":" + type + ":" + targetId;
        String reason = sourceId + " " + type + " " + targetId;
        Map<String, Object> fields = Map.of(PROVENANCE, provenance);
        return new Link(linkId, sourceId, targetId, type, confidence, reason, fields, PRODUCER, GENERATION_ID,
                List.of(evidence));
    }

    /**
     * The artifact's first located evidence line, or {@code null} when nothing was ever located.
     *
     * <p>Feature 338: this used to collapse both cases into {@code 1}. Callers that declared
     * {@code PARTIAL_LINE} over the fallback were asserting a nearest line had been found for a
     * number nobody found — the claim FR-006 exists to remove, inside the feature that removes it.
     */
    private static Integer locatedLineOf(Artifact artifact) {
        if (artifact.evidence() == null || artifact.evidence().isEmpty()) {
            return null;
        }
        return artifact.evidence().get(0).lineStart();
    }

    private static String stringField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private static List<String> interfaceNames(Artifact artifact) {
        if (artifact.fields().get(JavaArtifactFields.INTERFACES) instanceof List<?> interfaces) {
            return interfaces.stream().map(String::valueOf).filter(name -> !name.isBlank()).toList();
        }
        return List.of();
    }
}
