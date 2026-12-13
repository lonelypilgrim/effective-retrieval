package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 346, User Story 4 — a partially-qualified member reference such as {@code Outer.Inner}.
 *
 * <p>Source overwhelmingly writes nested types this way rather than fully qualified. The resolver
 * treated "contains a dot" as "fully qualified", so such a name missed the exact lookup and was then
 * excluded from simple-name resolution entirely — a silent recall loss with an indexed answer. The
 * census measured <b>258</b> recoverable instances across ten corpora, clearing this story's bar.
 *
 * <p>The rule stays exact: the leading segment must resolve to exactly one reachable project
 * <b>type</b>, and the assembled name must actually be indexed. A resolvable prefix is never licence to
 * invent a target.
 */
class PartiallyQualifiedTypeTest {

    @TempDir
    Path projectRoot;

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<Link> inheritanceLinks() {
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        return new JavaInheritanceLinkExtractor().extract(context);
    }

    private static List<String> edgeIds(List<Link> links, String type) {
        return links.stream().filter(l -> type.equals(l.type())).map(Link::id).sorted().toList();
    }

    /** The plain case: a same-package top-level holder, referenced as {@code Holder.Inner}. */
    @Test
    void partiallyQualifiedNestedNameResolvesThroughItsHolder() throws IOException {
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                public class Holder {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User extends Holder.Inner {}\n");

        assertThat(edgeIds(inheritanceLinks(), "extends")).containsExactly(
                "java.class:com.acme.User:extends:java.class:com.acme.Holder.Inner");
    }

    /**
     * TQ-008f — the load-bearing shape, the same one the census classifier is pinned on. The leading
     * segment {@code Mid} is itself nested and is neither same-package nor imported, so it is reachable
     * only through the enclosing-scope arm this feature added. Pinning it only in the census would
     * leave the shape that justified this story unverified in the code that implements it.
     */
    @Test
    void leadingSegmentThatIsItselfNestedResolvesThroughTheEnclosingArm() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Mid {
                        public static class Inner {}
                    }
                    public static class Writer extends Mid.Inner {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends")).containsExactly(
                "java.class:com.acme.Outer.Writer:extends:java.class:com.acme.Outer.Mid.Inner");
    }

    /** FR-018a: generic arguments are erased BEFORE the name is split for prefix resolution. */
    @Test
    void genericArgumentsAreErasedBeforeThePrefixSplit() throws IOException {
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                public class Holder {
                    public static class Inner<T> {}
                }
                """);
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User extends Holder.Inner<String> {}\n");

        assertThat(edgeIds(inheritanceLinks(), "extends")).containsExactly(
                "java.class:com.acme.User:extends:java.class:com.acme.Holder.Inner");
    }

    // ---- the negatives ----------------------------------------------------------------------------

    /** FR-018: a resolvable prefix is not licence to invent a target that is not indexed. */
    @Test
    void resolvablePrefixWithAnUnindexedTargetMintsNothing() throws IOException {
        write("src/main/java/com/acme/Holder.java", "package com.acme;\npublic class Holder {}\n");
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User extends Holder.Missing {}\n");

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }

    /** A leading segment that names a PACKAGE, not a type, must not be mistaken for a holder. */
    @Test
    void leadingSegmentThatIsAPackageResolvesNothing() throws IOException {
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                public class Holder {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/other/User.java",
                "package com.other;\npublic class User extends com.Foo.Bar {}\n");

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }

    /** An unreachable holder is still unreachable: prefix resolution uses the same scope rule. */
    @Test
    void unreachableHolderIsNotAValidPrefix() throws IOException {
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                public class Holder {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/other/User.java",
                "package com.other;\npublic class User extends Holder.Inner {}\n");

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }

    /** FR-017: the exact qualified-name lookup runs FIRST and is unchanged. */
    @Test
    void fullyQualifiedProjectNameStillResolvesByExactMatch() throws IOException {
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                public class Holder {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/other/User.java",
                "package com.other;\npublic class User extends com.acme.Holder.Inner {}\n");

        assertThat(edgeIds(inheritanceLinks(), "extends")).containsExactly(
                "java.class:com.other.User:extends:java.class:com.acme.Holder.Inner");
    }

    /**
     * A single-type import shadows a same-package top-level type (JLS 6.4.1), so
     * {@code import com.external.Outer;} makes {@code Outer.Inner} mean
     * {@code com.external.Outer.Inner} — even though the project has its own {@code com.acme.Outer}
     * with an {@code Inner}. Binding the project's would be a <b>new</b> false edge introduced by this
     * story, and one the census cannot see: a newly-resolving reference has no "before" target, so it
     * can never appear in the old-versus-new diff.
     */
    @Test
    void externalSingleTypeImportShadowsTheSamePackageHolder() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/acme/User.java", """
                package com.acme;
                import com.external.Outer;
                public class User extends Outer.Inner {}
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }

    /**
     * The inverse case, and it documents a <b>known, deliberate deviation from the JLS</b> rather than
     * the ideal answer.
     *
     * <p>Java ranks a single-type import strictly above a same-package top-level type (JLS 6.4.1), so
     * the correct holder here is {@code com.other.Outer} and the correct edge targets
     * {@code com.other.Outer.Inner}. This resolver ranks package scope and import scope <b>equal</b>
     * (FR-009), so the two candidates tie and the honesty path refuses.
     *
     * <p>FR-009 froze that ranking on purpose: introducing an order between package and import scope
     * would change simple-name resolutions across the whole corpus that this feature's census never
     * measured. The cost is a refusal, never a wrong edge — so the deviation is safe, and it is
     * asserted here so it is a recorded decision rather than an undiscovered bug. Filed as a follow-up
     * in the census report.
     */
    @Test
    void projectSingleTypeImportTiesWithTheSamePackageHolderAndRefuses() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/other/Outer.java", """
                package com.other;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/acme/User.java", """
                package com.acme;
                import com.other.Outer;
                public class User extends Outer.Inner {}
                """);

        // JLS-correct would be `java.class:com.other.Outer.Inner`; FR-009's equal ranking refuses.
        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }

    /** A genuinely external dotted name is unchanged: no prefix attempt rescues it. */
    @Test
    void genuinelyExternalDottedNameIsUnchanged() throws IOException {
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User extends java.util.ArrayList {}\n");

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }
}
