package io.effective.retrieval.core.runtime.validate;

import java.util.List;
import java.util.Optional;

/**
 * Feature 151 — the FR-006 NORMATIVE {@code subjectKind × changeType × domain → severity} table (NOT a flat
 * confidence→severity rule). {@link #severity(String, ChangeType, String)} returns the cell band, or
 * {@link Optional#empty()} when the cell is {@code —} (the domain is not applicable / not emitted for that
 * subject×change). A Java-type ({@link #TYPE_KINDS}) or {@code jpa.entity} {@code move} resolves to the {@code RENAME} row
 * for the package-change case; the same-FQN case is decided by the read model (SAFE-with-note) BEFORE this
 * lookup, so {@code move} here is treated as the rename row.
 *
 * <p>Domain strings are the FR-005 single source of truth — see {@link Domains}.
 *
 * <p>Plugin-first: references kind/link/domain values as registered namespaced STRINGS only; imports NO
 * {@code io.effective.retrieval.plugin.*} package.
 */
public final class SeverityMatrix {

    private SeverityMatrix() {
    }

    // ===== v1 subject kinds (gate-2 C-A: java.field DROPPED) =====
    public static final String KIND_CLASS = "java.class";
    public static final String KIND_METHOD = "java.method";
    public static final String KIND_BEAN = "spring.bean";
    public static final String KIND_ENTITY = "jpa.entity";
    public static final String KIND_TABLE = "db.table";
    /**
     * Feature 266 (US2/FR-008) — {@code java.interface} is a type subject that mirrors {@code java.class}:
     * it is the natural target of the same incoming-dependency links (injects / configured_as / tests /
     * calls / mybatis class.implements_statement), so it routes to the SAME {@link #classCell} cells.
     * Type-level only — no recursion into declared methods (FR-012a).
     */
    public static final String KIND_INTERFACE = "java.interface";
    /**
     * Feature 500 (FR-001): an enum, a record and an annotation type are type subjects like a class. They route to
     * the SAME {@link #classCell} cells and the same type-level handler, with no recursion into members.
     */
    public static final String KIND_ENUM = "java.enum";
    public static final String KIND_RECORD = "java.record";
    public static final String KIND_ANNOTATION = "java.annotation";

    /** The five Java type kinds, in a fixed order. */
    public static final List<String> TYPE_KINDS =
            List.of(KIND_CLASS, KIND_INTERFACE, KIND_ENUM, KIND_RECORD, KIND_ANNOTATION);

    /** True for the five Java type kinds: the subjects that take the java.class row. */
    public static boolean isTypeKind(String kind) {
        return kind != null && TYPE_KINDS.contains(kind);
    }

    /** The FR-005 domain enum — the single source of truth for domain strings (gate-2 O-C). */
    public static final class Domains {
        private Domains() {
        }

        public static final String SPRING_INJECTION = "spring.injection";       // injects
        public static final String SPRING_BEAN_CONFIG = "spring.bean-config";    // configured_as
        public static final String WEB_SERVLET = "web.servlet";                  // web.handled_by
        public static final String SPRING_ENDPOINT = "spring.endpoint";          // spring.endpoint.handled_by
        public static final String JUNIT_CALLER = "junit.caller";                // tests
        public static final String JAVA_CALLER = "java.caller";                  // calls (incl. ctor)
        public static final String JPA_MAPPING = "jpa.mapping";                  // maps_to
        public static final String LIQUIBASE = "liquibase";                      // changeset.creates_table
        public static final String CONFIG_REF = "config.ref";                    // configures (INFERRED)
        public static final String COLLISION = "collision";                      // exists() probe
        // Feature 493 (FR-001): a type named in another type's source (a type-reference link carrying the sites facet, extends, implements).
        public static final String JAVA_TYPE_REFERENCE = "java.type-reference";
        // Fixture-gated framework domains (absent from openmrs-core; surface as *.not-present-in-index when
        // the index carries 0 such links — gate-1 I4 / SC-009). When PRESENT they are finding domains.
        public static final String MYBATIS_MAPPER = "mybatis.mapper";            // class.implements_statement
        public static final String STRUTS_ACTION = "struts.action";              // bean.backs_action
        // NOTE: FreeMarker is NOT a checkable java.class contract domain — the graph carries no template→class
        // edge (renders_template is action→template; template.referenced_by is template→action). It is an
        // always-advisory uncheckedDomain (freemarker.template-refs), never a finding (151 gate-4 #1).
    }

    /**
     * The FR-006 lookup. {@code subjectKind} is a namespaced kind string; {@code changeType} the resolved
     * change; {@code domain} an FR-005 domain string. {@code Optional.empty()} = the {@code —} cell. A same-FQN
     * {@code MOVE} is handled by the read model (SAFE), never routed here; a package-change {@code MOVE}
     * resolves to the {@code RENAME} row.
     */
    public static Optional<Severity> severity(String subjectKind, ChangeType changeType, String domain) {
        if (subjectKind == null || changeType == null || domain == null) {
            return Optional.empty();
        }
        // collision is uniform: a candidate-id that already exists is always BREAKING (FR-007).
        if (Domains.COLLISION.equals(domain)) {
            return Optional.of(Severity.BREAKING);
        }
        // move is supported only for the five Java type kinds and jpa.entity (Q6; 266 FR-009 added java.interface,
        // feature 500 enum/record/annotation); for those a package-change move uses the rename row. A move on any other
        // kind is rejected by the read model before reaching here; the matrix returns empty so it never
        // fabricates a band.
        if (changeType == ChangeType.MOVE
                && !(isTypeKind(subjectKind) || KIND_ENTITY.equals(subjectKind))) {
            return Optional.empty();
        }
        ChangeType effective = changeType == ChangeType.MOVE ? ChangeType.RENAME : changeType;
        return switch (subjectKind) {
            // Feature 266 (FR-009): java.interface mirrors the java.class type cells verbatim.
            // Feature 500 (FR-001): enum, record and annotation types take the same cells.
            case KIND_CLASS, KIND_INTERFACE, KIND_ENUM, KIND_RECORD, KIND_ANNOTATION -> classCell(effective, domain);
            case KIND_METHOD -> methodCell(effective, domain);
            case KIND_BEAN -> beanCell(effective, domain);
            case KIND_ENTITY -> entityCell(effective, domain);
            case KIND_TABLE -> tableCell(effective, domain);
            default -> Optional.empty();
        };
    }

    // java.class row: delete vs rename split on injection/bean-config/config.ref (R on rename, B on delete);
    // web/endpoint/maps_to = B both; caller/junit = R both. (FR-006 + I-A by-type-wiring note.)
    private static Optional<Severity> classCell(ChangeType change, String domain) {
        // java.class supports delete/rename/move (move already resolved to rename). signature-change is
        // method-only (the read model rejects it for a class before reaching here); defensively empty.
        if (change == ChangeType.SIGNATURE_CHANGE) {
            return Optional.empty();
        }
        boolean delete = change == ChangeType.DELETE;
        return switch (domain) {
            // injection/bean-config flip B on delete (target removed) vs R on rename (by-type-wiring ambiguity).
            case Domains.SPRING_INJECTION, Domains.SPRING_BEAN_CONFIG ->
                    Optional.of(delete ? Severity.BREAKING : Severity.REVIEW);
            case Domains.WEB_SERVLET, Domains.SPRING_ENDPOINT, Domains.JPA_MAPPING, Domains.MYBATIS_MAPPER ->
                    Optional.of(Severity.BREAKING);
            // config.ref (configures, INFERRED) + caller/junit are REVIEW for BOTH rename and delete —
            // INFERRED/HEURISTIC links are never auto-BREAKING (FR-006).
            case Domains.JUNIT_CALLER, Domains.JAVA_CALLER, Domains.CONFIG_REF ->
                    Optional.of(Severity.REVIEW);
            // Feature 493 (R3): REVIEW in the confidence-blind matrix; the read model promotes an EXACT link to
            // BREAKING, as it does for a bytecode-confirmed java.caller.
            case Domains.JAVA_TYPE_REFERENCE -> Optional.of(Severity.REVIEW);
            default -> Optional.empty();
        };
    }

    // java.method row: rename == signature-change == delete contract set (I-E):
    // configured_as(method-target)=B, spring.endpoint=B, tests=B, calls=R. NO class-level injects/web.
    private static Optional<Severity> methodCell(ChangeType change, String domain) {
        if (change == ChangeType.MOVE) {
            return Optional.empty(); // move unsupported for java.method (Q6) — guarded earlier.
        }
        return switch (domain) {
            case Domains.SPRING_BEAN_CONFIG, Domains.SPRING_ENDPOINT, Domains.JUNIT_CALLER ->
                    Optional.of(Severity.BREAKING);
            case Domains.JAVA_CALLER -> Optional.of(Severity.REVIEW);
            default -> Optional.empty();
        };
    }

    // spring.bean row: rename injects=B (bean-id contract, I-A) / backing-class config=R; delete both=B.
    private static Optional<Severity> beanCell(ChangeType change, String domain) {
        if (change == ChangeType.SIGNATURE_CHANGE) {
            return Optional.empty(); // signature-change is method-only.
        }
        boolean delete = change == ChangeType.DELETE;
        return switch (domain) {
            case Domains.SPRING_INJECTION, Domains.STRUTS_ACTION -> Optional.of(Severity.BREAKING);
            case Domains.SPRING_BEAN_CONFIG -> Optional.of(delete ? Severity.BREAKING : Severity.REVIEW);
            default -> Optional.empty();
        };
    }

    // jpa.entity row: rename maps_to=R (I-B) / delete maps_to=B.
    private static Optional<Severity> entityCell(ChangeType change, String domain) {
        if (change == ChangeType.SIGNATURE_CHANGE || !Domains.JPA_MAPPING.equals(domain)) {
            return Optional.empty(); // signature-change is method-only.
        }
        return Optional.of(change == ChangeType.DELETE ? Severity.BREAKING : Severity.REVIEW);
    }

    // db.table row: rename/delete maps_to(entity)=B + changeset.creates_table(liquibase)=B.
    private static Optional<Severity> tableCell(ChangeType change, String domain) {
        if (change == ChangeType.SIGNATURE_CHANGE) {
            return Optional.empty(); // signature-change is method-only.
        }
        return switch (domain) {
            case Domains.JPA_MAPPING, Domains.LIQUIBASE -> Optional.of(Severity.BREAKING);
            default -> Optional.empty();
        };
    }
}
