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
 * Feature 346 (ROADMAP #204) — the negatives. What must stay <b>unreachable</b>, and what must keep
 * resolving exactly as it does today.
 *
 * <p>Most of these are <b>controls</b>: they pass before the change and must still pass after it. A
 * control first observed after the fix proves nothing about a regression, so every one of them is
 * written and run in the same phase as the failing tests in {@link NestedTypeResolutionTest}.
 *
 * <p>Each guard here is sabotage-verified (spec TQ-006 / SC-007): deleting the rule it protects must
 * make a named test in this class fail. A guard whose removal breaks nothing is not a guard.
 */
class NestedTypeScopeGuardTest {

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

    private List<Link> inheritanceLinks() {
        List<Artifact> artifacts = artifacts();
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        return new JavaInheritanceLinkExtractor().extract(context);
    }

    private static List<String> edgeIds(List<Link> links, String type) {
        return links.stream().filter(l -> type.equals(l.type())).map(Link::id).sorted().toList();
    }

    // ---- T007 (FR-007a): a nested candidate must never reach a package that merely LOOKS like it ---

    /**
     * A package literally named {@code com.acme.Outer} alongside a class {@code com.acme.Outer} with a
     * member {@code Inner}. Deriving the candidate's package by splitting its qualified name at the
     * last dot yields {@code com.acme.Outer}, which equals the declaring type's <i>real</i> package —
     * so the candidate looks same-package and resolves. Java grants no such reachability.
     *
     * <p>This needs a fixture of its own because the corpus census cannot discharge it: a corpus
     * containing zero package-versus-nested-class collisions would say nothing about the rule.
     */
    @Test
    void nestedCandidateIsNotReachableFromAPackageNamedLikeItsEnclosingType() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/acme/Outer/Writer.java", """
                package com.acme.Outer;
                public class Writer extends Inner {}
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }

    // ---- T008 (FR-006a / TQ-008c): the declaring type's OWN member types are not in header scope ----

    /**
     * A member type's scope is the enclosing class's <b>body</b>; the {@code extends} clause is in the
     * <b>header</b>, outside it. So {@code Foo extends Bar} names the package-level {@code Bar}, not
     * {@code Foo.Bar} — and this feature must not "improve" that into the nested one, which would be
     * its own headline defect with the arguments swapped.
     */
    @Test
    void ownMemberTypeDoesNotShadowPackageLevelHomonymInTheHeader() throws IOException {
        write("src/main/java/com/acme/Bar.java", "package com.acme;\npublic class Bar {}\n");
        write("src/main/java/com/acme/Foo.java", """
                package com.acme;
                public class Foo extends Bar {
                    public static class Bar {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends"))
                .containsExactly("java.class:com.acme.Foo:extends:java.class:com.acme.Bar");
    }

    /** The same rule with nothing else to bind to: a refusal, not a fallback to the own member. */
    @Test
    void ownMemberTypeAloneInTheHeaderIsRefused() throws IOException {
        write("src/main/java/com/acme/Foo.java", """
                package com.acme;
                public class Foo extends Inner {
                    public static class Inner {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }

    // ---- T009 (TQ-008a / FR-007): a non-enclosed writer still binds the package-level homonym -------

    /**
     * The control for the whole feature. The writer is <i>not</i> nested in {@code Outer}, so
     * {@code Outer.Inner} is out of scope for it and the same-package {@code Inner} is the answer —
     * before and after. Without this, nothing catches the fix turning a non-nested writer into a
     * nested bind, or into a spurious ambiguity refusal.
     */
    @Test
    void nonEnclosedWriterBindsThePackageLevelHomonymNotTheNestedOne() throws IOException {
        write("src/main/java/com/acme/Inner.java", "package com.acme;\npublic class Inner {}\n");
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/acme/Writer.java",
                "package com.acme;\npublic class Writer extends Inner {}\n");

        assertThat(edgeIds(inheritanceLinks(), "extends"))
                .containsExactly("java.class:com.acme.Writer:extends:java.class:com.acme.Inner");
    }

    // ---- T010 (FR-008): the import arms, which the ROADMAP row wrongly reported as broken ----------

    /**
     * {@code import com.acme.Outer.*;} is a type-import-on-demand naming a <b>type</b>, and it is what
     * brings that type's members into scope under their simple names. The resolver already looks for
     * exactly this.
     *
     * <p>ROADMAP #204 records this arm as defective — "it looks for {@code pkg.Outer.*}, which nobody
     * writes, instead of {@code pkg.*}". That is a defect report against correct behaviour, and this
     * test is the evidence. If it is ever red, the correction recorded in the spec is itself wrong and
     * the feature must stop rather than "fix" a working arm.
     */
    @Test
    void onDemandImportOfTheEnclosingTypeReachesItsMember() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/other/User.java", """
                package com.other;
                import com.acme.Outer.*;
                public class User extends Inner {}
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends"))
                .containsExactly("java.class:com.other.User:extends:java.class:com.acme.Outer.Inner");
    }

    /** The other half of the same rule: importing the <b>package</b> does not reach a member type. */
    @Test
    void onDemandImportOfThePackageDoesNotReachANestedType() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/other/User.java", """
                package com.other;
                import com.acme.*;
                public class User extends Inner {}
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }

    /** A single-type import of the member itself is unchanged and unambiguous. */
    @Test
    void singleTypeImportOfANestedTypeResolves() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/other/User.java", """
                package com.other;
                import com.acme.Outer.Inner;
                public class User extends Inner {}
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends"))
                .containsExactly("java.class:com.other.User:extends:java.class:com.acme.Outer.Inner");
    }

    // ---- T011 (FR-012 / TQ-008b): a method-local class carries NO enclosing segment ----------------

    /**
     * FR-012's premise, discharged by observation rather than by reading the extractor: the
     * qualified-name walk stops at the first ancestor that is not itself a type declaration, and a
     * local class's parent is a statement. So {@code class Local} inside a method of {@code Outer} is
     * {@code com.acme.Local} — it presents as top-level, and the member-type arm structurally cannot
     * select it.
     */
    @Test
    void methodLocalClassCarriesItsOwnerSegment() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    void m() {
                        class Local {}
                    }
                    public static class Sibling {}
                }
                """);

        // Feature 519: stored under its owner; before 519 this pinned com.acme.Local.
        assertThat(artifacts()).filteredOn(a -> "Local".equals(a.name()))
                .extracting(Artifact::qualifiedName)
                .containsExactly("com.acme.Outer.Local");
    }

    /**
     * TQ-008b's shape proper: a nested writer names the simple name a method-local class carries.
     *
     * <p>Before feature 519 the local class was stored as {@code com.acme.Inner}, presented as a top-level type,
     * and this test recorded that it was reachable through <b>package</b> scope (an edge was minted), calling it
     * "a pre-existing looseness in the extractor's qualified-name scheme". 519 fixes the scheme: the local class
     * is {@code com.acme.Outer.Inner}, a member type of {@code Outer} cannot see it (JLS 6.3: its scope is
     * {@code m()}'s block), and no edge is minted. FR-012's guarantee, that the member-type arm never selects a
     * local class, still holds.
     */
    @Test
    void nestedWriterNamingALocalClassDoesNotBindIt() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    void m() {
                        class Inner {}
                    }
                    public static class Writer extends Inner {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
        List<Artifact> all = artifacts();
        Artifact writer = all.stream().filter(a -> "com.acme.Outer.Writer".equals(a.qualifiedName()))
                .findFirst().orElseThrow();
        Artifact local = all.stream().filter(a -> "com.acme.Outer.Inner".equals(a.qualifiedName()))
                .findFirst().orElseThrow();
        assertThat(JavaTypeScope.enclosingChain(local)).containsExactly("com.acme.Outer");
        assertThat(JavaTypeScope.depth(writer, local)).isEqualTo(JavaTypeScope.UNREACHABLE);
    }

    // ---- T012: an anonymous class is not indexed as a type at all ---------------------------------

    @Test
    void anonymousClassProducesNoTypeArtifact() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    Runnable r = new Runnable() {
                        public void run() {}
                    };
                }
                """);

        assertThat(artifacts())
                .filteredOn(a -> a.kind().startsWith("java.class") || a.kind().startsWith("java.interface"))
                .extracting(Artifact::qualifiedName)
                .containsExactly("com.acme.Outer");
    }

    // ---- T013 (D3.1): the same enclosing NAME in two different files is not an enclosing scope -----

    /**
     * The collision the same-file conjunct exists for, and the one the research probe actually found.
     * A method-local {@code class Local} in one file gives its own member the qualified name
     * {@code com.acme.Local.Deeper} — indistinguishable by name from a member of the real top-level
     * {@code com.acme.Local} in another file.
     *
     * <p>A member type is always declared in its enclosing type's compilation unit, so the two are
     * never in the same scope. Deleting the same-file conjunct must make this test fail.
     */
    @Test
    void sameEnclosingNameInADifferentFileIsNotAnEnclosingScope() throws IOException {
        write("src/main/java/com/acme/Local.java", """
                package com.acme;
                public class Local {
                    public static class Sibling extends Deeper {}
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

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }

    // ---- T013a (FR-010): a tie at the SAME depth still refuses ------------------------------------

    /**
     * Two explicitly imported top-level homonyms are reachable at the same depth. Shadowing resolves
     * different depths; it must never break a tie. This oracle exists in this phase because the fix
     * rewrites the selection loop and nothing else here produces a tie — without it, a "pick one on a
     * tie" rewrite would ship green.
     */
    @Test
    void twoCandidatesReachableAtTheSameDepthStillRefuse() throws IOException {
        write("src/main/java/com/one/Thing.java", "package com.one;\npublic class Thing {}\n");
        write("src/main/java/com/two/Thing.java", "package com.two;\npublic class Thing {}\n");
        write("src/main/java/com/other/User.java", """
                package com.other;
                import com.one.Thing;
                import com.two.Thing;
                public class User extends Thing {}
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends")).isEmpty();
    }

    // ---- T031 (FR-011a): a SUPERTYPE's member types are legal Java that this feature refuses --------

    /**
     * {@code Sub} inherits the member type {@code Shared} from {@code Base}, so Java puts it in scope
     * inside {@code Sub}'s body. Resolving that would mean walking supertypes from inside the resolver
     * that is itself resolving supertypes, so the feature classifies this population (the census counts
     * it) and refuses it. Deleting the restriction must fail this test.
     */
    @Test
    void memberTypeInheritedFromASupertypeStaysUnreachable() throws IOException {
        write("src/main/java/com/acme/Base.java", """
                package com.acme;
                public class Base {
                    public static class Shared {}
                }
                """);
        write("src/main/java/com/acme/Sub.java", """
                package com.acme;
                public class Sub extends Base {
                    public static class Child extends Shared {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends"))
                .containsExactly("java.class:com.acme.Sub:extends:java.class:com.acme.Base");
    }

    /**
     * The same rule with the supertype in the <b>same compilation unit</b>.
     *
     * <p>This variant exists because the two-file version above is <b>not discriminating</b> on its
     * own: the enclosing arm's same-file conjunct rejects a cross-file candidate before any
     * supertype rule could apply, so an implementation that granted supertype-member scope for
     * same-file supertypes would pass it. The sabotage run found exactly that — a mutation that
     * granted supertype scope broke nothing — and this test is what closes the hole. What actually
     * enforces FR-011a is the <b>strict</b> enclosing chain: {@code com.acme.Base} is not an
     * enclosing type of {@code com.acme.Sub.Child}, whatever their inheritance relationship.
     */
    @Test
    void memberTypeInheritedFromASameFileSupertypeAlsoStaysUnreachable() throws IOException {
        write("src/main/java/com/acme/Together.java", """
                package com.acme;
                class Base {
                    static class Shared {}
                }
                class Sub extends Base {
                    static class Child extends Shared {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends"))
                .containsExactly("java.class:com.acme.Sub:extends:java.class:com.acme.Base");
    }

    // ---- T031 (FR-010): a tie at the same ENCLOSING depth also refuses -----------------------------

    /**
     * A nested candidate wins only against candidates that are genuinely unreachable — a homonym nested
     * in an <b>unrelated</b> type does not compete at all.
     *
     * <p><b>Naming note.</b> An earlier version of this test was called
     * {@code twoNestedCandidatesAtTheSameEnclosingDepthRefuse} and was counted as the FR-010 oracle at
     * enclosing depth. It never was one: its fixture has a single reachable candidate, so it asserts a
     * successful bind. A same-depth <i>enclosing</i> tie is in fact **unconstructible through the
     * extractor** — two members of one type cannot share a name in valid Java, and the same-file
     * conjunct rules out a duplicate from another source root — so the tie logic is pinned at the unit
     * level instead, by {@code JavaTypeScopeTest.selectionPrefersTheNearestDepthAndRefusesOnlyOnATieAtThatDepth},
     * which ties two candidates at depth 1 directly. Same-depth refusal at package/import depth is
     * pinned by {@link #twoCandidatesReachableAtTheSameDepthStillRefuse}.
     */
    @Test
    void nestedHomonymInAnUnrelatedTypeDoesNotCompete() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Thing {}
                    public static class Writer extends Thing {}
                }
                """);
        write("src/main/java/com/acme/Twin.java", """
                package com.acme;
                public class Twin {
                    public static class Thing {}
                }
                """);

        assertThat(edgeIds(inheritanceLinks(), "extends"))
                .containsExactly("java.class:com.acme.Outer.Writer:extends:java.class:com.acme.Outer.Thing");
    }

    // ---- T031 (D3.1 miss path): no source location means the enclosing arm is skipped --------------

    /**
     * The same-file conjunct needs a defined behaviour when a location is missing. Skipping the arm can
     * only refuse, never mint — the conservative direction. Stated and tested rather than left to
     * whichever way a null happens to fall.
     */
    @Test
    void missingSourceLocationSkipsTheEnclosingArmRatherThanIgnoringTheGuard() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                    public static class Writer {}
                }
                """);
        List<Artifact> all = artifacts();
        Artifact writer = all.stream().filter(a -> "com.acme.Outer.Writer".equals(a.qualifiedName()))
                .findFirst().orElseThrow();
        Artifact inner = all.stream().filter(a -> "com.acme.Outer.Inner".equals(a.qualifiedName()))
                .findFirst().orElseThrow();
        Artifact unlocated = new Artifact(inner.id(), inner.kind(), inner.module(), inner.name(),
                inner.qualifiedName(), inner.summary(), inner.searchableText(), null, inner.fields(),
                inner.producer(), inner.generationId(), inner.evidence());

        assertThat(JavaTypeScope.depth(writer, inner)).isEqualTo(1);
        assertThat(JavaTypeScope.depth(writer, unlocated)).isEqualTo(JavaTypeScope.UNREACHABLE);
    }
}
