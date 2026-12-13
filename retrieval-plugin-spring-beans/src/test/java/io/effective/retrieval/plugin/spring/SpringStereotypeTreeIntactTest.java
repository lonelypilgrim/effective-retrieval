package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.ParseService;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 486 (TQ-009a, FR-006a): resolving a stereotype's bean name leaves the cached tree unchanged.
 *
 * <p>Feature 435 wrapped the stereotype annotation in {@code new NodeList<>(annotation)}, and
 * JavaParser's node-list {@code add} re-parents its element. The annotation was detached from its
 * type in the tree the parse service caches and serves to every later extractor of the run.
 */
class SpringStereotypeTreeIntactTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "@Component(\"explicit\") | explicit",
            "@Service                 | named",
            "@Component(\"\")         | named"})
    void resolvingTheNameLeavesTheCachedTreeUnchanged(String annotation, String expectedName, @TempDir Path project)
            throws Exception {
        Path file = SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "p", "Named.java", """
                package p;
                import org.springframework.stereotype.Component;
                import org.springframework.stereotype.Service;
                %s
                @Deprecated
                class Named {}
                """.formatted(annotation));
        ExtractionContext context = new ExtractionContext(SpringAnnotationTestFixtures.profile(project), query -> null);
        ParseService service = ParseService.forRun(context.parseRunState(), context.projectProfile(), Optional.empty(),
                Runtime.version().feature(), context.projectProfile().profileHash());
        CompilationUnit unit = service.parse(file).compilationUnit().orElseThrow();
        ClassOrInterfaceDeclaration type = unit.findFirst(ClassOrInterfaceDeclaration.class).orElseThrow();
        AnnotationExpr stereotype = type.getAnnotations().get(0);
        int children = type.getChildNodes().size();
        int annotations = unit.findAll(AnnotationExpr.class).size();

        SpringBeanNameResolver.BeanNames names = SpringBeanNameResolver.fromStereotype(stereotype, "Named");

        assertThat(names.canonicalName()).isEqualTo(expectedName);
        assertThat(service.parse(file).compilationUnit().orElseThrow()).as("the cached tree").isSameAs(unit);
        assertThat(stereotype.getParentNode()).containsSame(type);
        assertThat(type.getChildNodes()).hasSize(children).contains(stereotype);
        assertThat(unit.findAll(AnnotationExpr.class)).hasSize(annotations);
    }
}
