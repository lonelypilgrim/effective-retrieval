package io.effective.retrieval.plugin.spring;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 522 (TQ-002, plan D4) — the one normaliser both sides of a Feign rendezvous go through.
 *
 * <p>Every FR-002 rule is pinned on a CLIENT spelling (a request-line path token as Feign users write it)
 * and on an ENDPOINT spelling (a stored {@code urlPatterns} entry as the JAX-RS and Spring extractors
 * compose it). The two must meet: a rule applied to one side only is a silent miss.
 */
class FeignPathsTest {

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @DisplayName("FR-002: each rule, client spelling and endpoint spelling")
    @CsvSource(delimiter = '|', value = {
            // the query is cut at the first '?'
            "/v1/runreports/{reportName}?genericResultSet=false | /v1/runreports/{}",
            "/v1/clients?offset=0&limit=10                      | /v1/clients",
            // a missing leading slash is prefixed (client side writes relative paths; server side stores bare @Path)
            "v1/clients                                          | /v1/clients",
            "clients/{clientId}                                  | /clients/{}",
            // runs of '/' collapse
            "//v1//clients///{id}                                | /v1/clients/{}",
            // a trailing '/' is dropped
            "/v1/clients/                                        | /v1/clients",
            // variable names are erased, including JAX-RS regex variables
            "/v1/clients/{clientId}/images/{imageId}             | /v1/clients/{}/images/{}",
            "/v1/clients/{id: [0-9]+}                            | /v1/clients/{}",
            "/v1/{entity: [a-z]+}/{entityId}/images              | /v1/{}/{}/images",
    })
    void eachRule(String raw, String normalised) {
        assertThat(FeignPaths.normalise(raw)).isEqualTo(normalised);
    }

    @Test
    @DisplayName("the root stays '/', and an empty path is the root")
    void rootIsKept() {
        assertThat(FeignPaths.normalise("/")).isEqualTo("/");
        assertThat(FeignPaths.normalise("//")).isEqualTo("/");
        assertThat(FeignPaths.normalise("")).isEqualTo("/");
        assertThat(FeignPaths.normalise("?q=1")).isEqualTo("/");
    }

    @Test
    @DisplayName("a regex variable with nested braces is ONE variable (brace-depth scan, not first '}')")
    void nestedBracesAreOneVariable() {
        assertThat(FeignPaths.normalise("/v1/loans/{id: [0-9]{1,3}}/charges"))
                .isEqualTo("/v1/loans/{}/charges");
    }

    @Test
    @DisplayName("an unbalanced '{' is left as written, so it matches no stored pattern")
    void unbalancedBraceStays() {
        assertThat(FeignPaths.normalise("/v1/loans/{id")).isEqualTo("/v1/loans/{id");
    }

    @Test
    @DisplayName("a {?q} template is cut at its '?', leaving a form no endpoint can share (precision-safe limit)")
    void queryTemplateLeavesANonMatchingForm() {
        String client = FeignPaths.normalise("/v1/clients{?offset,limit}");
        assertThat(client).isEqualTo("/v1/clients{");
        assertThat(client).isNotEqualTo(FeignPaths.normalise("/v1/clients"));
    }

    @Test
    @DisplayName("client and server name a variable differently and still meet; a variable never equals a literal")
    void variableNamesMeetButNeverEqualALiteral() {
        assertThat(FeignPaths.normalise("/v1/runreports/{reportName}"))
                .isEqualTo(FeignPaths.normalise("v1/runreports/{name: .+}"));
        assertThat(FeignPaths.normalise("/v1/clients/downloadtemplate"))
                .isNotEqualTo(FeignPaths.normalise("/v1/{entityPath}/downloadtemplate"));
        assertThat(FeignPaths.normalise("/v1/{entityPath}/downloadtemplate"))
                .isEqualTo("/v1/{}/downloadtemplate");
    }

    @Test
    @DisplayName("comparison is otherwise character for character: case and segment text are kept")
    void caseAndTextAreKept() {
        assertThat(FeignPaths.normalise("/V1/Clients")).isEqualTo("/V1/Clients");
        assertThat(FeignPaths.normalise("/v1/clients.json")).isEqualTo("/v1/clients.json");
    }
}
