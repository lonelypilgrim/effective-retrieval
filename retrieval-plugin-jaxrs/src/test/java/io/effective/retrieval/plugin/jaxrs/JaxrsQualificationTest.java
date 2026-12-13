package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.github.javaparser.StaticJavaParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 350 — the qualification predicate: which types are roots, which methods are designator
 * methods, which are locators, and what is excluded outright.
 */
class JaxrsQualificationTest {

    private static JaxrsQualification.Qualified qualify(String source) {
        return JaxrsQualification.qualify(StaticJavaParser.parse(source));
    }

    @Test
    @DisplayName("FR-003 — a class with a type-level @Path and a designator method is a root")
    void aClassWithTypeLevelPathAndDesignatorMethodIsARoot() {
        var qualified = qualify("""
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @GET @Path("/{id}") String getAccount(String id) { return null; }
                }
                """);

        assertThat(qualified.roots()).hasSize(1);
        JaxrsRoot root = qualified.roots().getFirst();
        assertThat(root.declaringTypeFqn()).isEqualTo("acme.AccountResource");
        assertThat(root.declaration()).isEqualTo(JaxrsRoot.Declaration.CLASS);
        assertThat(root.methods()).extracting(JaxrsDesignatorMethod::signature,
                        JaxrsDesignatorMethod::verbs)
                .containsExactly(tuple("getAccount(String)", java.util.List.of("GET")));
        assertThat(qualified.predictedEndpointCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("FR-003 — a designator method on a type with NO type-level @Path is not a root")
    void aDesignatorMethodOnATypeWithNoTypeLevelPathIsNotARoot() {
        var qualified = qualify("""
                package acme;
                class Loose {
                    @GET @Path("/x") String get() { return null; }
                }
                """);

        // v1 requires a type-level @Path. This rule is also what keeps the FR-010 same-file
        // inheritance bound narrow: an impl class carrying no @Path was never a root anyway.
        assertThat(qualified.roots()).isEmpty();
        assertThat(qualified.predictedEndpointCount()).isZero();
    }

    @Test
    @DisplayName("FR-003 — an INTERFACE carrying a type-level @Path is a root (Syncope's whole API)")
    void anInterfaceCarryingTypeLevelPathIsARoot() {
        var qualified = qualify("""
                package acme;
                @Path("/users")
                interface UserService {
                    @GET @Path("/{key}") String read(String key);
                }
                """);

        // Syncope declares 61 annotated interfaces against 3 annotated classes. Both shipped
        // extractors `continue` on isInterface(); doing that here would lose 95% of that corpus.
        assertThat(qualified.roots()).hasSize(1);
        assertThat(qualified.roots().getFirst().declaration())
                .isEqualTo(JaxrsRoot.Declaration.INTERFACE);
        assertThat(qualified.roots().getFirst().interfaceDeclared()).isTrue();
    }

    @Test
    @DisplayName("TQ-007.11 / FR-016 — a @RegisterRestClient interface yields ZERO roots")
    void aRegisterRestClientInterfaceYieldsZeroRoots() {
        var qualified = qualify("""
                package acme;
                @RegisterRestClient
                @Path("/remote")
                interface RemoteApi {
                    @GET @Path("/{id}") String fetch(String id);
                }
                """);

        // It satisfies "root + designator method" EXACTLY, which is why the exclusion has to live in
        // the predicate. Applied as a downstream filter, the census would predict this endpoint and
        // the extractor would drop it; applied in both, the totals would agree while the populations
        // differed. It is a CONSUMER of HTTP, not a server route.
        assertThat(qualified.roots()).isEmpty();
        assertThat(qualified.predictedEndpointCount()).isZero();
    }

    @Test
    @DisplayName("FR-015 — a @Path method with no designator is a locator, not an endpoint")
    void aPathMethodWithNoDesignatorIsALocator() {
        var qualified = qualify("""
                package acme;
                @Path("/accounts")
                class AccountResource {
                    @Path("/{id}/payments") Object payments(String id) { return null; }
                    @GET String list() { return null; }
                }
                """);

        assertThat(qualified.roots()).hasSize(1);
        assertThat(qualified.roots().getFirst().methods())
                .extracting(JaxrsDesignatorMethod::name).containsExactly("list");
        assertThat(qualified.locators())
                .extracting(JaxrsQualification.Locator::methodSignature)
                .containsExactly("payments(String)");
    }

    @Test
    @DisplayName("FR-013 — a method with two designators is reported as a specification error")
    void aMethodWithTwoDesignatorsIsReportedAsASpecificationError() {
        var qualified = qualify("""
                package acme;
                @Path("/x")
                class R {
                    @GET @POST String both() { return null; }
                }
                """);

        // Both are listed as written; the system never chooses. Stacking two @HttpMethod-meta
        // designators on one method is a JAX-RS spec error, not a shape to model.
        assertThat(qualified.roots().getFirst().methods().getFirst().verbs())
                .containsExactly("GET", "POST");
        assertThat(qualified.multiDesignatorMethods()).containsExactly("acme.R#both()");
    }

    @Test
    @DisplayName("FR-013a — a CUSTOM @HttpMethod designator yields zero endpoints in v1")
    void aCustomHttpMethodDesignatorYieldsZeroEndpointsInV1() {
        var qualified = qualify("""
                package acme;
                @Path("/locks")
                class LockResource {
                    @LOCK @Path("/{id}") String lock(String id) { return null; }
                }
                """);

        // TQ-007.8. Recognising @LOCK means minting THIS file's artifact from the @interface in
        // ANOTHER file, which forfeits PER_FILE_SAFE and forces a full rebuild on every incremental
        // re-index of every project. Measured: 12 usage sites, all in CXF.
        //
        // The observable outcome is ZERO endpoints. The type is still a root — it carries a
        // type-level @Path — and its method surfaces as a sub-resource LOCATOR, because from inside
        // one file `@LOCK` is indistinguishable from any other unmodelled annotation and the method
        // carries a @Path with no recognised designator. That is the honest reading: the system does
        // not claim to know @LOCK is a designator, because knowing that requires the cross-file read
        // it is refusing to do.
        assertThat(qualified.predictedEndpointCount()).isZero();
        assertThat(qualified.roots()).hasSize(1);
        assertThat(qualified.roots().getFirst().methods()).isEmpty();
        assertThat(qualified.locators())
                .extracting(JaxrsQualification.Locator::methodSignature)
                .containsExactly("lock(String)");
    }

    @Test
    @DisplayName("FR-002 — designators are recognised by their LAST name segment, so FQN usage works")
    void designatorsAreRecognisedByLastNameSegment() {
        var qualified = qualify("""
                package acme;
                @jakarta.ws.rs.Path("/x")
                class R {
                    @jakarta.ws.rs.GET String get() { return null; }
                }
                """);

        // A fully-qualified usage contains no "@GET" substring, which is also why FR-022's needle
        // set is spelled with BARE identifiers.
        assertThat(qualified.roots()).hasSize(1);
        assertThat(qualified.roots().getFirst().methods().getFirst().verbs()).containsExactly("GET");
    }

    @Test
    @DisplayName("a nested resource class gets its enclosing type in the FQN")
    void aNestedResourceClassGetsItsEnclosingTypeInTheFqn() {
        var qualified = qualify("""
                package acme;
                class Outer {
                    @Path("/inner")
                    static class Inner {
                        @GET String get() { return null; }
                    }
                }
                """);

        assertThat(qualified.roots().getFirst().declaringTypeFqn()).isEqualTo("acme.Outer.Inner");
    }

    @Test
    @DisplayName("FR-014 — a non-derivable type-level @Path still yields a root with its methods")
    void aNonDerivableTypeLevelPathStillYieldsARootWithItsMethods() {
        var qualified = qualify("""
                package acme;
                @Path(JaxrsResource.ACCOUNTS_PATH)
                class AccountResource {
                    @GET String list() { return null; }
                }
                """);

        // The handler fact is certain even when the template is not; withholding the whole root
        // would lose the endpoint entirely, which is what makes Killbill's 88.7% a diagnosed gap
        // rather than a silent one.
        assertThat(qualified.roots()).hasSize(1);
        // Feature 517: the refusal now also names its first operand, reason and line (here the whole
        // expression, unbound: the qualifier's declaration is not in this unit and no table is consulted).
        assertThat(qualified.roots().getFirst().pathValue())
                .isEqualTo(new JaxrsPathValue.NotDerivable("JaxrsResource.ACCOUNTS_PATH",
                        "JaxrsResource.ACCOUNTS_PATH", "unbound", 2));
        assertThat(qualified.predictedEndpointCount()).isEqualTo(1);
    }
}
