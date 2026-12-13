package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.IoDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.XmlDiagnosticCodes;

public final class SpringExtractionDiagnosticCodes {
    public static final String XML_PRODUCER = "spring.xml";
    public static final String XML_UNRESOLVED_REF = "spring.xml_unresolved_ref";
    public static final String DUPLICATE_BEAN_NAME = "spring.duplicate_bean_name";
    public static final String DUPLICATE_BEAN_ALIAS = "spring.duplicate_bean_alias";
    public static final String CONFIGURED_AS_UNRESOLVED = "spring.configured_as_unresolved";
    public static final String INJECTION_AMBIGUOUS = "spring.injection_ambiguous";
    public static final String INJECTION_UNRESOLVED = "spring.injection_unresolved";
    public static final String QUALIFIER_UNRESOLVED = "spring.qualifier_unresolved";
    public static final String ANNOTATION_UNRECOGNIZED = "spring.annotation_unrecognized";
    public static final String META_ANNOTATION_UNSUPPORTED = "spring.meta_annotation_unsupported";
    public static final String BEAN_METHOD_UNSUPPORTED = "spring.bean_method_unsupported";
    public static final String PARSE_FAILURE = IoDiagnosticCodes.PARSE_FAILURE;
    public static final String READ_FAILURE = IoDiagnosticCodes.READ_FAILURE;
    public static final String SOURCE_ROOT_FALLBACK = ProfileDiagnosticCodes.SOURCE_ROOT_FALLBACK;
    public static final String SOURCE_ROOT_MISSING = ProfileDiagnosticCodes.SOURCE_ROOT_MISSING;
    public static final String EVIDENCE_REDUCED_PRECISION = "spring.evidence_reduced_precision";
    public static final String XML_MISSING_REQUIRED_ATTRIBUTE = XmlDiagnosticCodes.MISSING_REQUIRED_ATTRIBUTE;
    /** Feature 517 (D7): a present mapping path that does not fold to a constant; the endpoint has no URL. */
    public static final String MAPPING_PATH_UNRESOLVED = "spring.mapping_path_unresolved";

    private SpringExtractionDiagnosticCodes() {
    }
}
