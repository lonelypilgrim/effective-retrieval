package io.effective.retrieval.javaparse.enrich;

import java.nio.file.Path;
import java.util.List;

/**
 * Feature 315 (FR-011): the CLOSED enumeration of convention dependency directories — the directories
 * an operator conventionally curates dependency jars into, borrowed from jdt.ls's
 * {@code InvisibleProjectBuildSupport.LIB_FOLDER}.
 *
 * <p>Membership is decided by the jar's <strong>immediate parent directory</strong> and by nothing
 * else. Reading a jar to decide whether it is "a dependency" would cost the read this feature exists
 * to make attributable, and would make the classification depend on content.
 *
 * <p><strong>Classification is from the PATH, never from {@code BytecodeRootResolver.Root.layout}.</strong>
 * That field is populated only in {@code discoverRoots}; on the settings-driven path merged jars
 * arrive as bare {@code Path}s and are rebuilt with {@code layout == null}, always — so a
 * layout-keyed consumer would be inert in production and live only on the no-settings fallback,
 * the exact inverse of the requirement.
 *
 * <p>This classification is computed <strong>unconditionally</strong>, whether or not the
 * convention-ordering rule of FR-012 ever ships: FR-008's {@code conventionCount} reports it either
 * way, and reporting a hardcoded zero for an uncomputed quantity is the absent-vs-zero conflation
 * FR-007 forbids elsewhere in this same feature.
 *
 * <p>Adding a member is a spec change.
 */
final class ConventionDependencyDirectory {

    /** Convention directories matched by leaf name alone. */
    private static final List<String> LEAVES = List.of("lib", "libs");

    /**
     * Convention directories matched as a parent/leaf PAIR, using the same {@code endsWith(parent,
     * leaf)} shape {@code BytecodeRootResolver.matchLayout} uses for compiled-output layouts.
     * {@code WEB-INF/lib} is already subsumed by the {@code lib} leaf; it is enumerated explicitly so
     * the servlet layout is a recorded member rather than an accident of the leaf rule.
     */
    private static final List<String[]> PAIRS = List.<String[]>of(new String[] { "WEB-INF", "lib" });

    private ConventionDependencyDirectory() {
    }

    /**
     * Is {@code jar} placed directly inside a convention dependency directory? Matching is on the
     * immediate parent only — a jar one level below {@code lib/} is not a convention jar.
     */
    static boolean isConventionJar(Path jar) {
        if (jar == null) {
            return false;
        }
        Path parent = jar.getParent();
        if (parent == null || parent.getFileName() == null) {
            return false;
        }
        String parentName = parent.getFileName().toString();
        if (LEAVES.contains(parentName)) {
            return true;
        }
        Path grandparent = parent.getParent();
        String grandparentName = grandparent == null || grandparent.getFileName() == null
                ? null : grandparent.getFileName().toString();
        for (String[] pair : PAIRS) {
            if (pair[1].equals(parentName) && pair[0].equals(grandparentName)) {
                return true;
            }
        }
        return false;
    }

    /** How many of {@code jars} sit directly under a convention dependency directory. */
    static int countConventionJars(List<Path> jars) {
        int count = 0;
        for (Path jar : jars) {
            if (isConventionJar(jar)) {
                count++;
            }
        }
        return count;
    }
}
