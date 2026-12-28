package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.JavaParser;
import org.junit.jupiter.api.Test;

class JavaAnnotationScopeTest {
    private static boolean hidden(String source) {
        var unit = new JavaParser().parse("package p; " + source).getResult().orElseThrow();
        return JavaAnnotationScope.inheritedPrefix(unit.getClassByName("Child").orElseThrow(), "org");
    }

    @Test void onlyCompatibleAncestorsCanShadow() {
        String base = "class Base<T> { class org {} } ";
        assertThat(hidden(base + "class Child extends external.Base<String> {}")).isFalse();
        assertThat(hidden(base + "class Child extends p.Base<String> {}")).isTrue();
        assertThat(hidden(base + "class Child extends Base<String> {}")).isTrue();
        assertThat(hidden(base + "class Child extends Unknown {}")).isFalse();
        assertThat(hidden(base + "class Child {}")).isFalse();
    }

    @Test void nestedAncestorsCanUseShortOrCanonicalQualification() {
        String parent = "class Outer { static class Base { class org {} } } ";
        assertThat(hidden(parent + "class Child extends Outer.Base {}")).isTrue();
        assertThat(hidden(parent + "class Child extends p.Outer.Base {}")).isTrue();
        assertThat(hidden(parent + "class Child extends q.Outer.Base {}")).isFalse();
        assertThat(hidden(parent + "class Child extends Other.Base {}")).isFalse();
    }

    @Test void subclassCanQualifyAnInheritedMemberType() {
        String base = "class A { static class Base { class org {} } } class B extends A {} ";
        assertThat(hidden(base + "class Child extends B.Base {}")).isTrue();
        assertThat(hidden(base + "class Child extends p.B.Base {}")).isTrue();
        assertThat(hidden(base + "class Child extends external.Base {}")).isFalse();
        String nested = "class A { static class Mid { static class Base { class org {} } } } class B extends A {} ";
        assertThat(hidden(nested + "class Child extends B.Mid.Base {}")).isTrue();
    }

    @Test void cyclesTerminateAndSharedInterfaceIsCheckedOnce() {
        assertThat(hidden("class Child extends A {} class A extends Child {}")).isFalse();
        String diamond = "class Child implements A, B {} interface A extends C {} interface B extends C {} ";
        assertThat(hidden(diamond + "interface C {}")).isFalse();
        assertThat(hidden(diamond + "interface C { class org {} }")).isTrue();
    }

    @Test void broadAncestryHitsTheConservativeBound() {
        String parents = java.util.stream.IntStream.range(0, 257)
                .mapToObj(i -> "P" + i).collect(java.util.stream.Collectors.joining(","));
        assertThat(hidden("class Child implements " + parents + " {}")).isTrue();
    }
}
