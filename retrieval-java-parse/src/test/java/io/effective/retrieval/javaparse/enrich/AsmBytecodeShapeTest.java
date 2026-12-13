package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (FR-006): the ASM enricher surfaces type facts for the full range of class SHAPES the
 * collector must handle — generic supertypes/interfaces (the erased FQN, no type args), multiple
 * interfaces in declaration order, a plain {@code Object}-extending class (no supertype of interest),
 * nested/inner classes (binary {@code Outer$Inner} FQN), and interface/abstract/annotation INPUTS. Also
 * pins the jar-root reading path and the deferred (always-empty) {@code resolveCall} lane. These are
 * distinct from {@link AsmBytecodeEnricherTest} (one mixed child) and the activation/staleness suites.
 */
class AsmBytecodeShapeTest {

    @Test
    void genericSupertypeAndInterfaceAreErasedToPlainFqns(@TempDir Path dir) throws IOException {
        // Generic super + generic interface: ASM reports the erased FQN (no <T>), which is what we index.
        List<BytecodeFixtures.Source> sources = List.of(
                new BytecodeFixtures.Source("com.ex.Box",
                        "package com.ex; public abstract class Box<T> {}"),
                new BytecodeFixtures.Source("com.ex.Holder",
                        "package com.ex; public interface Holder<T> {}"),
                new BytecodeFixtures.Source("com.ex.StringBox",
                        "package com.ex; public class StringBox extends Box<String> "
                                + "implements Holder<String> {}"));
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), sources);

        TypeFacts facts = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<>()))
                .resolveType(new TypeQuery("com.ex.StringBox")).orElseThrow();

        assertThat(facts.superType()).contains("com.ex.Box");
        assertThat(facts.interfaces()).containsExactly("com.ex.Holder");
        // No type arguments leak into the indexed facts.
        assertThat(facts.superType().orElseThrow()).doesNotContain("<").doesNotContain("String");
    }

    @Test
    void multipleInterfacesArePreservedInDeclarationOrder(@TempDir Path dir) throws IOException {
        List<BytecodeFixtures.Source> sources = List.of(
                new BytecodeFixtures.Source("com.ex.A", "package com.ex; public interface A {}"),
                new BytecodeFixtures.Source("com.ex.B", "package com.ex; public interface B {}"),
                new BytecodeFixtures.Source("com.ex.C", "package com.ex; public interface C {}"),
                new BytecodeFixtures.Source("com.ex.Multi",
                        "package com.ex; public class Multi implements A, B, C {}"));
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), sources);

        TypeFacts facts = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<>()))
                .resolveType(new TypeQuery("com.ex.Multi")).orElseThrow();

        assertThat(facts.interfaces()).containsExactly("com.ex.A", "com.ex.B", "com.ex.C");
        // A plain implementor extends Object => no supertype of interest.
        assertThat(facts.superType()).isEmpty();
    }

    @Test
    void plainObjectSubclassHasNoSupertypeOfInterest(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(
                new BytecodeFixtures.Source("com.ex.Plain", "package com.ex; public class Plain {}")));

        TypeFacts facts = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<>()))
                .resolveType(new TypeQuery("com.ex.Plain")).orElseThrow();

        // java/lang/Object is explicitly filtered out (no fact noise).
        assertThat(facts.superType()).isEmpty();
        assertThat(facts.interfaces()).isEmpty();
    }

    @Test
    void nestedClassIsIndexedUnderItsBinaryDollarName(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(
                new BytecodeFixtures.Source("com.ex.Outer",
                        "package com.ex; public class Outer { "
                                + "public static class Inner extends Outer {} }")));
        AsmBytecodeEnricher enricher =
                AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<>()));

        // The nested class is keyed by its binary name Outer$Inner; its supertype is the enclosing Outer.
        TypeFacts inner = enricher.resolveType(new TypeQuery("com.ex.Outer$Inner")).orElseThrow();
        assertThat(inner.superType()).contains("com.ex.Outer");
        // The outer class is also indexed under its own FQN.
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Outer"))).isPresent();
    }

    @Test
    void interfaceInputReportsExtendedInterfacesAsInterfaces(@TempDir Path dir) throws IOException {
        // An interface that extends another interface: in bytecode the parent is in the interfaces list,
        // and there is no super of interest (interfaces extend Object at the JVM level).
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(
                new BytecodeFixtures.Source("com.ex.Parent", "package com.ex; public interface Parent {}"),
                new BytecodeFixtures.Source("com.ex.Childface",
                        "package com.ex; public interface Childface extends Parent {}")));

        TypeFacts facts = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<>()))
                .resolveType(new TypeQuery("com.ex.Childface")).orElseThrow();

        assertThat(facts.superType()).isEmpty();
        assertThat(facts.interfaces()).containsExactly("com.ex.Parent");
    }

    @Test
    void abstractClassInputIsIndexedWithItsSupertype(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(
                new BytecodeFixtures.Source("com.ex.AbsBase", "package com.ex; public abstract class AbsBase {}"),
                new BytecodeFixtures.Source("com.ex.AbsChild",
                        "package com.ex; public abstract class AbsChild extends AbsBase {}")));

        TypeFacts facts = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<>()))
                .resolveType(new TypeQuery("com.ex.AbsChild")).orElseThrow();

        assertThat(facts.superType()).contains("com.ex.AbsBase");
    }

    @Test
    void annotationTypeInputCarriesAnnotationInterface(@TempDir Path dir) throws IOException {
        // An @interface compiles to a class implementing java.lang.annotation.Annotation.
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(
                new BytecodeFixtures.Source("com.ex.MyAnno",
                        "package com.ex; public @interface MyAnno {}")));

        TypeFacts facts = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<>()))
                .resolveType(new TypeQuery("com.ex.MyAnno")).orElseThrow();

        assertThat(facts.interfaces()).contains("java.lang.annotation.Annotation");
    }

    @Test
    void readsFactsFromAJarRoot(@TempDir Path dir) throws IOException {
        // Compile to a staging dir, then pack the .class files into a real jar fixture and read from it.
        Path classes = BytecodeFixtures.compile(dir.resolve("stage"), dir.resolve("stage/classes"), List.of(
                new BytecodeFixtures.Source("com.ex.JarBase", "package com.ex; public class JarBase {}"),
                new BytecodeFixtures.Source("com.ex.JarChild",
                        "package com.ex; public class JarChild extends JarBase {}")));
        Path jar = dir.resolve("dep.jar");
        packJar(classes, jar);

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, new ArrayList<>()), new BytecodeRootResolver(),
                List.of(), List.of(jar));

        TypeFacts facts = enricher.resolveType(new TypeQuery("com.ex.JarChild")).orElseThrow();
        assertThat(facts.superType()).contains("com.ex.JarBase");
        // Jar-origin facts are never stale (no companion source in the project) and carry the jar!entry path.
        assertThat(facts.provenance().sourceNewerThanBytecode()).isFalse();
        assertThat(facts.provenance().bytecodePath().orElseThrow()).contains("dep.jar!");
    }

    @Test
    void resolveCallIsAlwaysEmptyForTheAsmLane(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(
                new BytecodeFixtures.Source("com.ex.Svc",
                        "package com.ex; public class Svc { public void run(){} }")));
        AsmBytecodeEnricher enricher =
                AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<>()));

        // ASM-driven call retargeting is deferred: resolveCall returns empty even for a present method.
        assertThat(enricher.resolveCall(new CallQuery("com.ex.Svc", "run", ""))).isEmpty();
    }

    /** Pack every {@code .class} under {@code classesDir} into a jar at {@code jar} (preserving paths). */
    private static void packJar(Path classesDir, Path jar) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            List<Path> classFiles;
            try (var stream = Files.walk(classesDir)) {
                classFiles = stream.filter(p -> p.toString().endsWith(".class")).sorted().toList();
            }
            for (Path classFile : classFiles) {
                String entryName = classesDir.relativize(classFile).toString().replace('\\', '/');
                out.putNextEntry(new JarEntry(entryName));
                writeAll(out, Files.readAllBytes(classFile));
                out.closeEntry();
            }
        }
    }

    private static void writeAll(OutputStream out, byte[] bytes) throws IOException {
        out.write(bytes);
    }
}
