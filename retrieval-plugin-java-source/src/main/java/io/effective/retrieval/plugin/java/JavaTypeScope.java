package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 346 (ROADMAP #204) — the COMPLETE simple-name reachability and selection rule for Java type
 * references, extracted as one callable unit so that production ({@link TypeResolver}) and the
 * nested-resolution census measure the same thing by construction rather than by review.
 *
 * <p><b>Why this class exists at all.</b> Before it, a candidate's package was derived by splitting its
 * qualified name at the last dot. A nested type {@code pkg.Outer.Inner} therefore reported its package
 * as {@code pkg.Outer} and could never be same-package reachable — so a nested sibling either resolved
 * to nothing, or lost to a top-level homonym that only *looked* like the sole reachable candidate.
 * Both failures are reproduced in {@link NestedTypeResolutionTest}.
 *
 * <h2>The rule</h2>
 *
 * A candidate is reachable from a declaring type through exactly one of four arms, each carrying a
 * <b>scope depth</b>; the nearest depth wins, and only a tie at the minimum depth is ambiguous:
 *
 * <ol>
 *   <li><b>enclosing</b> (depth 1..k, nearest first) — the candidate is a member type of a type that
 *       <i>lexically encloses</i> the declaring type. Gated on package-field equality, the same source
 *       file, and membership of the declaring type's <b>strict</b> enclosing chain.</li>
 *   <li><b>same-package</b> ({@link #PACKAGE_OR_IMPORT}) — equal package <i>fields</i>, and the
 *       candidate is <b>top-level</b>.</li>
 *   <li><b>single-type import</b> ({@link #PACKAGE_OR_IMPORT}) — unchanged.</li>
 *   <li><b>type-import-on-demand</b> ({@link #PACKAGE_OR_IMPORT}) — an import of the candidate's
 *       <i>enclosing type</i> (or, for a top-level candidate, its package) followed by {@code .*}.
 *       Unchanged, and deliberately so: {@code import pkg.Outer.*;} is what brings {@code Inner} into
 *       scope under its simple name, and {@code import pkg.*;} does not.</li>
 * </ol>
 *
 * <h2>Three things this rule deliberately does NOT do</h2>
 *
 * <ul>
 *   <li><b>The declaring type's own member types are not reachable.</b> A member type's scope is the
 *       enclosing class's <i>body</i>; the {@code extends} / {@code implements} clause being resolved
 *       is in the <i>header</i>, outside it. Granting own-member scope would make
 *       {@code class Foo extends Bar} prefer a nested {@code Foo.Bar} over a correctly package-reachable
 *       {@code pkg.Bar} — this feature's own defect with the arguments swapped. Enforced structurally:
 *       {@link #enclosingChain} returns <b>proper</b> prefixes only.</li>
 *   <li><b>A supertype's member types are not reachable.</b> Legal Java, but resolving it means walking
 *       supertypes from inside the resolver that is resolving supertypes.</li>
 *   <li><b>Package scope is not widened for nested candidates.</b> Reading the package <i>field</i>
 *       rather than splitting the qualified name is a <b>narrowing</b>: it removes the accidental
 *       reachability that a package literally named {@code pkg.Outer} used to grant to
 *       {@code pkg.Outer.Inner}.</li>
 * </ul>
 *
 * <p><b>The same-file conjunct is a language consequence, not a heuristic.</b> A member type is always
 * declared in its enclosing type's compilation unit, and a type nested in that same enclosing type is
 * in that file too. Requiring it removed the one collision 346's measurement found: before feature 519 a
 * class nested inside a <i>method-local</i> class was stored as {@code com.acme.Local.Deeper}, which can
 * coincide with a member of a real top-level {@code com.acme.Local} elsewhere in the package. Since 519 it
 * is stored under its owner ({@code com.acme.Host.Local.Deeper}); the conjunct stays as the language rule.
 * When either source location is missing the arm is <b>skipped</b> — which can only refuse, never mint.
 *
 * <p><b>Local and anonymous-body types (feature 519).</b> They are stored under every enclosing named type
 * ({@code pkg.Outer.Local}), so the chain arithmetic below sees them as nested in their owner. Their scope is
 * a block of the owner's body, not a member scope. This class resolves headers ({@code extends}, {@code implements}),
 * and no header lies inside that block, so {@link #depth} reaches such a type only from a type declared inside one
 * of its owner's bodies, never from the owner itself, and keeps it out of the same-package and import arms.
 */
final class JavaTypeScope {

    /** Scope depth shared by the same-package and both import arms; strictly farther than any nesting. */
    static final int PACKAGE_OR_IMPORT = Integer.MAX_VALUE;

    /** Not reachable by any arm. */
    static final int UNREACHABLE = -1;

    private final JavaCallProjectIndex index;

    JavaTypeScope(JavaCallProjectIndex index) {
        this.index = index;
    }

    // ---- chain / nesting -------------------------------------------------------------------------

    /** The package this artifact records for itself — the exact ground truth, never a name split. */
    static String packageField(Artifact type) {
        Object value = type.fields().get(JavaArtifactFields.PACKAGE_NAME);
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * The nesting path: the qualified name with its own recorded package prefix removed. For
     * {@code com.acme.Outer.Mid.Leaf} in package {@code com.acme} this is {@code Outer.Mid.Leaf}.
     */
    static String nestingPath(Artifact type) {
        String qualified = type.qualifiedName() == null ? "" : type.qualifiedName();
        String pkg = packageField(type);
        if (pkg.isEmpty()) {
            return qualified;
        }
        String prefix = pkg + ".";
        return qualified.startsWith(prefix) ? qualified.substring(prefix.length()) : qualified;
    }

    /**
     * The enclosing types of {@code type}, <b>innermost first</b>, as fully-qualified names. Empty for a
     * top-level type. Since feature 519 a method-local class has its owner here ({@code pkg.Host} for
     * {@code pkg.Host.Local}); before it the qualified-name walk stopped at the method body and the chain was
     * empty.
     *
     * <p>These are <b>proper</b> prefixes: {@code type} itself is never a member of its own chain. That
     * is what makes own-member scope structurally unreachable rather than merely unimplemented.
     */
    static List<String> enclosingChain(Artifact type) {
        String path = nestingPath(type);
        int lastDot = path.lastIndexOf('.');
        if (lastDot < 0) {
            return List.of();
        }
        String pkg = packageField(type);
        List<String> chain = new ArrayList<>();
        // Walk the proper prefixes from the longest (innermost) to the shortest (outermost).
        for (int dot = lastDot; dot > 0; dot = path.lastIndexOf('.', dot - 1)) {
            String prefix = path.substring(0, dot);
            chain.add(pkg.isEmpty() ? prefix : pkg + "." + prefix);
        }
        return List.copyOf(chain);
    }

    /** The type that directly encloses {@code type}, or {@code ""} when it is top-level. */
    static String enclosingFqn(Artifact type) {
        List<String> chain = enclosingChain(type);
        return chain.isEmpty() ? "" : chain.get(0);
    }

    static boolean isTopLevel(Artifact type) {
        return enclosingChain(type).isEmpty();
    }

    // ---- reachability ----------------------------------------------------------------------------

    /**
     * The scope depth at which {@code candidate} is reachable from {@code declaring}, or
     * {@link #UNREACHABLE}. Smaller is nearer; {@link #PACKAGE_OR_IMPORT} is farther than any nesting.
     */
    static int depth(Artifact declaring, Artifact candidate) {
        // Feature 519: a local or anonymous-body type is in scope inside its block of the owner's body only (JLS 6.3).
        // Every caller resolves a header, and the owner's own header is outside that block, so the owner never sees
        // it. From a type declared inside one of the owner's bodies (a later local class, or a type nested in one)
        // the enclosing arm applies; from a member type of the owner, any other type of the package, or through an
        // import, it is unreachable. A member of a local type is an ordinary member: the enclosing arm alone, so
        // never in its own type's header. Before 519 all of these were stored as `pkg.Local`, read as top-level,
        // and reached by every type in their package.
        if (isLocal(candidate)) {
            if (!declaredInBody(candidate)) {
                return enclosingDepth(declaring, candidate);
            }
            return localScopes(declaring).contains(enclosingFqn(candidate))
                    ? enclosingDepth(declaring, candidate)
                    : UNREACHABLE;
        }
        int enclosing = enclosingDepth(declaring, candidate);
        if (enclosing != UNREACHABLE) {
            return enclosing;
        }
        return samePackage(declaring, candidate) || importsCandidate(declaring, candidate)
                ? PACKAGE_OR_IMPORT
                : UNREACHABLE;
    }

    /** Whether {@code type} is a local or anonymous-body type, or is nested in one (the producer's flag). */
    static boolean isLocal(Artifact type) {
        return Boolean.TRUE.equals(type.fields().get(JavaArtifactFields.LOCAL_TYPE));
    }

    /** The named types whose bodies enclose {@code type}, innermost first; empty for a type outside every body. */
    static List<String> localScopes(Artifact type) {
        return asStringList(type.fields().get(JavaArtifactFields.LOCAL_SCOPES));
    }

    /**
     * Whether {@code type} was declared in a body of its enclosing type (a method, initializer or anonymous body)
     * rather than as a member of it. Both are stored as {@code pkg.Outer.Name}; only the first is scoped to a body.
     */
    static boolean declaredInBody(Artifact type) {
        return isLocal(type) && localScopes(type).contains(enclosingFqn(type));
    }

    /** Arm 1. Depth is 1 for the innermost enclosing type, 2 for the next one out, and so on. */
    private static int enclosingDepth(Artifact declaring, Artifact candidate) {
        String candidateEnclosing = enclosingFqn(candidate);
        if (candidateEnclosing.isEmpty()) {
            return UNREACHABLE;
        }
        if (!packageField(declaring).equals(packageField(candidate))) {
            return UNREACHABLE;
        }
        // A member type is always declared in its enclosing type's compilation unit, so the declaring
        // type and a sibling member share a file. Missing either location skips the arm entirely.
        String declaringFile = declaring.sourceLocation();
        String candidateFile = candidate.sourceLocation();
        if (declaringFile == null || declaringFile.isBlank() || !declaringFile.equals(candidateFile)) {
            return UNREACHABLE;
        }
        int position = enclosingChain(declaring).indexOf(candidateEnclosing);
        return position < 0 ? UNREACHABLE : position + 1;
    }

    /** Arm 2. Package FIELDS, and top-level candidates only — a nested type is not in package scope. */
    private static boolean samePackage(Artifact declaring, Artifact candidate) {
        return isTopLevel(candidate) && packageField(declaring).equals(packageField(candidate));
    }

    /** Arms 3 and 4, unchanged in behaviour: single-type import, then type-import-on-demand. */
    private static boolean importsCandidate(Artifact declaring, Artifact candidate) {
        Object importsObj = declaring.fields().get(JavaArtifactFields.IMPORTS);
        if (!(importsObj instanceof Map<?, ?> imports)) {
            return false;
        }
        String candidateFqn = candidate.qualifiedName();
        if (asStringList(imports.get("normal")).contains(candidateFqn)) {
            return true;
        }
        // On demand, the scope named is the candidate's ENCLOSING TYPE when it is nested, and its
        // package when it is top-level: `import pkg.Outer.*;` reaches `Inner`, `import pkg.*;` does not.
        String onDemandScope = isTopLevel(candidate) ? packageField(candidate) : enclosingFqn(candidate);
        if (onDemandScope.isEmpty()) {
            return false;
        }
        return asStringList(imports.get("wildcard")).contains(onDemandScope + ".*");
    }

    private static List<String> asStringList(Object value) {
        return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }

    // ---- selection -------------------------------------------------------------------------------

    /**
     * Resolve {@code simple} against the project index relative to {@code declaring}: the reachable
     * candidate at the nearest scope depth, or {@code null} when nothing is reachable or when two or
     * more tie at that depth. A tie is the honesty path and is never broken by preference.
     */
    Artifact resolveSimpleName(Artifact declaring, String simple) {
        return select(declaring, index.typesBySimpleName(simple));
    }

    /** Package-private for the census, which selects over candidate lists it has gathered itself. */
    static Artifact select(Artifact declaring, List<Artifact> candidates) {
        Artifact nearest = null;
        int nearestDepth = 0;
        boolean tied = false;
        for (Artifact candidate : candidates) {
            int depth = depth(declaring, candidate);
            if (depth == UNREACHABLE) {
                continue;
            }
            // `nearest == null` must lead: PACKAGE_OR_IMPORT is Integer.MAX_VALUE, so seeding
            // nearestDepth with MAX and testing `depth < nearestDepth` would read the FIRST
            // package-reachable candidate as a tie with nothing and refuse every one of them.
            if (nearest == null || depth < nearestDepth) {
                nearestDepth = depth;
                nearest = candidate;
                tied = false;
            } else if (depth == nearestDepth) {
                tied = true;
            }
        }
        return tied ? null : nearest;
    }

    // ---- refusal reasons -------------------------------------------------------------------------

    /**
     * Why a simple name produced no target, plus the candidates involved, for the unresolved-supertype
     * diagnostic. {@code null} when no project type carries the name at all — absence of the reason IS
     * that third case, so the payload on that path is unchanged.
     */
    record Refusal(String reason, List<String> candidateIds) {
    }

    /** The reason a name was refused because two or more candidates tie at the nearest scope depth. */
    static final String AMBIGUOUS = "ambiguous";

    /** The reason a name was refused because candidates exist but none is in scope. */
    static final String UNREACHABLE_SCOPE = "unreachable-scope";

    /**
     * The reason a <b>qualified</b> name was refused: it missed the exact lookup and could not be
     * recovered as a partially-qualified member reference.
     *
     * <p>This exists because the scope reasons above describe <b>simple-name</b> resolution, and a
     * qualified name never enters it. Explaining {@code java.util.List} by looking up whatever project
     * type happens to be called {@code List} would make the diagnostic state something false — and,
     * worse, would hand an agent an artifact id that has nothing to do with the reference (RC-006).
     * Whether such a name is genuinely external is ROADMAP #185's question, so this reason states only
     * what is known: the qualified name did not resolve.
     */
    static final String QUALIFIED_NAME_UNRESOLVED = "qualified-name-unresolved";

    /**
     * Explain the refusal of an already-erased written name, or {@code null} when there is nothing to
     * explain because no project type carries its simple name.
     */
    Refusal explainRefusal(Artifact declaring, String erased) {
        if (erased.contains(".")) {
            return new Refusal(QUALIFIED_NAME_UNRESOLVED, List.of());
        }
        List<Artifact> candidates = index.typesBySimpleName(erased);
        if (candidates.isEmpty()) {
            return null;
        }
        List<Artifact> reachable = candidates.stream()
                .filter(c -> depth(declaring, c) != UNREACHABLE)
                .toList();
        if (reachable.isEmpty()) {
            return new Refusal(UNREACHABLE_SCOPE, candidates.stream().map(Artifact::id).sorted().toList());
        }
        int nearest = reachable.stream().mapToInt(c -> depth(declaring, c)).min().orElseThrow();
        List<String> tied = reachable.stream()
                .filter(c -> depth(declaring, c) == nearest)
                .map(Artifact::id)
                .sorted()
                .toList();
        return tied.size() >= 2 ? new Refusal(AMBIGUOUS, tied) : null;
    }

    // ---- the whole source branch -----------------------------------------------------------------

    /**
     * The complete source-branch resolution for an already-erased written name: exact qualified-name
     * match first and unchanged, then simple-name resolution by the rule above, then — only when
     * {@code allowPartiallyQualified} — a partially-qualified member reference.
     *
     * <p>{@link TypeResolver} calls this and adds only the bytecode branch on top. The census calls it
     * for its "new" side. One implementation, so the measurement and the shipped rule cannot diverge.
     *
     * @param allowPartiallyQualified User Story 4. The census passes {@code true} to size the dotted
     *     population; production passes it only once that story has cleared its census bar.
     */
    Artifact resolveSourceBranch(Artifact declaring, String erased, boolean allowPartiallyQualified) {
        if (erased.isEmpty()) {
            return null;
        }
        Artifact exact = index.type(erased).orElse(null);
        if (exact != null) {
            // Feature 519: a local type is stored under its owner, but no qualified spelling names it (it has no
            // canonical name, JLS 6.7), so writing the stored name binds nothing.
            return isLocal(exact) ? null : exact;
        }
        if (!erased.contains(".")) {
            return resolveSimpleName(declaring, erased);
        }
        // A dotted name that missed the exact lookup is either genuinely external or a member
        // reference through a simple name. Before User Story 4 the resolver assumed the former.
        return allowPartiallyQualified ? resolvePartiallyQualified(declaring, erased) : null;
    }

    // ---- partially-qualified names ---------------------------------------------------------------

    /**
     * Feature 346 User Story 4. A name such as {@code Outer.Inner} is not fully qualified — it is a
     * member reference through a simple name. Resolve the leading segment by the rule above; if it
     * names exactly one reachable project type, the target is that type's qualified name followed by
     * the remaining segments, and <b>only</b> if such an artifact is actually indexed. A resolvable
     * prefix alone is never licence to invent a target.
     *
     * <p>{@code null} when the name carries no dot, when the leading segment is a package or is
     * ambiguous or unreachable, or when the assembled name is not in the index.
     */
    Artifact resolvePartiallyQualified(Artifact declaring, String erased) {
        int firstDot = erased.indexOf('.');
        if (firstDot <= 0 || firstDot == erased.length() - 1) {
            return null;
        }
        String leading = erased.substring(0, firstDot);
        if (singleTypeImportShadowsExternally(declaring, leading)) {
            return null;
        }
        Artifact prefix = resolveSimpleName(declaring, leading);
        if (prefix == null) {
            return null;
        }
        String assembled = prefix.qualifiedName() + "." + erased.substring(firstDot + 1);
        Artifact member = index.type(assembled).orElse(null);
        // Feature 519: Local.Deeper reaches a member of a local type through the local type's own simple name; a
        // named prefix (Owner.Local) never reaches a local type, and no prefix reaches a type declared in a body.
        return member != null && (isLocal(prefix) ? declaredInBody(member) : isLocal(member)) ? null : member;
    }

    /**
     * Does a single-type import bind {@code simple} to something that is NOT a project type?
     *
     * <p>A single-type import shadows a same-package top-level type (JLS 6.4.1), so in package
     * {@code pkg} with {@code import com.external.Outer;}, the name {@code Outer} means
     * {@code com.external.Outer} even though {@code pkg.Outer} exists. Without this check the
     * partially-qualified path would resolve {@code Outer.Inner} to the project's
     * {@code pkg.Outer.Inner} while Java binds {@code com.external.Outer.Inner} — a <b>new</b> false
     * edge shape, since before this feature a dotted name was refused outright.
     *
     * <p>It is also structurally invisible to the census: a newly-resolving reference has no "before"
     * target, so it can never appear in the old-versus-new retarget diff. That is exactly why it is
     * guarded here rather than measured away.
     *
     * <p><b>Deliberately scoped to the prefix path.</b> The same shadowing gap exists on the plain
     * simple-name path and is <b>pre-existing</b> — closing it there would change resolutions this
     * feature's census never measured. Recorded in the census report as a follow-up rather than fixed
     * opportunistically.
     */
    private boolean singleTypeImportShadowsExternally(Artifact declaring, String simple) {
        Object importsObj = declaring.fields().get(JavaArtifactFields.IMPORTS);
        if (!(importsObj instanceof Map<?, ?> imports)) {
            return false;
        }
        for (String imported : asStringList(imports.get("normal"))) {
            if (!simple.equals(JavaCallProjectIndex.simpleName(imported))) {
                continue;
            }
            // The import decides the name against PACKAGE scope. If it names a project type the
            // normal-import arm resolves it in the usual way; if it does not, the target is external
            // and must not be guessed at.
            //
            // Known over-refusal, in the safe direction: JLS 6.4.1 lets a member type of an ENCLOSING
            // class shadow a single-type import, and this guard returns before the enclosing arm is
            // consulted, so that shape is refused rather than resolved. It costs a refusal, never a
            // wrong edge, and it occurs zero times across the ten census corpora.
            return index.type(imported).isEmpty();
        }
        return false;
    }
}
