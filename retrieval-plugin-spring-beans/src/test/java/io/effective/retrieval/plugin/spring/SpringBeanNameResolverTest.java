package io.effective.retrieval.plugin.spring;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SpringBeanNameResolverTest {
    @Test
    void derivesSpringDefaultClassAndMethodBeanNames() {
        ClassOrInterfaceDeclaration orderService = StaticJavaParser.parse("""
                class OrderService {
                    Object orderClient() { return null; }
                }
                """).findFirst(ClassOrInterfaceDeclaration.class).orElseThrow();
        MethodDeclaration method = orderService.getMethodsByName("orderClient").getFirst();

        assertThat(SpringBeanNameResolver.defaultName(orderService.getNameAsString())).isEqualTo("orderService");
        assertThat(SpringBeanNameResolver.defaultName("URLService")).isEqualTo("URLService");
        assertThat(SpringBeanNameResolver.defaultName(method.getNameAsString())).isEqualTo("orderClient");
    }

    @Test
    void retainsAnExplicitBlankFactoryNameAtTheFactoryResolverBoundary() {
        MethodDeclaration method = StaticJavaParser.parse("""
                class Config {
                    @org.springframework.context.annotation.Bean(" ")
                    Object orderClient() { return null; }
                }
                """).findFirst(MethodDeclaration.class).orElseThrow();

        SpringBeanNameResolver.BeanNames names = SpringBeanNameResolver.fromAnnotations(
                method.getAnnotations(), method.getNameAsString());

        assertThat(names.canonicalName()).isEqualTo(" ");
        assertThat(names.aliases()).isEmpty();
    }

    @Test
    void extractsExplicitNamesAndAliasesInDeclarationOrder() {
        MethodDeclaration method = StaticJavaParser.parse("""
                class Config {
                    @org.springframework.context.annotation.Bean(name = {"primaryOrderClient", "legacyOrderClient"})
                    Object orderClient() { return null; }
                }
                """).findFirst(MethodDeclaration.class).orElseThrow();

        SpringBeanNameResolver.BeanNames names = SpringBeanNameResolver.fromAnnotations(
                method.getAnnotations(), method.getNameAsString());

        assertThat(names.canonicalName()).isEqualTo("primaryOrderClient");
        assertThat(names.aliases()).containsExactly("legacyOrderClient");
    }
}
