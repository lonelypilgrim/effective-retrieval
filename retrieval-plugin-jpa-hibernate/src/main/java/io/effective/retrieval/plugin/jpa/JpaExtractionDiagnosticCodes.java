package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.IoDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.XmlDiagnosticCodes;

public final class JpaExtractionDiagnosticCodes {
    public static final String PARSE_FAILED = IoDiagnosticCodes.PARSE_FAILURE;
    public static final String READ_FAILED = IoDiagnosticCodes.READ_FAILURE;
    public static final String SOURCE_ROOT_MISSING = ProfileDiagnosticCodes.SOURCE_ROOT_MISSING;
    public static final String SOURCE_ROOT_FALLBACK = ProfileDiagnosticCodes.SOURCE_ROOT_FALLBACK;
    public static final String ANNOTATION_UNSUPPORTED = "jpa.annotation_unsupported";
    public static final String ANNOTATION_UNVERIFIED = "jpa.annotation_unverified";
    public static final String RELATIONSHIP_UNRESOLVED = "jpa.relationship_unresolved";
    public static final String SCHEMA_QUALIFIED_TABLE_DEFERRED = "jpa.schema_qualified_table_deferred";
    // Feature 102: a bare table name materialized at two qualification levels as distinct db.table
    // artifacts (e.g. unqualified JPA mapping vs schema-qualified SQL DDL). v1 keeps them distinct;
    // cross-qualifier convergence is deferred. Preserved in the indexing/manifest diagnostics.
    public static final String TABLE_QUALIFIER_DIVERGENCE = "jpa.table_qualifier_divergence";
    public static final String EVIDENCE_MISSING = "jpa.evidence_missing";
    public static final String EVIDENCE_REDUCED_PRECISION = "jpa.evidence_reduced_precision";
    // Feature 124: entity name is unqualified (no dot) AND its <hibernate-mapping> has no package, so the
    // jpa.entity id cannot be fully qualified.
    public static final String ENTITY_NAME_UNQUALIFIED = "jpa.entity_name_unqualified";
    // Feature 124: a single-table <subclass> has no own table and no enclosing element with a resolvable
    // table, so the entity is emitted without a maps_to link.
    public static final String SUBCLASS_TABLE_UNRESOLVED = "jpa.subclass_table_unresolved";
    // Feature 517 (FR-005): a string attribute (@Entity.name, @Table name/schema/catalog, @Column.name,
    // mappedBy) is not a foldable constant; the attribute is not published and the operand is named.
    public static final String ATTRIBUTE_UNRESOLVED = "jpa.attribute_unresolved";
    public static final String XML_MISSING_REQUIRED_ATTRIBUTE = XmlDiagnosticCodes.MISSING_REQUIRED_ATTRIBUTE;

    private JpaExtractionDiagnosticCodes() {
    }
}
