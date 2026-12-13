package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.ParseService;
import io.effective.retrieval.javaparse.SourceNeedles;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347: the needle sets of the three spring-beans extractors that shipped with none.
 *
 * <p>Four extractors in this module gained a byte-scan pre-filter, and only
 * {@link SpringBeanNeedleSkipTest} covered one of them — while `test-quality-review.md` claimed
 * "every needled extractor has a false-negative fixture". A round-5 review found that claim false.
 * It matters here more than the arithmetic suggests: **two of this feature's Criticals were a needle
 * set narrower than its own recogniser**, and both were found by reading rather than by a test. A
 * needle that misses an accepted form silently drops artifacts on a file nothing refused — no
 * diagnostic, no count change a reviewer would notice.
 *
 * <p>So the load-bearing test here is the second one, which asserts the containment directly: for
 * every source form a recogniser accepts, the file must contain at least one of that extractor's
 * needles. It reads the needle arrays reflectively rather than restating them, because a test that
 * restates the production list passes by construction when the list is wrong.
 */
class SpringNeedleCoverageTest {

    private static String[] needlesOf(Class<?> extractor) throws Exception {
        Field field = extractor.getDeclaredField("PARSE_NEEDLES");
        field.setAccessible(true);
        return (String[]) field.get(null);
    }

    private static void assertEveryFormIsNeedled(Path dir, Class<?> extractor, String label,
            List<String> acceptedForms) throws Exception {
        String[] needles = needlesOf(extractor);
        assertThat(needles).as("%s declares needles at all", label).isNotEmpty();
        for (int i = 0; i < acceptedForms.size(); i++) {
            Path file = dir.resolve(label + "-" + i + ".java");
            Files.writeString(file, acceptedForms.get(i));
            assertThat(SourceNeedles.containsAny(file, needles))
                    .as("%s: this form is recognised, so its file must survive the needle scan:%n%s",
                            label, acceptedForms.get(i))
                    .isTrue();
        }
    }

    /**
     * Each form here contains exactly one token from its extractor's needle set — with two stated
     * exceptions, {@code @RestController}, which contains {@code Controller} as a substring and so
     * inevitably carries both. That is harmless for the same reason
     * {@link #endpointVerbNeedlesAreRedundantAndThatIsWhyTheyCannotBeIsolated()} gives: {@code
     * RestController} is redundant in both sets, since anything it appears in already matches {@code
     * Controller}. It is named here because the round-6 review found the "exactly one" claim stated
     * universally while being false for those two forms, and an isolation property that is quietly
     * untrue in places is how a test drifts back into proving nothing.
     *
     * <p>Removing the needle a form is testing makes this red. That property is what makes it a test
     * rather than a restatement:
     * the first draft used forms like {@code @RestController class F { @PatchMapping void m() {} }},
     * which survives the scan on {@code RestController} no matter what happens to {@code
     * PatchMapping} — deleting a needle left it green. See
     * {@link #endpointVerbNeedlesAreRedundantAndThatIsWhyTheyCannotBeIsolated()} for the one
     * extractor where isolation is impossible, and why that is sound rather than untested.
     */
    @Test
    void everyRecognisedFormSurvivesItsExtractorsNeedleScan(@TempDir Path dir) throws Exception {
        assertEveryFormIsNeedled(dir, SpringEndpointArtifactExtractor.class, "endpoint", List.of(
                "package p; @Controller class A { void m() {} }",
                "package p; @RestController class B { void m() {} }",
                "package p; class C { @RequestMapping(\"/c\") void m() {} }"));

        assertEveryFormIsNeedled(dir, SpringInjectionLinkExtractor.class, "injection", List.of(
                "package p; class A { @Autowired B b; }",
                "package p; class B { @Inject C c; }",
                "package p; class C { @Resource D d; }",
                "package p; class D { D(@Qualifier(\"x\") E e) {} }"));

        assertEveryFormIsNeedled(dir, SpringHttpInvokesLinkExtractor.class, "http", List.of(
                "package p; class A { RestTemplate t = new RestTemplate(); }",
                "package p; class B { WebClient c = WebClient.create(); }",
                "package p; class C { RestClient c = RestClient.create(); }",
                "package p; @FeignClient(name = \"x\") interface D { }",
                "package p; interface E { @HttpExchange(\"/x\") String get(); }"));

        assertEveryFormIsNeedled(dir, SpringBeanArtifactExtractor.class, "bean", List.of(
                "package p; @Component class A {}",
                "package p; @Service class B {}",
                "package p; @Repository class C {}",
                "package p; @RestController class E {}",
                "package p; @Configuration class F {}",
                "package p; class G { @Bean H h() { return null; } }"));
    }

    /**
     * The endpoint extractor's five HTTP-verb needles ({@code GetMapping} … {@code PatchMapping})
     * cannot be isolated, and this records WHY rather than leaving a test that silently proves
     * nothing about them.
     *
     * <p>{@code SpringEndpointArtifactExtractor} skips any type without a class-level
     * {@code @Controller} or {@code @RestController} (the {@code CONTROLLER_ANNOTATIONS} gate), so
     * every file it can produce an endpoint from necessarily contains {@code Controller} —
     * {@code RestController} contains it as a substring. The two class-level needles are therefore
     * sufficient on their own and the verb needles are redundant. Redundant is not wrong: they cost
     * nothing and they keep the set readable next to {@code SHORTCUT_VERBS}. But no fixture can make
     * their removal fail, so no test here pretends otherwise.
     *
     * <p>What IS asserted: the gate that makes them redundant still holds.
     */
    @Test
    void endpointVerbNeedlesAreRedundantAndThatIsWhyTheyCannotBeIsolated(@TempDir Path dir)
            throws Exception {
        Path verbOnly = dir.resolve("VerbOnly.java");
        Files.writeString(verbOnly, "package p; class VerbOnly { @GetMapping void m() {} }");
        assertThat(new SpringEndpointArtifactExtractor().extract(dir, null, path -> true))
                .as("a mapping annotation with no class-level controller yields no endpoint — which "
                        + "is what makes Controller/RestController sufficient as needles")
                .isEmpty();

        Path controlled = dir.resolve("Controlled.java");
        Files.writeString(controlled,
                "package p; @RestController class Controlled { @GetMapping void m() {} }");
        assertThat(SourceNeedles.containsAny(controlled,
                needlesOf(SpringEndpointArtifactExtractor.class)))
                .as("and any file that CAN yield an endpoint contains a class-level needle")
                .isTrue();
    }

    /**
     * The vacuity guard for the above: a file with none of the accepted forms must NOT survive the
     * scan. Without this, a needle array containing the empty string — which matches everything —
     * would satisfy every assertion in the previous test.
     */
    @Test
    void aFileWithNoRecognisedFormIsSkippedByEveryNeedleSet(@TempDir Path dir) throws Exception {
        Path plain = dir.resolve("Plain.java");
        Files.writeString(plain, "package p; class Plain { void m() { int x = 1; } }");
        for (Class<?> extractor : List.of(SpringEndpointArtifactExtractor.class,
                SpringInjectionLinkExtractor.class, SpringHttpInvokesLinkExtractor.class,
                SpringBeanArtifactExtractor.class)) {
            assertThat(SourceNeedles.containsAny(plain, needlesOf(extractor)))
                    .as("%s must skip a file with nothing it recognises", extractor.getSimpleName())
                    .isFalse();
        }
    }

    /**
     * The behavioural half for the endpoint extractor — the same shape as
     * {@link SpringBeanNeedleSkipTest}: the non-matching file is never handed to the parser, which is
     * the whole point of the scan and is observable in the parse cache.
     */
    @Test
    void endpointExtractorNeverParsesAFileWithoutAMappingNeedle(@TempDir Path project) throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "p", "Plain.java",
                "package p; class Plain { void m() {} }");
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "p", "Api.java", """
                package p;
                import org.springframework.web.bind.annotation.RestController;
                import org.springframework.web.bind.annotation.GetMapping;
                @RestController
                class Api {
                    @GetMapping("/things")
                    String things() { return "x"; }
                }
                """);
        ExtractionContext context = new ExtractionContext(SpringAnnotationTestFixtures.profile(project),
                query -> null);
        // Feature 484 diff gate r2 (Opus): the first forRun on a run state creates the cache slot. Creating
        // it here through the test factory sizes its budget from a fixed heap, so hasSize(1) below does not
        // depend on how full this test JVM's heap happens to be (FR-005c, FR-005b).
        ParseService.forRun(context.parseRunState(), context.projectProfile(), Optional.empty(),
                Runtime.version().feature(), context.projectProfile().profileHash());

        List<Artifact> artifacts = new SpringEndpointArtifactExtractor().extract(project,
                context.projectProfile(), path -> true,
                io.effective.retrieval.javaparse.ParseService.forRun(context));

        assertThat(artifacts)
                .as("the endpoint IS found — otherwise the skip below proves nothing")
                .isNotEmpty();
        Map<?, ?> cache = context.parseRunState().get("java-parse.parse-cache");
        assertThat(cache)
                .as("exactly one file reached the parser; Plain.java was skipped on the byte scan")
                .hasSize(1);
    }
}
