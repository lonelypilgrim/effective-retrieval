package io.effective.retrieval.core.runtime.unreferenced;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 (FR-007/FR-008, TQ-005) — conjunctive scope filters narrow the candidate set BEFORE
 * absence evaluation and BEFORE counting; module glob over the canonical {@code root} module;
 * path glob never matches a missing source location; empty scope is a valid success; the validation
 * matrix yields exact stable diagnostic codes with no partial results.
 */
class FindUnreferencedFilterTest {

    private final FindUnreferencedReadModel model = new FindUnreferencedReadModel();

    private static final String API_A = "java.method:org.example.api.A#a()";
    private static final String API_B = "java.class:org.example.api.B";
    private static final String ROOTED = "java.method:com.example.Rooted#r()";
    private static final String NO_LOCATION = "java.method:com.example.NoLocation#n()";

    private static GraphSnapshot fixture() {
        // All four artifacts are link-free (every one matches no_incoming/orphan absent filters).
        return UnreferencedFixtures.builder()
                .add(ROOTED, "java.method", "rooted", "root", "src/com/example/Rooted.java")
                .add(API_B, "java.class", "B", "org.example.api", "src/org/example/api/B.java")
                .add(NO_LOCATION, "java.method", "noLocation", "root", null)
                .add(API_A, "java.method", "a", "org.example.api", "src/org/example/api/A.java")
                .buildNoUnboundedScan();
    }

    private FindUnreferencedResult find(String mode, String kind, String module, String path) {
        return model.find(fixture(), new FindUnreferencedRequest(mode, null, kind, module, path,
                null, null, null), UnreferencedFixtures.registry(), UnreferencedFixtures.allActive(),
                "FRESH", EntrypointKindRegistry.empty());
    }

    private FindUnreferencedResult find(FindUnreferencedRequest request) {
        return model.find(fixture(), request, UnreferencedFixtures.registry(),
                UnreferencedFixtures.allActive(), "FRESH", EntrypointKindRegistry.empty());
    }

    private static List<String> ids(FindUnreferencedResult result) {
        return result.entries().stream().map(FindUnreferencedResult.Entry::artifactId).toList();
    }

    @Test
    void kindFilterIsExactAndCountsOnlyInScopeArtifacts() {
        FindUnreferencedResult result = find("no_incoming", "java.class", null, null);

        assertThat(ids(result)).containsExactly(API_B);
        assertThat(result.totalMatched()).isEqualTo(1); // FR-007: filters narrow BEFORE counting.
        assertThat(result.scopeEcho().get("kind")).isEqualTo("java.class");
    }

    @Test
    void moduleGlobMatchesDottedModulesWithinTheGlob() {
        FindUnreferencedResult result = find("no_incoming", null, "org.example.*", null);

        assertThat(ids(result)).containsExactly(API_B, API_A); // ascending lexicographic id.
        assertThat(result.totalMatched()).isEqualTo(2);
    }

    @Test
    void canonicalRootModuleMatchesRootButNotOrgGlob() {
        // MIN-1 as corrected: a blank module canonicalizes to "root" at construction and matches a
        // module glob as that literal value.
        FindUnreferencedResult byRoot = find("no_incoming", null, "root", null);
        FindUnreferencedResult byOrg = find("no_incoming", null, "org.*", null);

        assertThat(ids(byRoot)).containsExactly(NO_LOCATION, ROOTED); // ascending id order.
        assertThat(ids(byOrg)).containsExactly(API_B, API_A).doesNotContain(ROOTED, NO_LOCATION);
    }

    @Test
    void artifactsWithoutASourceLocationNeverMatchAPathGlob() {
        FindUnreferencedResult result = find("no_incoming", null, null, "src/**");

        // NO_LOCATION has a null sourceLocation — absence of a path is NOT a wildcard match.
        assertThat(ids(result)).containsExactly(API_B, ROOTED, API_A).doesNotContain(NO_LOCATION);
    }

    @Test
    void conjunctiveFiltersIntersect() {
        FindUnreferencedResult result =
                find("no_incoming", "java.method", "org.example.*", "src/org/**");

        assertThat(ids(result)).containsExactly(API_A);
        assertThat(result.totalMatched()).isEqualTo(1);
    }

    @Test
    void emptyScopeIsAValidSuccessWithHonestZeroTotalNotADiagnostic() {
        FindUnreferencedResult result = find("no_incoming", "db.table", null, null);

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.totalMatched()).isZero();
        assertThat(result.entries()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.caveat()).isEqualTo(FindUnreferencedReadModel.CAVEAT);
    }

    @Test
    void nonCoverableKindUnderNoTestYieldsTheStableNotCoverableDiagnostic() {
        FindUnreferencedResult result = find("no_test", "db.table", null, null);

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.entries()).isEmpty();
        assertThat(result.totalMatched()).isZero();
        assertThat(result.diagnostics())
                .extracting(io.effective.retrieval.core.api.model.Diagnostic::code)
                .contains(FindUnreferencedReadModel.KIND_NOT_COVERABLE); // US2 scenario 4: not silent.
    }

    @Test
    void coverableKindFilterUnderNoTestIsAccepted() {
        FindUnreferencedResult result = find("no_test", "java.class", null, null);

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(ids(result)).containsExactly(API_B);
        assertThat(result.diagnostics()).isEmpty();
    }

    // ===== validation matrix (exact codes, no partial results) =====

    @Test
    void limitZeroNegativeAndNonNumericAreRejectedWithInvalidLimit() {
        for (String bad : List.of("0", "-5", "abc", "1.5")) {
            FindUnreferencedResult result = find(new FindUnreferencedRequest(
                    "no_incoming", null, null, null, null, bad, null, null));

            assertThat(result.status()).as("limit=" + bad)
                    .isEqualTo(FindUnreferencedResult.STATUS_INVALID);
            assertThat(result.diagnostics()).singleElement().satisfies(d ->
                    assertThat(d.code()).isEqualTo(FindUnreferencedReadModel.INVALID_LIMIT));
            assertThat(result.entries()).isEmpty();
        }
    }

    @Test
    void aboveCapLimitIsClampedWithTheEffectiveLimitEchoed() {
        FindUnreferencedResult result = find(new FindUnreferencedRequest(
                "no_incoming", null, null, null, null, "9999", null, null));

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.scopeEcho().get("effectiveLimit"))
                .isEqualTo(FindUnreferencedReadModel.MAX_LIMIT); // FR-008 clamp + echo.
    }

    @Test
    void absentLimitDefaultsToFiftyAndIsEchoed() {
        FindUnreferencedResult result = find("no_incoming", null, null, null);

        assertThat(result.scopeEcho().get("effectiveLimit"))
                .isEqualTo(FindUnreferencedReadModel.DEFAULT_LIMIT);
    }

    @Test
    void validationErrorPrecedenceIsFixedModeBeforeLinkTypeBeforeLimit() {
        // Invalid mode + invalid linkType + invalid limit → the MODE diagnostic wins (deterministic
        // error precedence, plan §1 step 1).
        FindUnreferencedResult result = find(new FindUnreferencedRequest(
                "bogus", "no_such_type", null, null, null, "-1", null, null));

        assertThat(result.diagnostics()).singleElement().satisfies(d ->
                assertThat(d.code()).isEqualTo(FindUnreferencedReadModel.INVALID_MODE));
    }
}
