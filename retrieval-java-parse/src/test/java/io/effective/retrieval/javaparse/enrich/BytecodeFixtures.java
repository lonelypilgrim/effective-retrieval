package io.effective.retrieval.javaparse.enrich;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Feature 241 test support: compile inline Java sources to {@code .class} files at test time using
 * {@link ToolProvider#getSystemJavaCompiler()}, producing a binary fixture the ASM enricher reads. This
 * gives real bytecode (the ASM error/normal branches the JaCoCo gate requires) without committing
 * compiled artifacts.
 */
final class BytecodeFixtures {

    private BytecodeFixtures() {
    }

    /** One inline source: a FQN and its full source text. */
    record Source(String fqn, String code) {
        String relativeSourcePath() {
            return fqn.replace('.', '/') + ".java";
        }
    }

    /**
     * Compile {@code sources} into {@code classesDir} (creating it). Sources are first written under a
     * sibling {@code src} dir so the {@code .class} can find a companion {@code .java} only when asked.
     * Returns the classes output dir.
     */
    static Path compile(Path baseDir, Path classesDir, List<Source> sources) throws IOException {
        Path srcDir = baseDir.resolve("src");
        List<Path> files = new ArrayList<>();
        for (Source source : sources) {
            Path file = srcDir.resolve(source.relativeSourcePath());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.code());
            files.add(file);
        }
        Files.createDirectories(classesDir);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("No system Java compiler available (run on a JDK, not a JRE).");
        }
        String[] args = buildArgs(classesDir, files);
        int rc = compiler.run(null, null, null, args);
        if (rc != 0) {
            throw new IllegalStateException("Fixture compilation failed (rc=" + rc + ")");
        }
        return classesDir;
    }

    /**
     * Feature 302 (D4, T003): compile {@code sources} with extra javac {@code options} — notably
     * {@code -g:none}, which strips the {@code LineNumberTable} and produces the "no line information"
     * bytecode the FR-005a fallback and SC-004 byte-identity claims are about. Without a fixture that
     * genuinely lacks line data, every no-line test would pass vacuously.
     */
    static Path compileWithOptions(Path baseDir, Path classesDir, List<Source> sources,
            List<String> options) throws IOException {
        Path srcDir = baseDir.resolve("src");
        List<Path> files = new ArrayList<>();
        for (Source source : sources) {
            Path file = srcDir.resolve(source.relativeSourcePath());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.code());
            files.add(file);
        }
        Files.createDirectories(classesDir);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("No system Java compiler available (run on a JDK, not a JRE).");
        }
        List<String> args = new ArrayList<>();
        args.add("-d");
        args.add(classesDir.toString());
        if (options != null) {
            args.addAll(options);
        }
        for (Path file : files) {
            args.add(file.toString());
        }
        int rc = compiler.run(null, null, null, args.toArray(new String[0]));
        if (rc != 0) {
            throw new IllegalStateException("Fixture compilation failed (rc=" + rc + ")");
        }
        return classesDir;
    }

    /**
     * Feature 260: compile {@code sources} against an extra {@code classpath} (so a caller can reference a
     * type that lives only in an out-of-tree jar's exploded classes). Returns the classes output dir.
     */
    static Path compileWithClasspath(Path baseDir, Path classesDir, List<Source> sources,
            List<String> classpath) throws IOException {
        Path srcDir = baseDir.resolve("src");
        List<Path> files = new ArrayList<>();
        for (Source source : sources) {
            Path file = srcDir.resolve(source.relativeSourcePath());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.code());
            files.add(file);
        }
        Files.createDirectories(classesDir);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("No system Java compiler available (run on a JDK, not a JRE).");
        }
        List<String> args = new ArrayList<>();
        args.add("-d");
        args.add(classesDir.toString());
        if (classpath != null && !classpath.isEmpty()) {
            args.add("-classpath");
            args.add(String.join(java.io.File.pathSeparator, classpath));
        }
        for (Path file : files) {
            args.add(file.toString());
        }
        int rc = compiler.run(null, null, null, args.toArray(new String[0]));
        if (rc != 0) {
            throw new IllegalStateException("Fixture compilation failed (rc=" + rc + ")");
        }
        return classesDir;
    }

    private static String[] buildArgs(Path classesDir, List<Path> files) {
        List<String> args = new ArrayList<>();
        args.add("-d");
        args.add(classesDir.toString());
        for (Path file : files) {
            args.add(file.toString());
        }
        return args.toArray(new String[0]);
    }

    /** Copy each compiled {@code .class} next to a same-stem {@code .java} so staleness can be tested. */
    static void placeSourceBesideClasses(Path classesDir, List<Source> sources) throws IOException {
        for (Source source : sources) {
            String simple = source.fqn().substring(source.fqn().lastIndexOf('.') + 1);
            Path pkgDir = classesDir.resolve(packageDir(source.fqn()));
            Path java = pkgDir.resolve(simple + ".java");
            Files.createDirectories(pkgDir);
            Files.writeString(java, source.code());
        }
    }

    private static String packageDir(String fqn) {
        int lastDot = fqn.lastIndexOf('.');
        return lastDot < 0 ? "" : fqn.substring(0, lastDot).replace('.', '/');
    }

    static EnricherContext context(Path projectRoot, List<Diagnostic> sink) {
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "gen-1");
        Consumer<Diagnostic> consumer = sink::add;
        return new EnricherContext(projectRoot, profile, ParseRunState.create(), consumer);
    }

    static List<Diagnostic> withCode(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream().filter(d -> code.equals(d.code())).toList();
    }

    static Path[] split(Path... paths) {
        return Arrays.copyOf(paths, paths.length);
    }

    /**
     * Feature 315 test support: compile {@code sources} and package them into a REAL jar at
     * {@code jarPath}. Existing fixtures create empty {@code .jar} files, which are admitted as roots
     * but fail to open ({@code asm.skipped reason=corrupt-bytecode}) — fine for admission tests, useless
     * for any test asserting that a jar's types actually RESOLVE. Returns {@code jarPath}.
     */
    static Path jar(Path baseDir, Path jarPath, List<Source> sources) throws IOException {
        Path classesDir = compile(baseDir, baseDir.resolve("jar-classes"), sources);
        Files.createDirectories(jarPath.getParent());
        try (java.util.zip.ZipOutputStream out =
                new java.util.zip.ZipOutputStream(Files.newOutputStream(jarPath));
                java.util.stream.Stream<Path> walk = Files.walk(classesDir)) {
            List<Path> classFiles = walk.filter(p -> p.toString().endsWith(".class"))
                    .sorted(java.util.Comparator.comparing(Path::toString)).toList();
            for (Path classFile : classFiles) {
                out.putNextEntry(new java.util.zip.ZipEntry(
                        classesDir.relativize(classFile).toString().replace(java.io.File.separatorChar, '/')));
                out.write(Files.readAllBytes(classFile));
                out.closeEntry();
            }
        }
        return jarPath;
    }

    /**
     * Feature 315: a jar whose bytes are NOT a valid archive, so {@code indexJar} raises the existing
     * {@code asm.skipped reason=corrupt-bytecode}. Admission is a guard decision and readability is not,
     * so such a jar must still be counted as admitted.
     */
    static Path corruptJar(Path jarPath) throws IOException {
        Files.createDirectories(jarPath.getParent());
        Files.write(jarPath, new byte[] { 0x50, 0x4b, 0x03, 0x04, 0x00, 0x00, (byte) 0xff });
        return jarPath;
    }
}
