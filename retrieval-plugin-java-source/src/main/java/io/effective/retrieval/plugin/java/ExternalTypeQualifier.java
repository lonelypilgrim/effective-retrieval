package io.effective.retrieval.plugin.java;

import java.util.List;

/**
 * Feature 348 (ROADMAP #185) — turn a source-written type name that resolves to no project artifact
 * into an <b>exact</b> external fully-qualified name, or into a named refusal. One predicate, run by
 * the census and by production alike, so the instrument and the shipped behaviour cannot disagree
 * (the same discipline feature 346 established for {@link JavaTypeScope}).
 *
 * <h2>The rule (spec FR-002, FR-002b, FR-002c, FR-002d)</h2>
 *
 * The name is normalised first — annotations dropped, generic arguments erased — and a primitive,
 * an array, {@code var}, {@code void} or an empty result is {@code not-a-type-reference}. Then two
 * arms are tried in order, and the first that applies produces the FQN:
 *
 * <ol>
 *   <li><b>first-segment-import</b> — the first segment has a single-type import ⇒ that import
 *       followed by the remaining segments (a one-segment name yields the import itself,
 *       <b>single-type-import</b>).</li>
 *   <li><b>canonical-name</b> — ≥2 segments, no import for the first segment, and it begins with a
 *       lower-case letter ⇒ the written name IS the canonical name.</li>
 * </ol>
 *
 * If an arm produced a name whose first segment is the reserved {@code java} package, nothing is
 * minted: code cannot be declared there, so the name can never be in-tree and carries no
 * repository-specific meaning. Otherwise the refusal is a type-import-on-demand, or nothing left to
 * blame.
 *
 * <h2>Nothing here asks what is in the project, and that is the point</h2>
 *
 * An earlier cut gated every arm on project membership, which made a boundary record's existence
 * depend on a <b>global absence</b>. The producing pass is per-file-safe, so on an incremental
 * re-index it sees only the changed files — and feature 163's bounded-relink oracle failed exactly
 * as it should: deleting a project type elsewhere never re-extracts the file that referenced it, so
 * the incremental union kept a graph the full rebuild did not produce, and vice versa.
 *
 * <p>The global question is now asked exactly once, over the whole union, by the platform's
 * placeholder-shadowing rule: a record with no source location loses to a real declaration of the
 * same qualified name (or of any prefix of it). This predicate is a pure function of ONE compilation
 * unit's imports and one written name, which is what makes the incremental and full paths agree by
 * construction rather than by an oracle that has to keep checking.
 *
 * <h2>Why arm (b) refuses an upper-case first segment</h2>
 *
 * A source-only index cannot enumerate what an on-demand import or the implicitly-imported platform
 * package supplies, so for a dotted name it cannot decide whether the first segment is a package or
 * a type. {@code Map.Entry} under {@code import java.util.*;}, {@code Thread.State} under no imports
 * at all, and {@code Ext.Inner} under {@code import p.q.*;} are all member references whose first
 * segment is a type — and treating any of them as canonical mints a node whose id is not a
 * fully-qualified name. The condition is <b>refusal-side only</b>: it can prevent a mint, never
 * cause one, which is the same posture {@link JavaTypeScope} takes when a required fact is missing.
 * Its cost is measured by the census rather than assumed away.
 */
final class ExternalTypeQualifier {

    /**
     * What the qualifier needs, which is one compilation unit and nothing else. An interface rather
     * than the artifacts themselves so the rule can be exercised — and sabotaged — without building
     * a graph. Note what is <b>absent</b>: there is no way to ask what the project declares. An
     * earlier cut had one, and FR-012a took it away; the "is this in-tree?" question is asked over the
     * WHOLE UNION by {@code PlaceholderArtifactShadowing}, never per-file and never here. (Over the
     * union, but not at one site: the coordinator applies it to the artifact set and each link
     * extractor applies the same predicate to its own targets, which is why they are separate rows
     * in the sabotage roster.)
     */
    interface Scope {
        /** Non-static single-type imports of the compilation unit, as written FQNs. */
        List<String> normalImports();

        /**
         * On-demand import entries as written, INCLUDING the static ones, which are prefixed
         * {@code "static "}. The distinction matters: only a non-static one can supply a type under
         * a simple name.
         */
        List<String> wildcardImports();

        /**
         * Is this simple name a type VARIABLE in scope — a type parameter of the member carrying the
         * position, or of its declaring type?
         *
         * <p>A type variable is not a type reference at all, and it <b>shadows</b> a type of the same
         * name (JLS 6.4.1). Without this arm a class written {@code class Box<Entry>} in a file that
         * imports {@code java.util.Map.Entry} would mint a boundary record for the import and
         * attribute a type-variable use to it. It also keeps the census's largest refusal bucket from
         * quietly counting every {@code T} and {@code K} as an undecidable external name.
         */
        boolean isTypeVariable(String simpleName);
    }

    /**
     * The single outcome of classifying one reference. {@code fullyQualifiedName} is present only for
     * a minting outcome; every refusal carries {@code null}, so a caller cannot accidentally use a
     * half-derived name.
     */
    record Outcome(String token, String fullyQualifiedName) {
        boolean mints() {
            return JavaExternalBoundaryFields.MINTING_OUTCOMES.contains(token);
        }
    }

    private static final List<String> PRIMITIVES = List.of(
            "byte", "short", "int", "long", "float", "double", "char", "boolean", "void", "var");

    private ExternalTypeQualifier() {
    }

    /**
     * The FR-002b normaliser, shared by both channels so a generic member type cannot mint on one
     * side and vanish on the other. Returns {@code ""} for anything that is not a type reference.
     *
     * <p>Array-ness is decided BEFORE erasure on purpose: {@link JavaCallProjectIndex#eraseGenericArguments}
     * strips {@code []} and {@code ...} along with the type arguments, so a check afterwards could
     * never see them and {@code Ext[]} would silently qualify as {@code Ext}.
     */
    static String normalise(String writtenName) {
        String collapsed = JavaCallProjectIndex.normalizeType(writtenName);
        if (collapsed.isEmpty()) {
            return "";
        }
        // Type annotations are written ahead of the type (`@NonNull String`, `java.util.@Nullable List`).
        StringBuilder withoutAnnotations = new StringBuilder();
        boolean skipping = false;
        for (int i = 0; i < collapsed.length(); i++) {
            char ch = collapsed.charAt(i);
            if (ch == '@') {
                skipping = true;
                continue;
            }
            if (skipping) {
                // An annotation name runs until whitespace; a dot inside it belongs to the annotation.
                if (ch == ' ') {
                    skipping = false;
                }
                continue;
            }
            withoutAnnotations.append(ch);
        }
        String bare = withoutAnnotations.toString().trim();
        if (bare.isEmpty() || bare.indexOf('[') >= 0 || bare.contains("...")) {
            return "";
        }
        String erased = JavaCallProjectIndex.eraseGenericArguments(bare);
        if (erased.isEmpty() || PRIMITIVES.contains(erased) || erased.endsWith(".")) {
            return "";
        }
        return erased;
    }

    /** Classify one written type name. Total and single-valued: exactly one outcome, always. */
    static Outcome qualify(String writtenName, Scope scope) {
        String name = normalise(writtenName);
        if (name.isEmpty() || scope.isTypeVariable(name)) {
            return new Outcome(JavaExternalBoundaryFields.NOT_A_TYPE_REFERENCE, null);
        }
        int firstDot = name.indexOf('.');
        String first = firstDot < 0 ? name : name.substring(0, firstDot);
        String rest = firstDot < 0 ? "" : name.substring(firstDot + 1);

        String importedFirst = singleTypeImportFor(scope, first);
        if (importedFirst != null) {
            String derived = rest.isEmpty() ? importedFirst : importedFirst + "." + rest;
            String arm = rest.isEmpty()
                    ? JavaExternalBoundaryFields.SINGLE_TYPE_IMPORT
                    : JavaExternalBoundaryFields.FIRST_SEGMENT_IMPORT;
            return mintOrReserved(arm, derived);
        }
        if (!rest.isEmpty() && isLowerCaseInitial(first)) {
            return mintOrReserved(JavaExternalBoundaryFields.CANONICAL_NAME, name);
        }
        if (scope.wildcardImports().stream().anyMatch(ExternalTypeQualifier::isTypeImportOnDemand)) {
            return new Outcome(JavaExternalBoundaryFields.ON_DEMAND_IMPORT_ONLY, null);
        }
        return new Outcome(JavaExternalBoundaryFields.BARE_NAME_UNDECIDABLE, null);
    }

    /**
     * The reserved-namespace test runs on the DERIVED name, never on the written one — {@code Map.Entry}
     * under {@code import java.util.Map;} derives {@code java.util.Map.Entry}, and a test against the
     * written name would see no {@code java} segment at all.
     */
    private static Outcome mintOrReserved(String arm, String derived) {
        int dot = derived.indexOf('.');
        String head = dot < 0 ? derived : derived.substring(0, dot);
        return JavaExternalBoundaryFields.RESERVED_PACKAGE_SEGMENT.equals(head)
                ? new Outcome(JavaExternalBoundaryFields.RESERVED_JAVA_NAMESPACE, null)
                : new Outcome(arm, derived);
    }

    /**
     * Would arm (b), {@code canonical-name}, have minted this name but for the lower-case-initial
     * condition? The census
     * reports this separately (spec FR-002c) so the price of that narrowing is a measured number
     * rather than a claim. Production never calls it — a rule whose cost is only argued about is
     * exactly what this feature refuses to ship.
     */
    static boolean refusedOnlyByUpperCaseInitial(String writtenName, Scope scope) {
        String name = normalise(writtenName);
        int firstDot = name.indexOf('.');
        if (firstDot < 0) {
            return false;
        }
        String first = name.substring(0, firstDot);
        return singleTypeImportFor(scope, first) == null && !isLowerCaseInitial(first);
    }

    private static String singleTypeImportFor(Scope scope, String simpleName) {
        for (String imported : scope.normalImports()) {
            if (simpleName.equals(JavaCallProjectIndex.simpleName(imported))) {
                return imported;
            }
        }
        return null;
    }

    /**
     * A <b>type</b>-import-on-demand, not a static one. {@code import static p.Q.*;} imports static
     * members; it cannot bring a type into scope under a simple name, so blaming it for an
     * unresolvable type name would put the wrong token in the payload — the name is undecidable, and
     * nothing in the compilation unit explains it.
     */
    private static boolean isTypeImportOnDemand(String onDemand) {
        return !onDemand.startsWith("static ");
    }

    private static boolean isLowerCaseInitial(String segment) {
        return !segment.isEmpty() && Character.isLowerCase(segment.codePointAt(0));
    }
}
