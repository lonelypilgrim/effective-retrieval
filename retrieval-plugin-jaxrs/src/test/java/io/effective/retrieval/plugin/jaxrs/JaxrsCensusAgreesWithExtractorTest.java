package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ast.CompilationUnit;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 (FR-001a, SC-002a) — the census and the extractor must agree **per site**, not merely
 * on a total.
 *
 * <p>This is a committed, executable harness rather than a reconciliation written into a markdown
 * file. Feature 349 did the latter and published four census defects that were not defects at all;
 * feature 346 and 348 both established the shape this follows
 * ({@code NestedResolutionCensus} / {@code SourceRootCensusAgreesWithResolver}).
 *
 * <p><b>A matching total is not agreement.</b> A mint-time filter that drops one endpoint and adds
 * another leaves the count identical while the populations differ, and a totals check passes. These
 * tests compare the predicted {@code (id, urlPatterns, httpMethods, rootDeclaration)} against what
 * was actually minted, keyed on id.
 */
class JaxrsCensusAgreesWithExtractorTest {

    @TempDir
    Path projectRoot;

    private final JaxrsEndpointArtifactExtractor extractor = new JaxrsEndpointArtifactExtractor();

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /** What the census predicts, computed exactly as the census computes it. */
    private Map<String, List<Object>> predicted() throws IOException {
        JavaParser parser = new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
        Map<String, List<Object>> byId = new LinkedHashMap<>();
        for (Path file : JaxrsCensus.javaFiles(projectRoot)) {
            var result = parser.parse(file);
            if (result.getResult().isEmpty()) {
                continue;
            }
            CompilationUnit unit = result.getResult().orElseThrow();
            JaxrsQualification.Qualified qualified = JaxrsQualification.qualify(unit);
            for (JaxrsRoot root : qualified.roots()) {
                for (JaxrsDesignatorMethod method : root.methods()) {
                    byId.put("jaxrs.endpoint:" + root.declaringTypeFqn() + "#" + method.signature(),
                            List.of(JaxrsPathComposition.compose(root.pathValue(), method.pathValue()),
                                    method.verbs(), root.declaration().fieldValue()));
                }
            }
        }
        return byId;
    }

    /**
     * The LIST production returns, before any id-keyed collapse. {@link #minted()} keys by id and so
     * cannot observe duplicate-id emission at all; anything asserting on how MANY artifacts were
     * minted must use this.
     */
    private List<Artifact> rawMinted() {
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "gen-1");
        return extractor.extract(projectRoot, new ExtractionContext(profile, query -> null));
    }

    /** What production actually minted. */
    private Map<String, List<Object>> minted() {
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "gen-1");
        Map<String, List<Object>> byId = new LinkedHashMap<>();
        for (Artifact a : extractor.extract(projectRoot,
                new ExtractionContext(profile, query -> null))) {
            byId.put(a.id(), List.of(a.fields().get("urlPatterns"), a.fields().get("httpMethods"),
                    a.fields().get("rootDeclaration")));
        }
        return byId;
    }

    private void assertTheyAgree() throws IOException {
        Map<String, List<Object>> predicted = predicted();
        Map<String, List<Object>> minted = minted();

        // Anti-vacuity: an empty fixture would satisfy every comparison below.
        assertThat(predicted).isNotEmpty();

        assertThat(minted.keySet())
                .as("population: every predicted endpoint minted, and nothing minted that was not predicted")
                .containsExactlyInAnyOrderElementsOf(predicted.keySet());

        List<String> disagreeing = new ArrayList<>();
        predicted.forEach((id, expected) -> {
            if (!expected.equals(minted.get(id))) {
                disagreeing.add(id + " predicted=" + expected + " minted=" + minted.get(id));
            }
        });
        assertThat(disagreeing)
                .as("per-site classification: a matching TOTAL is not agreement")
                .isEmpty();
    }

    @Test
    @DisplayName("FR-001a — census and extractor agree per site on a mixed fixture")
    void censusAndExtractorAgreePerSiteOnAMixedFixture() throws IOException {
        write("src/main/java/com/acme/AccountResource.java", """
                package com.acme;
                import jakarta.ws.rs.DELETE; import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/accounts")
                public class AccountResource {
                    @GET @Path("/{id}") public String read(String id) { return id; }
                    @DELETE @Path("/{id}") public String close(String id) { return id; }
                    @GET public String list() { return "[]"; }
                }
                """);
        write("src/main/java/com/acme/UserService.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/users")
                public interface UserService {
                    @GET @Path("/{key}") String read(String key);
                }
                """);
        write("src/main/java/com/acme/Unresolved.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path(Constants.BASE)
                public class Unresolved {
                    @GET public String list() { return "[]"; }
                }
                """);

        assertTheyAgree();
    }

    @Test
    @DisplayName("FR-001a — they agree on the populations v1 refuses, not only on what it mints")
    void theyAgreeOnTheRefusedPopulationsToo() throws IOException {
        write("src/main/java/com/acme/Mixed.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/mixed")
                public class Mixed {
                    @GET public String kept() { return "[]"; }
                    @Path("/{id}/sub") public Object locator(String id) { return null; }
                }
                """);
        write("src/main/java/com/acme/Client.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @RegisterRestClient @Path("/remote")
                public interface Client { @GET String fetch(); }
                """);

        // The locator and the @RegisterRestClient interface must be absent from BOTH sides. If the
        // exclusion lived in a downstream filter instead of the shared predicate, the census would
        // predict them and this test would fail — which is the whole reason FR-016 lives in
        // JaxrsQualification.
        assertTheyAgree();
        assertThat(minted().keySet()).containsExactly("jaxrs.endpoint:com.acme.Mixed#kept()");
    }

    @Test
    @DisplayName("SC-002 — two files declaring the SAME FQN mint two artifacts under ONE id")
    void twoFilesDeclaringTheSameFqnShareOneId() throws IOException {
        // CXF's sample trees declare a duplicated FQN under 35 ids, and that accounts for the whole
        // of its 897-vs-829 gap. The artifact id is `jaxrs.endpoint:<FQN>#<signature>`, so BOTH
        // files mint an artifact and the two carry the SAME id; the coordinator merges them into one
        // indexed artifact. That is an identity property, not a loss of coverage — but it means the
        // census's DESIGNATOR-METHOD count and the indexed count legitimately differ, and SC-002
        // must compare against distinct ids or it reports a defect that is not there.
        //
        // This asserts on the LIST production returns, never on a Map keyed by id: a map
        // de-duplicates by construction, so `assertThat(minted()).hasSize(1)` would hold no matter
        // how many artifacts extract() emitted. The sixth review found exactly that vacuity here.
        write("src/main/java/one/com/acme/AccountResource.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/accounts") public class AccountResource { @GET public String list() { return null; } }
                """);
        write("src/main/java/two/com/acme/AccountResource.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/accounts") public class AccountResource { @GET public String list() { return null; } }
                """);

        List<Artifact> raw = rawMinted();
        assertThat(raw)
                .as("both files mint — the collapse is by shared id downstream, not by skipping a file")
                .hasSize(2);
        assertThat(raw).extracting(Artifact::id)
                .containsExactly("jaxrs.endpoint:com.acme.AccountResource#list()",
                        "jaxrs.endpoint:com.acme.AccountResource#list()");
        assertThat(raw.stream().map(Artifact::id).distinct().toList())
                .as("one id, therefore one indexed artifact")
                .hasSize(1);

        assertThat(predicted()).hasSize(1);   // keyed on id, so the duplicate collapses here too
        assertTheyAgree();
    }

    @Test
    @DisplayName("the harness can actually FAIL — a fixture the census sees and the extractor skips")
    void theHarnessCanActuallyFail() throws IOException {
        write("src/main/java/com/acme/R.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/r") public class R { @GET public String list() { return "[]"; } }
                """);
        // The census walks unpruned; production walks resolved source roots. A resource OUTSIDE any
        // source root is therefore predicted and not minted — a real population divergence, and the
        // exact shape SC-002a reports per file on the corpora.
        write("extras/com/acme/Outside.java", """
                package com.acme;
                import jakarta.ws.rs.GET; import jakarta.ws.rs.Path;
                @Path("/outside") public class Outside { @GET public String list() { return "[]"; } }
                """);

        assertThat(predicted().keySet()).contains("jaxrs.endpoint:com.acme.Outside#list()");
        assertThat(minted().keySet()).doesNotContain("jaxrs.endpoint:com.acme.Outside#list()");
        // Without this test the two above would be indistinguishable from a harness that compares
        // nothing: it proves the comparison has teeth before its zeroes are believed.
    }
}
