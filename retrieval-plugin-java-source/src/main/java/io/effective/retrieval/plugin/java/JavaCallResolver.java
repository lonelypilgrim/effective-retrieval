package io.effective.retrieval.plugin.java;

import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class JavaCallResolver {
    private static final Set<String> EXTERNAL_PREFIXES = Set.of("java.", "javax.", "jakarta.", "org.", "com.google.",
            "com.fasterxml.", "org.slf4j.", "org.junit.", "org.assertj.");
    // Feature 084: cap the bounded candidate-id list carried on inferred links (RC-006).
    static final int CANDIDATE_ID_CAP = 8;

    private final JavaCallProjectIndex index;
    // CG5 (Feature 277, D2): one TypeResolver per resolver (cheap/stateless over the shared index), so the
    // inherited-field walk reuses CG1's supertype resolution without re-deriving the hierarchy.
    private final TypeResolver typeResolver;
    // Feature 468 (SC-006): a declaring type's scope and its key, built once per run. The inherited-field
    // seed asks for every supertype's scope in every caller file; rebuilding it each time doubled the
    // call-link pass on OpenMRS. The index is fixed for the resolver's life, so the cache never goes stale.
    private final Map<String, Optional<DeclaringScope>> declaringScopes = new ConcurrentHashMap<>();

    private record DeclaringScope(FileContext context, String key) { }

    // Feature 468 (final review r1): the inherited-member-type walk per (enclosing type, simple name), with
    // the keys it read, replayed on every read. Same lifetime argument as declaringScopes.
    private final Map<String, InheritedMembers> inheritedMembers = new ConcurrentHashMap<>();

    private record InheritedMembers(List<String> hits, List<String> keys) { }

    // Bound on the types one inherited-member walk visits (cycle-safe via the visited set as well).
    private static final int MAX_INHERITED_WALK = 30;

    JavaCallResolver(JavaCallProjectIndex index) {
        this.index = index;
        this.typeResolver = new TypeResolver(index);
    }

    /** CG5 (Feature 277): the shared project index (read-only) — for the heuristic inherited-field walk. */
    JavaCallProjectIndex index() {
        return index;
    }

    /** CG5 (Feature 277): the shared CG1 TypeResolver (read-only) — for the heuristic inherited-field walk. */
    TypeResolver typeResolver() {
        return typeResolver;
    }

    Resolution resolveMethod(MethodRequest request) {
        return resolveMethod(request, NO_CAPTURE);
    }

    Resolution resolveConstructor(ConstructorRequest request) {
        return resolveConstructor(request, NO_CAPTURE);
    }

    List<String> resolveType(String typeName, FileContext context) {
        return resolveType(typeName, context, NO_CAPTURE);
    }

    // Feature 163 (FR-011): a no-op sink for the legacy/no-capture callers (symbol-solver helpers,
    // classifyReceiver) so probe capture is opt-in per resolution without duplicating the resolve logic.
    private static final java.util.function.Consumer<String> NO_CAPTURE = key -> { };

    /**
     * Feature 163 (FR-011 — the make-or-break C1 invariant): resolve a method call, recording EVERY index
     * probe issued into {@code keySink} (hit OR miss). A miss is captured too — a later single-file MODIFY
     * can add the type/method/ctor that makes this call resolve, and the file is pulled into the closure
     * ONLY if it recorded the missed probe.
     */
    Resolution resolveMethod(MethodRequest request, java.util.function.Consumer<String> keySink) {
        return resolveMethod(request, keySink, null);
    }

    Resolution resolveMethod(MethodRequest request, java.util.function.Consumer<String> keySink, MethodCallExpr call) {
        List<String> typeCandidates = request.scopeType()
                .map(type -> resolveType(type, request.fileContext(), keySink))
                .orElse(List.of(request.enclosingType()));
        if (typeCandidates.isEmpty()) {
            return ignoredExternal();
        }
        if (typeCandidates.size() > 1) {
            return diagnostic(JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE,
                    "Multiple project-local receiver types matched " + request.scopeLabel(),
                    request, "method", typeCandidates);
        }
        String targetType = typeCandidates.getFirst();
        // CG2 (Feature 274, FR-001/FR-004): the Feature-064 single-implementor interface redirect is
        // RETIRED. The static `calls` edge now attaches to the statically-typed receiver target — the
        // interface method (matching Moderne static semantics). Polymorphic reach into the concrete
        // implementor is a QUERY-time concern (PolymorphicCallerUnion over CG1 `overrides` edges), not an
        // extraction-time redirect. The call falls through to the unchanged exact-member / fallback logic
        // below, which yields the interface's own method as the unique member on the receiver type.
        // Capture the method bucket the call consults: the exact-arity key always; the all-arity key
        // when the exact-arity bucket was empty (the candidatesByArity fallback fired) — mirrored by the
        // derive side so adding ANY overload re-checks both exact and fell-back callers.
        List<Artifact> allCandidates = index.methodCandidates(targetType, request.methodName());
        captureMethodKeys(keySink, targetType, request.methodName(), request.argumentCount(), allCandidates);
        List<Artifact> candidates = candidatesByArity(allCandidates, request.argumentCount());
        if (candidates.size() == 1) {
            // Feature 210 (FR-002): when the receiver type was DERIVED from a method-chain (not a bare
            // name / declared receiver), credit the unique-member edge at HEURISTIC with the additive
            // `method-chain-receiver` label — the static type is locally inferred, a weaker guarantee than
            // a directly-declared receiver. The single-impl redirect above is UNAFFECTED (still INFERRED).
            if (request.chainedReceiver()) {
                return chained(request.sourceId(), candidates.getFirst().id(), "method");
            }
            return exact(request.sourceId(), candidates.getFirst().id(), "method", "exact-member",
                    "unique project-local method", "Resolved Java method call from AST");
        }
        if (candidates.size() > 1 && !request.chainedReceiver()) {
            var member = PrimitiveOverload.match(call, targetType, candidates, request.sourcePath(), this, request.fileContext(), keySink);
            if (member.isEmpty()) {
                member = StaticParameterOverload.match(call, targetType, candidates, this, request.fileContext(), keySink);
            }
            if (member.isPresent()) {
                return exact(request.sourceId(), member.get().id(), "method", "exact-member",
                        "public primitive signature match", "Resolved Java method call from AST");
            }
            member = SelfTypeOverload.match(call, targetType, candidates, index, request.fileContext(), keySink);
            if (member.isPresent()) {
                return exact(request.sourceId(), member.get().id(), "method", "exact-member",
                        "public self-type signature match", "Resolved Java method call from AST");
            }
        }
        keySink.accept(JavaResolutionKeys.type(targetType));
        Optional<Artifact> fallbackType = index.type(targetType);
        if (fallbackType.isPresent()) {
            return fallback(request.sourceId(), fallbackType.get().id(), "method",
                    candidates.isEmpty() ? "no exact member candidate" : "ambiguous member candidates",
                    request, candidates.stream().map(Artifact::id).toList());
        }
        if (looksProjectLocal(targetType, request.fileContext())) {
            return diagnostic(JavaExtractionDiagnosticCodes.UNRESOLVED_PROJECT_REFERENCE,
                    "Unable to resolve project-local Java method call " + request.methodName(),
                    request, "method", List.of(targetType));
        }
        return ignoredExternal();
    }

    Resolution resolveConstructor(ConstructorRequest request, java.util.function.Consumer<String> keySink) {
        List<String> typeCandidates = resolveType(request.typeName(), request.fileContext(), keySink);
        if (typeCandidates.isEmpty()) {
            return ignoredExternal();
        }
        if (typeCandidates.size() > 1) {
            return diagnostic(JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE,
                    "Multiple project-local constructor types matched " + request.typeName(),
                    request, "constructor", typeCandidates);
        }
        String targetType = typeCandidates.getFirst();
        // Feature 163: the ctor key is ALL-arity (a different-arity ctor flips a no-exact-arity call).
        keySink.accept(JavaResolutionKeys.ctor(targetType));
        List<Artifact> candidates = candidatesByArity(index.constructorCandidates(targetType), request.argumentCount());
        if (candidates.size() == 1) {
            return exact(request.sourceId(), candidates.getFirst().id(), "constructor", "exact-member",
                    "unique project-local constructor", "Resolved Java constructor call from AST");
        }
        keySink.accept(JavaResolutionKeys.type(targetType));
        Optional<Artifact> fallbackType = index.type(targetType);
        if (fallbackType.isPresent()) {
            return fallback(request.sourceId(), fallbackType.get().id(), "constructor",
                    candidates.isEmpty() ? "no exact constructor candidate" : "ambiguous constructor candidates",
                    request, candidates.stream().map(Artifact::id).toList());
        }
        if (looksProjectLocal(targetType, request.fileContext())) {
            return diagnostic(JavaExtractionDiagnosticCodes.UNRESOLVED_PROJECT_REFERENCE,
                    "Unable to resolve project-local Java constructor call " + request.typeName(),
                    request, "constructor", List.of(targetType));
        }
        return ignoredExternal();
    }

    /**
     * Feature 210 (FR-001, INV-1): given the static type of a method-chain INNER call's receiver, resolve
     * the inner call to EXACTLY ONE project-local method (arity-filtered via the SAME {@link
     * #candidatesByArity} helper the outer call uses — I5), read that method's declared {@code returnType},
     * erase generic arguments, and return it IFF it resolves to a unique project-local in-source type.
     * Otherwise {@link Optional#empty()} — no fabrication. The returned type is the outer call's static
     * receiver type. {@code keySink} captures the same method-bucket probes as the outer resolution so the
     * bounded-relink closure (163) stays sound for chained callers.
     */
    Optional<String> chainedReturnType(String innerReceiverType, String methodName, int argumentCount,
            FileContext context, java.util.function.Consumer<String> keySink) {
        List<Artifact> allCandidates = index.methodCandidates(innerReceiverType, methodName);
        captureMethodKeys(keySink, innerReceiverType, methodName, argumentCount, allCandidates);
        List<Artifact> candidates = candidatesByArity(allCandidates, argumentCount);
        if (candidates.size() != 1) {
            return Optional.empty();
        }
        Artifact candidate = candidates.getFirst();
        // Feature 468 (FR-006): the chain now depends on this method's declared return type, which the
        // method-bucket keys do not see (a return-type-only edit keeps every bucket's count).
        JavaResolutionKeys.returnType(candidate).ifPresent(keySink);
        Object declaredReturn = candidate.fields().get(JavaArtifactFields.RETURN_TYPE);
        if (!(declaredReturn instanceof String returnType) || returnType.isBlank()) {
            return Optional.empty();
        }
        String erased = JavaCallProjectIndex.eraseGenericArguments(returnType);
        // Feature 468 (FR-003): the return type is written in the file that declares the method, so it
        // resolves in that file's scope, not the caller's.
        String declaring = JavaCallProjectIndex.containingTypeOf(candidate)
                .orElseGet(() -> JavaCallProjectIndex.typeOfMember(candidate));
        List<String> typeCandidates = resolveType(erased, declaringScope(declaring, context, keySink), keySink);
        // The erased return type MUST resolve to a unique project-local in-source type (an artifact in the
        // index). A non-project-local (external/unknown/primitive/void) return type yields no edge.
        if (typeCandidates.size() != 1) {
            return Optional.empty();
        }
        String resolved = typeCandidates.getFirst();
        return index.type(resolved).isPresent() ? Optional.of(resolved) : Optional.empty();
    }

    /**
     * Feature 468 (FR-003, plan D2): the scope a type written in {@code typeFqn}'s body resolves in — that
     * type's file package and imports, with {@code typeFqn} as the enclosing type. Falls back to
     * {@code fallback} (the caller's scope, as before 468) when the type is not indexed or records neither
     * package nor imports (US3-5).
     */
    FileContext declaringScope(String typeFqn, FileContext fallback, java.util.function.Consumer<String> keySink) {
        Optional<DeclaringScope> declaring = declaringScopes.computeIfAbsent(typeFqn, fqn -> index.type(fqn)
                .flatMap(FileContext::ofDeclaringType)
                .map(scope -> new DeclaringScope(scope, JavaResolutionKeys.scope(scope))));
        // Feature 468 (FR-006): the caller now depends on the declaring file's package and imports, so it
        // records that scope's key on every read (the cache must not hide it from a second caller); an
        // import or package edit there changes the key and re-links it.
        declaring.ifPresent(scope -> keySink.accept(scope.key()));
        return declaring.map(DeclaringScope::context).orElse(fallback);
    }

    List<String> resolveType(String typeName, FileContext context, java.util.function.Consumer<String> keySink) {
        return resolveTypeTiered(typeName, context, keySink, false).candidates();
    }

    /**
     * Feature 490 (research R8): which JLS scope tier decided a type name. {@code NONE} covers both "no
     * candidate" and the qualified miss that {@link #resolveType} still answers with the unindexed name.
     */
    enum Tier { QUALIFIED, PARTIAL, ENCLOSING, SINGLE_IMPORT, PACKAGE, ON_DEMAND, JAVA_LANG, FALLBACK, EXTERNAL, NONE }

    /** Feature 490: {@link #resolveType}'s candidates plus the tier that produced them. */
    record TypeResolution(List<String> candidates, Tier tier) {
        TypeResolution {
            candidates = List.copyOf(candidates);
        }
    }

    /**
     * Feature 490 (R8): the tier-aware core of {@link #resolveType}. With {@code header = false} the candidates
     * and every recorded key are exactly {@code resolveType}'s (the calls pin). With {@code header = true} the
     * name is read in the declaring type's HEADER (its {@code extends}/{@code implements} clauses), where the
     * type's own and inherited member types are not in scope (JLS §6.3, §8.1.6) but its enclosing types'
     * members are; the skipped probes are still recorded, so the key set stays a superset.
     */
    TypeResolution resolveTypeTiered(String typeName, FileContext context,
            java.util.function.Consumer<String> keySink, boolean header) {
        String erased = JavaCallProjectIndex.eraseGenericArguments(typeName);
        if (erased.isBlank() || isPrimitiveOrVoid(erased)) {
            return new TypeResolution(List.of(), Tier.NONE);
        }
        if (erased.contains(".")) {
            // FR-011: capture the qualified-type probe UNCONDITIONALLY, mirroring the UNCONDITIONAL
            // index.type(erased) probe below. A project-local type living under an external-LOOKING prefix
            // (org.openmrs.*, javax.*, jakarta.*, com.* …) is still resolved here, and the derive side mints
            // type:<fqn> for it on add/remove — so an FQN-referencing caller that did NOT record this probe
            // would be dropped from the closure, silently keeping a stale link. Capturing the probe (hit OR
            // miss) regardless of the external-look is what closes that hole (FR-011). Resolution logic below
            // is unchanged — only the capture is now unconditional.
            keySink.accept(JavaResolutionKeys.type(erased));
            // Feature 519: a local type's stored name is accepted here. This resolver re-resolves the names it has
            // already qualified (a local variable typed with a local class comes back as its stored name), so it
            // cannot tell a written spelling from a resolved one; a written qualified spelling of a local type does
            // not compile (JLS 6.7), so accepting it binds nothing real code writes.
            Optional<Artifact> exact = index.type(erased);
            if (exact.isPresent()) {
                return new TypeResolution(List.of(exact.get().qualifiedName()), Tier.QUALIFIED);
            }
            if (looksExternal(erased)) {
                return new TypeResolution(List.of(), Tier.EXTERNAL);
            }
            return partiallyQualified(erased, context, keySink, header)
                    // The pre-490 answer for calls: the unindexed name itself. No project type matched.
                    .orElse(new TypeResolution(List.of(erased), Tier.NONE));
        }
        // Feature 468 (FR-001): Java's scope order, nearest first. Every tier's probes are issued and
        // recorded (163 FR-011, hit OR miss) BEFORE one tier is selected, so the captured key set is a
        // superset of the pre-468 union's and no bounded-relink closure can shrink (plan R1).
        List<String> enclosing = probeEnclosing(erased, context, keySink, header);
        String imported = context.importsBySimpleName().get(erased);
        List<String> singleImport = imported == null ? List.of() : probe(imported, keySink);
        String samePackage = context.packageName().isBlank() ? erased : context.packageName() + "." + erased;
        List<String> packageTier = probe(samePackage, keySink);
        LinkedHashSet<String> onDemand = new LinkedHashSet<>();
        for (String wildcard : context.wildcardImports()) {
            onDemand.addAll(probe(wildcard + "." + erased, keySink));
        }
        keySink.accept(JavaResolutionKeys.simpleName(erased));
        List<String> fallback = index.typesBySimpleName(erased).stream().map(Artifact::qualifiedName)
                .distinct().sorted().toList();
        if (!enclosing.isEmpty()) {
            return new TypeResolution(enclosing, Tier.ENCLOSING);
        }
        if (imported != null) {
            // A single-type import decides the name even when it names no project type: the fallback
            // must never substitute an unrelated homonym for an imported external class.
            return new TypeResolution(singleImport, singleImport.isEmpty() ? Tier.EXTERNAL : Tier.SINGLE_IMPORT);
        }
        if (!packageTier.isEmpty()) {
            return new TypeResolution(packageTier, Tier.PACKAGE);
        }
        if (!onDemand.isEmpty()) {
            return new TypeResolution(onDemand.stream().sorted().toList(), Tier.ON_DEMAND);
        }
        // Feature 471 (FR-001): java.lang.* is imported on demand implicitly (JLS §7.3). Tiers 1-4 shadow
        // it; the project-wide fallback must not hand an unimported java.lang name to a project homonym.
        if (JavaLangNames.contains(erased)) {
            return new TypeResolution(List.of(), Tier.JAVA_LANG);
        }
        return new TypeResolution(fallback, fallback.isEmpty() ? Tier.NONE : Tier.FALLBACK);
    }

    /**
     * Feature 476: a dotted name that missed the exact lookup may be a member type written through a
     * simple name ({@code Outer.Inner}, JLS §6.5.5.2), not a fully qualified one. The rule is feature
     * 346's ({@link JavaTypeScope#resolvePartiallyQualified}), applied with this resolver's own tiers:
     * the leading segment must resolve to exactly one project type, and the assembled name must be
     * indexed. Every probe is recorded, hit or miss, so adding the holder or the member re-links.
     * Empty when the rule does not apply; the caller then keeps the pre-476 answer.
     */
    private Optional<TypeResolution> partiallyQualified(String erased, FileContext context,
            java.util.function.Consumer<String> keySink, boolean header) {
        int firstDot = erased.indexOf('.');
        if (firstDot <= 0 || firstDot == erased.length() - 1) {
            return Optional.empty();
        }
        TypeResolution holder = resolveTypeTiered(erased.substring(0, firstDot), context, keySink, header);
        if (holder.candidates().size() != 1) {
            return Optional.empty();
        }
        List<String> assembled = probe(holder.candidates().getFirst() + erased.substring(firstDot), keySink);
        // Feature 519: Local.Deeper names a member of a local type only through that local type's own simple name; a
        // named holder (Owner.Local) never reaches a local type, and no holder reaches a type declared in a body.
        assembled = isLocalType(holder.candidates().getFirst()) ? withoutBodyDeclared(assembled)
                : withoutLocalTypes(assembled);
        if (assembled.isEmpty()) {
            return Optional.empty();
        }
        // Feature 490: a holder that only the project-wide fallback or a single on-demand import names keeps
        // that tier, so references_type refuses (fallback) or downgrades (on-demand) it exactly as it would the
        // holder written alone. The candidates are unchanged, so calls is unaffected.
        Tier tier = holder.tier() == Tier.FALLBACK || holder.tier() == Tier.ON_DEMAND ? holder.tier() : Tier.PARTIAL;
        return Optional.of(new TypeResolution(assembled, tier));
    }

    /** One exact-FQN probe, recorded; the hit as a one-element list. */
    private List<String> probe(String qualifiedName, java.util.function.Consumer<String> keySink) {
        keySink.accept(JavaResolutionKeys.type(qualifiedName));
        return index.type(qualifiedName).map(artifact -> List.of(artifact.qualifiedName())).orElse(List.of());
    }

    /**
     * Tier 1: member types of the enclosing type and of each type enclosing it, innermost first. The
     * first enclosing type with a member of this name decides. A member is declared by that type or,
     * when it declares none, inherited from its project supertypes (JLS §8.5): an inherited member type
     * shadows imports and the package as much as a declared one. All probes are recorded.
     */
    private List<String> probeEnclosing(String simpleName, FileContext context,
            java.util.function.Consumer<String> keySink, boolean header) {
        List<String> hit = List.of();
        boolean declaringType = true;
        List<String> chain = enclosingChain(context);
        // Feature 519: a type declared in a body is stored under its owner, so the probe below finds it as if it
        // were a member. Accept it from the owner itself (the innermost type: this resolver resolves bodies, unlike
        // JavaTypeScope, which resolves headers only) or from a type declared inside one of that owner's bodies; a
        // member type of the owner does not see it (JLS 6.3: its scope is the declaring block). The enclosing types are all in this file, so this reads no other file.
        Set<String> bodyScopes = chain.isEmpty() ? Set.of()
                : index.type(chain.getFirst()).map(JavaTypeScope::localScopes).map(Set::copyOf).orElse(Set.of());
        for (String enclosingType : chain) {
            List<String> found = probe(enclosingType + "." + simpleName, keySink);
            if (!declaringType && !bodyScopes.contains(enclosingType)) {
                found = withoutBodyDeclared(found);
            }
            if (header && declaringType) {
                // Feature 490 (R8): in its own header a type's members are out of scope. The probes are
                // still recorded (superset), and the walk continues outward.
                declaringType = false;
                if (found.isEmpty()) {
                    inheritedMemberTypes(enclosingType, simpleName, keySink);
                }
                continue;
            }
            declaringType = false;
            if (hit.isEmpty()) {
                // The walk runs only while nothing nearer matched: a nearer hit hides every farther
                // member, and losing it changes a recorded type: key, which re-links the caller anyway.
                hit = found.isEmpty() ? inheritedMemberTypes(enclosingType, simpleName, keySink) : found;
            }
        }
        return hit;
    }

    private boolean isLocalType(String qualifiedName) {
        return index.type(qualifiedName).map(JavaTypeScope::isLocal).orElse(false);
    }

    private List<String> withoutBodyDeclared(List<String> found) {
        return found.stream().filter(name -> index.type(name).map(type -> !JavaTypeScope.declaredInBody(type)).orElse(true))
                .toList();
    }

    private List<String> withoutLocalTypes(List<String> found) {
        return found.stream().filter(name -> index.type(name).map(type -> !JavaTypeScope.isLocal(type)).orElse(true))
                .toList();
    }

    /**
     * Member types named {@code simpleName} that {@code typeFqn} inherits: its project supertypes level by
     * level, nearest first; the first level with a hit decides, and two distinct hits there stay
     * ambiguous (JLS: the name is inherited from both). External supertypes are invisible (their members
     * are unknown). Records, for every type visited, its {@code supers:} key and the probes that resolve
     * its supertype names, and every member probe.
     */
    private List<String> inheritedMemberTypes(String typeFqn, String simpleName,
            java.util.function.Consumer<String> keySink) {
        InheritedMembers walk = inheritedMembers.computeIfAbsent(typeFqn + "#" + simpleName,
                ignored -> walkInheritedMembers(typeFqn, simpleName));
        walk.keys().forEach(keySink);
        return walk.hits();
    }

    private InheritedMembers walkInheritedMembers(String typeFqn, String simpleName) {
        List<String> keys = new ArrayList<>();
        Optional<Artifact> start = index.type(typeFqn);
        if (start.isEmpty()) {
            return new InheritedMembers(List.of(), List.of());
        }
        String inheritorPackage = packageOf(start.get());
        Set<String> visited = new java.util.HashSet<>();
        visited.add(typeFqn);
        List<Artifact> level = List.of(start.get());
        while (!level.isEmpty() && visited.size() <= MAX_INHERITED_WALK) {
            java.util.TreeSet<String> hits = new java.util.TreeSet<>();
            List<Artifact> next = new ArrayList<>();
            for (Artifact type : level) {
                keys.add(JavaResolutionKeys.supertypes(type));
                keys.addAll(JavaResolutionKeys.supertypeNameProbes(type));
                for (String supertype : index.supertypeFqns(type)) {
                    if (!visited.add(supertype)) {
                        continue;
                    }
                    Optional<Artifact> declaring = index.type(supertype);
                    // Feature 519: a type declared in a body is stored under its owner but is not a member, so not
                    // inherited; a member of a local supertype is a member, and is.
                    Optional<Artifact> member = probe(supertype + "." + simpleName, keys::add).stream()
                            .findFirst().flatMap(index::type).filter(found -> !JavaTypeScope.declaredInBody(found));
                    if (member.isPresent()) {
                        // A supertype that declares the name hides any deeper one, inherited or not.
                        keys.add(JavaResolutionKeys.visibility(member.get()));
                        declaring.ifPresent(owner -> keys.add(JavaResolutionKeys.kind(owner)));
                        if (inherited(member.get(), declaring, inheritorPackage)) {
                            hits.add(member.get().qualifiedName());
                        }
                    } else {
                        declaring.ifPresent(next::add);
                    }
                }
            }
            if (!hits.isEmpty()) {
                return new InheritedMembers(List.copyOf(hits), List.copyOf(keys));
            }
            level = next;
        }
        return new InheritedMembers(List.of(), List.copyOf(keys));
    }

    /**
     * JLS §8.5: a member type is inherited unless it is private, and a package-private one only by a
     * type in its own package. A member of an interface or annotation type is implicitly public
     * (JavaParser records it as package-private, having no explicit modifier).
     */
    private static boolean inherited(Artifact member, Optional<Artifact> declaring, String inheritorPackage) {
        Object visibility = member.fields().get(JavaArtifactFields.VISIBILITY);
        if ("public".equals(visibility) || "protected".equals(visibility)) {
            return true;
        }
        boolean declaredInInterface = declaring
                .map(type -> "java.interface".equals(type.kind())
                        || "java.annotation".equals(type.kind())).orElse(false);
        if (declaredInInterface) {
            return true;
        }
        return !"private".equals(visibility) && packageOf(member).equals(inheritorPackage);
    }

    private static String packageOf(Artifact type) {
        Object pkg = type.fields().get(JavaArtifactFields.PACKAGE_NAME);
        return pkg == null ? "" : String.valueOf(pkg);
    }

    /**
     * The enclosing type and every type enclosing it, innermost first: {@code a.Outer.Inner} in package
     * {@code a} gives {@code [a.Outer.Inner, a.Outer]}. Empty when the context has no enclosing type or
     * the enclosing type is not inside the context's package (defensive; data-model E1).
     */
    static List<String> enclosingChain(FileContext context) {
        String type = context.enclosingType();
        if (type.isBlank()) {
            return List.of();
        }
        String pkg = context.packageName();
        if (!pkg.isBlank() && !type.startsWith(pkg + ".")) {
            return List.of();
        }
        int floor = pkg.isBlank() ? 0 : pkg.length() + 1;
        List<String> chain = new ArrayList<>();
        for (String current = type; current.length() > floor; ) {
            chain.add(current);
            int dot = current.lastIndexOf('.');
            if (dot < floor) {
                break;
            }
            current = current.substring(0, dot);
        }
        return List.copyOf(chain);
    }

    // Feature 163 (FR-011): capture the method bucket key(s) — the exact-arity key always; the all-arity
    // key whenever the exact-arity bucket is EMPTY (the candidatesByArity all-arity fallback path). The
    // captured arity is the call-site argument count (= the exact-arity bucket the call probes); the
    // DERIVE side mints the same exact-arity key from each candidate method's DECLARED parameterCount, so
    // adding an overload of arity N pulls in every caller that probed method#N or fell back to #*.
    private void captureMethodKeys(java.util.function.Consumer<String> keySink, String targetType,
            String methodName, int argumentCount, List<Artifact> allCandidates) {
        keySink.accept(JavaResolutionKeys.method(targetType, methodName, argumentCount));
        boolean exactArityEmpty = allCandidates.stream()
                .noneMatch(candidate -> JavaCallProjectIndex.parameterCount(candidate) == argumentCount);
        if (exactArityEmpty) {
            keySink.accept(JavaResolutionKeys.methodAllArity(targetType, methodName));
        }
    }

    boolean looksProjectLocal(String typeName, FileContext context) {
        String erased = JavaCallProjectIndex.eraseGenericArguments(typeName);
        return index.hasProjectPackagePrefix(erased)
                || (!context.packageName().isBlank() && erased.startsWith(context.packageName() + "."))
                || context.importsBySimpleName().containsValue(erased)
                || context.wildcardImports().stream().anyMatch(erased::startsWith);
    }

    // Feature 210 (FR-002): a unique-member edge whose receiver type was locally DERIVED from a
    // method-chain inner call. HEURISTIC (the locally-derived static type is a weaker guarantee than a
    // declared receiver) with the additive `method-chain-receiver` strategy/precision label. EXACT_MEMBER
    // state (it emits a real link to the unique member) — only the confidence + label differ from exact().
    private Resolution chained(String sourceId, String targetId, String callKind) {
        return new Resolution(State.EXACT_MEMBER, sourceId, targetId, Confidence.HEURISTIC,
                "Resolved Java " + callKind + " call via a locally-derived method-chain receiver type",
                "Call expression resolved to project-local " + callKind, callKind, "method-chain-receiver",
                "method-chain receiver type", List.of(), 1, boundedCandidateIds(List.of(targetId)));
    }

    private Resolution exact(String sourceId, String targetId, String callKind, String targetPrecision,
                             String resolutionReason, String reason) {
        return new Resolution(State.EXACT_MEMBER, sourceId, targetId, Confidence.INFERRED, reason,
                "Call expression resolved to project-local " + callKind, callKind, targetPrecision,
                resolutionReason, List.of(), 1, boundedCandidateIds(List.of(targetId)));
    }

    private Resolution fallback(String sourceId, String targetId, String callKind, String resolutionReason,
                                ResolutionRequest request, List<String> memberCandidateIds) {
        Diagnostic diagnostic = requestDiagnostic(JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK,
                DiagnosticSeverity.INFO, "Java call fell back to unambiguous declaring class.", request,
                List.of(targetId), Map.of("targetPrecision", "declaring-class-fallback"));
        return new Resolution(State.CLASS_FALLBACK, sourceId, targetId, Confidence.HEURISTIC,
                "Resolved Java " + callKind + " call to declaring class fallback",
                "Call expression resolved to declaring class fallback", callKind, "declaring-class-fallback",
                resolutionReason, List.of(diagnostic), memberCandidateIds.size(),
                boundedCandidateIds(memberCandidateIds));
    }

    private Resolution diagnostic(String code, String message, ResolutionRequest request, String callKind,
                                  List<String> candidates) {
        DiagnosticSeverity severity = DiagnosticSeverity.WARN;
        Diagnostic diagnostic = requestDiagnostic(code, severity, message, request, candidates, Map.of());
        State state = JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE.equals(code)
                ? State.AMBIGUOUS : State.UNRESOLVED_PROJECT_LOOKING;
        return new Resolution(state, request.sourceId(), "", Confidence.HEURISTIC, message, message, callKind,
                "", "", List.of(diagnostic), 0, List.of());
    }

    // Feature 084: deterministic, bounded candidate-id list for inferred links. Sorted for stable
    // output (SC-005); emitted only at/below the cap so per-link payloads stay bounded (RC-006).
    private static List<String> boundedCandidateIds(List<String> ids) {
        if (ids.isEmpty() || ids.size() > CANDIDATE_ID_CAP) {
            return List.of();
        }
        return ids.stream().sorted().toList();
    }

    /**
     * Feature 084: classify a receiver expression whose type the extractor could NOT infer (the former
     * silent-drop point). Resolve the receiver text to a qualified type when possible, then match the
     * resolver's external-prefix set; default to PROJECT_LOCAL when unresolvable (the honest default —
     * an external receiver normally types via an import and never reaches this point).
     */
    ReceiverClassification classifyReceiver(String receiverText, FileContext context) {
        return classifyReceiver(receiverText, context, NO_CAPTURE);
    }

    /**
     * Feature 471 (FR-002, plan D3): as above, recording every probe into {@code keySink}. The first
     * segment's tiers now decide a dotted receiver's classification, so the stored diagnostic depends on
     * the index and its inputs must be keyed.
     */
    ReceiverClassification classifyReceiver(String receiverText, FileContext context,
            java.util.function.Consumer<String> keySink) {
        if (receiverText == null || receiverText.isBlank()) {
            return ReceiverClassification.PROJECT_LOCAL;
        }
        if (receiverText.contains(".")) {
            // Feature 471: a dotted receiver on a java.lang type (System.out, Thread.currentThread()) is
            // classified as its first segment would be. Set members are identifiers, so `(x`, `a[0]` or
            // `f()` never match.
            String first = receiverText.substring(0, receiverText.indexOf('.'));
            if (JavaLangNames.contains(first)) {
                return classifyReceiver(first, context, keySink);
            }
            return looksExternal(receiverText) ? ReceiverClassification.EXTERNAL
                    : ReceiverClassification.PROJECT_LOCAL;
        }
        // A bare simple name: prefer a project-local resolution, else consult the single-name import
        // map (an explicitly imported external type resolves to nothing project-local but its import
        // target is a known-external qualified name).
        List<String> resolved = resolveType(receiverText, context, keySink);
        if (resolved.size() == 1 && looksExternal(resolved.getFirst())) {
            return ReceiverClassification.EXTERNAL;
        }
        if (resolved.isEmpty()) {
            // Feature 468 (plan R5): a single-type import decides the name. An imported simple name that
            // resolves to no project type is external whatever its package looks like.
            String imported = context.importsBySimpleName().get(receiverText);
            if (imported != null && (looksExternal(imported) || index.type(imported).isEmpty())) {
                return ReceiverClassification.EXTERNAL;
            }
            // Feature 471 (FR-002): no scope tier names it, so Java means the java.lang type.
            if (imported == null && JavaLangNames.contains(receiverText)) {
                return ReceiverClassification.EXTERNAL;
            }
        }
        return ReceiverClassification.PROJECT_LOCAL;
    }

    private Diagnostic requestDiagnostic(String code, DiagnosticSeverity severity, String message,
                                         ResolutionRequest request, List<String> candidates,
                                         Map<String, Object> extraDetails) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("call", request.callLabel());
        details.put("candidates", candidates);
        details.putAll(extraDetails);
        Evidence evidence = new Evidence(JavaCallEvidenceFactory.PRODUCER, request.sourcePath(),
                request.lineStart().orElse(null), request.lineEnd().orElse(null), request.callLabel(), message,
                Confidence.HEURISTIC);
        return new Diagnostic(code, severity, message, List.of(request.sourceId()), request.sourcePath(),
                List.of(evidence), "Inspect the call target or add missing project artifacts.",
                request.generationId(), JavaCallEvidenceFactory.PRODUCER, details);
    }

    private List<Artifact> candidatesByArity(List<Artifact> candidates, int argumentCount) {
        List<Artifact> exactArity = candidates.stream()
                .filter(candidate -> JavaCallProjectIndex.parameterCount(candidate) == argumentCount)
                .toList();
        return exactArity.isEmpty() ? candidates : exactArity;
    }

    private boolean looksExternal(String typeName) {
        return EXTERNAL_PREFIXES.stream().anyMatch(typeName::startsWith);
    }

    private boolean isPrimitiveOrVoid(String typeName) {
        return Set.of("byte", "short", "int", "long", "float", "double", "boolean", "char", "void")
                .contains(typeName);
    }

    private Resolution ignoredExternal() {
        return new Resolution(State.IGNORED_EXTERNAL, "", "", Confidence.HEURISTIC, "", "", "", "", "", List.of(),
                0, List.of());
    }

    enum ReceiverClassification {
        PROJECT_LOCAL,
        EXTERNAL
    }

    static FileContext fileContext(String packageName, List<ImportDeclaration> imports) {
        Map<String, String> importsBySimpleName = new LinkedHashMap<>();
        List<String> wildcardImports = new ArrayList<>();
        for (ImportDeclaration declaration : imports) {
            if (declaration.isStatic()) {
                continue;
            }
            if (declaration.isAsterisk()) {
                wildcardImports.add(declaration.getNameAsString());
            } else {
                String qualifiedName = declaration.getNameAsString();
                importsBySimpleName.put(JavaCallProjectIndex.simpleName(qualifiedName), qualifiedName);
            }
        }
        return new FileContext(packageName == null ? "" : packageName, importsBySimpleName, wildcardImports);
    }

    enum State {
        EXACT_MEMBER,
        CLASS_FALLBACK,
        UNRESOLVED_PROJECT_LOOKING,
        AMBIGUOUS,
        IGNORED_EXTERNAL
    }

    /**
     * The scope a simple type name is resolved in. Feature 468: {@code enclosingType} is the FQN of the
     * type whose body contains the reference ({@code ""} when none); its member types, and those of every
     * type enclosing it, are scope tier 1.
     */
    record FileContext(String packageName, Map<String, String> importsBySimpleName, List<String> wildcardImports,
            String enclosingType) {
        FileContext {
            packageName = packageName == null ? "" : packageName;
            importsBySimpleName = Map.copyOf(importsBySimpleName == null ? Map.of() : importsBySimpleName);
            wildcardImports = List.copyOf(wildcardImports == null ? List.of() : wildcardImports);
            enclosingType = enclosingType == null ? "" : enclosingType;
        }

        FileContext(String packageName, Map<String, String> importsBySimpleName, List<String> wildcardImports) {
            this(packageName, importsBySimpleName, wildcardImports, "");
        }

        /** This file's scope, seen from inside the body of {@code typeFqn}. */
        FileContext withEnclosingType(String typeFqn) {
            return new FileContext(packageName, importsBySimpleName, wildcardImports, typeFqn);
        }

        /**
         * Feature 468 (FR-003): the scope of the body of {@code type}, rebuilt from the package and imports
         * its artifact records ({@link JavaDeclarationArtifactFactory} writes them on every type). Empty
         * when the artifact records neither, so the caller keeps its own scope.
         */
        static Optional<FileContext> ofDeclaringType(Artifact type) {
            if (type == null) {
                return Optional.empty();
            }
            Object pkg = type.fields().get(JavaArtifactFields.PACKAGE_NAME);
            Object imports = type.fields().get(JavaArtifactFields.IMPORTS);
            if (pkg == null && !(imports instanceof Map<?, ?>)) {
                return Optional.empty();
            }
            Map<String, String> bySimpleName = new LinkedHashMap<>();
            List<String> wildcards = new ArrayList<>();
            if (imports instanceof Map<?, ?> map) {
                for (String normal : stringList(map.get("normal"))) {
                    bySimpleName.put(JavaCallProjectIndex.simpleName(normal), normal);
                }
                for (String wildcard : stringList(map.get("wildcard"))) {
                    if (wildcard.startsWith("static ") || !wildcard.endsWith(".*")) {
                        continue;
                    }
                    wildcards.add(wildcard.substring(0, wildcard.length() - 2));
                }
            }
            return Optional.of(new FileContext(pkg == null ? "" : String.valueOf(pkg), bySimpleName, wildcards,
                    type.qualifiedName()));
        }

        private static List<String> stringList(Object value) {
            return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
        }
    }

    interface ResolutionRequest {
        String sourceId();

        FileContext fileContext();

        String sourcePath();

        String callLabel();

        String generationId();

        Optional<Integer> lineStart();

        Optional<Integer> lineEnd();
    }

    record MethodRequest(
            String sourceId,
            String enclosingType,
            Optional<String> scopeType,
            String scopeLabel,
            String methodName,
            int argumentCount,
            FileContext fileContext,
            String sourcePath,
            String callLabel,
            String generationId,
            Optional<Integer> lineStart,
            Optional<Integer> lineEnd,
            // Feature 210 (FR-002): true when scopeType was DERIVED from a method-chain receiver (the
            // outer call of a `inner().outer()` chain). Drives the HEURISTIC method-chain-receiver label.
            boolean chainedReceiver
    ) implements ResolutionRequest {
        // Convenience constructor preserving the pre-210 12-arg shape (non-chained receiver). Keeps
        // existing call sites/tests compiling without restating the additive chainedReceiver flag.
        MethodRequest(String sourceId, String enclosingType, Optional<String> scopeType, String scopeLabel,
                String methodName, int argumentCount, FileContext fileContext, String sourcePath,
                String callLabel, String generationId, Optional<Integer> lineStart, Optional<Integer> lineEnd) {
            this(sourceId, enclosingType, scopeType, scopeLabel, methodName, argumentCount, fileContext,
                    sourcePath, callLabel, generationId, lineStart, lineEnd, false);
        }
    }

    record ConstructorRequest(
            String sourceId,
            String typeName,
            int argumentCount,
            FileContext fileContext,
            String sourcePath,
            String callLabel,
            String generationId,
            Optional<Integer> lineStart,
            Optional<Integer> lineEnd
    ) implements ResolutionRequest {
    }

    record Resolution(
            State state,
            String sourceId,
            String targetId,
            Confidence confidence,
            String reason,
            String evidenceReason,
            String callKind,
            String targetPrecision,
            String resolutionReason,
            List<Diagnostic> diagnostics,
            int candidateCount,
            List<String> candidateIds
    ) {
        Resolution {
            candidateIds = List.copyOf(candidateIds == null ? List.of() : candidateIds);
        }

        boolean emitsLink() {
            return state == State.EXACT_MEMBER || state == State.CLASS_FALLBACK;
        }

        /**
         * Feature 242 (FR-007/FR-010): a copy retargeted/upgraded by a higher-precedence lane. The state
         * becomes {@code EXACT_MEMBER} (it emits a link), the target/confidence/precision/reason are
         * rewritten to the producing lane's values, and the heuristic candidate set is reset (the bytecode
         * resolution is exact, not a candidate list).
         */
        Resolution withRetarget(String newTargetId, Confidence newConfidence, String newPrecision,
                String newReason) {
            return new Resolution(State.EXACT_MEMBER, sourceId, newTargetId, newConfidence, newReason,
                    newReason, callKind, newPrecision, newReason, diagnostics, 0, List.of());
        }

        /**
         * Feature 243 (FR-007): ORIGINATE a freshly MINTED edge for a call the heuristic dropped
         * (receiver untypable) but fresh bytecode confirms resolves to a single project method. Unlike
         * {@link #withRetarget} this does not copy an existing resolution — the drop branch has none. State
         * is {@code EXACT_MEMBER} (it emits a link) at {@code INFERRED}: a MINTED edge is recall recovery,
         * NOT a confirmed retarget, so CG3 (275, FR-003) keeps it {@code INFERRED} — only the
         * {@code bytecode-confirmed} confirm path is promoted to {@code EXACT}; the {@code bytecode-minted}
         * marker lands in {@code targetPrecision} (the evidence factory mirrors it into
         * {@code resolutionStrategy}); no
         * candidate set (the bytecode resolution is a single exact target, not a candidate list).
         */
        static Resolution minted(String sourceId, String targetId, String callKind, String resolutionReason,
                String reason) {
            return new Resolution(State.EXACT_MEMBER, sourceId, targetId, Confidence.INFERRED, reason,
                    "Call expression resolved to project-local " + callKind + " via bytecode (minted)",
                    callKind, BYTECODE_MINTED, resolutionReason, List.of(), 0, List.of());
        }
    }

    /** Feature 243: the precision/strategy marker distinguishing a minted recall edge (FR-007). */
    static final String BYTECODE_MINTED = "bytecode-minted";
}
