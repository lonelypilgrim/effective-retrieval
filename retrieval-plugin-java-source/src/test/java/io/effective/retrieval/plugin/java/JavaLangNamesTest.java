package io.effective.retrieval.plugin.java;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 471 (FR-003, TQ-005 mutant 4): pins the frozen {@code java.lang} list against the running JDK.
 * The list is a union over JDK 8–25, so the check is one-way: every public top-level {@code java.lang}
 * type of the running JDK must be listed. A JDK that adds a type fails here until the list is
 * regenerated with {@code specs/471-java-lang-shadowing/measurements/JavaLangNames.java}.
 */
class JavaLangNamesTest {

    @Test
    void theListContainsEveryPublicTopLevelJavaLangTypeOfTheRunningJdk() throws IOException {
        List<String> running = runningJdkJavaLang();
        assertThat(running).as("the jrt walk found java.lang").contains("Object", "String", "Record", "Enum");
        assertThat(JavaLangNames.SORTED)
                .as("every public top-level java.lang type of JDK %s", Runtime.version())
                .containsAll(running);
        running.forEach(name -> assertThat(JavaLangNames.contains(name)).as(name).isTrue());
    }

    @Test
    void theListIsSortedUniqueAndMadeOfIdentifiers() {
        assertThat(JavaLangNames.SORTED).isSorted().doesNotHaveDuplicates();
        assertThat(JavaLangNames.SORTED).allMatch(name -> name.matches("[A-Za-z_$][A-Za-z0-9_$]*"));
        assertThat(JavaLangNames.SORTED).noneMatch(name -> name.contains("$") || name.contains("."));
    }

    @Test
    void typesRemovedSinceJdk8AreKept() {
        assertThat(JavaLangNames.contains("Compiler")).as("removed in JDK 21").isTrue();
        assertThat(JavaLangNames.contains("StringTemplate")).as("preview in JDK 21-22").isTrue();
    }

    @Test
    void nonNamesAreNotContained() {
        assertThat(JavaLangNames.contains(null)).isFalse();
        assertThat(JavaLangNames.contains("")).isFalse();
        assertThat(JavaLangNames.contains("string")).as("case-sensitive").isFalse();
        assertThat(JavaLangNames.contains("State")).as("a nested type (Thread.State) is not imported").isFalse();
        assertThat(JavaLangNames.contains("Helper")).isFalse();
    }

    private static List<String> runningJdkJavaLang() throws IOException {
        FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
        Path lang = jrt.getPath("/modules/java.base/java/lang");
        List<String> names = new ArrayList<>();
        try (Stream<Path> files = Files.list(lang)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String fileName = file.getFileName().toString();
                if (!fileName.endsWith(".class") || fileName.contains("$") || fileName.equals("module-info.class")
                        || fileName.equals("package-info.class")) {
                    continue;
                }
                String simple = fileName.substring(0, fileName.length() - ".class".length());
                if (isPublic("java.lang." + simple)) {
                    names.add(simple);
                }
            }
        }
        return names.stream().sorted().toList();
    }

    private static boolean isPublic(String fqn) {
        try {
            return Modifier.isPublic(Class.forName(fqn, false, ClassLoader.getPlatformClassLoader()).getModifiers());
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
