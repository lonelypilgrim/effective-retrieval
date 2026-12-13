package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JavaDeprecatedMigrationRiskFactsTest {

    private static final String RULE_KEY = "java.deprecated-declaration";

    @Test
    void jdkDeprecatedDeclarationsCarryRisksButCallSitesAndCustomAnnotationsDoNot(@TempDir Path project)
            throws IOException {
        write(project, "src/main/java/com/acme/legacy/LegacyService.java", """
                package com.acme.legacy;

                @Deprecated
                class LegacyService {
                    @java.lang.Deprecated
                    void oldMethod() {}

                    void caller() {
                        oldMethod();
                    }
                }
                """);
        write(project, "src/main/java/com/acme/Deprecated.java", """
                package com.acme;

                public @interface Deprecated {}
                """);
        write(project, "src/main/java/com/acme/CustomDeprecated.java", """
                package com.acme;

                @Deprecated
                class CustomDeprecated {}
                """);
        write(project, "src/main/java/com/other/ImportedDeprecated.java", """
                package com.other;

                import com.acme.Deprecated;

                @Deprecated
                class ImportedDeprecated {}
                """);
        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, extractionContext(project));

        List<Artifact> risks = artifacts.stream()
                .filter(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .toList();

        String classId = ArtifactIds.javaClass("com.acme.legacy.LegacyService");
        String methodId = ArtifactIds.javaMethod("com.acme.legacy.LegacyService", "oldMethod", List.of());
        String callerId = ArtifactIds.javaMethod("com.acme.legacy.LegacyService", "caller", List.of());
        String customId = ArtifactIds.javaClass("com.acme.CustomDeprecated");
        assertThat(risks).extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactlyInAnyOrder(classId, methodId)
                .doesNotContain(callerId, customId);
        assertThat(risks).extracting(Artifact::id)
                .containsExactlyInAnyOrder(
                        ArtifactIds.migrationRisk(MigrationRiskFields.CATEGORY_DEPRECATED_API, classId, RULE_KEY),
                        ArtifactIds.migrationRisk(MigrationRiskFields.CATEGORY_DEPRECATED_API, methodId, RULE_KEY));
        assertThat(risks).allSatisfy(risk -> {
            assertThat(risk.fields())
                    .containsEntry(MigrationRiskFields.CATEGORY, MigrationRiskFields.CATEGORY_DEPRECATED_API)
                    .containsEntry(MigrationRiskFields.SEVERITY, MigrationRiskFields.SEVERITY_MEDIUM)
                    .containsEntry(MigrationRiskFields.RULE_KEY, RULE_KEY);
            assertThat((String) risk.fields().get(MigrationRiskFields.TITLE)).contains("Deprecated");
            assertThat(risk.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.producer()).isEqualTo("java-source");
                assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
            });
        });

        List<Link> links = new JavaSourceRetrievalPlugin().linkExtractors().stream()
                .flatMap(extractor -> extractor.extract(linkContext(project, artifacts)).stream())
                .toList();

        assertThat(links).filteredOn(link -> MigrationRiskFields.HAS_RISK.equals(link.type()))
                .hasSize(2)
                .allSatisfy(link -> {
                    assertThat(link.sourceId()).isIn(classId, methodId);
                    assertThat(link.targetId()).startsWith(MigrationRiskFields.KIND + ":");
                    assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
                    assertThat(link.producer()).isEqualTo("java-source");
                });
    }

    @Test
    void explicitJdkImportTakesPrecedenceOverASamePackageAnnotation(@TempDir Path project)
            throws IOException {
        write(project, "src/main/java/p/Deprecated.java", """
                package p;
                @interface Deprecated {}
                """);
        write(project, "src/main/java/p/Legacy.java", """
                package p;

                import java.lang.Deprecated;

                @Deprecated(since = "1")
                class Legacy {
                    @interface Deprecated {}

                    @Deprecated
                    void custom() {}

                    @java.lang.Deprecated
                    void jdk() {}
                }
                """);

        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, extractionContext(project));

        assertThat(artifacts).filteredOn(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactlyInAnyOrder("java.class:p.Legacy", "java.method:p.Legacy#jdk()");
    }

    @Test
    void inheritedAnnotationTypesShadowTheJdkButStaticFieldsDoNot(@TempDir Path project) throws IOException {
        write(project, "src/main/java/p/Base.java", """
                package p;

                public class Base {
                    public @interface Deprecated {}
                }
                """);
        write(project, "src/main/java/p/Child.java", """
                package p;

                class Child extends Base {
                    @Deprecated
                    void custom() {}
                }
                """);
        write(project, "src/main/java/p/Constants.java", """
                package p;

                public class Constants {
                    private @interface Deprecated {}
                    public static final int Deprecated = 1;
                }
                """);
        write(project, "src/main/java/q/Legacy.java", """
                package q;

                import static p.Constants.Deprecated;

                @Deprecated
                class Legacy {}
                """);
        write(project, "src/main/java/p/InheritedImportOwner.java", """
                package p;

                public class InheritedImportOwner extends Base {}
                """);
        write(project, "src/main/java/q/ImportedUse.java", """
                package q;

                import static p.InheritedImportOwner.Deprecated;

                @Deprecated
                class ImportedUse {}
                """);

        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, extractionContext(project));

        assertThat(artifacts).filteredOn(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactly("java.class:q.Legacy");
    }

    @Test
    void staticImportOfAnImplicitlyPublicInterfaceAnnotationShadowsTheJdk(@TempDir Path project)
            throws IOException {
        write(project, "src/main/java/p/Annotations.java", """
                package p;
                public interface Annotations {
                    @interface Deprecated {}
                }
                """);
        write(project, "src/main/java/p/ZLocalHost.java", """
                package p;
                class ZLocalHost {
                    void declare() {
                        class Annotations {
                            class Deprecated {}
                        }
                    }
                }
                """);
        write(project, "src/main/java/p/ZZAnonymousHost.java", """
                package p;
                class ZZAnonymousHost {
                    Object field = new Object() {
                        class Annotations {
                            class Deprecated {}
                        }
                    };
                }
                """);
        write(project, "src/main/java/q/UsesCustom.java", """
                package q;
                import static p.Annotations.Deprecated;

                @Deprecated
                class UsesCustom {
                    @java.lang.Deprecated
                    void jdk() {}
                }
                """);

        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, extractionContext(project));

        assertThat(artifacts).filteredOn(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactly("java.method:q.UsesCustom#jdk()");
    }

    @Test
    void aLocalClassInheritsTheCustomAnnotationInItsOwnScope(@TempDir Path project) throws IOException {
        write(project, "src/main/java/p/Host.java", """
                package p;
                class Base {
                    public @interface Deprecated {}
                }
                class Host {
                    void declare() {
                        class Local extends Base {
                            @Deprecated
                            void custom() {}

                            @java.lang.Deprecated
                            void jdk() {}
                        }
                    }
                }
                """);

        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, extractionContext(project));

        assertThat(artifacts).filteredOn(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactly("java.method:p.Host.Local#jdk()"); // 519: stored under Host
    }

    @Test
    void aScopedSuperclassProvidesItsAnnotationToAnAnonymousClassMember(@TempDir Path project) throws IOException {
        write(project, "src/main/java/p/Host.java", """
                package p;
                class Host {
                    Object field = new Object() {
                        class Parent { public @interface Deprecated {} }
                        class Child extends Parent {
                            @Deprecated void custom() {}
                            @java.lang.Deprecated void jdk() {}
                        }
                    };
                }
                """);

        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, extractionContext(project));

        assertThat(artifacts).filteredOn(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactly("java.method:p.Host.Child#jdk()"); // 519: stored under Host
    }

    @Test
    void anAnonymousBodyCannotShadowTheTypeUsedInItsConstructorArgument(@TempDir Path project) throws IOException {
        write(project, "src/main/java/p/Host.java", """
                package p;
                class Base {}
                class Wrapper { Wrapper(Object value) {} }
                class Host {
                    Object field = new Wrapper(new Object() {
                        class Child extends Base { @Deprecated void jdk() {} }
                    }) {
                        class Base { public @interface Deprecated {} }
                    };
                }
                """);

        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, extractionContext(project));

        assertThat(artifacts).filteredOn(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactly("java.method:p.Host.Child#jdk()"); // 519: stored under Host
    }

    @Test
    void sameLineLocalHomonymsKeepTheirOwnInheritance(@TempDir Path project) throws IOException {
        write(project, "src/main/java/p/Host.java", """
                package p;
                class Base { public @interface Deprecated {} }
                class Host {
                    void one() { class Local extends Base { @Deprecated void custom() {} } } void two() { class Local { @Deprecated void jdk() {} } }
                }
                """);

        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, extractionContext(project));

        assertThat(artifacts).filteredOn(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactly("java.method:p.Host.Local#jdk()"); // 519: stored under Host
    }

    @Test
    void aPrivateMemberHidesAnOlderAncestorAnnotation(@TempDir Path project) throws IOException {
        write(project, "src/main/java/p/Base.java", """
                package p;
                class Base {
                    public @interface Deprecated {}
                }
                """);
        write(project, "src/main/java/p/Middle.java", """
                package p;
                class Middle extends Base {
                    private @interface Deprecated {}
                }
                """);
        write(project, "src/main/java/p/Child.java", """
                package p;
                class Child extends Middle {
                    @Deprecated
                    void jdk() {}
                }
                """);

        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, extractionContext(project));

        assertThat(artifacts).filteredOn(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactly("java.method:p.Child#jdk()");
    }

    @Test
    void testScopeAnnotationDoesNotShadowTheJdkInProductionSource(@TempDir Path project) throws IOException {
        write(project, "src/main/java/p/Legacy.java", """
                package p;

                @Deprecated
                class Legacy {}
                """);
        write(project, "src/test/java/p/Deprecated.java", """
                package p;

                @interface Deprecated {}
                """);
        write(project, "src/test/java/p/TestUse.java", """
                package p;

                @Deprecated
                class TestUse {}
                """);

        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of("java.source", List.of("src/main/java"),
                        "java.test", List.of("src/test/java")), "artifacts-1");
        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, new ExtractionContext(profile, query -> null));

        assertThat(artifacts).extracting(Artifact::id)
                .contains("java.annotation:p.Deprecated", "java.class:p.TestUse");
        assertThat(artifacts).filteredOn(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .extracting(artifact -> artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .containsExactly("java.class:p.Legacy");
    }

    @Test
    void commentsStringsMethodNamesAndFullyQualifiedCustomDeprecatedAreRiskFree(@TempDir Path project)
            throws IOException {
        write(project, "src/main/java/com/acme/RiskFree.java", """
                package com.acme;

                class RiskFree {
                    String text = "Deprecated";
                    // @Deprecated in a comment must not become a risk.
                    void deprecatedMethodNameOnly() {}
                }
                """);
        write(project, "src/main/java/com/acme/CustomUse.java", """
                package com.acme;

                @com.acme.Deprecated
                class CustomUse {
                    @com.acme.Deprecated
                    void customOnly() {}
                }

                @interface Deprecated {
                }
                """);

        List<Artifact> artifacts = new JavaSourceRetrievalPlugin().artifactExtractors().getFirst()
                .extract(project, extractionContext(project));
        List<String> riskSourceIds = artifacts.stream()
                .filter(artifact -> MigrationRiskFields.KIND.equals(artifact.kind()))
                .map(artifact -> (String) artifact.fields().get(MigrationRiskFields.SOURCE_ARTIFACT_ID))
                .toList();

        assertThat(riskSourceIds)
                .doesNotContain(
                        ArtifactIds.javaClass("com.acme.RiskFree"),
                        ArtifactIds.javaMethod("com.acme.RiskFree", "deprecatedMethodNameOnly", List.of()),
                        ArtifactIds.javaClass("com.acme.CustomUse"),
                        ArtifactIds.javaMethod("com.acme.CustomUse", "customOnly", List.of()));
    }

    private static ExtractionContext extractionContext(Path project) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of("java", List.of("src/main/java")), "artifacts-1");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new ExtractionContext(profile, lookup);
    }

    private static LinkContext linkContext(Path project, List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of("java", List.of("src/main/java")), "graph-1");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    private static void write(Path project, String relative, String content) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
