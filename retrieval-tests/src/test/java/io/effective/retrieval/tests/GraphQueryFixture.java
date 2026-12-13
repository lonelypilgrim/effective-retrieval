package io.effective.retrieval.tests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Feature 204 (T008, US1) — a deterministic {@code @TempDir} Java corpus producing a KNOWN reachability
 * graph for {@link GraphQueryRegressionGateTest}. Two method-call chains across three classes so
 * {@code calls} edges connect methods and {@code declares} edges connect class → members.
 *
 * <p><b>Intended structure</b> (exact ids/kinds/edges are MEASURED-then-pinned in the gate; this header
 * documents the design):
 * <ul>
 *   <li>{@code Alpha} (class) declares methods {@code a1}, {@code a2} and field {@code alphaField}.</li>
 *   <li>{@code Beta} (class) declares methods {@code b1}, {@code b2}.</li>
 *   <li>{@code Gamma} (class) declares method {@code g1}.</li>
 *   <li>Call chain: {@code Alpha.a1 → Alpha.a2 → Beta.b1 → Beta.b2 → Gamma.g1} (linear, so the bounded
 *       reachable set from {@code a1} grows by exactly one method per hop).</li>
 *   <li>Declares: each class → its own methods/fields ({@code declares} edges).</li>
 * </ul>
 * The corpus is intentionally small and acyclic on {@code calls} so the BFS depth/limit/budget bounds
 * fire at predictable, pinnable points.
 */
final class GraphQueryFixture {

    private GraphQueryFixture() {
    }

    static void write(Path projectRoot) throws IOException {
        write(projectRoot, "src/main/java/com/acme/Alpha.java", """
                package com.acme;
                public class Alpha {
                    private final int alphaField = 1;
                    private final Beta beta = new Beta();
                    public int a1() {
                        return a2() + alphaField;
                    }
                    public int a2() {
                        return beta.b1();
                    }
                }
                """);
        write(projectRoot, "src/main/java/com/acme/Beta.java", """
                package com.acme;
                public class Beta {
                    private final Gamma gamma = new Gamma();
                    public int b1() {
                        return b2();
                    }
                    public int b2() {
                        return gamma.g1();
                    }
                }
                """);
        write(projectRoot, "src/main/java/com/acme/Gamma.java", """
                package com.acme;
                public class Gamma {
                    public int g1() {
                        return 42;
                    }
                }
                """);
    }

    private static void write(Path projectRoot, String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
