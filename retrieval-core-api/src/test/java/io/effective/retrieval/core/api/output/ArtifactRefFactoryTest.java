package io.effective.retrieval.core.api.output;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SourceLocation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 130 T006 — ArtifactRefFactory compact reference + Rule 2/2a + module omission. */
class ArtifactRefFactoryTest {

    private static RankedResult result(String id, String qualifiedName, String kind, String module,
                                       ModuleSource moduleSource, SourceLocation location) {
        return new RankedResult(id, id, /*name*/ "n", qualifiedName, MatchPhase.PROBE, 1, 0.9,
                List.of("name"), /*sourceLocation*/ "ignored.java", true, "why", Confidence.EXACT,
                List.of(), kind, module, moduleSource, location);
    }

    @Test
    void dropsArtifactIdAndSourceLocationStringAndAddsStructuredLocation() {
        SourceLocation loc = new SourceLocation("api/Foo.java", 10, 20,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                result("java.class:org.a.Foo", "org.a.Foo", "java.class", "api", ModuleSource.DECLARED, loc));

        assertThat(ref).doesNotContainKey("artifactId");
        assertThat(ref).doesNotContainKey("sourceLocation");
        assertThat(ref).containsEntry("id", "java.class:org.a.Foo");
        @SuppressWarnings("unchecked")
        Map<String, Object> l = (Map<String, Object>) ref.get("location");
        assertThat(l).containsEntry("path", "api/Foo.java")
                .containsEntry("startLine", 10).containsEntry("endLine", 20)
                .containsEntry("rangePrecision", "ARTIFACT_RANGE")
                .containsEntry("coordinateSource", "PRIMARY_EVIDENCE");
    }

    @Test
    void rule2aOmitsQualifiedNameWhenEqualToIdSuffix() {
        // java.method: qualifiedName == id after the first ':'
        String id = "java.method:org.a.Foo#m(P)";
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                result(id, "org.a.Foo#m(P)", "java.method", "api", ModuleSource.DECLARED, null));
        assertThat(ref).doesNotContainKey("qualifiedName");
    }

    @Test
    void retainsQualifiedNameForSpringBeanWhereItDiffersFromIdSuffix() {
        // spring.bean: id suffix is the bean name, qualifiedName is the backing class
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                result("spring.bean:patientDAO", "org.openmrs.api.db.hibernate.HibernatePatientDAO",
                        "spring.bean", "api", ModuleSource.DECLARED, null));
        assertThat(ref).containsEntry("qualifiedName", "org.openmrs.api.db.hibernate.HibernatePatientDAO");
    }

    @Test
    void retainsQualifiedNameForDbTableWhereIdEmbedsCoordinates() {
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                result("db.table:catalog=@missing;schema=@missing;table=u:PATIENT", "PATIENT",
                        "db.table", "api", ModuleSource.DECLARED, null));
        assertThat(ref).containsEntry("qualifiedName", "PATIENT");
    }

    @Test
    void omitsBlankQualifiedName() {
        // RankedResult normalizes a null/absent qualifiedName to "" — treated as absent (≡ id-suffix)
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                result("java.method:org.a.Foo#m()", null, "java.method", "api", ModuleSource.DECLARED, null));
        assertThat(ref).doesNotContainKey("qualifiedName");
    }

    @Test
    void omitsModuleWhenDefaultedRootSentinel() {
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                result("java.class:org.a.Foo", "org.a.Foo", "java.class", "root", ModuleSource.DEFAULTED, null));
        assertThat(ref).doesNotContainKey("module");
        assertThat(ref).doesNotContainKey("moduleSource");
    }

    @Test
    void emitsDeclaredModuleAndSource() {
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                result("java.class:org.a.Foo", "org.a.Foo", "java.class", "api", ModuleSource.DECLARED, null));
        assertThat(ref).containsEntry("module", "api").containsEntry("moduleSource", "DECLARED");
    }

    @Test
    void nullLocationReportedAsUnknownNone() {
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                result("java.class:org.a.Foo", "org.a.Foo", "java.class", "api", ModuleSource.DECLARED, null));
        @SuppressWarnings("unchecked")
        Map<String, Object> l = (Map<String, Object>) ref.get("location");
        assertThat(l).containsEntry("rangePrecision", "UNKNOWN").containsEntry("coordinateSource", "NONE");
        assertThat(l).doesNotContainKey("path");
    }

    @Test
    void idSuffixHandlesNoColon() {
        assertThat(ArtifactRefFactory.idSuffix("plainid")).isEqualTo("plainid");
        assertThat(ArtifactRefFactory.idSuffix("k:rest:more")).isEqualTo("rest:more");
    }

    // ====== 130 US2: general overload + sourceLocation-string overload ======

    @Test
    void fromSourceLocationString_parsesRangeIntoStructuredLocation() {
        Map<String, Object> ref = ArtifactRefFactory.compactRefFromSourceLocation(
                "java.method:a.B#m()", "m", null, "java.method",
                "src/a/B.java:L10-L20", Confidence.EXACT);
        assertThat(ref).containsEntry("id", "java.method:a.B#m()").containsEntry("name", "m")
                .containsEntry("kind", "java.method").containsEntry("confidence", "EXACT");
        assertThat(ref).doesNotContainKeys("qualifiedName", "module", "moduleSource");
        @SuppressWarnings("unchecked")
        Map<String, Object> loc = (Map<String, Object>) ref.get("location");
        assertThat(loc).containsEntry("path", "src/a/B.java")
                .containsEntry("startLine", 10).containsEntry("endLine", 20)
                .containsEntry("rangePrecision", "DERIVED_FROM_SOURCE_LOCATION")
                .containsEntry("coordinateSource", "SOURCE_LOCATION_STRING");
    }

    @Test
    void fromSourceLocationString_barePathIsFileOnly_nullIsUnknown() {
        @SuppressWarnings("unchecked")
        Map<String, Object> bare = (Map<String, Object>) ArtifactRefFactory.compactRefFromSourceLocation(
                "k:x", "x", null, "k", "src/only/Path.java", Confidence.HEURISTIC).get("location");
        assertThat(bare).containsEntry("path", "src/only/Path.java")
                .containsEntry("rangePrecision", "FILE_ONLY")
                .containsEntry("coordinateSource", "SOURCE_LOCATION_STRING")
                .doesNotContainKeys("startLine", "endLine");

        @SuppressWarnings("unchecked")
        Map<String, Object> none = (Map<String, Object>) ArtifactRefFactory.compactRefFromSourceLocation(
                "k:x", "x", null, "k", null, Confidence.HEURISTIC).get("location");
        assertThat(none).containsEntry("rangePrecision", "UNKNOWN").containsEntry("coordinateSource", "NONE")
                .doesNotContainKey("path");
    }

    @Test
    void fromSourceLocationString_retainsQualifiedNameWhenNotIdSuffix() {
        // spring.bean: qualifiedName is the backing class, != id suffix → retained (Rule 2a).
        Map<String, Object> ref = ArtifactRefFactory.compactRefFromSourceLocation(
                "spring.bean:patientService", "patientService", "org.openmrs.api.PatientService",
                "spring.bean", "api/PatientService.java:L5", Confidence.EXACT);
        assertThat(ref).containsEntry("qualifiedName", "org.openmrs.api.PatientService");
    }

    @Test
    void generalOverload_omitsDefaultedModuleAndIdSuffixQualifiedName() {
        Map<String, Object> ref = ArtifactRefFactory.compactRef(
                "java.method:a.B#m()", "m", "a.B#m()", "java.method",
                "root", ModuleSource.DEFAULTED, null, Confidence.EXACT);
        assertThat(ref).doesNotContainKeys("qualifiedName", "module", "moduleSource");
        @SuppressWarnings("unchecked")
        Map<String, Object> loc = (Map<String, Object>) ref.get("location");
        assertThat(loc).containsEntry("rangePrecision", "UNKNOWN").containsEntry("coordinateSource", "NONE");
    }
}
