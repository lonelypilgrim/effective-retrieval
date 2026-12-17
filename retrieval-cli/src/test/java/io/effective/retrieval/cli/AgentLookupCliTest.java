package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import com.fasterxml.jackson.databind.ObjectMapper;

class AgentLookupCliTest {
    @ParameterizedTest
    @ValueSource(strings={"[]","null","true","no","{} {}","{\"query\":\"a\",\"query\":\"b\"}"})
    void badInputFailsBeforeSession(String arg) {
        var out=new ByteArrayOutputStream();
        var err=new ByteArrayOutputStream();
        var facade=RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.withPlugins(List.of()));
        try {
            int code=JavaRetrievalCli.execute(new String[]{"agent-lookup",arg},facade,
                    new PrintStream(out),new PrintStream(err));
            assertThat(code).isEqualTo(2);
            assertThat(out.size()).isZero();
            assertThat(err.toString().trim()).isEqualTo("Expected one JSON object");
        } finally { facade.close(); }
    }

    @ParameterizedTest
    @ValueSource(strings={"root","verification","inline"})
    void rejectsUnknownFieldsOnSharedRoute(String key) throws Exception {
        var out=new ByteArrayOutputStream();
        var err=new ByteArrayOutputStream();
        var facade=RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.withPlugins(List.of()));
        try {
            String input=new ObjectMapper().writeValueAsString(Map.of("query","Foo",key,key.equals("root")?"/other":key.equals("inline")?true:"sites"));
            int code=JavaRetrievalCli.execute(new String[]{"agent-lookup",input},facade,
                    new PrintStream(out),new PrintStream(err));
            assertThat(code).isOne();
            assertThat(err.size()).isZero();
            var reply=new ObjectMapper().readTree(out.toByteArray());
            assertThat(reply.path("error").asText()).isEqualTo("invalid_request");
            assertThat(reply.path("status").asText()).isEqualTo("error");
            assertThat(reply.path("next").asText()).isNotBlank();
            assertThat(reply.has("generation")).isFalse();
            assertThat(reply.has("root")).isFalse();
        } finally { facade.close(); }
    }
}
