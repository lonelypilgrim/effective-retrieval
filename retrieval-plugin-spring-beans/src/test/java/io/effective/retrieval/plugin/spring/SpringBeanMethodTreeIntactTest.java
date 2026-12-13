package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.ParseService;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 486 (TQ-009a, FR-006a; found by plan gate r1): extracting {@code @Bean} methods leaves the
 * cached tree unchanged.
 *
 * <p>The {@code @Bean} path wrapped the annotation in {@code new com.github.javaparser.ast.NodeList<>(…)},
 * which re-parents it: the annotation was detached from its method in the tree the parse service
 * caches and serves to every later extractor of the run.
 */
class SpringBeanMethodTreeIntactTest {

    @Test
    void extractingBeanMethodsLeavesTheCachedTreeUnchanged(@TempDir Path project) throws Exception {
        Path file = SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "p", "Config.java", """
                package p;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;
                @Configuration
                class Config {
                    @Bean("named")
                    String first() { return "a"; }

                    @Bean
                    Integer second() { return 1; }
                }
                """);
        ExtractionContext context = new ExtractionContext(SpringAnnotationTestFixtures.profile(project), query -> null);
        ParseService service = ParseService.forRun(context.parseRunState(), context.projectProfile(), Optional.empty(),
                Runtime.version().feature(), context.projectProfile().profileHash());
        CompilationUnit unit = service.parse(file).compilationUnit().orElseThrow();
        List<MethodDeclaration> methods = unit.findAll(MethodDeclaration.class);
        List<AnnotationExpr> beans = methods.stream().map(m -> m.getAnnotations().get(0)).toList();
        int annotations = unit.findAll(AnnotationExpr.class).size();

        List<Artifact> artifacts = new SpringBeanArtifactExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id)
                .contains("spring.bean:named", "spring.bean:second", "spring.bean:config");
        assertThat(service.parse(file).compilationUnit().orElseThrow()).as("the cached tree").isSameAs(unit);
        for (int i = 0; i < methods.size(); i++) {
            assertThat(beans.get(i).getParentNode()).as("@Bean on " + methods.get(i).getNameAsString())
                    .containsSame(methods.get(i));
            assertThat(methods.get(i).getChildNodes()).contains(beans.get(i));
        }
        assertThat(unit.findAll(AnnotationExpr.class)).hasSize(annotations);
    }
}
