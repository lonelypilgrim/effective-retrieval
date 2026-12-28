package io.effective.retrieval.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class AgentRouteCliTest {
    private static final String HEAD = """
            {"start":"N0","goals":["N9","N8"],"generation":"v1","complete":true,"relation":"calls",
            """;
    private static final String QUERY = HEAD + """
            "rows":[["N0","N8","W1","EXACT"],["N9","N0","W2","INFERRED"]]}
            """;

    private static String call(int expected, String... rest) {
        String[] argv = new String[rest.length + 1];
        argv[0] = "agent-route";
        System.arraycopy(rest,0,argv,1,rest.length);
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(argv,null,new PrintStream(out),new PrintStream(err));
        assertThat(code).as(Arrays.toString(rest)).isEqualTo(expected);
        String result = out.toString(UTF_8);
        assertThat(err.toString(UTF_8)).doesNotContain("private");
        assertThat(result).doesNotContain("private");
        if (expected == 2) {
            assertThat(result).isEmpty();
            assertThat(err.size()).isPositive();
        } else {
            assertThat(err.size()).isZero();
            assertThat(result).startsWith("{").contains("}");
        }
        return result;
    }

    @Test
    void strictInputWithNoProject() {
        call(2);
        call(2,QUERY,QUERY);
        call(2,"private");
        call(2,"[]");
        call(2,"null");
        call(2,QUERY + " {}");
        call(2,QUERY.replace(HEAD, HEAD + "\"start\":\"private\","));
        call(2,QUERY.replace(HEAD, HEAD + "\"explanation\":{\"a\":1,\"a\":\"private\"},"));
        call(2,"--project-root","private",QUERY);
        assertThat(call(1, "{}")).contains("invalid_request").doesNotContain("path");
        assertThat(call(1,QUERY.replace("calls","private"))).contains("invalid_request");
    }

    @Test
    void limitCountsUtf8Bytes() {
        String base = QUERY.replace(HEAD,HEAD + "\"explanation\":\"privateé\",");
        String exact = base + " ".repeat(8192 - base.getBytes(UTF_8).length);
        assertThat(exact.length()).isEqualTo(8191);
        assertThat(call(0,exact)).contains("rejected","unique");
        call(2,exact+" ");
    }

    @Test
    void completeProofForEveryOutcome() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        String base = """
                {"generation":"v1","relation":"calls","start":"N0","goals":["N8","N9"],
                 "limit":3,"coverage":"supplied","explanationStatus":"unrequested",
                """;
        assertThat(json.readTree(call(0,QUERY))).isEqualTo(json.readTree(base + """
                "status":"unique","distance":1,"path":[["N0","N8","W1","EXACT"]]}
                """));
        String tie = QUERY.replace("\"N9\",\"N0\"","\"N0\",\"N9\"");
        assertThat(json.readTree(call(0,tie))).isEqualTo(json.readTree(base + """
                "status":"tied","distance":1}
                """));
        String absent = QUERY.replace("\"N0\",\"N8\"","\"N8\",\"N0\"");
        assertThat(json.readTree(call(0,absent))).isEqualTo(json.readTree(base + """
                "status":"absent"}
                """));
        String wrong = tie.replace(HEAD, HEAD + "\"explanation\":\"In this diagram, neither goal is reachable within 3 hops.\",");
        assertThat(call(0,wrong)).isEqualTo(call(0,tie).replace("unrequested","rejected"));
    }

    @Test
    void orderedStableJsonWithOrWithoutExplanation() {
        String result = call(0,QUERY);
        assertThat(result).contains("unique","unrequested","W1","EXACT","supplied").doesNotContain("W2");
        String reordered = HEAD.replace("\"N9\",\"N8\"","\"N8\",\"N9\"") + """
                "rows":[["N9","N0","W2","INFERRED"],["N0","N8","W1","EXACT"]]}
                """;
        assertThat(call(0,reordered)).isEqualTo(result);
        String text = "In this diagram, the unique shortest route takes 1 hop via W1 and uses only exact edges.";
        String request = QUERY.replace(HEAD,HEAD + "\"explanation\":\"" + text + "\",");
        assertThat(call(0,request)).contains("accepted",text);
        assertThat(call(0,request.replace("1 hop","private"))).isEqualTo(result.replace("unrequested","rejected"));
    }

    @Test
    void renderIsExplicitAndLegacyBytesRemainStable() throws Exception {
        String field = "\"render\":true,";
        String text = "In this diagram, the unique shortest route takes 1 hop via W1 and uses only exact edges.";
        String request = QUERY.replace(HEAD,HEAD + field);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var expected = json.readTree("""
                {"generation":"v1","relation":"calls","start":"N0","goals":["N8","N9"],
                 "limit":3,"coverage":"supplied","explanationStatus":"rendered",
                 "explanation":"%s","status":"unique","distance":1,"path":[["N0","N8","W1","EXACT"]]}
                """.formatted(text));
        assertThat(json.readTree(call(0,request))).isEqualTo(expected);
        call(2,request.replace(HEAD,HEAD + field));
        String full = request + " ".repeat(8192 - request.getBytes(UTF_8).length);
        assertThat(call(0,full)).isEqualTo(call(0,request));
        call(2,full+" ");
        for (String extra : new String[]{"","\"explanation\":\""+text+"\",","\"explanation\":\"private\","}) {
            String original = QUERY.replace(HEAD,HEAD + extra);
            String disabled = original.replace(HEAD,HEAD + "\"render\":false,");
            assertThat(call(0,disabled)).isEqualTo(call(0,original));
            if (!extra.isEmpty()) {
                assertThat(call(1,original.replace(HEAD,HEAD + field)))
                        .contains("invalid_request").doesNotContain("explanationStatus",text);
            }
        }
    }
}
