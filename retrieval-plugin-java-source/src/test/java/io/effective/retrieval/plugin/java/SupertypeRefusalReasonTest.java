package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 346, User Story 3 — an engineer looking at a type with no {@code extends} edge must be able
 * to tell WHY without reading source. Before this, the diagnostic split only on "is there any project
 * candidate at all".
 *
 * <p>The addition is a value in the <b>existing</b> detail map, not a new diagnostic code and not a new
 * tool field: one code, with the reason carried as data. The census measured <b>555</b>
 * enclosing-scope refusals across ten corpora, clearing this story's bar.
 */
class SupertypeRefusalReasonTest {

    @TempDir
    Path projectRoot;

    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private List<Diagnostic> extractDiagnostics() {
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        new JavaInheritanceLinkExtractor().extract(context);
        diagnostics.clear();
        diagnostics.addAll(context.diagnostics());
        return diagnostics;
    }

    private Diagnostic unresolved() {
        return extractDiagnostics().stream()
                .filter(d -> "inheritance.supertype-unresolved".equals(d.code()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no unresolved-supertype diagnostic; got "
                        + diagnostics.stream().map(Diagnostic::code).toList()));
    }

    // ---- ambiguity names EVERY competitor ---------------------------------------------------------

    @Test
    void ambiguityNamesEveryTiedCandidate() throws IOException {
        write("src/main/java/com/one/Thing.java", "package com.one;\npublic class Thing {}\n");
        write("src/main/java/com/two/Thing.java", "package com.two;\npublic class Thing {}\n");
        write("src/main/java/com/other/User.java", """
                package com.other;
                import com.one.Thing;
                import com.two.Thing;
                public class User extends Thing {}
                """);

        Diagnostic diagnostic = unresolved();

        assertThat(diagnostic.details()).containsEntry("refusalReason", "ambiguous");
        assertThat(diagnostic.details().get("candidates"))
                .isEqualTo(List.of("java.class:com.one.Thing", "java.class:com.two.Thing"));
    }

    // ---- unreachable scope names the rejected candidate -------------------------------------------

    @Test
    void unreachableScopeNamesTheCandidateThatWasRejected() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/other/User.java",
                "package com.other;\npublic class User extends Inner {}\n");

        Diagnostic diagnostic = unresolved();

        assertThat(diagnostic.details()).containsEntry("refusalReason", "unreachable-scope");
        assertThat(diagnostic.details().get("candidates"))
                .isEqualTo(List.of("java.class:com.acme.Outer.Inner"));
    }

    // ---- absence IS the third reason, and that payload must not change ----------------------------

    /**
     * The no-candidate path is the one that already worked: neither of feature 346's two keys appears,
     * and their absence is what says "no project type carries this name".
     *
     * <p><b>Feature 348 added a third key, and this pin is where that decision is recorded.</b> The
     * 346 requirement was that the *scope* payload must not change — {@code refusalReason} and
     * {@code candidates} stay absent, because absence is the reason. {@code qualificationOutcome} is
     * a different fact from a different pass: it says why no EXTERNAL boundary was minted either, and
     * on this path it says {@code bare-name-undecidable}. Adding it does not resurrect the defect 346
     * fixed, which was a payload that said one thing in prose and another in data — the message is
     * updated in the same commit and asserted below.
     */
    @Test
    void noProjectCandidateEmitsNeitherOf346sKeysAndCarriesOnlyTheQualificationOutcome()
            throws IOException {
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User extends Nowhere {}\n");

        Diagnostic diagnostic = unresolved();

        assertThat(diagnostic.details()).doesNotContainKey("refusalReason");
        assertThat(diagnostic.details()).doesNotContainKey("candidates");
        assertThat(diagnostic.details().keySet())
                .containsExactlyInAnyOrder("type", "unresolvedName", "declaringArtifact",
                        "qualificationOutcome");
        assertThat(diagnostic.details()).containsEntry("qualificationOutcome",
                "bare-name-undecidable");
    }

    // ---- a fourth fact the spec did not anticipate, given its own reason --------------------------

    /**
     * The name RESOLVED and the clause rejected the target's kind — {@code implements} naming a class.
     * That is neither a scope refusal nor "no candidate", and folding it into the absent-key case would
     * make one code carry two facts with nothing in the payload to tell them apart.
     */
    @Test
    void clauseKindMismatchCarriesItsOwnReasonRatherThanSharingTheAbsentKeyCase() throws IOException {
        write("src/main/java/com/acme/NotAnInterface.java",
                "package com.acme;\npublic class NotAnInterface {}\n");
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User implements NotAnInterface {}\n");

        Diagnostic diagnostic = unresolved();

        assertThat(diagnostic.details()).containsEntry("refusalReason", "clause-kind-mismatch");
        assertThat(diagnostic.details().get("candidates"))
                .isEqualTo(List.of("java.class:com.acme.NotAnInterface"));
    }

    // ---- a qualified name is NOT explained by its last segment ------------------------------------

    /**
     * The failure the diff gate caught. {@code java.util.ArrayList} never enters simple-name
     * resolution, so classifying it by whatever project type happens to be called {@code ArrayList}
     * would make the diagnostic state something false and would hand an agent an unrelated artifact id.
     * The reason says only what is known.
     */
    @Test
    void qualifiedNameIsNotClassifiedByAProjectHomonymOfItsLastSegment() throws IOException {
        write("src/main/java/com/acme/ArrayList.java", "package com.acme;\npublic class ArrayList {}\n");
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User extends java.util.ArrayList {}\n");

        Diagnostic diagnostic = unresolved();

        assertThat(diagnostic.details()).containsEntry("refusalReason", "qualified-name-unresolved");
        assertThat(diagnostic.details()).doesNotContainKey("candidates");
    }

    /**
     * A partially-qualified name whose holder resolves but whose member is not indexed. The last
     * segment {@code Missing} has no project homonym here, but the reason must still be about the
     * qualified name rather than falling through to the no-candidate payload.
     */
    @Test
    void partiallyQualifiedMissIsReportedAsAQualifiedNameNotAsNoCandidate() throws IOException {
        write("src/main/java/com/acme/Holder.java", "package com.acme;\npublic class Holder {}\n");
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User extends Holder.Missing {}\n");

        Diagnostic diagnostic = unresolved();

        assertThat(diagnostic.details()).containsEntry("refusalReason", "qualified-name-unresolved");
    }

    /**
     * And the inverse trap: a dotted miss whose last segment DOES have a reachable project homonym must
     * not be reported as a scope refusal naming that homonym.
     */
    @Test
    void dottedMissDoesNotBorrowTheScopeReasonOfAReachableHomonym() throws IOException {
        write("src/main/java/com/acme/Inner.java", "package com.acme;\npublic class Inner {}\n");
        write("src/main/java/com/acme/Holder.java", "package com.acme;\npublic class Holder {}\n");
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User extends Holder.Inner {}\n");

        Diagnostic diagnostic = unresolved();

        assertThat(diagnostic.details()).containsEntry("refusalReason", "qualified-name-unresolved");
        assertThat(diagnostic.details()).doesNotContainKey("candidates");
    }

    /**
     * The message and the payload must agree. The old wording said "no project artifact, no bytecode"
     * on every path — factually false alongside `clause-kind-mismatch`, where the name DID resolve to a
     * project artifact that the payload then names. One diagnostic saying one thing in prose and
     * another in data is the failure mode SC-006 exists to prevent.
     */
    @Test
    void theMessageAgreesWithTheReasonRatherThanAssertingNoProjectArtifact() throws IOException {
        write("src/main/java/com/acme/NotAnInterface.java",
                "package com.acme;\npublic class NotAnInterface {}\n");
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User implements NotAnInterface {}\n");

        Diagnostic diagnostic = unresolved();

        assertThat(diagnostic.message()).contains("clause-kind-mismatch");
        assertThat(diagnostic.message()).doesNotContain("no project artifact");
    }

    /**
     * The no-candidate path keeps its original wording, since there the claim is true — and feature
     * 348 appends the external-qualification outcome to it rather than replacing it, so the message
     * carries both facts the payload now carries. The whole point of this suite is that the two must
     * not disagree.
     */
    @Test
    void theNoCandidatePathKeepsItsOriginalWordingAndGainsTheQualificationOutcome()
            throws IOException {
        write("src/main/java/com/acme/User.java",
                "package com.acme;\npublic class User extends Nowhere {}\n");

        assertThat(unresolved().message()).isEqualTo("com.acme.User extends Nowhere — unresolved "
                + "(no project artifact, no bytecode; external qualification: bare-name-undecidable)");
    }

    // ---- the code itself must not change ----------------------------------------------------------

    /**
     * RC-003: the addition is a value inside an existing map. A new diagnostic <b>code</b> would be a
     * contract change, and a reason assertion alone would pass while one slipped in beside it.
     */
    @Test
    void theDiagnosticCodeIsUnchangedOnEveryRefusalPath() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                }
                """);
        write("src/main/java/com/other/A.java",
                "package com.other;\npublic class A extends Inner {}\n");
        write("src/main/java/com/other/B.java",
                "package com.other;\npublic class B extends Nowhere {}\n");

        assertThat(extractDiagnostics())
                .extracting(Diagnostic::code)
                .containsOnly("inheritance.supertype-unresolved");
    }
}
