package io.effective.retrieval.size;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Fixture tests for {@link LicencePostureRule} — feature 360 (ROADMAP #226).
 *
 * <p>These hold the cases the real tree does not contain. {@link LicencePostureGuardTest} can only
 * assert what happens to be true of this repository right now; every mutation below would have to
 * live in the sabotage log otherwise, and a case that lives only in a log disappears the day someone
 * stops reading it.
 */
class LicencePostureRuleTest {

    private static final String ROOT_POM = """
            <project>
              <artifactId>effective-retrieval-parent</artifactId>
              <licenses>
                <license>
                  <name>Apache License, Version 2.0</name>
                  <url>https://www.apache.org/licenses/LICENSE-2.0.txt</url>
                  <distribution>repo</distribution>
                </license>
              </licenses>
              <properties><javaparser.version>3.28.2</javaparser.version></properties>
              <modules><module>retrieval-core-api</module><module>samples/sample-app</module></modules>
            </project>
            """;

    private static final String CHILD_POM = """
            <project>
              <parent><artifactId>effective-retrieval-parent</artifactId></parent>
              <artifactId>retrieval-core-api</artifactId>
            </project>
            """;

    // ---------------------------------------------------------------- comment stripping

    @Test
    @DisplayName("comment stripping bites in BOTH directions — the 323 defect, controlled")
    void commentStrippingIsProvenNotAssumed() {
        // Direction 1, false PASS: a commented-out declaration must not satisfy an assertion about
        // the live configuration. Maven ignores comments; a raw-text grep does not.
        String commentedOut = "<project><!-- <licenses><license><name>Apache License, Version 2.0"
                + "</name></license></licenses> --></project>";
        assertThat(LicencePostureRule.declaresLicencesElement(commentedOut))
                .as("a commented-out <licenses> block declares nothing, and must not read as a "
                        + "declaration — this is the shape feature 323 shipped")
                .isFalse();
        assertThat(LicencePostureRule.licences(commentedOut)).isEmpty();

        // Direction 2, false FAILURE: prose describing the element must not count as the element.
        // The carrier POMs carry comments explaining exactly this ban.
        String documentedBan = "<project><!-- no <licenses> here; the root declares it --></project>";
        assertThat(LicencePostureRule.declaresLicencesElement(documentedBan))
                .as("the comment documenting the rule must not trip the rule")
                .isFalse();

        // And the live element still survives stripping, so neither check is vacuous.
        assertThat(LicencePostureRule.declaresLicencesElement(ROOT_POM)).isTrue();
    }

    // ---------------------------------------------------------------- L2 / L3b

    @Test
    @DisplayName("an EMPTY <licenses/> is a declaration — the child-count check that stays green (L3b)")
    void emptyLicencesElementIsDetected() {
        // This is the case the plan gate found. An empty <licenses/> in a child OVERRIDES the
        // inherited value and wipes the grant for that module. A check written as "zero <license>
        // children" reports zero here and passes, which is precisely wrong.
        String wiped = """
                <project>
                  <parent><artifactId>effective-retrieval-parent</artifactId></parent>
                  <licenses/>
                </project>
                """;

        assertThat(LicencePostureRule.licences(wiped))
                .as("there are indeed zero <license> CHILDREN — which is why a child-count check "
                        + "is the wrong instrument")
                .isEmpty();
        assertThat(LicencePostureRule.declaresLicencesElement(wiped))
                .as("but the ELEMENT is present, and its presence is what overrides inheritance")
                .isTrue();
    }

    @Test
    @DisplayName("root declares, child does not — one tree-wide substring scan cannot express both")
    void rootDeclaresAndChildDoesNot() {
        // L2 REQUIRES the root to carry <licenses>; L3b REQUIRES the 42 children not to. A single
        // tree-wide "no <licenses" scan would contradict L2 on its first read. This fixture is the
        // pair, so the two legs cannot be collapsed into one.
        assertThat(LicencePostureRule.declaresLicencesElement(ROOT_POM)).isTrue();
        assertThat(LicencePostureRule.declaresLicencesElement(CHILD_POM)).isFalse();

        List<LicencePostureRule.Licence> declared = LicencePostureRule.licences(ROOT_POM);
        assertThat(declared).hasSize(1);
        assertThat(declared.get(0))
                .isEqualTo(new LicencePostureRule.Licence(
                        LicencePostureRule.APACHE_NAME, LicencePostureRule.APACHE_URL, "repo"));
    }

    @Test
    @DisplayName("a second <license> entry is visible — an ambiguous grant is not a green build")
    void twoLicenceEntriesAreVisible() {
        String dual = ROOT_POM.replace("</licenses>",
                "<license><name>MIT</name><url>u</url><distribution>repo</distribution></license></licenses>");
        assertThat(LicencePostureRule.licences(dual))
                .as("two entries means the grant is ambiguous, which L2 must reject rather than "
                        + "silently read the first one")
                .hasSize(2);
    }

    // ---------------------------------------------------------------- parent / property / modules

    @Test
    @DisplayName("an ATTRIBUTED empty <licenses/> is detected — combine.self=\"override\" (L3b)")
    void attributedEmptyLicencesElementIsDetected() {
        // The diff gate found that <licenses\s*/?> misses this. It is not an exotic case: it is
        // Maven's own merge-control attribute, and it is the most idiomatic way to write exactly the
        // defect L3b exists to catch. Invisible to the first regex, to a <license> child count, and
        // to a reader skimming the POM.
        String overridden = """
                <project>
                  <parent><artifactId>effective-retrieval-parent</artifactId></parent>
                  <licenses combine.self="override"/>
                </project>
                """;
        assertThat(LicencePostureRule.licences(overridden)).isEmpty();
        assertThat(LicencePostureRule.declaresLicencesElement(overridden))
                .as("an attributed empty element wipes the inherited grant exactly as a bare one "
                        + "does, and must be caught the same way")
                .isTrue();

        // The open-tag-with-attributes form too, so the fix is not narrowly about self-closing.
        assertThat(LicencePostureRule.declaresLicencesElement(
                        "<project><licenses combine.children=\"append\"></licenses></project>"))
                .isTrue();
    }

    @Test
    @DisplayName("L3a: the FULL parent coordinate, because artifactId alone is not inheritance")
    void parentCoordinateIsCompleteNotJustArtifactId() {
        // A child naming the right artifactId under a wrong groupId or version resolves a DIFFERENT
        // parent, or none, and publishes no grant — while an artifactId-only comparison stays
        // green. Found by the diff gate.
        String full = """
                <project>
                  <parent>
                    <groupId>io.effective.retrieval</groupId>
                    <artifactId>effective-retrieval-parent</artifactId>
                    <version>0.1.0-SNAPSHOT</version>
                  </parent>
                </project>
                """;
        assertThat(LicencePostureRule.parentCoordinate(full))
                .contains("io.effective.retrieval:effective-retrieval-parent:0.1.0-SNAPSHOT");

        String wrongGroup = full.replace("io.effective.retrieval</groupId>", "com.example</groupId>");
        assertThat(LicencePostureRule.parentArtifactId(wrongGroup))
                .as("the artifactId is UNCHANGED, which is why the old check passed")
                .contains("effective-retrieval-parent");
        assertThat(LicencePostureRule.parentCoordinate(wrongGroup))
                .as("the coordinate is not, which is why the new one catches it")
                .contains("com.example:effective-retrieval-parent:0.1.0-SNAPSHOT");

        String partial = "<project><parent><artifactId>effective-retrieval-parent</artifactId>"
                + "</parent></project>";
        assertThat(LicencePostureRule.parentCoordinate(partial))
                .as("a partial <parent> block renders its gaps as <none> rather than silently "
                        + "matching")
                .contains("<none>:effective-retrieval-parent:<none>");
        assertThat(LicencePostureRule.parentCoordinate("<project/>")).isEmpty();
    }

    @Test
    @DisplayName("M5's table extraction takes the whole table, not a containment match")
    void tableExtractionIsWholeTable() {
        String marker = "<!-- generated -->";
        String doc = "intro\n\n" + marker + "\n| a | b |\n|---|---|\n| 1 | 2 |\n\ntrailing prose\n";
        assertThat(LicencePostureRule.tableAfter(doc, marker))
                .contains("| a | b |\n|---|---|\n| 1 | 2 |\n");

        // An extra row appended after the generated block is the drift a containment check misses.
        String appended = doc.replace("| 1 | 2 |\n", "| 1 | 2 |\n| 3 | 4 |\n");
        assertThat(LicencePostureRule.tableAfter(appended, marker))
                .contains("| a | b |\n|---|---|\n| 1 | 2 |\n| 3 | 4 |\n");

        assertThat(LicencePostureRule.tableAfter(doc, "<!-- absent -->")).isEmpty();
    }

    @Test
    @DisplayName("L6c: a document naming a version the POM does not resolve is detected (SC-015)")
    void versionMismatchIsDetectedOnFixtures() {
        // The fourth SC-015 mutation, which previously existed only against the live tree.
        String pom = ROOT_POM;
        String resolved = LicencePostureRule.property(pom, "javaparser.version").orElseThrow();
        assertThat(resolved).isEqualTo("3.28.2");

        String doc = "ER elects the Apache-2.0 arm at version **3.28.2**.";
        assertThat(LicencePostureRule.missingPhrases(doc, List.of("version **" + resolved + "**")))
                .isEmpty();

        String stale = "ER elects the Apache-2.0 arm at version **3.28.1**.";
        assertThat(LicencePostureRule.missingPhrases(stale, List.of("version **" + resolved + "**")))
                .as("an election describing a version nobody resolves is an election of nothing")
                .containsExactly("version **3.28.2**");
    }

    @Test
    @DisplayName("parent, property and module extraction (L3a, L6c, L4's denominator)")
    void structuralExtraction() {
        assertThat(LicencePostureRule.parentArtifactId(CHILD_POM))
                .contains("effective-retrieval-parent");
        assertThat(LicencePostureRule.parentArtifactId(ROOT_POM))
                .as("the aggregator has no <parent>, and that is how L3a distinguishes it")
                .isEmpty();
        assertThat(LicencePostureRule.property(ROOT_POM, "javaparser.version")).contains("3.28.2");
        assertThat(LicencePostureRule.property(ROOT_POM, "absent.property")).isEmpty();
        assertThat(LicencePostureRule.modules(ROOT_POM))
                .containsExactly("retrieval-core-api", "samples/sample-app");
    }

    @Test
    @DisplayName("a <parent> naming a different artifact is not the reactor parent (L3a)")
    void foreignParentIsRejected() {
        String foreign = CHILD_POM.replace("effective-retrieval-parent", "some-other-parent");
        assertThat(LicencePostureRule.parentArtifactId(foreign))
                .as("a module reparented away from the aggregator stops inheriting the grant, "
                        + "which is the escape L3a exists to catch")
                .contains("some-other-parent");
    }

    // ---------------------------------------------------------------- L6a-e, L8, L9 as predicates

    /** A posture document carrying every phrase the guard requires. */
    private static final String POSTURE = """
            # Licensing

            Effective Retrieval is licensed under the Apache License, Version 2.0.
            The LICENSE bytes have SHA-256 cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30
            and were corroborated against commons-beanutils 1.7.0, commons-beanutils 1.9.4 and
            commons-net 3.11.1.

            ## JavaParser: Apache-2.0 elected

            ER elects the Apache-2.0 arm for com.github.javaparser:javaparser-core and
            com.github.javaparser:javaparser-symbol-solver-core at version 3.28.2. The published POM
            declares two licences, and the election relies on the disjunctive reading.

            A per-module NOTICE is not required. This is not the dependency-licence audit.
            The pre-public rider is untouched.
            """;

    private static final List<String> REQUIRED = List.of(
            "Apache-2.0 arm",
            "com.github.javaparser:javaparser-core",
            "com.github.javaparser:javaparser-symbol-solver-core",
            "declares two licences",
            "disjunctive reading",
            "A per-module NOTICE is not required",
            "not the dependency-licence audit",
            "pre-public rider is untouched");

    @Test
    @DisplayName("the complete posture document is missing nothing — the positive control")
    void completePostureDocumentPasses() {
        assertThat(LicencePostureRule.missingPhrases(POSTURE, REQUIRED))
                .as("if the positive control ever fails, every negative below is failing for the "
                        + "wrong reason")
                .isEmpty();
    }

    @Test
    @DisplayName("SC-015: four election mutations, each detected, each NAMED")
    void eachElectionMutationIsDetectedIndependently() {
        // Written as four separate mutations of one document rather than four documents, so a
        // mutation cannot pass by accidentally satisfying a phrase it was supposed to remove.
        assertThat(LicencePostureRule.missingPhrases(
                        POSTURE.replace("Apache-2.0 arm", "LGPL-3.0 arm"), REQUIRED))
                .as("the elected licence reversed")
                .containsExactly("Apache-2.0 arm");

        assertThat(LicencePostureRule.missingPhrases(
                        POSTURE.replace("com.github.javaparser:javaparser-symbol-solver-core", "it"),
                        REQUIRED))
                .as("one GAV dropping out of the election's coverage")
                .containsExactly("com.github.javaparser:javaparser-symbol-solver-core");

        assertThat(LicencePostureRule.missingPhrases(
                        POSTURE.replace("declares two licences", "is dual-licensed"), REQUIRED))
                .as("the two-licence fact — what makes an election NECESSARY — softened away")
                .containsExactly("declares two licences");

        assertThat(LicencePostureRule.missingPhrases(
                        POSTURE.replace("the election relies on the disjunctive reading", "we chose one"),
                        REQUIRED))
                .as("the one legal sentence the election depends on")
                .containsExactly("disjunctive reading");
    }

    @Test
    @DisplayName("L9: each boundary statement is detected independently when deleted")
    void eachBoundaryStatementIsDetectedIndependently() {
        // These three are claims about what the feature does NOT do. Nothing else protects them,
        // which is exactly why they are the ones a later editor removes as "tidying".
        assertThat(LicencePostureRule.missingPhrases(
                        POSTURE.replace("A per-module NOTICE is not required.", ""), REQUIRED))
                .containsExactly("A per-module NOTICE is not required");
        assertThat(LicencePostureRule.missingPhrases(
                        POSTURE.replace("This is not the dependency-licence audit.", ""), REQUIRED))
                .containsExactly("not the dependency-licence audit");
        assertThat(LicencePostureRule.missingPhrases(
                        POSTURE.replace("The pre-public rider is untouched.", ""), REQUIRED))
                .containsExactly("pre-public rider is untouched");
    }

    @Test
    @DisplayName("L8: the provenance statement survives line wrapping, and its absence does not")
    void provenanceIsMatchedAcrossLineWraps() {
        // The document wraps at 100 columns, so a required phrase can span a newline. Collapsing
        // whitespace is what makes the check about content rather than about formatting — and the
        // negative below is what stops the collapse from making everything match.
        assertThat(LicencePostureRule.missingPhrases(
                        POSTURE, List.of("corroborated against commons-beanutils 1.7.0, "
                                + "commons-beanutils 1.9.4 and commons-net 3.11.1")))
                .as("a phrase broken across two source lines must still be found")
                .isEmpty();
        assertThat(LicencePostureRule.missingPhrases(POSTURE, List.of("corroborated against nothing")))
                .containsExactly("corroborated against nothing");
    }
}
