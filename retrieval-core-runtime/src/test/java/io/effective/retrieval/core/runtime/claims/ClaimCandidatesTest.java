package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.CandidateFixtures.*;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.artifact;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.graph;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimCandidate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 496 (T013; FR-007, FR-008): exact expected candidate lists on a hand fixture. */
class ClaimCandidatesTest {

    private final GraphSnapshot snapshot = snapshot();
    private final ClaimCandidates candidates = new ClaimCandidates(snapshot);

    private List<String> ids(String ref) {
        return ids(ClaimReference.of(ref));
    }

    private List<String> ids(ClaimReference ref) {
        return candidates.forRef(ref).stream().map(ClaimCandidate::id).toList();
    }

    @Test
    void aTransposedMemberOnAResolvedOwnerListsTheOwnersOverloadsFirst() {
        List<ClaimCandidate> c = candidates.forRef(ClaimReference.of("PatientService#savePatinet"));
        assertThat(c).containsExactly(
                new ClaimCandidate(SAVE_1, "org.openmrs.api.PatientService#savePatient(Patient)", "java.method", 1),
                new ClaimCandidate(SAVE_2, "org.openmrs.api.PatientService#savePatient(Patient,boolean)",
                        "java.method", 1),
                new ClaimCandidate(SAVES, "org.openmrs.api.PatientService#savePatients(List)", "java.method", 2));
        assertThat(candidates.declaringOwner(ClaimReference.of("PatientService#savePatinet"))).contains("PatientService");
    }

    @Test
    void theMemberRungNeverListsAnotherOwnersMember() {
        // VisitService#savePatient is distance 1 by name but is not declared on PatientService.
        assertThat(ids("PatientService.savePatinet")).doesNotContain(OTHER_SAVE).startsWith(SAVE_1, SAVE_2);
    }

    @Test
    void aWrongSignatureListsTheRealOverloadsAtDistanceZero() {
        List<ClaimCandidate> c = candidates.forRef(ClaimReference.of("PatientService#savePatient(String)"));
        assertThat(c).extracting(ClaimCandidate::id).containsExactly(SAVE_1, SAVE_2, SAVES);
        assertThat(c).extracting(ClaimCandidate::distance).containsExactly(0, 0, 1);
    }

    @Test
    void anInsertionADeletionAndASubstitutionAreEachOneEdit() {
        assertThat(candidates.forRef(ClaimReference.of("PatientService#savePatientt")).getFirst().distance()).isEqualTo(1);
        assertThat(candidates.forRef(ClaimReference.of("PatientService#savePatent")).getFirst().distance()).isEqualTo(1);
        assertThat(candidates.forRef(ClaimReference.of("PatientService#savePatiant")).getFirst().distance()).isEqualTo(1);
        assertThat(ids("PatientService#savePatientt")).startsWith(SAVE_1, SAVE_2);
    }

    @Test
    void anOwnerWithMoreThanThreeOverloadsServesExactlyThreeInIdOrder() {
        List<io.effective.retrieval.core.api.model.Artifact> arts = new ArrayList<>();
        arts.add(artifact("java.class:app.Svc", "java.class", "Svc", "app.Svc"));
        for (String sig : List.of("e", "b", "d", "a", "c")) {
            arts.add(artifact("java.method:app.Svc#run(" + sig + ")", "java.method", "run", "app.Svc#run(" + sig + ")"));
        }
        ClaimCandidates five = new ClaimCandidates(graph(arts, List.of()));
        assertThat(five.forRef(ClaimReference.of("Svc#run(Z)")).stream().map(ClaimCandidate::id).toList())
                .containsExactly("java.method:app.Svc#run(a)", "java.method:app.Svc#run(b)", "java.method:app.Svc#run(c)");
    }

    @Test
    void aMistypedQualifiedTypePrefersTheArtifactInTheWrittenPackage() {
        // Three artifacts named patient at distance 1: the class in org.openmrs ranks first by qualifier, then the
        // rest by (name, id). The package org.openmrs resolves but declares no members, so this is never rule 1.
        assertThat(ids("org.openmrs.Patinet")).containsExactly(PATIENT, TABLE, PATIENT_FORM);
        assertThat(candidates.declaringOwner(ClaimReference.of("org.openmrs.Patinet"))).isEmpty();
        assertThat(ids("org.openmrs.web.Patinet")).containsExactly(PATIENT_FORM, TABLE, PATIENT);
    }

    @Test
    void withoutAQualifierOrHintTheOrderIsDistanceNameId() {
        assertThat(ids("Patinet")).containsExactly(TABLE, PATIENT, PATIENT_FORM);
    }

    @Test
    void aKindHintRanksMatchingKindsFirstButKeepsTheOthers() {
        assertThat(ids(ClaimReference.of("Patinet", "java.class"))).containsExactly(PATIENT, PATIENT_FORM, TABLE);
        assertThat(ids(ClaimReference.of("Patinet", "db.table"))).containsExactly(TABLE, PATIENT, PATIENT_FORM);
        assertThat(ids(ClaimReference.of("Patinet", "no.such.kind"))).containsExactly(TABLE, PATIENT, PATIENT_FORM);
    }

    @Test
    void aDottedParameterListNeverMovesAMembersQualifier() {
        GraphSnapshot g = graph(List.of(
                artifact("java.class:app.Owner", "java.class", "Owner", "app.Owner"),
                artifact("java.method:app.Owner#save(org.x.P)", "java.method", "save", "app.Owner#save(org.x.P)"),
                artifact("java.method:app.Other#save(P)", "java.method", "save", "app.Other#save(P)"),
                artifact("java.field:app.Aaa.svae", "java.field", "svae", "app.Aaa.svae")), List.of());
        ClaimCandidates c = new ClaimCandidates(g);
        // Owner.svae is not declared on anything named Owner with that name, so rule 1 lists Owner's members only.
        assertThat(c.forRef(ClaimReference.of("Owner.svae")).stream().map(ClaimCandidate::id).toList())
                .containsExactly("java.method:app.Owner#save(org.x.P)");
        // A TYPE-form ref (capitalized tail) is rule 2; its qualifier app.Owner matches the member's text before '#'.
        // A naive last-dot qualifier ("app.Owner#save(org.x") would not match, and (name, id) would put Other first.
        assertThat(c.forRef(ClaimReference.of("app.Owner.Save")).stream().map(ClaimCandidate::id).toList())
                .containsExactly("java.method:app.Owner#save(org.x.P)", "java.method:app.Other#save(P)",
                        "java.field:app.Aaa.svae");
        assertThat(ClaimCandidates.qualifierOf("app.Owner#save(org.x.P)")).isEqualTo("app.Owner");
        assertThat(ClaimCandidates.qualifierOf("org.openmrs.Patient")).isEqualTo("org.openmrs");
        assertThat(ClaimCandidates.qualifierOf("Patient")).isNull();
        assertThat(ClaimCandidates.qualifierOf(null)).isNull();
    }

    @Test
    void mixedCaseInputIsCaseInsensitive() {
        assertThat(ids("PATIENTSERVICE#SAVEPATINET")).startsWith(SAVE_1, SAVE_2);
        assertThat(ids("patinet")).containsExactly(TABLE, PATIENT, PATIENT_FORM);
    }

    @Test
    void nothingWithinTwoEditsMeansNoCandidates() {
        assertThat(ids("Zzzzzzzz")).isEmpty();
        assertThat(ids("PatientService#zzzzzzzz")).isEmpty();
    }

    @Test
    void anEmptyOrAbsentSnapshotHasNoCandidates() {
        assertThat(new ClaimCandidates(graph(List.of(), List.of())).forRef(ClaimReference.of("Patinet"))).isEmpty();
        assertThat(new ClaimCandidates(null).forRef(ClaimReference.of("Patinet"))).isEmpty();
    }

    @Test
    void atMostThreeAndNeverADuplicate() {
        for (String ref : List.of("Patinet", "PatientService#save", "savePatient", "patient", "Patient")) {
            List<String> got = ids(ref);
            assertThat(got).as(ref).hasSizeLessThanOrEqualTo(3).doesNotHaveDuplicates();
        }
    }

    @Test
    void aWrongSignatureConstructorListsTheRealConstructorsAtDistanceZero() {
        // The java-source shape (T030 SC-002 finding): a constructor's name is its class's simple name, while its
        // qualified name spells the member `<init>`. Rule 1 scores a member by the nearer of the two, so both
        // written spellings list the real constructors, and the class itself (no `#`) is never on the member rung.
        String c0 = "java.constructor:org.openmrs.PersonName#<init>()";
        String c1 = "java.constructor:org.openmrs.PersonName#<init>(Integer)";
        String c3 = "java.constructor:org.openmrs.PersonName#<init>(String,String,String)";
        String init = "java.method:org.openmrs.PersonName#init()";
        ClaimCandidates ctors = new ClaimCandidates(graph(List.of(
                artifact("java.class:org.openmrs.PersonName", "java.class", "PersonName", "org.openmrs.PersonName"),
                artifact(c3, "java.constructor", "PersonName", "org.openmrs.PersonName#<init>(String,String,String)"),
                artifact(c1, "java.constructor", "PersonName", "org.openmrs.PersonName#<init>(Integer)"),
                artifact(c0, "java.constructor", "PersonName", "org.openmrs.PersonName#<init>()"),
                artifact(init, "java.method", "init", "org.openmrs.PersonName#init()")), List.of()));
        List<ClaimCandidate> bySegment = ctors.forRef(ClaimReference.of("org.openmrs.PersonName#<init>(Validator)"));
        assertThat(bySegment).containsExactly(
                new ClaimCandidate(c0, "org.openmrs.PersonName#<init>()", "java.constructor", 0),
                new ClaimCandidate(c1, "org.openmrs.PersonName#<init>(Integer)", "java.constructor", 0),
                new ClaimCandidate(c3, "org.openmrs.PersonName#<init>(String,String,String)", "java.constructor", 0));
        assertThat(ctors.forRef(ClaimReference.of("PersonName#PersonName(Validator)")))
                .extracting(ClaimCandidate::id, ClaimCandidate::distance)
                .containsExactly(tuple(c0, 0), tuple(c1, 0),
                        tuple(c3, 0));
        // A typo in the spelled `<init>` is one edit on the segment (the method `init` is more than two away).
        assertThat(ctors.forRef(ClaimReference.of("PersonName#<inti>()")))
                .extracting(ClaimCandidate::id, ClaimCandidate::distance)
                .containsExactly(tuple(c0, 1), tuple(c1, 1),
                        tuple(c3, 1));
    }

    @Test
    void aResolvedOwnerWithNoNearMemberNeverFallsBackToTheWholeIndex() {
        // Rule 1 is the whole pool when the owner declares members: `Patient` is distance 0 to the Patient classes and
        // the table under rule 2, but no member of PatientService is within two edits of it (diff r1, Opus).
        assertThat(ids("Patient")).isNotEmpty();
        assertThat(ids("PatientService#Patient")).isEmpty();
        assertThat(candidates.declaringOwner(ClaimReference.of("PatientService#Patient"))).contains("PatientService");
    }

    @Test
    void oneAndTwoCharacterNamesAreDeterministicAndCapped() {
        ClaimCandidates tiny = new ClaimCandidates(graph(List.of(
                artifact("java.field:a.B#id", "java.field", "id", "a.B#id"),
                artifact("java.field:a.B#io", "java.field", "io", "a.B#io"),
                artifact("java.field:a.C#ix", "java.field", "ix", "a.C#ix"),
                artifact("java.field:a.C#x", "java.field", "x", "a.C#x"),
                artifact("java.field:a.D#y", "java.field", "y", "a.D#y")), List.of()));
        List<ClaimCandidate> got = tiny.forRef(ClaimReference.of("id"));
        assertThat(got).extracting(ClaimCandidate::id, ClaimCandidate::distance).containsExactly(
                tuple("java.field:a.B#id", 0), tuple("java.field:a.B#io", 1), tuple("java.field:a.C#ix", 1));
        assertThat(tiny.forRef(ClaimReference.of("z"))).extracting(ClaimCandidate::id, ClaimCandidate::distance)
                .containsExactly(tuple("java.field:a.C#x", 1), tuple("java.field:a.D#y", 1),
                        tuple("java.field:a.B#id", 2));
        assertThat(tiny.forRef(ClaimReference.of("z"))).isEqualTo(tiny.forRef(ClaimReference.of("z")));
    }

    @Test
    void onlyASignatureFormQualifiedNameLendsItsMemberSegment() {
        // T030 run 2: a plugin row whose qualified name embeds `Owner#member(..)` but is not itself a member signature
        // (here migration.risk's `<kind>:<Owner>#<member>(..):<rule>`) owns the member by the `#` rule yet must not be
        // scored by that segment, or it outranks the real overloads. Its name is far, so it is not listed at all.
        String ctor = "java.constructor:org.openmrs.PersonName#<init>(Integer)";
        ClaimCandidates rows = new ClaimCandidates(graph(List.of(
                artifact(ctor, "java.constructor", "PersonName", "org.openmrs.PersonName#<init>(Integer)"),
                artifact("migration.risk:DEPRECATED_API:01", "migration.risk", "DEPRECATED_API",
                        "java.constructor:org.openmrs.PersonName#<init>(Integer):java.deprecated-declaration"),
                artifact("migration.risk:DEPRECATED_API:02", "migration.risk", "DEPRECATED_API",
                        "org.openmrs.PersonName#<init>(Integer)x")), List.of()));
        assertThat(rows.forRef(ClaimReference.of("org.openmrs.PersonName#<init>(Validator)")))
                .extracting(ClaimCandidate::id, ClaimCandidate::distance).containsExactly(tuple(ctor, 0));
        // By the owner's simple name (the real run-2 shape, diff r2 I-3): row 01's owner text
        // `java.constructor:org.openmrs.PersonName` is a dot-boundary suffix match for `PersonName`, so it IS on the
        // member rung, and only its name (far) scores it.
        assertThat(rows.forRef(ClaimReference.of("PersonName#<init>(Validator)")))
                .extracting(ClaimCandidate::id, ClaimCandidate::distance).containsExactly(tuple(ctor, 0));
        assertThat(rows.forRef(ClaimReference.of("PersonName#DEPRECATED_AP")))
                .extracting(ClaimCandidate::id, ClaimCandidate::distance)
                .containsExactly(tuple("migration.risk:DEPRECATED_API:01", 1), tuple("migration.risk:DEPRECATED_API:02", 1));
    }
}
