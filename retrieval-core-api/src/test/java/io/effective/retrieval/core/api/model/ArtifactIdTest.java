package io.effective.retrieval.core.api.model;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArtifactIdTest {
    @Test
    void normalizesMvpArtifactIdsDeterministically() {
        assertThat(ArtifactIds.javaClass("com.acme.OrderService")).isEqualTo("java.class:com.acme.OrderService");
        assertThat(ArtifactIds.javaMethod("com.acme.OrderService", "save", List.of("java.lang.String")))
                .isEqualTo("java.method:com.acme.OrderService#save(java.lang.String)");
        assertThat(ArtifactIds.javaInterface("com.acme.Port")).isEqualTo("java.interface:com.acme.Port");
        assertThat(ArtifactIds.javaEnum("com.acme.Status")).isEqualTo("java.enum:com.acme.Status");
        assertThat(ArtifactIds.javaRecord("com.acme.OrderKey")).isEqualTo("java.record:com.acme.OrderKey");
        assertThat(ArtifactIds.javaAnnotation("com.acme.Audited")).isEqualTo("java.annotation:com.acme.Audited");
        assertThat(ArtifactIds.javaConstructor("com.acme.OrderService", List.of("String", "int")))
                .isEqualTo("java.constructor:com.acme.OrderService#<init>(String,int)");
        assertThat(ArtifactIds.javaField("com.acme.OrderService", "repository"))
                .isEqualTo("java.field:com.acme.OrderService#repository");
        assertThat(ArtifactIds.javaEnumConstant("com.acme.Status", "OPEN"))
                .isEqualTo("java.enum_constant:com.acme.Status#OPEN");
        assertThat(ArtifactIds.javaRecordComponent("com.acme.OrderKey", "id"))
                .isEqualTo("java.record_component:com.acme.OrderKey#id");
        assertThat(ArtifactIds.javaAnnotationMember("com.acme.Audited", "value"))
                .isEqualTo("java.annotation_member:com.acme.Audited#value()");
        assertThat(ArtifactIds.databaseTable("orders"))
                .isEqualTo("db.table:catalog=@missing;schema=@missing;table=u:ORDERS");
    }

    @Test
    void coveredCrossPluginArtifactIdsHaveCanonicalExamples() {
        assertThat(ArtifactIds.springBean("orderService")).isEqualTo("spring.bean:orderService");
        assertThat(ArtifactIds.jpaEntity("com.acme.Order")).isEqualTo("jpa.entity:com.acme.Order");
        assertThat(ArtifactIds.configProperty("app.timeout.seconds"))
                .isEqualTo("config.property:app.timeout.seconds");
        assertThat(ArtifactIds.junitMethod("com.acme.OrderServiceTest", "testAll"))
                .isEqualTo("test.junit.method:com.acme.OrderServiceTest#testAll");
        assertThat(ArtifactIds.myBatisStatement("com.example.chain.DocumentDao", "getDocuments"))
                .isEqualTo("mybatis.statement:com.example.chain.DocumentDao.getDocuments");
        assertThat(ArtifactIds.databaseTable("erp", "sales", "orders"))
                .isEqualTo("db.table:catalog=u:ERP;schema=u:SALES;table=u:ORDERS");
    }

    @Test
    void javaMemberIdsDoNotCollideWithClassAndMethodIds() {
        List<String> ids = List.of(
                ArtifactIds.javaClass("com.acme.OrderService"),
                ArtifactIds.javaMethod("com.acme.OrderService", "save", List.of("String")),
                ArtifactIds.javaConstructor("com.acme.OrderService", List.of("String")),
                ArtifactIds.javaField("com.acme.OrderService", "save"),
                ArtifactIds.javaEnumConstant("com.acme.OrderService", "save"),
                ArtifactIds.javaRecordComponent("com.acme.OrderService", "save"),
                ArtifactIds.javaAnnotationMember("com.acme.OrderService", "save")
        );

        assertThat(ids).doesNotHaveDuplicates();
    }

    @Test
    void overloadedJavaMembersPreserveCollisionBoundaries() {
        List<String> ids = List.of(
                ArtifactIds.javaMethod("com.acme.OrderService", "save", List.of()),
                ArtifactIds.javaMethod("com.acme.OrderService", "save", List.of("java.lang.String")),
                ArtifactIds.javaMethod("com.acme.OrderService", "save", List.of("com.acme.Order")),
                ArtifactIds.javaConstructor("com.acme.OrderService", List.of("java.lang.String")),
                ArtifactIds.javaField("com.acme.OrderService", "save")
        );

        assertThat(ids).containsExactly(
                "java.method:com.acme.OrderService#save()",
                "java.method:com.acme.OrderService#save(java.lang.String)",
                "java.method:com.acme.OrderService#save(com.acme.Order)",
                "java.constructor:com.acme.OrderService#<init>(java.lang.String)",
                "java.field:com.acme.OrderService#save"
        );
        assertThat(ids).doesNotHaveDuplicates();
    }

    @Test
    void fallsBackToRootScopeWhenModuleIsBlank() {
        Evidence evidence = new Evidence("test", "src/F.java", 1, 1, "class F", "fixture", Confidence.EXACT);
        Artifact artifact = new Artifact("java.class:F", "java.class", " ", "F", "F", "summary",
                "search text", "src/F.java", Map.of(), "java", "artifacts-1", List.of(evidence));

        assertThat(artifact.module()).isEqualTo("root");
    }

    @Test
    void exactIdMatchReceivesScoreOne() {
        RankedResult result = RankedResult.exact("java.class:F", "java.class:F", 1);

        assertThat(result.score()).isEqualTo(1.0);
        assertThat(result.matchPhase()).isEqualTo(MatchPhase.EXACT);
    }

    @Test
    void detectsArtifactIdCollisions() {
        Evidence evidence = new Evidence("test", "src/F.java", 1, 1, "class F", "fixture", Confidence.EXACT);
        Artifact one = new Artifact("java.class:F", "java.class", "root", "F", "F", "summary",
                "search text", "src/F.java", Map.of(), "java", "artifacts-1", List.of(evidence));
        Artifact two = new Artifact("java.class:F", "java.class", "root", "F2", "F2", "summary",
                "search text", "src/F2.java", Map.of(), "java", "artifacts-1", List.of(evidence));

        assertThat(Artifact.detectCollisions(List.of(one, two))).containsExactly("java.class:F");
    }

    @Test
    void rejectsInvalidNamespacedValues() {
        assertThatThrownBy(() -> NamespacedName.requireValid("bad value", "kind"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("kind");
    }
}
