package io.effective.retrieval.tests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Feature 203 (T014, US3) — the purpose-built deterministic clustering fixture shared by the
 * regression gate ({@link ClusterRegressionGateTest}) and the not-indexed contract test's
 * clustered-positive case.
 *
 * <p><b>Why this shape</b> (critique C-1/E): {@code calls} edges connect java.METHODS (not classes),
 * and EVERY owned-kind artifact — class, method, field, constructor — is a Leiden node. A cluster's
 * members are therefore mutually-calling METHODS; class declarations and any uncalled members become
 * singleton sub-{@code minClusterSize} orphans. To get exactly TWO clusters we build two DISCONNECTED
 * components, each a connected mutual-call chain of three methods
 * ({@code m1()->m2()->m3()->m1()}). The two classes never reference each other, so the two
 * method-call components are graph-disconnected. The classes themselves (and nothing else — no
 * fields, no extra constructors) become the incidental orphans, kept minimal and STABLE.
 */
final class ClusterRegressionGateFixture {

    private ClusterRegressionGateFixture() {
    }

    static void write(Path projectRoot) throws IOException {
        // Component A: three mutually-calling methods on one class → cluster #1 (3 method members).
        write(projectRoot, "src/main/java/com/acme/Alpha.java",
                "package com.acme;\n"
                        + "public class Alpha {\n"
                        + "    public int a1() { return a2(); }\n"
                        + "    public int a2() { return a3(); }\n"
                        + "    public int a3() { return a1(); }\n"
                        + "}\n");
        // Component B: a second, disconnected three-method call chain → cluster #2.
        write(projectRoot, "src/main/java/com/acme/Beta.java",
                "package com.acme;\n"
                        + "public class Beta {\n"
                        + "    public int b1() { return b2(); }\n"
                        + "    public int b2() { return b3(); }\n"
                        + "    public int b3() { return b1(); }\n"
                        + "}\n");
    }

    private static void write(Path projectRoot, String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
