package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.artifact;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.graph;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.link;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;

/** Feature 496: a small OpenMRS-shaped fixture with overloads, a near-twin owner, a table and a package. */
final class CandidateFixtures {

    static final String SERVICE = "java.class:org.openmrs.api.PatientService";
    static final String SAVE_1 = "java.method:org.openmrs.api.PatientService#savePatient(Patient)";
    static final String SAVE_2 = "java.method:org.openmrs.api.PatientService#savePatient(Patient,boolean)";
    static final String GET = "java.method:org.openmrs.api.PatientService#getPatient(Integer)";
    static final String SAVES = "java.method:org.openmrs.api.PatientService#savePatients(List)";
    static final String OTHER_SAVE = "java.method:org.openmrs.api.VisitService#savePatient(Visit)";
    static final String PATIENT = "java.class:org.openmrs.Patient";
    static final String PATIENT_FORM = "java.class:org.openmrs.web.Patient";
    static final String TABLE = "db.table:patient";
    static final String PACKAGE = "java.package:org.openmrs";

    private CandidateFixtures() {
    }

    static GraphSnapshot snapshot() {
        return graph(List.of(
                artifact(SERVICE, "java.class", "PatientService", "org.openmrs.api.PatientService"),
                artifact(SAVE_1, "java.method", "savePatient", "org.openmrs.api.PatientService#savePatient(Patient)"),
                artifact(SAVE_2, "java.method", "savePatient",
                        "org.openmrs.api.PatientService#savePatient(Patient,boolean)"),
                artifact(GET, "java.method", "getPatient", "org.openmrs.api.PatientService#getPatient(Integer)"),
                artifact(SAVES, "java.method", "savePatients", "org.openmrs.api.PatientService#savePatients(List)"),
                artifact("java.class:org.openmrs.api.VisitService", "java.class", "VisitService",
                        "org.openmrs.api.VisitService"),
                artifact(OTHER_SAVE, "java.method", "savePatient", "org.openmrs.api.VisitService#savePatient(Visit)"),
                artifact(PATIENT, "java.class", "Patient", "org.openmrs.Patient"),
                artifact(PATIENT_FORM, "java.class", "Patient", "org.openmrs.web.Patient"),
                artifact(TABLE, "db.table", "patient", "public.patient"),
                artifact(PACKAGE, "java.package", "openmrs", "org.openmrs")),
                List.of(link(SAVE_1, TABLE, "writes")));
    }

    static Artifact only(GraphSnapshot snapshot, String id) {
        return snapshot.artifact(id).orElseThrow();
    }
}
