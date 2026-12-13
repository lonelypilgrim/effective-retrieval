package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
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
 * Feature 346 (ROADMAP #204), User Story 2 — a nested type must be reachable from its own enclosing
 * scope, so that a nested sibling resolves at all and so that a nested sibling BEATS a same-package
 * top-level homonym instead of losing to it.
 *
 * <p>Every assertion here is on an exact link <b>id</b>, never on a count. That is not style: the
 * headline defect changes a target <i>without</i> changing any count, so a count-based assertion is
 * structurally blind to it (spec TQ-007).
 *
 * <p>See {@link NestedTypeScopeGuardTest} for the negatives — what must stay unreachable — and
 * {@link NestedTypeConsumerTest} for the second use of the shared resolver (the ancestry walk).
 */
class NestedTypeResolutionTest {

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

    // ---- T003: the false bind — the shipped defect this feature exists to remove ------------------

    /**
     * The cxf shape, reduced. {@code BookBeanExtended} and {@code BookBean} are siblings nested in
     * {@code BookStore}; a top-level {@code BookBean} also exists in the same package.
     *
     * <p>Java binds the nested sibling: the {@code extends} clause sits inside {@code BookStore}'s
     * body, where the member type {@code BookBean} is in scope and shadows the package-level one.
     * Before this feature the resolver could not reach a nested candidate at all, so the "two
     * candidates ⇒ refuse" guard never fired — exactly one candidate looked reachable and it was the
     * wrong one.
     */
    @Test
    void nestedSiblingBeatsSamePackageTopLevelHomonym() throws IOException {
        write("src/main/java/com/acme/BookBean.java",
                "package com.acme;\npublic class BookBean {}\n");
        write("src/main/java/com/acme/BookStore.java", """
                package com.acme;
                public class BookStore {
                    public static class BookBean {}
                    public static class BookBeanExtended extends BookBean {}
                }
                """);

        List<Link> links = inheritanceLinks();

        assertThat(edgeIds(links, "extends")).containsExactly(
                "java.class:com.acme.BookStore.BookBeanExtended"
                        + ":extends:java.class:com.acme.BookStore.BookBean");
    }

    // ---- T004: the recall loss — a nested sibling with no competitor at all ------------------------

    @Test
    void nestedSiblingWithNoCompetitorResolves() throws IOException {
        write("src/main/java/com/acme/Only.java", """
                package com.acme;
                public class Only {
                    public static class Base {}
                    public static class Derived extends Base {}
                }
                """);

        List<Link> links = inheritanceLinks();

        assertThat(edgeIds(links, "extends")).containsExactly(
                "java.class:com.acme.Only.Derived:extends:java.class:com.acme.Only.Base");
    }

    // ---- T005: a deep writer reaching an outer enclosing type's member -----------------------------

    /**
     * Spec US2 AS5. {@code Leaf} is two levels deep and the target is declared on the outermost type,
     * so every lexically enclosing type must contribute its member types to scope.
     *
     * <p>This case is also why the enclosing arm compares <b>package fields</b>: a last-dot split of
     * the writer's qualified name yields {@code com.acme.Outer.Mid}, which can never equal the
     * candidate's {@code com.acme}.
     */
    @Test
    void deeplyNestedWriterReachesOutermostEnclosingMember() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Target {}
                    public static class Mid {
                        public static class Leaf extends Target {}
                    }
                }
                """);

        List<Link> links = inheritanceLinks();

        assertThat(edgeIds(links, "extends")).containsExactly(
                "java.class:com.acme.Outer.Mid.Leaf:extends:java.class:com.acme.Outer.Target");
    }

    // ---- T006: the nearer enclosing scope shadows the farther one ----------------------------------

    /**
     * Two candidates carry the simple name, both reachable, at <i>different</i> enclosing depths. The
     * nearer one wins and there is no refusal — shadowing resolves different depths, and only a tie at
     * the minimum depth is ambiguous (spec FR-009 / FR-010).
     */
    @Test
    void nearerEnclosingScopeShadowsFartherOne() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                    public static class Mid {
                        public static class Inner {}
                        public static class Writer extends Inner {}
                    }
                }
                """);

        List<Link> links = inheritanceLinks();

        assertThat(edgeIds(links, "extends")).containsExactly(
                "java.class:com.acme.Outer.Mid.Writer:extends:java.class:com.acme.Outer.Mid.Inner");
    }

    // ---- T030: the rest of User Story 2's surface ---------------------------------------------------

    @Test
    void nestedInterfaceIsReachableForAnImplementsClauseToo() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public interface Contract {}
                    public static class Impl implements Contract {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "implements")).containsExactly(
                "java.class:com.acme.Outer.Impl:implements:java.interface:com.acme.Outer.Contract");
    }

    /** The enclosing type need not be a class: any type declaration can declare member types. */
    @Test
    void recordHostContributesItsMemberTypes() throws IOException {
        write("src/main/java/com/acme/AsRecord.java", """
                package com.acme;
                public record AsRecord(int value) {
                    static class Base {}
                    static class Derived extends Base {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends")).containsExactly(
                "java.class:com.acme.AsRecord.Derived:extends:java.class:com.acme.AsRecord.Base");
    }

    @Test
    void interfaceEnumAndAnnotationHostsAllContributeTheirMemberTypes() throws IOException {
        write("src/main/java/com/acme/AsInterface.java", """
                package com.acme;
                public interface AsInterface {
                    class Base {}
                    class Derived extends Base {}
                }
                """);
        write("src/main/java/com/acme/AsEnum.java", """
                package com.acme;
                public enum AsEnum {
                    ONE;
                    static class Base {}
                    static class Derived extends Base {}
                }
                """);
        write("src/main/java/com/acme/AsAnnotation.java", """
                package com.acme;
                public @interface AsAnnotation {
                    class Base {}
                    class Derived extends Base {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends")).containsExactly(
                "java.class:com.acme.AsAnnotation.Derived:extends:java.class:com.acme.AsAnnotation.Base",
                "java.class:com.acme.AsEnum.Derived:extends:java.class:com.acme.AsEnum.Base",
                "java.class:com.acme.AsInterface.Derived:extends:java.class:com.acme.AsInterface.Base");
    }

    /** FR-011: the default (unnamed) package, where the qualified name IS the nesting path. */
    @Test
    void nestedTypesResolveInTheDefaultPackage() throws IOException {
        write("src/main/java/Root.java", """
                public class Root {
                    public static class Base {}
                    public static class Derived extends Base {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends"))
                .containsExactly("java.class:Root.Derived:extends:java.class:Root.Base");
    }

    /**
     * FR-014 / RC-002: a newly-minted and a REBOUND edge both take the existing source-derived banding.
     * This feature adds no confidence band and no provenance value.
     */
    @Test
    void newlyMintedAndReboundEdgesKeepTheExistingSourceDerivedBanding() throws IOException {
        write("src/main/java/com/acme/BookBean.java", "package com.acme;\npublic class BookBean {}\n");
        write("src/main/java/com/acme/BookStore.java", """
                package com.acme;
                public class BookStore {
                    public static class BookBean {}
                    public static class BookBeanExtended extends BookBean {}
                    public static class Fresh {}
                    public static class FreshChild extends Fresh {}
                }
                """);

        List<Link> links = inheritanceLinks();

        assertThat(links).filteredOn(l -> "extends".equals(l.type())).allSatisfy(link -> {
            assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
            assertThat(link.fields()).containsEntry("provenance", "source-derived");
            assertThat(link.producer()).isEqualTo("java-source");
            assertThat(link.evidence().get(0).sourcePath())
                    .isEqualTo("src/main/java/com/acme/BookStore.java");
        });
        assertThat(edgeIds(links, "extends")).containsExactly(
                "java.class:com.acme.BookStore.BookBeanExtended"
                        + ":extends:java.class:com.acme.BookStore.BookBean",
                "java.class:com.acme.BookStore.FreshChild:extends:java.class:com.acme.BookStore.Fresh");
    }
}
