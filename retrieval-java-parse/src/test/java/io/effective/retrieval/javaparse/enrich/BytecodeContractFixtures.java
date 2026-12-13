package io.effective.retrieval.javaparse.enrich;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

/**
 * Feature 241 (T041) test support: targeted bytecode fixtures + accessors for the diagnostics contract
 * test, which lives in the parent {@code io.effective.retrieval.javaparse} package and so cannot reach
 * the package-private {@link BytecodeFixtures} / {@link BytecodeRootResolver} cap directly. Thin
 * delegates compiled at test time (real bytecode for the ASM branches the JaCoCo gate requires).
 */
public final class BytecodeContractFixtures {

    private static final BytecodeFixtures.Source BASE = new BytecodeFixtures.Source(
            "com.ex.Base", "package com.ex; public class Base {}");
    private static final BytecodeFixtures.Source CHILD = new BytecodeFixtures.Source(
            "com.ex.Child", "package com.ex; public class Child extends Base {}");

    private BytecodeContractFixtures() {
    }

    /** Compile Base+Child into {@code target/classes} (one conventional root). */
    public static Path compileChildExtendsBase(Path baseDir) throws IOException {
        return BytecodeFixtures.compile(baseDir, baseDir.resolve("target/classes"), List.of(BASE, CHILD));
    }

    /** Compile Base into {@code relativeDir}; returns the classes dir. */
    public static Path compileBaseInto(Path baseDir, String relativeDir) throws IOException {
        return BytecodeFixtures.compile(baseDir.resolve(relativeDir.replace('/', '_')),
                baseDir.resolve(relativeDir), List.of(BASE));
    }

    /**
     * Compile Base into {@code target/classes} and place a companion {@code Base.java} next to the
     * {@code .class} with a NEWER mtime so the staleness check fires.
     */
    public static Path compileStaleBase(Path baseDir) throws IOException {
        Path classes = BytecodeFixtures.compile(baseDir, baseDir.resolve("target/classes"), List.of(BASE));
        BytecodeFixtures.placeSourceBesideClasses(classes, List.of(BASE));
        Path javaCompanion = classes.resolve("com/ex/Base.java");
        Path classFile = classes.resolve("com/ex/Base.class");
        // Make the source strictly newer than the class.
        long classMillis = Files.getLastModifiedTime(classFile).toMillis();
        Files.setLastModifiedTime(javaCompanion, FileTime.fromMillis(classMillis + 60_000));
        return classes;
    }

    /** A root resolver with a low root cap, to drive the roots-capped diagnostic. */
    public static BytecodeRootResolver cappedResolver(int cap) {
        return new BytecodeRootResolver(cap);
    }
}
