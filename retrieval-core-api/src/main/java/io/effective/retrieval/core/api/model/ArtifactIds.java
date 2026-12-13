package io.effective.retrieval.core.api.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

public final class ArtifactIds {
    private ArtifactIds() {
    }

    public static String javaClass(String fullyQualifiedClassName) {
        return "java.class:" + requireText(fullyQualifiedClassName, "fullyQualifiedClassName");
    }

    public static String javaInterface(String fullyQualifiedInterfaceName) {
        return "java.interface:" + requireText(fullyQualifiedInterfaceName, "fullyQualifiedInterfaceName");
    }

    public static String javaEnum(String fullyQualifiedEnumName) {
        return "java.enum:" + requireText(fullyQualifiedEnumName, "fullyQualifiedEnumName");
    }

    public static String javaRecord(String fullyQualifiedRecordName) {
        return "java.record:" + requireText(fullyQualifiedRecordName, "fullyQualifiedRecordName");
    }

    public static String javaAnnotation(String fullyQualifiedAnnotationName) {
        return "java.annotation:" + requireText(fullyQualifiedAnnotationName, "fullyQualifiedAnnotationName");
    }

    public static String javaMethod(String fullyQualifiedClassName, String methodName, List<String> parameterTypes) {
        return "java.method:" + requireText(fullyQualifiedClassName, "fullyQualifiedClassName")
                + "#" + requireText(methodName, "methodName")
                + "(" + String.join(",", parameterTypes == null ? List.of() : parameterTypes) + ")";
    }

    public static String javaConstructor(String fullyQualifiedClassName, List<String> parameterTypes) {
        return "java.constructor:" + requireText(fullyQualifiedClassName, "fullyQualifiedClassName")
                + "#<init>(" + String.join(",", parameterTypes == null ? List.of() : parameterTypes) + ")";
    }

    public static String javaField(String fullyQualifiedClassName, String fieldName) {
        return "java.field:" + requireText(fullyQualifiedClassName, "fullyQualifiedClassName")
                + "#" + requireText(fieldName, "fieldName");
    }

    public static String javaEnumConstant(String fullyQualifiedEnumName, String constantName) {
        return "java.enum_constant:" + requireText(fullyQualifiedEnumName, "fullyQualifiedEnumName")
                + "#" + requireText(constantName, "constantName");
    }

    public static String javaRecordComponent(String fullyQualifiedRecordName, String componentName) {
        return "java.record_component:" + requireText(fullyQualifiedRecordName, "fullyQualifiedRecordName")
                + "#" + requireText(componentName, "componentName");
    }

    public static String javaAnnotationMember(String fullyQualifiedAnnotationName, String memberName) {
        return "java.annotation_member:" + requireText(fullyQualifiedAnnotationName, "fullyQualifiedAnnotationName")
                + "#" + requireText(memberName, "memberName") + "()";
    }

    public static String springBean(String beanId) {
        return "spring.bean:" + requireText(beanId, "beanId");
    }

    public static String myBatisStatement(String namespace, String statementId) {
        return "mybatis.statement:" + requireText(namespace, "namespace") + "." + requireText(statementId, "statementId");
    }

    public static String jpaEntity(String fullyQualifiedEntityClassName) {
        return "jpa.entity:" + requireText(fullyQualifiedEntityClassName, "fullyQualifiedEntityClassName");
    }

    public static String springDataRepository(String fullyQualifiedRepositoryInterfaceName) {
        return "springdata.repository:"
                + requireText(fullyQualifiedRepositoryInterfaceName, "fullyQualifiedRepositoryInterfaceName");
    }

    public static String databaseTable(String tableName) {
        return DatabaseTableIdentity.unqualified(tableName, "missing").id();
    }

    public static String databaseTable(String catalog, String schema, String tableName) {
        return DatabaseTableIdentity.qualified(catalog, schema, tableName, "missing").id();
    }

    public static String databaseTable(DatabaseTableIdentity identity) {
        return java.util.Objects.requireNonNull(identity, "identity").id();
    }

    public static String legacyDatabaseTable(String tableName) {
        return "db.table:" + requireText(tableName, "tableName").toUpperCase();
    }

    /**
     * Feature 155 (FR-005/O-3) — the deterministic {@code build.maven.module:<groupId>:<artifactId>} id, where
     * {@code groupId}/{@code artifactId} are the module's resolved own GA (single-level {@code <parent>}
     * fallback applied by the plugin — F1). NEVER mints a {@code :null:}/empty segment; a blank/null segment is
     * rejected so the {@code Artifact} id-must-contain-a-real-segment invariant always holds.
     */
    public static String mavenModule(String groupId, String artifactId) {
        return "build.maven.module:" + requireText(groupId, "groupId") + ":" + requireText(artifactId, "artifactId");
    }

    public static String configProperty(String key) {
        return "config.property:" + requireText(key, "key");
    }

    public static String migrationRisk(String category, String sourceArtifactId, String ruleKey) {
        String normalizedCategory = requireText(category, "category");
        String normalizedSourceArtifactId = requireText(sourceArtifactId, "sourceArtifactId");
        String normalizedRuleKey = requireText(ruleKey, "ruleKey");
        String input = "migration-risk-v1\0" + normalizedCategory
                + "\0" + normalizedSourceArtifactId
                + "\0" + normalizedRuleKey;
        return MigrationRiskFields.KIND + ":" + normalizedCategory + ":" + sha256Prefix(input, 16);
    }

    public static String junitMethod(String fullyQualifiedTestClassName, String testMethodName) {
        return "test.junit.method:" + requireText(fullyQualifiedTestClassName, "fullyQualifiedTestClassName")
                + "#" + requireText(testMethodName, "testMethodName");
    }

    public static String kindOf(String artifactId) {
        int separator = artifactId == null ? -1 : artifactId.indexOf(':');
        if (separator <= 0) {
            throw new IllegalArgumentException("artifactId must contain kind prefix");
        }
        return artifactId.substring(0, separator);
    }

    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }

    private static String sha256Prefix(String value, int length) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String hex = HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
            return hex.substring(0, length);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
