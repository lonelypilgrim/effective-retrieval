package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 346 — the chain, depth and prefix primitives in isolation, over REAL extraction output so
 * the qualified names and package fields are authentic rather than hand-built.
 *
 * <p>Behaviour at the edge-minting level lives in {@link NestedTypeResolutionTest} and
 * {@link NestedTypeScopeGuardTest}; this class pins the arithmetic those depend on.
 */
class JavaTypeScopeTest {

    @TempDir
    Path projectRoot;

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<Artifact> artifacts() {
        return new JavaSourceArtifactExtractor().extract(projectRoot);
    }

    private Artifact type(String qualifiedName) {
        return artifacts().stream()
                .filter(a -> qualifiedName.equals(a.qualifiedName()))
                .filter(a -> a.kind().startsWith("java.class") || a.kind().startsWith("java.interface"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no type artifact " + qualifiedName));
    }

    private void writeNestedFixture() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Mid {
                        public static class Leaf {}
                    }
                    public static class Sibling {}
                }
                """);
    }

    // ---- chain ------------------------------------------------------------------------------------

    @Test
    void topLevelTypeHasAnEmptyEnclosingChain() throws IOException {
        writeNestedFixture();

        assertThat(JavaTypeScope.enclosingChain(type("com.acme.Outer"))).isEmpty();
        assertThat(JavaTypeScope.isTopLevel(type("com.acme.Outer"))).isTrue();
        assertThat(JavaTypeScope.enclosingFqn(type("com.acme.Outer"))).isEmpty();
    }

    @Test
    void enclosingChainIsInnermostFirstAndExcludesTheTypeItself() throws IOException {
        writeNestedFixture();

        assertThat(JavaTypeScope.enclosingChain(type("com.acme.Outer.Mid.Leaf")))
                .containsExactly("com.acme.Outer.Mid", "com.acme.Outer");
        assertThat(JavaTypeScope.enclosingFqn(type("com.acme.Outer.Mid.Leaf")))
                .isEqualTo("com.acme.Outer.Mid");
    }

    /**
     * The structural guarantee behind FR-006a: because the chain holds only PROPER prefixes, a type is
     * never a member of its own scope, so own-member reachability cannot be reintroduced by accident.
     */
    @Test
    void aTypeIsNeverPresentInItsOwnEnclosingChain() throws IOException {
        writeNestedFixture();

        assertThat(JavaTypeScope.enclosingChain(type("com.acme.Outer.Mid")))
                .containsExactly("com.acme.Outer")
                .doesNotContain("com.acme.Outer.Mid");
    }

    @Test
    void defaultPackageTypesUseTheWholeQualifiedNameAsTheNestingPath() throws IOException {
        write("src/main/java/Root.java", """
                public class Root {
                    public static class Nested {}
                }
                """);

        assertThat(JavaTypeScope.packageField(type("Root"))).isEmpty();
        assertThat(JavaTypeScope.nestingPath(type("Root.Nested"))).isEqualTo("Root.Nested");
        assertThat(JavaTypeScope.enclosingChain(type("Root.Nested"))).containsExactly("Root");
    }

    /**
     * 346's research R1 measured a method-local class presenting as top-level (stored {@code com.acme.Local}, empty
     * chain). Feature 519 stores it under its owner, so its chain is the owner; the member arm still cannot select
     * it from a member type of the owner, because {@link JavaTypeScope#depth} gives local types their own rule.
     */
    @Test
    void methodLocalClassHasItsOwnerAsItsChainButNoMemberOfTheOwnerReachesIt() throws IOException {
        write("src/main/java/com/acme/Host.java", """
                package com.acme;
                public class Host {
                    void m() {
                        class Local {}
                        class Later {}
                    }
                    static class Other {}
                }
                """);

        Artifact local = type("com.acme.Host.Local");
        assertThat(JavaTypeScope.enclosingChain(local)).containsExactly("com.acme.Host");
        assertThat(JavaTypeScope.depth(type("com.acme.Host.Other"), local)).isEqualTo(JavaTypeScope.UNREACHABLE);
        assertThat(JavaTypeScope.depth(type("com.acme.Host.Later"), local)).isEqualTo(1);
        // The owner's header is outside the local type's block, and JavaTypeScope resolves headers only.
        assertThat(JavaTypeScope.depth(type("com.acme.Host"), local)).isEqualTo(JavaTypeScope.UNREACHABLE);
    }

    // ---- depth ------------------------------------------------------------------------------------

    @Test
    void enclosingDepthCountsOutwardFromTheInnermostEnclosingType() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Far {}
                    public static class Mid {
                        public static class Near {}
                        public static class Writer {}
                    }
                }
                """);
        Artifact writer = type("com.acme.Outer.Mid.Writer");

        assertThat(JavaTypeScope.depth(writer, type("com.acme.Outer.Mid.Near"))).isEqualTo(1);
        assertThat(JavaTypeScope.depth(writer, type("com.acme.Outer.Far"))).isEqualTo(2);
    }

    @Test
    void topLevelSamePackageCandidateSitsAtThePackageOrImportDepth() throws IOException {
        write("src/main/java/com/acme/Peer.java", "package com.acme;\npublic class Peer {}\n");
        write("src/main/java/com/acme/Writer.java", "package com.acme;\npublic class Writer {}\n");

        assertThat(JavaTypeScope.depth(type("com.acme.Writer"), type("com.acme.Peer")))
                .isEqualTo(JavaTypeScope.PACKAGE_OR_IMPORT);
    }

    /** FR-007a: package scope is for top-level candidates only, even when the names line up. */
    @Test
    void nestedCandidateIsNotAtPackageDepthForAPackageNamedLikeItsEnclosingType() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/acme/Outer/Writer.java",
                "package com.acme.Outer;\npublic class Writer {}\n");

        assertThat(JavaTypeScope.depth(type("com.acme.Outer.Writer"), type("com.acme.Outer.Inner")))
                .isEqualTo(JavaTypeScope.UNREACHABLE);
    }

    /** D3.1: the same enclosing NAME in a different compilation unit is not an enclosing scope. */
    @Test
    void sameEnclosingNameInADifferentFileIsUnreachable() throws IOException {
        write("src/main/java/com/acme/Local.java", """
                package com.acme;
                public class Local {
                    public static class Sibling {}
                }
                """);
        write("src/main/java/com/acme/Host.java", """
                package com.acme;
                public class Host {
                    void m() {
                        class Local {
                            class Deeper {}
                        }
                    }
                }
                """);

        // Feature 519: the nested-in-local type is stored under its owner (com.acme.Host.Local.Deeper), so its
        // name no longer coincides with the top-level Local's members; the different-file rule still refuses it.
        assertThat(JavaTypeScope.depth(type("com.acme.Local.Sibling"), type("com.acme.Host.Local.Deeper")))
                .isEqualTo(JavaTypeScope.UNREACHABLE);
    }

    // ---- selection --------------------------------------------------------------------------------

    @Test
    void selectionPrefersTheNearestDepthAndRefusesOnlyOnATieAtThatDepth() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                    public static class Mid {
                        public static class Inner {}
                        public static class Writer {}
                    }
                }
                """);
        Artifact writer = type("com.acme.Outer.Mid.Writer");
        Artifact near = type("com.acme.Outer.Mid.Inner");
        Artifact far = type("com.acme.Outer.Inner");

        assertThat(JavaTypeScope.select(writer, List.of(far, near))).isEqualTo(near);
        assertThat(JavaTypeScope.select(writer, List.of(near, far))).isEqualTo(near);
        assertThat(JavaTypeScope.select(writer, List.of(near, near))).isNull();
        assertThat(JavaTypeScope.select(writer, List.of())).isNull();
    }

    // ---- partially-qualified names -----------------------------------------------------------------

    @Test
    void partiallyQualifiedNameResolvesThroughAReachableLeadingSegment() throws IOException {
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                public class Holder {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/acme/User.java", "package com.acme;\npublic class User {}\n");
        List<Artifact> all = artifacts();
        JavaTypeScope scope = new JavaTypeScope(JavaCallProjectIndex.from(all));

        assertThat(scope.resolvePartiallyQualified(type("com.acme.User"), "Holder.Inner"))
                .isEqualTo(type("com.acme.Holder.Inner"));
    }

    @Test
    void partiallyQualifiedNameRefusesWhenTheAssembledTargetIsNotIndexed() throws IOException {
        write("src/main/java/com/acme/Holder.java", "package com.acme;\npublic class Holder {}\n");
        write("src/main/java/com/acme/User.java", "package com.acme;\npublic class User {}\n");
        JavaTypeScope scope = new JavaTypeScope(JavaCallProjectIndex.from(artifacts()));

        assertThat(scope.resolvePartiallyQualified(type("com.acme.User"), "Holder.Missing")).isNull();
    }

    @Test
    void partiallyQualifiedNameRefusesWhenTheLeadingSegmentIsAPackageOrIsUnreachable() throws IOException {
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                public class Holder {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/other/User.java", "package com.other;\npublic class User {}\n");
        JavaTypeScope scope = new JavaTypeScope(JavaCallProjectIndex.from(artifacts()));
        Artifact user = type("com.other.User");

        // `com` is a package, not a type — no leading-segment resolution exists for it.
        assertThat(scope.resolvePartiallyQualified(user, "com.acme.Holder.Inner")).isNull();
        // `Holder` is a real project type but is neither same-package nor imported from com.other.
        assertThat(scope.resolvePartiallyQualified(user, "Holder.Inner")).isNull();
        // No dot at all is not a partially-qualified name.
        assertThat(scope.resolvePartiallyQualified(user, "Holder")).isNull();
    }
}
