package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 (FR-001, FR-001a) — the census must agree with the production model BY CONSTRUCTION,
 * because it calls it.
 *
 * <p>The tests here are the ones that would fail if the census ever grew a private copy of a
 * production rule — the feature-349 defect, where a census scanned pom text with a regex, matched
 * inside an XML comment, and reported four mispredictions in production code that was right every
 * time.
 */
class JaxrsCensusTest {

    private static Path write(Path dir, String name, String source) throws IOException {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        return file;
    }

    @Test
    @DisplayName("the predicted endpoint count equals what the production model yields, per file")
    void predictedEndpointCountEqualsTheProductionModel(@TempDir Path dir) throws IOException {
        write(dir, "AccountResource.java", """
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @GET @Path("/{id}") String read(String id) { return null; }
                    @DELETE @Path("/{id}") String close(String id) { return null; }
                    String notAnEndpoint() { return null; }
                }
                """);

        var census = JaxrsCensus.measure("fixture", dir);

        assertThat(census.predictedEndpoints()).isEqualTo(2);
        assertThat(census.classRoots()).isEqualTo(1);
        assertThat(census.interfaceRoots()).isZero();
        assertThat(census.designatorMethods()).isEqualTo(2);
    }

    @Test
    @DisplayName("SC-002 — predictedDistinctIds COLLAPSES a duplicated FQN; predictedEndpoints does not")
    void predictedDistinctIdsCollapsesDuplicatedFqns(@TempDir Path dir) throws IOException {
        // SC-002's headline figure is predictedDistinctIds — CXF is published as 829, not 897, and
        // the whole "CXF misses nothing" finding rests on this column. Until the sixth review it had
        // NO test: substituting `predicted` for `predictedIds.size()` would have republished 897 and
        // turned nothing red. The two columns must differ here, or the collapse is not happening.
        write(dir, "one/AccountResource.java", """
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @GET String list() { return null; }
                }
                """);
        write(dir, "two/AccountResource.java", """
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @GET String list() { return null; }
                }
                """);

        var census = JaxrsCensus.measure("fixture", dir);

        assertThat(census.designatorMethods())
                .as("both files carry a designator method")
                .isEqualTo(2);
        assertThat(census.predictedEndpoints())
                .as("the occurrence count does NOT collapse")
                .isEqualTo(2);
        assertThat(census.predictedDistinctIds())
                .as("the id count DOES collapse — this is the CXF 897-vs-829 mechanism in miniature")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("SC-002 — distinct ids are keyed on FQN **and** signature, not signature alone")
    void predictedDistinctIdsIsKeyedOnTheFqnToo(@TempDir Path dir) throws IOException {
        // The seventh review found the two guards above could BOTH pass while the id was built from
        // the signature alone: in the collapsing fixture the two files share a signature anyway, and
        // in the non-collapsing one the two signatures differ. That mutation would have silently
        // merged every distinct type sharing a method shape, across every corpus, and stayed green.
        // Two DIFFERENT types with the SAME signature is the case that separates them.
        write(dir, "one/AccountResource.java", """
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @GET String list() { return null; }
                }
                """);
        // A DIFFERENT PACKAGE with the SAME simple name. Using two differently-named types in one
        // package would leave `simpleName + "#" + signature` passing: the eighth review measured
        // that construction at 742 distinct ids on CXF against the true 829, green suite-wide.
        write(dir, "two/AccountResource.java", """
                package other;
                @Path("/other-accounts")
                class AccountResource {
                    @GET String list() { return null; }
                }
                """);

        var census = JaxrsCensus.measure("fixture", dir);

        assertThat(census.predictedDistinctIds())
                .as("acme.AccountResource#list() and other.AccountResource#list() are DIFFERENT ids")
                .isEqualTo(2);
        assertThat(census.predictedEndpoints()).isEqualTo(2);
    }

    @Test
    @DisplayName("SC-002 — distinct ids separate OVERLOADS, so the id carries the signature not the name")
    void predictedDistinctIdsSeparatesOverloads(@TempDir Path dir) throws IOException {
        // The eighth review found `method.name()` in place of `method.signature()` passed every
        // other guard here: all their fixtures use single-arity, distinctly-named methods, so no
        // overload separates them. On CXF that construction yields 809 distinct ids against the true
        // 829 — a 20-endpoint undercount, green across the whole suite. FR-004 requires overloads to
        // be distinct ids and `JaxrsModelTest` pins it for the PRODUCTION id; this pins it for the
        // census column SC-002 actually publishes.
        write(dir, "AccountResource.java", """
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @GET String read(String id) { return null; }
                    @GET String read(String id, String scope) { return null; }
                }
                """);

        var census = JaxrsCensus.measure("fixture", dir);

        assertThat(census.designatorMethods()).isEqualTo(2);
        assertThat(census.predictedDistinctIds())
                .as("read(String) and read(String, String) are DIFFERENT ids")
                .isEqualTo(2);
    }

    @Test
    @DisplayName("SC-002 — predictedDistinctIds equals predictedEndpoints when no FQN repeats")
    void predictedDistinctIdsEqualsPredictedEndpointsWithoutDuplication(@TempDir Path dir)
            throws IOException {
        // The negative half. A column that ALWAYS collapsed would pass the test above while
        // silently under-reporting every corpus that has no duplication at all — which is four of
        // the five the feature measures.
        write(dir, "AccountResource.java", """
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @GET @Path("/{id}") String read(String id) { return null; }
                    @DELETE @Path("/{id}") String close(String id) { return null; }
                }
                """);

        var census = JaxrsCensus.measure("fixture", dir);

        assertThat(census.predictedDistinctIds()).isEqualTo(census.predictedEndpoints()).isEqualTo(2);
    }

    @Test
    @DisplayName("FR-016 — the census excludes @RegisterRestClient because PRODUCTION does, not because it repeats the rule")
    void theCensusExcludesRegisterRestClientBecauseProductionDoes(@TempDir Path dir) throws IOException {
        write(dir, "RemoteApi.java", """
                package acme;
                @RegisterRestClient @Path("/remote")
                interface RemoteApi { @GET String fetch(); }
                """);

        // This is the load-bearing property of FR-001: the census calls JaxrsQualification, so a
        // change to the exclusion moves BOTH sides together and they can never drift apart into a
        // matching-total-but-different-population agreement.
        assertThat(JaxrsCensus.measure("fixture", dir).predictedEndpoints()).isZero();
    }

    @Test
    @DisplayName("FR-015 — locators come from production's own locators(), not a census-local rule")
    void locatorsComeFromProductionsOwnDefinition(@TempDir Path dir) throws IOException {
        write(dir, "AccountResource.java", """
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @Path("/{id}/payments") Object payments(String id) { return null; }
                    @GET String list() { return null; }
                }
                """);

        var census = JaxrsCensus.measure("fixture", dir);
        assertThat(census.locators()).isEqualTo(1);
        assertThat(census.predictedEndpoints()).isEqualTo(1);
    }

    @Test
    @DisplayName("census-only detectors measure exactly the populations v1 does not mint")
    void censusOnlyDetectorsMeasureWhatV1DoesNotMint(@TempDir Path dir) throws IOException {
        write(dir, "LOCK.java", """
                package acme;
                @HttpMethod("LOCK") @interface LOCK {}
                """);
        write(dir, "LockResource.java", """
                package acme;
                @Path("/locks")
                class LockResource { @LOCK String lock() { return null; } }
                """);
        write(dir, "Api.java", """
                package acme;
                @ApplicationPath("/api") class Api {}
                """);

        var census = JaxrsCensus.measure("fixture", dir);

        // The three figures FR-013a and FR-011 rest on. Zero endpoints minted, and the cost of that
        // is a published number rather than an assurance.
        assertThat(census.customDesignatorDeclarations()).isEqualTo(1);
        assertThat(census.customDesignatorUsages()).isEqualTo(1);
        assertThat(census.applicationPathDeclarations()).isEqualTo(1);
        assertThat(census.predictedEndpoints()).isZero();
    }

    @Test
    @DisplayName("a corpus with no JAX-RS types measures ZERO in every column")
    void aCorpusWithNoJaxrsTypesMeasuresZero(@TempDir Path dir) throws IOException {
        write(dir, "Plain.java", """
                package acme;
                class Plain { String hello() { return "hi"; } }
                """);

        var census = JaxrsCensus.measure("fixture", dir);
        assertThat(census.filesParsed()).isEqualTo(1);
        assertThat(census.classRoots() + census.interfaceRoots()).isZero();
        assertThat(census.predictedEndpoints()).isZero();
        assertThat(census.locators()).isZero();
    }

    @Test
    @DisplayName("FR-014 — the census classifies derivability through production's own decision")
    void theCensusClassifiesDerivabilityThroughProductionsDecision(@TempDir Path dir) throws IOException {
        write(dir, "R.java", """
                package acme;
                @Path(JaxrsResource.ACCOUNTS_PATH)
                class R {
                    @GET @Path("/" + PAGINATION) String list() { return null; }
                    @POST @Path("/create") String create() { return null; }
                }
                """);

        var census = JaxrsCensus.measure("fixture", dir);
        assertThat(census.nonDerivableTypePaths()).isEqualTo(1);
        assertThat(census.derivableTypePaths()).isZero();
        assertThat(census.nonDerivableMethodPaths()).isEqualTo(1);
        assertThat(census.derivableMethodPaths()).isEqualTo(1);
    }
}
