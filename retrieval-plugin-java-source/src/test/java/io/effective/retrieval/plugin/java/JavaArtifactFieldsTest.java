package io.effective.retrieval.plugin.java;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JavaArtifactFieldsTest {
    @Test
    void structuralFieldNamesAreStableAndSearchSchemaFriendly() {
        assertThat(Set.of(
                JavaArtifactFields.DECLARATION_KIND,
                JavaArtifactFields.PACKAGE_NAME,
                JavaArtifactFields.SOURCE_ROOT,
                JavaArtifactFields.TEST_SCOPE,
                JavaArtifactFields.VISIBILITY,
                JavaArtifactFields.MODIFIERS,
                JavaArtifactFields.ANNOTATIONS,
                JavaArtifactFields.ANNOTATION_VALUES,
                JavaArtifactFields.TYPE_PARAMETERS,
                JavaArtifactFields.IMPORTS,
                JavaArtifactFields.SUPERCLASS,
                JavaArtifactFields.INTERFACES,
                JavaArtifactFields.CONTAINING_TYPE,
                JavaArtifactFields.RETURN_TYPE,
                JavaArtifactFields.PARAMETERS,
                JavaArtifactFields.THROWS_TYPES,
                JavaArtifactFields.VARARGS,
                JavaArtifactFields.FIELD_TYPE,
                JavaArtifactFields.STATIC,
                JavaArtifactFields.FINAL,
                JavaArtifactFields.TRANSIENT,
                JavaArtifactFields.VOLATILE,
                JavaArtifactFields.HAS_INITIALIZER,
                JavaArtifactFields.VALUE,
                JavaArtifactFields.ORDINAL,
                JavaArtifactFields.HAS_ANONYMOUS_BODY,
                JavaArtifactFields.COMPONENT_TYPE,
                JavaArtifactFields.HAS_DEFAULT_VALUE
        )).containsExactlyInAnyOrder(
                "declarationKind",
                "packageName",
                "sourceRoot",
                "testScope",
                "visibility",
                "modifiers",
                "annotations",
                "annotationValues",
                "typeParameters",
                "imports",
                "superclass",
                "interfaces",
                "containingType",
                "returnType",
                "parameters",
                "throwsTypes",
                "varargs",
                "fieldType",
                "static",
                "final",
                "transient",
                "volatile",
                "hasInitializer",
                "value",
                "ordinal",
                "hasAnonymousBody",
                "componentType",
                "hasDefaultValue"
        );
    }

    @Test
    void forbiddenRawSourceFieldsBlockCommonLeakageNames() {
        assertThat(JavaArtifactFields.forbiddenRawSourceFields()).containsExactlyInAnyOrder(
                "body",
                "methodBody",
                "bodyPreview",
                "snippet",
                "rawSource",
                "sourceText",
                "source"
        );
        assertThat(JavaArtifactFields.isForbiddenRawSourceField("body")).isTrue();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField("methodBody")).isTrue();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField("bodyPreview")).isTrue();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField("snippet")).isTrue();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField("rawSource")).isTrue();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField("sourceText")).isTrue();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField("source")).isTrue();
    }

    @Test
    void structuralFieldsAreNotAccidentallyClassifiedAsRawSource() {
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.DECLARATION_KIND)).isFalse();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.PACKAGE_NAME)).isFalse();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.IMPORTS)).isFalse();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.PARAMETERS)).isFalse();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.RETURN_TYPE)).isFalse();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.FIELD_TYPE)).isFalse();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.COMPONENT_TYPE)).isFalse();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.HAS_INITIALIZER)).isFalse();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.VALUE)).isFalse();
    }

    @Test
    void feature470KeysAreLiteralValuesNotRawSource() {
        assertThat(JavaArtifactFields.BODY_STRING_LITERALS).isEqualTo("bodyStringLiterals");
        assertThat(JavaArtifactFields.BODY_STRING_LITERALS_TRUNCATED).isEqualTo("bodyStringLiteralsTruncated");
        assertThat(JavaArtifactFields.VALUE_TRUNCATED).isEqualTo("valueTruncated");
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.BODY_STRING_LITERALS)).isFalse();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.BODY_STRING_LITERALS_TRUNCATED)).isFalse();
        assertThat(JavaArtifactFields.isForbiddenRawSourceField(JavaArtifactFields.VALUE_TRUNCATED)).isFalse();
    }
}
