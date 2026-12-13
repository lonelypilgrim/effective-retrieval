package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.SearchLiteralFields;
import java.util.Set;

public final class JavaArtifactFields {
    public static final String DECLARATION_KIND = "declarationKind";
    public static final String PACKAGE_NAME = "packageName";
    public static final String SOURCE_ROOT = "sourceRoot";
    public static final String TEST_SCOPE = "testScope";
    public static final String VISIBILITY = "visibility";
    public static final String MODIFIERS = "modifiers";
    public static final String ANNOTATIONS = "annotations";
    public static final String ANNOTATION_VALUES = SearchLiteralFields.ANNOTATION_VALUES;
    public static final String TYPE_PARAMETERS = "typeParameters";
    public static final String IMPORTS = "imports";
    public static final String SUPERCLASS = "superclass";
    public static final String INTERFACES = "interfaces";
    public static final String CONTAINING_TYPE = "containingType";
    static final String LOCAL_TYPE = "localType";
    static final String LOCAL_RANGE = "localDeclarationRange";
    static final String LOCAL_SUPERTYPES = "localSupertypes";
    // Feature 519: the named types whose method, initializer or anonymous bodies enclose a local type, innermost first.
    static final String LOCAL_SCOPES = "localScopes";
    // Feature 075: at-a-glance counts of a type's OWN declared members.
    public static final String METHOD_COUNT = "methodCount";
    public static final String FIELD_COUNT = "fieldCount";
    public static final String RETURN_TYPE = "returnType";
    public static final String PARAMETERS = "parameters";
    // Feature 272: the FLAT erased parameter-type FQN list (varargs as "T..."), additive to the rich
    // PARAMETERS map-list. The structurally-searchable signature field (declared MULTI/GLOB) — the value
    // already computed locally to mint the artifact id.
    public static final String PARAMETER_TYPES = "parameterTypes";
    public static final String THROWS_TYPES = "throwsTypes";
    public static final String VARARGS = "varargs";
    public static final String FIELD_TYPE = "fieldType";
    public static final String STATIC = "static";
    public static final String FINAL = "final";
    public static final String TRANSIENT = "transient";
    public static final String VOLATILE = "volatile";
    public static final String HAS_INITIALIZER = "hasInitializer";
    // Feature 298 (FR-003): the scrubbed field-initializer source text (present only when non-empty).
    public static final String VALUE = SearchLiteralFields.INITIALIZER_VALUE;
    public static final String ORDINAL = "ordinal";
    public static final String HAS_ANONYMOUS_BODY = "hasAnonymousBody";
    public static final String COMPONENT_TYPE = "componentType";
    public static final String HAS_DEFAULT_VALUE = "hasDefaultValue";

    // Feature 241 (FR-006b/FR-009): ADDITIVE bytecode-enrichment fields on class artifacts. These never
    // overwrite the source-derived SUPERCLASS/INTERFACES/ANNOTATIONS (source wins on disagreement); they
    // carry the ASM-resolved external supertype/interfaces/annotations + provenance so they are queryable
    // alongside the authoritative source facts. Topology is invariant (no new artifacts/links).
    public static final String ENRICHED_SUPER_TYPE = "enrichedSuperType";
    public static final String ENRICHED_INTERFACES = "enrichedInterfaces";
    public static final String ENRICHED_ANNOTATIONS = "enrichedAnnotations";
    public static final String ENRICHED_PROVENANCE = "enrichedProvenance";

    // Feature 287 (FR-013): the additive curated `java.method` field — an ordered {value,line} list of
    // ONLY the method-body string literals passing the distinctive-join-token gate (a copy of
    // `retrieval-plugin-lexical-join`'s `LexicalGate` rules, kept identical by a cross-module parity
    // test; java-source MUST NOT depend on the lexical-join plugin, Principle I). Present iff >=1 entry;
    // omitted (not an empty list) when a method has no gate-passing literal, so byte-identity is
    // preserved for the common case.
    public static final String DISTINCTIVE_STRING_LITERALS = SearchLiteralFields.DISTINCTIVE_STRING_LITERALS;

    // Feature 470: the search-only list of a member's body string literals (methods, constructors; a
    // type's initializer blocks on the type), minus the distinctive ones above, minus any literal bound
    // to a credential key. Values only, never raw body text. Capped at 1,024 characters per literal and
    // 4,096 in total; the flag is present (true) only when the total cap stopped the list.
    public static final String BODY_STRING_LITERALS = SearchLiteralFields.BODY_STRING_LITERALS;
    public static final String BODY_STRING_LITERALS_TRUNCATED = "bodyStringLiteralsTruncated";
    // Feature 470: present (true) only when an unredacted field initializer exceeded the 16,384 cap.
    public static final String VALUE_TRUNCATED = "valueTruncated";

    private static final Set<String> FORBIDDEN_RAW_SOURCE_FIELDS = Set.of(
            "body", "methodBody", "bodyPreview", "snippet", "rawSource", "sourceText", "source"
    );

    private JavaArtifactFields() {
    }

    public static boolean isForbiddenRawSourceField(String fieldName) {
        return FORBIDDEN_RAW_SOURCE_FIELDS.contains(fieldName);
    }

    public static Set<String> forbiddenRawSourceFields() {
        return FORBIDDEN_RAW_SOURCE_FIELDS;
    }
}
