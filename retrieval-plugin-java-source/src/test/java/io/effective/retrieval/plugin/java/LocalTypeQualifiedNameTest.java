package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 519 (FR-001–FR-004): a local or anonymous-body type is stored under every named type that lexically
 * encloses it, its members' ids follow, links name the same ids, and scope treats it as visible from its owner's
 * body and from nowhere else in the package.
 */
class LocalTypeQualifiedNameTest {

    private static final Set<String> TYPE_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation");

    @TempDir
    Path projectRoot;

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve("src/main/java").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<Artifact> artifacts() {
        return new JavaSourceArtifactExtractor().extract(projectRoot);
    }

    private Set<String> typeNames() {
        return artifacts().stream().filter(a -> TYPE_KINDS.contains(a.kind())).map(Artifact::qualifiedName)
                .collect(Collectors.toSet());
    }

    private Artifact type(List<Artifact> artifacts, String qualifiedName) {
        return artifacts.stream().filter(a -> TYPE_KINDS.contains(a.kind()))
                .filter(a -> qualifiedName.equals(a.qualifiedName())).findFirst()
                .orElseThrow(() -> new AssertionError("no type " + qualifiedName + " in " + typeNames()));
    }

    private List<Link> links(List<Artifact> artifacts) {
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new ArrayList<>();
        for (LinkExtractor extractor : new JavaSourceRetrievalPlugin().linkExtractors()) {
            links.addAll(extractor.extract(context));
        }
        return links;
    }

    private static List<String> edges(List<Link> links, String type) {
        return links.stream().filter(l -> type.equals(l.type())).map(l -> l.sourceId() + " -> " + l.targetId())
                .sorted().toList();
    }

    // ---- FR-006: an index built before 519 is rebuilt, not mixed ----------------------------------------

    /**
     * A java-source version change is what forces a full rebuild of an older index
     * ({@code IndexingCoordinator.pluginVersionsChanged}). 519 changed stored ids, so the version must have moved
     * past the last one that wrote the old spelling.
     */
    @Test
    void thePluginVersionMovedPastTheLastOneThatStoredThePre519Spelling() {
        assertThat(new JavaSourceRetrievalPlugin().descriptor().version())
                .isNotIn("0.1.0", "0.1.1", "0.1.2", "0.1.3", "0.1.4", "0.1.5", "0.1.6", "0.1.7");
    }

    // ---- FR-001: the spelling -----------------------------------------------------------------------

    @Test
    void everyBodyKindSpellsTheTypeUnderItsNamedEnclosingTypes() throws IOException {
        write("com/acme/ledger/Journal.java", """
                package com.acme.ledger;
                public class Journal {
                    static { class InStaticInit {} }
                    { class InInstanceInit {} }
                    Runnable field = () -> { class InLambda {} };
                    Journal() { class InConstructor {} }
                    void post() {
                        class Draft { class Deeper {} }
                        record Entry(long amount) {}
                        interface Rule {}
                        new Object() { class InAnonymous {} };
                        switch (1) { default -> { class InSwitch {} } }
                    }
                    enum Kind { A { class InConstantBody {} } }
                    static class Member {
                        void m() { class InMember {} }
                    }
                }
                """);

        assertThat(typeNames()).containsExactlyInAnyOrder(
                "com.acme.ledger.Journal",
                "com.acme.ledger.Journal.InStaticInit",
                "com.acme.ledger.Journal.InInstanceInit",
                "com.acme.ledger.Journal.InLambda",
                "com.acme.ledger.Journal.InConstructor",
                "com.acme.ledger.Journal.Draft",
                "com.acme.ledger.Journal.Draft.Deeper",
                "com.acme.ledger.Journal.Entry",
                "com.acme.ledger.Journal.Rule",
                "com.acme.ledger.Journal.InAnonymous",
                "com.acme.ledger.Journal.InSwitch",
                "com.acme.ledger.Journal.Kind",
                "com.acme.ledger.Journal.Kind.InConstantBody",
                "com.acme.ledger.Journal.Member",
                "com.acme.ledger.Journal.Member.InMember");
    }

    @Test
    void aLocalTypeInsideALocalTypesMethodNamesBothOwners() throws IOException {
        write("com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    void m() {
                        class L1 {
                            void n() { class L2 {} }
                        }
                    }
                }
                """);

        assertThat(typeNames()).contains("com.acme.Outer.L1", "com.acme.Outer.L1.L2");
    }

    @Test
    void theDefaultPackageHasNoPrefix() throws IOException {
        write("Root.java", "public class Root { void m() { class Local {} } }\n");

        assertThat(typeNames()).containsExactlyInAnyOrder("Root", "Root.Local");
    }

    @Test
    void topLevelAndMemberTypesKeepTheirSpelling() throws IOException {
        write("com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner { public interface Deep {} }
                }
                """);

        assertThat(typeNames()).containsExactlyInAnyOrder("com.acme.Outer", "com.acme.Outer.Inner",
                "com.acme.Outer.Inner.Deep");
    }

    // ---- FR-003: member ids follow; the local flag is kept --------------------------------------------

    @Test
    void membersOfALocalTypeAreKeyedUnderItsNewName() throws IOException {
        write("com/acme/ledger/Journal.java", """
                package com.acme.ledger;
                public class Journal {
                    long post() {
                        class Draft {
                            long amount;
                            Draft(long amount) { this.amount = amount; }
                            long total() { return amount; }
                        }
                        return new Draft(1L).total();
                    }
                }
                """);

        List<Artifact> artifacts = artifacts();
        assertThat(artifacts).extracting(Artifact::id).contains(
                "java.class:com.acme.ledger.Journal.Draft",
                "java.field:com.acme.ledger.Journal.Draft#amount",
                "java.constructor:com.acme.ledger.Journal.Draft#<init>(long)",
                "java.method:com.acme.ledger.Journal.Draft#total()");
        assertThat(artifacts).extracting(Artifact::id).noneMatch(id -> id.contains("com.acme.ledger.Draft"));
        assertThat(type(artifacts, "com.acme.ledger.Journal.Draft").fields())
                .containsEntry(JavaArtifactFields.LOCAL_TYPE, true)
                .containsKey(JavaArtifactFields.LOCAL_RANGE);
        assertThat(type(artifacts, "com.acme.ledger.Journal").fields())
                .doesNotContainKey(JavaArtifactFields.LOCAL_TYPE);
    }

    // ---- FR-002: links name the same ids --------------------------------------------------------------

    @Test
    void callsIntoAndOutOfALocalTypeNameItsStoredIds() throws IOException {
        write("com/acme/ledger/Journal.java", """
                package com.acme.ledger;
                public class Journal {
                    long base() { return 0L; }
                    long post() {
                        class Draft {
                            long total() {
                                Journal journal = new Journal();
                                return journal.base();
                            }
                        }
                        Draft draft = new Draft();
                        return draft.total();
                    }
                }
                """);

        List<Artifact> artifacts = artifacts();
        Set<String> ids = artifacts.stream().map(Artifact::id).collect(Collectors.toSet());
        List<String> calls = edges(links(artifacts), "calls");

        assertThat(calls).contains(
                "java.method:com.acme.ledger.Journal#post() -> java.method:com.acme.ledger.Journal.Draft#total()",
                "java.method:com.acme.ledger.Journal.Draft#total() -> java.method:com.acme.ledger.Journal#base()");
        // US3-1: the constructor call. Draft declares no constructor, so the call links to the class itself.
        assertThat(calls).contains(
                "java.method:com.acme.ledger.Journal#post() -> java.class:com.acme.ledger.Journal.Draft");
        assertThat(links(artifacts)).allSatisfy(link -> {
            if (link.sourceId().startsWith("java.") && link.sourceId().contains("Draft")) {
                assertThat(ids).contains(link.sourceId());
            }
            if (link.targetId().startsWith("java.") && link.targetId().contains("Draft")) {
                assertThat(ids).contains(link.targetId());
            }
        });
    }

    // ---- FR-004: scope ---------------------------------------------------------------------------------

    @Test
    void aLocalTypeIsNotInScopeInItsOwnersHeaderNorFromThePackage() throws IOException {
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() { class Helper {} }
                }
                """);
        write("com/acme/Audit.java", "package com.acme;\npublic class Audit {}\n");

        List<Artifact> artifacts = artifacts();
        Artifact helper = type(artifacts, "com.acme.Journal.Helper");
        assertThat(JavaTypeScope.depth(type(artifacts, "com.acme.Journal"), helper))
                .isEqualTo(JavaTypeScope.UNREACHABLE);
        assertThat(JavaTypeScope.depth(type(artifacts, "com.acme.Audit"), helper))
                .isEqualTo(JavaTypeScope.UNREACHABLE);
    }

    @Test
    void anImportOfTheOwnerDoesNotReachItsLocalType() throws IOException {
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() { class Helper {} }
                }
                """);
        write("com/other/Audit.java", """
                package com.other;
                import com.acme.Journal.*;
                import com.acme.Journal.Helper;
                public class Audit {}
                """);

        List<Artifact> artifacts = artifacts();
        assertThat(JavaTypeScope.depth(type(artifacts, "com.other.Audit"), type(artifacts, "com.acme.Journal.Helper")))
                .isEqualTo(JavaTypeScope.UNREACHABLE);
    }

    @Test
    void aTypeNestedInALocalTypeKeepsTheEnclosingArm() throws IOException {
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() {
                        class Local {
                            class Deeper {}
                            class Sibling {}
                        }
                    }
                }
                """);

        List<Artifact> artifacts = artifacts();
        Artifact deeper = type(artifacts, "com.acme.Journal.Local.Deeper");
        assertThat(JavaTypeScope.enclosingChain(deeper)).containsExactly("com.acme.Journal.Local", "com.acme.Journal");
        assertThat(JavaTypeScope.depth(type(artifacts, "com.acme.Journal.Local.Sibling"), deeper)).isEqualTo(1);
        assertThat(JavaTypeScope.depth(type(artifacts, "com.acme.Journal"), deeper))
                .isEqualTo(JavaTypeScope.UNREACHABLE);
    }

    @Test
    void aSupertypeNamedLikeALocalTypeBindsTheTopLevelTypeAndBothSurvive() throws IOException {
        write("com/acme/Helper.java", "package com.acme;\npublic class Helper {}\n");
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() { class Helper {} }
                }
                """);
        write("com/acme/Audit.java", "package com.acme;\npublic class Audit extends Helper {}\n");

        List<Artifact> artifacts = artifacts();
        assertThat(artifacts).extracting(Artifact::id)
                .contains("java.class:com.acme.Helper", "java.class:com.acme.Journal.Helper")
                .doesNotHaveDuplicates();
        assertThat(edges(links(artifacts), "extends"))
                .contains("java.class:com.acme.Audit -> java.class:com.acme.Helper")
                .noneMatch(edge -> edge.endsWith("java.class:com.acme.Journal.Helper"));
    }

    @Test
    void aSupertypeNamedOnlyByALocalTypeElsewhereDoesNotBindIt() throws IOException {
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() { class Helper {} }
                }
                """);
        write("com/acme/Audit.java", "package com.acme;\npublic class Audit extends Helper {}\n");
        write("com/acme/Base.java", "package com.acme;\npublic class Base {}\n");
        write("com/acme/Kept.java", "package com.acme;\npublic class Kept extends Base {}\n");

        assertThat(edges(links(artifacts()), "extends"))
                .containsExactly("java.class:com.acme.Kept -> java.class:com.acme.Base");
    }

    @Test
    void aLocalSupertypeDeclaredEarlierInTheSameBlockStillBinds() throws IOException {
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() {
                        class Base {}
                        class Derived extends Base {}
                    }
                }
                """);

        assertThat(edges(links(artifacts()), "extends"))
                .contains("java.class:com.acme.Journal.Derived -> java.class:com.acme.Journal.Base");
    }
    // ---- spec-gate findings: the owner's members, qualified spellings, and a member homonym ------------------

    /** A member type of the owner is outside the local type's block (JLS 6.3), so it does not bind it. */
    @Test
    void aMemberTypeOfTheOwnerDoesNotBindALocalTypeItNames() throws IOException {
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() { class Helper {} }
                    class Inner extends Helper {}
                }
                """);

        List<Artifact> artifacts = artifacts();
        assertThat(edges(links(artifacts), "extends")).isEmpty();
        assertThat(JavaTypeScope.depth(type(artifacts, "com.acme.Journal.Inner"),
                type(artifacts, "com.acme.Journal.Helper"))).isEqualTo(JavaTypeScope.UNREACHABLE);
    }

    /** The stored spelling is not a Java name for the local type, so writing it in another file binds nothing. */
    @Test
    void aQualifiedSpellingOfALocalTypeInAnotherFileDoesNotBindIt() throws IOException {
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() { class Helper { void util() {} } }
                }
                """);
        write("com/acme/Audit.java", "package com.acme;\npublic class Audit extends Journal.Helper {}\n");
        write("com/other/Report.java", """
                package com.other;
                import com.acme.Journal;
                public class Report extends com.acme.Journal.Helper {}
                """);
        write("com/acme/Member.java", """
                package com.acme;
                public class Member {
                    public static class Kept { public void util() {} }
                }
                """);
        write("com/acme/Caller.java", """
                package com.acme;
                public class Caller extends Member.Kept {
                    void viaLocal(Journal.Helper helper) { helper.util(); }
                    void viaMember(Member.Kept kept) { kept.util(); }
                }
                """);

        List<Link> links = links(artifacts());
        assertThat(edges(links, "extends"))
                .containsExactly("java.class:com.acme.Caller -> java.class:com.acme.Member.Kept");
        assertThat(edges(links, "calls")).filteredOn(edge -> edge.endsWith("#util()")).containsExactly(
                "java.method:com.acme.Caller#viaMember(Member.Kept) -> java.method:com.acme.Member.Kept#util()");
    }

    /**
     * A member {@code Outer.Inner} and a local {@code Inner} in one of Outer's methods now share an id. The extractor
     * emits every type outside a body first, so the member is the occurrence the indexing coordinator keeps, even
     * when the local type comes first in the file.
     */
    @Test
    void aMemberAndALocalTypeOfTheSameNameEmitTheMemberFirst() throws IOException {
        write("com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    void m() {
                        class Inner { void local() {} }
                    }
                    class Inner { void member() {} }
                }
                """);

        List<Artifact> sameId = artifacts().stream().filter(a -> "java.class:com.acme.Outer.Inner".equals(a.id()))
                .toList();
        assertThat(sameId).hasSize(2);
        assertThat(sameId.get(0).fields()).doesNotContainKey(JavaArtifactFields.LOCAL_TYPE);
        assertThat(sameId.get(1).fields()).containsEntry(JavaArtifactFields.LOCAL_TYPE, true);
        List<String> methods = artifacts().stream().filter(a -> "java.method".equals(a.kind())).map(Artifact::id)
                .toList();
        assertThat(methods.indexOf("java.method:com.acme.Outer.Inner#member()"))
                .isLessThan(methods.indexOf("java.method:com.acme.Outer.Inner#local()"));
    }
    /**
     * The call resolver probes {@code Enclosing.Name} for member types (tier 1). A local type is stored under its
     * owner, so the probe finds it; it counts only from the owner's own body. A member type of the owner and a
     * subclass (a local type is not inherited) bind the top-level homonym. A written qualified spelling of a local
     * type is not covered: it does not compile, and this resolver re-resolves its own qualified answers.
     */
    @Test
    void callsFromOutsideTheOwnersBodyBindTheTopLevelHomonymNotTheLocalType() throws IOException {
        write("com/acme/Helper.java", """
                package com.acme;
                public class Helper {
                    public void util() {}
                }
                """);
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() {
                        class Helper { void util() {} }
                        Helper mine = new Helper();
                        mine.util();
                    }
                    class Inner {
                        void run() {
                            Helper helper = new Helper();
                            helper.util();
                        }
                    }
                }
                """);
        write("com/acme/Sub.java", """
                package com.acme;
                public class Sub extends Journal {
                    void run() {
                        Helper helper = new Helper();
                        helper.util();
                    }
                }
                """);
        List<String> calls = edges(links(artifacts()), "calls");
        assertThat(calls).contains(
                "java.method:com.acme.Journal#post() -> java.method:com.acme.Journal.Helper#util()",
                "java.method:com.acme.Journal.Inner#run() -> java.method:com.acme.Helper#util()",
                "java.method:com.acme.Sub#run() -> java.method:com.acme.Helper#util()");
        assertThat(calls).filteredOn(edge -> edge.endsWith("java.method:com.acme.Journal.Helper#util()"))
                .containsExactly("java.method:com.acme.Journal#post() -> java.method:com.acme.Journal.Helper#util()");
    }
    // ---- plan-gate findings: every link kind (US3) and a positive Local.Deeper ------------------------------

    /**
     * US3: extends, overrides and declares out of a local type name its stored ids. references_type keeps sourcing a
     * local type's sites at its owner, and the owner gets no link to its own local type (D3: nested, like a member).
     */
    @Test
    void everyLinkKindOutOfALocalTypeNamesItsStoredIds() throws IOException {
        write("com/acme/ledger/Base.java", """
                package com.acme.ledger;
                public abstract class Base {
                    public abstract long run();
                }
                """);
        write("com/acme/ledger/Audit.java", "package com.acme.ledger;\npublic class Audit {}\n");
        write("com/acme/ledger/Journal.java", """
                package com.acme.ledger;
                public class Journal {
                    long post() {
                        class Draft extends Base {
                            Audit audit = new Audit();
                            @Override
                            public long run() { return 1L; }
                        }
                        Draft draft = new Draft();
                        return draft.run();
                    }
                }
                """);

        List<Link> links = links(artifacts());
        String draft = "java.class:com.acme.ledger.Journal.Draft";
        assertThat(edges(links, "extends")).contains(draft + " -> java.class:com.acme.ledger.Base");
        assertThat(edges(links, "overrides")).contains(
                "java.method:com.acme.ledger.Journal.Draft#run() -> java.method:com.acme.ledger.Base#run()");
        assertThat(edges(links, "declares"))
                .anyMatch(edge -> edge.contains(draft + " ") || edge.endsWith(draft))
                .anyMatch(edge -> edge.contains("java.method:com.acme.ledger.Journal.Draft#run()"));
        // references_type sources a site at the innermost named, non-local type (feature 492), so Draft's field
        // counts for Journal, as before 519.
        assertThat(edges(links, "references_type"))
                .contains("java.class:com.acme.ledger.Journal -> java.class:com.acme.ledger.Audit")
                .noneMatch(edge -> edge.endsWith(" -> " + draft));
        assertThat(links).noneMatch(link -> link.sourceId().contains("com.acme.ledger.Draft")
                || link.targetId().contains("com.acme.ledger.Draft"));
    }

    /** Local.Deeper reaches a type nested in a local type through the local type's simple name, in its block. */
    @Test
    void aTypeNestedInALocalTypeIsNamedThroughTheLocalTypeInItsBlock() throws IOException {
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() {
                        class Local {
                            class Deeper { void g() {} }
                            void m() { class Hidden { void f() {} } }
                        }
                        class User extends Local.Deeper {}
                        class Peeker extends Local.Hidden {}
                        class Caller {
                            void useDeeper(Local.Deeper deeper) { deeper.g(); }
                            void useHidden(Local.Hidden hidden) { hidden.f(); }
                        }
                    }
                }
                """);

        // Local.Hidden is not a Java name: Hidden is declared in a body of Local, not a member of it. Both the
        // header (JavaTypeScope) and the call resolver's partially qualified lookup refuse it.
        List<Link> links = links(artifacts());
        assertThat(edges(links, "extends"))
                .containsExactly("java.class:com.acme.Journal.User -> java.class:com.acme.Journal.Local.Deeper");
        assertThat(edges(links, "calls")).filteredOn(edge -> edge.endsWith("#g()") || edge.endsWith("#f()"))
                .containsExactly("java.method:com.acme.Journal.Caller#useDeeper(Local.Deeper)"
                        + " -> java.method:com.acme.Journal.Local.Deeper#g()");
    }

    // ---- final-review findings: package of a local type, own members in its header, and enclosing locality -------

    /**
     * A local type's package is its recorded package, not its name cut at the last dot ({@code com.acme.Service}),
     * so a package-private field it inherits still types the receiver, by simple name and through {@code this}.
     */
    @Test
    void aLocalTypeInheritsAPackagePrivateFieldOfItsSupertype() throws IOException {
        write("com/acme/Repo.java", """
                package com.acme;
                public class Repo {
                    public void save() {}
                    public void flush() {}
                }
                """);
        write("com/acme/Base.java", "package com.acme;\npublic class Base { Repo repo; }\n");
        write("com/acme/Service.java", """
                package com.acme;
                public class Service {
                    void run() {
                        class Job extends Base {
                            void go() { repo.save(); }
                            void stop() { this.repo.flush(); }
                        }
                    }
                }
                """);

        assertThat(edges(links(artifacts()), "calls")).contains(
                "java.method:com.acme.Service.Job#go() -> java.method:com.acme.Repo#save()",
                "java.method:com.acme.Service.Job#stop() -> java.method:com.acme.Repo#flush()");
    }

    /**
     * A member of a local type is a member, not a type declared in a body: out of scope in its own type's header
     * (346), so the header binds the top-level homonym, and in scope from a sibling member through the enclosing arm.
     */
    @Test
    void aLocalTypesOwnMemberIsNotInScopeInItsHeader() throws IOException {
        write("com/acme/Base.java", "package com.acme;\npublic class Base {}\n");
        write("com/acme/Service.java", """
                package com.acme;
                public class Service {
                    void run() {
                        class Local extends Base {
                            class Base {}
                            class Sibling extends Base {}
                        }
                    }
                }
                """);

        List<Artifact> artifacts = artifacts();
        assertThat(edges(links(artifacts), "extends")).containsExactly(
                "java.class:com.acme.Service.Local -> java.class:com.acme.Base",
                "java.class:com.acme.Service.Local.Sibling -> java.class:com.acme.Service.Local.Base");
        Artifact member = type(artifacts, "com.acme.Service.Local.Base");
        assertThat(JavaTypeScope.declaredInBody(member)).isFalse();
        assertThat(JavaTypeScope.declaredInBody(type(artifacts, "com.acme.Service.Local"))).isTrue();
        assertThat(JavaTypeScope.depth(type(artifacts, "com.acme.Service.Local"), member))
                .isEqualTo(JavaTypeScope.UNREACHABLE);
    }

    /**
     * A local type of a member type's method is not inside the outer class's bodies: every type between it and the
     * outer class must itself be declared in a body. So Outer's local {@code Helper} stays out of its scope, for both
     * the supertype and the call, and so does a local type of a local type's method from that local type's member.
     */
    @Test
    void aLocalTypeInsideAMemberTypeDoesNotSeeTheOuterClassesLocalTypes() throws IOException {
        write("com/acme/Helper.java", """
                package com.acme;
                public class Helper {
                    public void util() {}
                }
                """);
        write("com/acme/Journal.java", """
                package com.acme;
                public class Journal {
                    void post() {
                        class Helper { void util() {} }
                    }
                    class Inner {
                        void run() {
                            class Worker extends Helper {
                                void go() {
                                    Helper helper = new Helper();
                                    helper.util();
                                }
                            }
                        }
                    }
                }
                """);
        write("com/acme/Desk.java", """
                package com.acme;
                public class Desk {
                    void audit() {
                        class Local {
                            void m() { class Helper {} }
                            class Member extends Helper {}
                        }
                    }
                }
                """);

        List<Link> links = links(artifacts());
        assertThat(edges(links, "extends")).containsExactlyInAnyOrder(
                "java.class:com.acme.Journal.Inner.Worker -> java.class:com.acme.Helper",
                "java.class:com.acme.Desk.Local.Member -> java.class:com.acme.Helper");
        assertThat(edges(links, "calls")).contains(
                "java.method:com.acme.Journal.Inner.Worker#go() -> java.method:com.acme.Helper#util()");
        assertThat(edges(links, "calls")).noneMatch(edge -> edge.endsWith("com.acme.Journal.Helper#util()"));
    }

    /**
     * Known limit (use-site scope, a successor): the resolver works at type granularity, so every method of the owner
     * sees its local type, and a sibling method naming an imported homonym binds the local type. Java binds the
     * import there. Pinned so that a use-site fix flips it deliberately.
     */
    @Test
    void limitASiblingMethodOfTheOwnerSeesItsLocalTypeOverAnImportedHomonym() throws IOException {
        write("com/other/Helper.java", """
                package com.other;
                public class Helper {
                    public void util() {}
                }
                """);
        write("com/acme/Journal.java", """
                package com.acme;
                import com.other.Helper;
                public class Journal {
                    void post() { class Helper { void util() {} } }
                    void audit() {
                        Helper helper = new Helper();
                        helper.util();
                    }
                }
                """);

        assertThat(edges(links(artifacts()), "calls")).filteredOn(edge -> edge.endsWith("#util()")).containsExactly(
                "java.method:com.acme.Journal#audit() -> java.method:com.acme.Journal.Helper#util()");
    }

    /**
     * Second final review (A): JavaTypeScope resolves headers only, and an owner's header lies outside every block of
     * its body (JLS 6.3). So the owner binds an imported or same-package homonym, and so does a local type whose own
     * method declares a type of the name its header uses.
     */
    @Test
    void anOwnersHeaderBindsAHomonymNotATypeDeclaredInItsOwnBody() throws IOException {
        write("com/other/Base.java", "package com.other;\npublic class Base {}\n");
        write("com/acme/Service.java", """
                package com.acme;
                import com.other.Base;
                public class Service extends Base {
                    void run() { class Base {} }
                }
                """);
        write("com/acme/Shelf.java", "package com.acme;\npublic class Shelf {}\n");
        write("com/acme/Store.java", """
                package com.acme;
                public class Store extends Shelf {
                    void run() { class Shelf {} }
                }
                """);
        write("com/acme/Note.java", "package com.acme;\npublic class Note {}\n");
        write("com/acme/Desk.java", """
                package com.acme;
                public class Desk {
                    void m() {
                        class Local extends Note {
                            void n() { class Note {} }
                        }
                    }
                }
                """);

        assertThat(edges(links(artifacts()), "extends")).containsExactlyInAnyOrder(
                "java.class:com.acme.Service -> java.class:com.other.Base",
                "java.class:com.acme.Store -> java.class:com.acme.Shelf",
                "java.class:com.acme.Desk.Local -> java.class:com.acme.Note");
    }

    /**
     * Second final review (B): a member of a local supertype is a member, so it is inherited (JLS 8.5) and shadows
     * the package's homonym. Only a type declared in a body is left out of the inherited-member walk.
     */
    @Test
    void aMemberOfALocalSupertypeIsInherited() throws IOException {
        write("com/acme/Node.java", """
                package com.acme;
                public class Node {
                    public void go() {}
                }
                """);
        write("com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    void m() {
                        class Base {
                            class Node { void go() {} }
                        }
                        class Derived extends Base {
                            void run(Node node) { node.go(); }
                        }
                    }
                }
                """);

        assertThat(edges(links(artifacts()), "calls")).filteredOn(edge -> edge.endsWith("#go()")).containsExactly(
                "java.method:com.acme.Outer.Derived#run(Node) -> java.method:com.acme.Outer.Base.Node#go()");
    }
}
