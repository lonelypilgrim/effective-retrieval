package io.effective.retrieval.core.runtime.negative.rules;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import java.util.Optional;

/**
 * Feature 166 — shared bounded-read helpers for the rule evaluators. Keyed ENTIRELY on namespaced strings
 * (Principle I). Reads via the BOUNDED {@code artifact}/{@code linksFrom}/{@code linksTo} accessors only.
 */
final class RuleSupport {

    // ===== Registered namespaced kind/link/field STRINGS (no plugin import) =====
    static final String KIND_JAVA_METHOD = "java.method";
    static final String KIND_JAVA_CLASS = "java.class";
    static final String KIND_JAVA_INTERFACE = "java.interface";
    static final String KIND_DB_TABLE = "db.table";
    static final String KIND_SPRING_BEAN = "spring.bean";
    static final String KIND_MYBATIS_STATEMENT = "mybatis.statement";

    static final String LINK_DECLARES = "declares";
    static final String LINK_CLASS_IMPLEMENTS_STATEMENT = "class.implements_statement";
    static final String LINK_CONFIGURED_AS = "configured_as";
    static final String LINK_CHANGESET_CREATES_TABLE = "changeset.creates_table";

    static final String FIELD_STATEMENT_ID = "statementId";
    static final String FIELD_XML_SOURCE = "xmlSource";
    static final String XML_SOURCE_SPRING_XML = "spring-xml";
    static final String FIELD_ANNOTATIONS = "annotations";

    private RuleSupport() {
    }

    /** Declaring type id of {@code memberId} via the {@code declares} edge ({@code type --declares--> member}). */
    static String declaringTypeId(GraphSnapshot snapshot, String memberId) {
        for (Link link : snapshot.linksTo(memberId)) {
            if (LINK_DECLARES.equals(link.type())) {
                return link.sourceId();
            }
        }
        return null;
    }

    /** A constraint-evidence row for an artifact id: type=kind, file/line from primary Evidence. */
    static ConstraintEvidence artifactEvidence(GraphSnapshot snapshot, String id, String detail) {
        Optional<Artifact> artifact = snapshot.artifact(id);
        if (artifact.isEmpty()) {
            return new ConstraintEvidence(idKind(id), id, null, null, detail);
        }
        Artifact a = artifact.get();
        Evidence first = a.evidence().isEmpty() ? null : a.evidence().get(0);
        String file = first == null ? null : first.sourcePath();
        Integer line = first == null ? null : first.lineStart();
        return new ConstraintEvidence(a.kind(), id, blankToNull(file), line, detail);
    }

    /** A constraint-evidence row for a link: type=link.type, file/line from the link's primary Evidence. */
    static ConstraintEvidence linkEvidence(Link link, String detail) {
        Evidence first = link.evidence().isEmpty() ? null : link.evidence().get(0);
        String file = first == null ? null : first.sourcePath();
        Integer line = first == null ? null : first.lineStart();
        return new ConstraintEvidence(link.type(), link.id(), blankToNull(file), line, detail);
    }

    static String stringField(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private static String idKind(String id) {
        int colon = id.indexOf(':');
        return colon > 0 ? id.substring(0, colon) : id;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
