package io.effective.retrieval.plugin.java;

import java.util.Set;

/**
 * Feature 348 (ROADMAP #185) — the vocabulary of the external-FQN boundary substrate, in one place so
 * the census, the artifact factory, both link extractors and the plugin descriptor cannot drift apart
 * on a literal.
 *
 * <p>The kind carries <b>no</b> declared fields on purpose. Every candidate field considered — the
 * external type's own kind, a reference count, an implementor count, a dispatch posture — is either
 * an order-dependent join over files or a project-wide aggregate, and the producing extractor is
 * per-file-safe: an incremental re-index recomputes it over a <i>subset</i> of files. A stored
 * aggregate would then be quietly wrong while still reading as exact. Arity is derived from the
 * graph instead (spec FR-004a / FR-009).
 */
final class JavaExternalBoundaryFields {

    /**
     * The artifact kind for a type this repository references and does not declare.
     *
     * <p><b>Deliberately outside the {@code java.} namespace, and the corpus measurement is why.</b>
     * The first cut named it {@code java.external.type}, which reads naturally and is wrong: five
     * independent places test {@code kind().startsWith("java.")} as a shorthand for "an in-tree Java
     * declaration". One of them is feature 201's soundness gate in {@code SpringBeanIndex}, which
     * keys a bean under a supertype only when that supertype "is itself an indexed java type" — the
     * gate that exists to prevent false keys. Under the old name a boundary record satisfied it, and
     * the shopizer and nifi corpora grew {@code injects} edges keyed on types that are not in the
     * tree at all.
     *
     * <p>Fixing that one consumer would have left four more written against an assumption this kind
     * breaks by definition: its whole identity is "not declared in this project". The namespace is
     * the fix.
     */
    static final String KIND = "external.java.type";

    /** Artifact id prefix; the id is the kind plus the fully-qualified name and nothing else. */
    static final String ID_PREFIX = KIND + ":";

    /** The link type for "this type's surface names something declared outside this repository". */
    static final String EXITS_REPOSITORY = "exits_repository";

    /**
     * The record's summary. A pure function of nothing — deliberately constant, so that two emissions
     * of the same record differ only in evidence and a duplicate-id merge is lossless.
     */
    static final String SUMMARY =
            "Type declared outside this repository. Effective Retrieval holds reference evidence only: "
                    + "no members, no source, and no claim about the external declaration.";

    /** Diagnostic payload key carrying the qualification outcome (spec FR-010). */
    static final String QUALIFICATION_OUTCOME = "qualificationOutcome";

    // ---- the closed outcome vocabulary (spec FR-010, data-model §4) --------------------------------

    /** Mints: ≥2 segments, first segment not in scope, and it begins with a lower-case letter. */
    static final String CANONICAL_NAME = "canonical-name";
    /** Mints: the first segment is single-type-imported to a non-project FQN. */
    static final String FIRST_SEGMENT_IMPORT = "first-segment-import";
    /** Mints: a one-segment name single-type-imported to a non-project FQN. */
    static final String SINGLE_TYPE_IMPORT = "single-type-import";

    /** Refuses: the DERIVED fully-qualified name starts with the reserved {@code java} package. */
    static final String RESERVED_JAVA_NAMESPACE = "reserved-java-namespace";
    /** Refuses: nothing above decided it and the compilation unit has a type-import-on-demand. */
    static final String ON_DEMAND_IMPORT_ONLY = "on-demand-import-only";
    /** Refuses: nothing above decided it and there is no on-demand import to blame either. */
    static final String BARE_NAME_UNDECIDABLE = "bare-name-undecidable";
    /** Refuses: a primitive, an array, {@code var}, {@code void}, or empty after normalisation. */
    static final String NOT_A_TYPE_REFERENCE = "not-a-type-reference";

    /**
     * Refuses, and it is the ONLY outcome the qualifier never produces: the name qualified, and the
     * platform's union rule then removed it because this repository declares it (or declares a type
     * it is nested in).
     *
     * <p>It exists because a diagnostic must not report a minting arm. A prefix-shadowed
     * {@code Outer.Inner} qualifies as {@code first-segment-import} and mints nothing, so writing
     * that arm into an "unresolved" payload would say the reference both did and did not produce a
     * boundary record. The verdict belongs to the union, so the token names the union.
     */
    static final String SHADOWED_BY_IN_TREE_DECLARATION = "shadowed-by-in-tree-declaration";

    /** Every outcome. A reference lands in exactly one of these; the census population is total. */
    static final Set<String> OUTCOMES = Set.of(
            CANONICAL_NAME, FIRST_SEGMENT_IMPORT, SINGLE_TYPE_IMPORT,
            RESERVED_JAVA_NAMESPACE, ON_DEMAND_IMPORT_ONLY,
            BARE_NAME_UNDECIDABLE, NOT_A_TYPE_REFERENCE, SHADOWED_BY_IN_TREE_DECLARATION);

    /** The outcomes the QUALIFIER can return — every member of {@link #OUTCOMES} but the last. */
    static final Set<String> QUALIFIER_OUTCOMES = Set.of(
            CANONICAL_NAME, FIRST_SEGMENT_IMPORT, SINGLE_TYPE_IMPORT,
            RESERVED_JAVA_NAMESPACE, ON_DEMAND_IMPORT_ONLY,
            BARE_NAME_UNDECIDABLE, NOT_A_TYPE_REFERENCE);

    /** The three that produce a boundary record and an edge. */
    static final Set<String> MINTING_OUTCOMES =
            Set.of(CANONICAL_NAME, FIRST_SEGMENT_IMPORT, SINGLE_TYPE_IMPORT);

    /** The reserved platform prefix. Code cannot be declared in it, so such a name is never in-tree. */
    static final String RESERVED_PACKAGE_SEGMENT = "java";

    /**
     * The five project type kinds. Retained for the census, which reports how many minted names the
     * platform's shadowing rule removes — the qualifier itself no longer asks what is in the project.
     */
    static final Set<String> PROJECT_TYPE_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation");

    /**
     * The evidence bound on a boundary record: the platform's aggregate cap (feature 499). Each per-file
     * contribution and the assembled record are both capped at it by {@code AggregateEvidence.assemble}.
     */
    static final int EVIDENCE_CAP = io.effective.retrieval.core.api.model.AggregateEvidence.CAP;

    static String idOf(String fullyQualifiedName) {
        return ID_PREFIX + fullyQualifiedName;
    }

    private JavaExternalBoundaryFields() {
    }
}
