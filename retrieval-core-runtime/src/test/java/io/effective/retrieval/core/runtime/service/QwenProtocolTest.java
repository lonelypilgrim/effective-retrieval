package io.effective.retrieval.core.runtime.service;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QwenProtocolTest {
    final ObjectMapper mapper=new ObjectMapper();
    final List<String> tokens=new ArrayList<>();
    final List<List<String>> batches=new ArrayList<>();
    static final String PREFIX="Instruct: Retrieve Java code implementing the requested behavior\nQuery: ";
    static final String PATH="/v1/embeddings";

    JsonNode read(byte[] bytes) {
        try {return mapper.readTree(bytes);}
        catch(Exception e) {throw new AssertionError(e);}
    }
    ObjectNode response(int count,int total) {
        var reply=mapper.createObjectNode();
        reply.putObject("usage").put("prompt_tokens",total);
        var rows=reply.putArray("data");
        for(int i=0;i<count;i++) {
            var row=rows.addObject().put("index",i);
            var floats=row.putArray("embedding");
            for(int j=0;j<1024;j++) floats.add(j==i?3:j==i+1?4:0);
        }
        return reply;
    }
    JsonNode fake(String path,byte[] body) {
        assertThat(body.length).isLessThanOrEqualTo(1048576);
        var input=read(body);
        if(path.equals("/tokenize")) {
            assertThat(input.path("parse_special").asBoolean()).isTrue();
            assertThat(input.path("add_special").asBoolean()).isTrue();
            String text=input.get("content").textValue();
            tokens.add(text);
            int n=text.startsWith("length-")?Integer.parseInt(text.substring(7)):1;
            return mapper.valueToTree(Map.of("tokens",Collections.nCopies(n,23)));
        }
        assertThat(path).isEqualTo(PATH);
        assertThat(input.path("model").asText()).isEqualTo("local");
        List<String> texts=new ArrayList<>();
        int total=0;
        for(var text:input.path("input")) {
            String s=text.textValue();
            texts.add(s);
            total+=s.startsWith("length-")?Integer.parseInt(s.substring(7)):1;
        }
        assertThat(texts.size()).isBetween(1,16);
        assertThat(total).isBetween(1,8192);
        batches.add(texts);
        return response(texts.size(),total);
    }
    final QwenProtocol encoder=new QwenProtocol(this::fake);
    void error(String code,Runnable action) {
        var failure=assertThrows(LocalEmbeddings.Failure.class,action::run);
        assertThat(failure.getMessage()).isEqualTo(code);
        assertThat(failure.getCause()).isNull();
        assertThat(failure.getSuppressed()).isEmpty();
    }
    @Test void noPromptForDocumentsAndOneExactQueryPrefix() {
        var result=encoder.encode(List.of("short","long document","中"),List.of("find","scan"));
        assertThat(tokens).containsExactly("short","long document","中",PREFIX+"find",PREFIX+"scan");
        assertThat(batches).containsExactly(List.of("long document","short","中"),List.of(PREFIX+"find"),List.of(PREFIX+"scan"));
        assertThat(result).hasSize(5);
        assertThat(result.get(0).values()[0]).isZero();
        assertThat(result.get(0).values()[1]).isEqualTo(0.6f);
        assertThat(result.get(1).values()[0]).isEqualTo(0.6f);
        assertThat(result.get(2).values()[2]).isEqualTo(0.6f);
        assertThat(result.get(3).values()[1]).isEqualTo(0.8f);
        assertThat(result.get(4).values()[2]).isZero();
        for(var vector:result) {
            assertThat(vector.tokens()).isOne();
            assertThat(vector.values()).hasSize(1024);
            double square=0;
            for(float f:vector.values()) square+=f*f;
            assertThat(Math.abs(square-1)).isLessThan(0.001);
            assertThat(vector.toString()).doesNotContain("short","document","find","scan","0.6","0.8");
        }
    }
    @Test void serializedOverflowAndByteLimits() {
        assertThat(encoder.encode(List.of("a".repeat(262144)),List.of("b".repeat(4096)))).hasSize(2);
        for(String tooLong:List.of("a".repeat(262145),"🚀".repeat(65537),"\u0001".repeat(262144))) {
            error("input_limit",()->encoder.encode(List.of(tooLong),List.of()));
        }
        for(String bad:List.of("x".repeat(4097),"あ".repeat(1366),"","   ","\ud800")) {
            error("input_limit",()->encoder.encode(List.of(),List.of(bad)));
        }
        assertThat(batches).hasSize(2);
        batches.clear();
        var reply=encoder.encode(Collections.nCopies(4,"\u0001".repeat(100000)),List.of());
        assertThat(reply).hasSize(4);
        assertThat(batches).hasSize(4);
        for(var batch:batches) assertThat(batch).hasSize(1);
    }
    @Test void strictPreflightBeforeAnyEmbedding() {
        error("input_limit",()->encoder.encode(List.of("ok","length-8193"),List.of()));
        assertThat(tokens).containsExactly("ok","length-8193");
        assertThat(batches).isEmpty();
        error("input_limit",()->encoder.encode(List.of("ok"),Collections.nCopies(129,"q")));
        error("input_limit",()->encoder.encode(Collections.nCopies(20001,"ok"),List.of()));
        assertThat(batches).isEmpty();
        var vector=encoder.encode(List.of("length-8192"),List.of()).getFirst();
        assertThat(vector.tokens()).isEqualTo(8192);
        assertThat(batches).containsExactly(List.of("length-8192"));
    }
    @Test void batchSizeAndTokenSplits() {
        var inputs=new ArrayList<>(Collections.nCopies(16,"length-2048"));
        inputs.add("length-4097");
        var result=encoder.encode(inputs,List.of());
        assertThat(result).hasSize(17);
        for(int i=0;i<16;i++) assertThat(result.get(i).tokens()).isEqualTo(2048);
        assertThat(result.getLast().tokens()).isEqualTo(4097);
        assertThat(batches).hasSize(5);
        for(int i=0;i<4;i++) assertThat(batches.get(i)).hasSize(4);
        assertThat(batches.getLast()).hasSize(1);
        batches.clear();
        assertThat(encoder.encode(Collections.nCopies(33,"hello"),List.of())).hasSize(33);
        assertThat(batches).hasSize(3);
        assertThat(batches.getFirst()).hasSize(16);
        assertThat(batches.get(1)).hasSize(16);
        assertThat(batches.getLast()).hasSize(1);
    }
    @Test void refuseMalformedTokenListsAndContext() {
        for(Object bad:List.of("a",true,List.of(),List.of("1"),List.of(1.0),List.of(Integer.MAX_VALUE+1L))) {
            var client=new QwenProtocol((p,b)->mapper.valueToTree(Map.of("tokens",bad)));
            error("invalid_response",()->client.count("hello"));
        }
        for(Object bad:List.of("8192",8191,0,false,8192.0,Long.MAX_VALUE)) {
            var client=new QwenProtocol((p,b)->mapper.valueToTree(Map.of("default_generation_settings",Map.of("n_ctx",bad))));
            error("invalid_response",client::context);
        }
        var valid=new QwenProtocol((p,b)->{
            assertThat(p).isEqualTo("/props");
            assertThat(b).isNull();
            return mapper.valueToTree(Map.of("default_generation_settings",Map.of("n_ctx",8192)));
        });
        valid.context();
    }
    @Test void rejectMalformedIndexAndAccounting() {
        for(Object value:List.of(true,"0",-1,2,0.0,Long.MAX_VALUE)) {
            var reply=response(2,2);
            ((ObjectNode)reply.at("/data/0")).set("index",mapper.valueToTree(value));
            error("invalid_response",()->QwenProtocol.decode(reply,List.of(1,1)));
        }
        for(Object value:List.of("2",true,1,3,2.0,Long.MAX_VALUE)) {
            var reply=response(2,2);
            ((ObjectNode)reply.get("usage")).set("prompt_tokens",mapper.valueToTree(value));
            error("invalid_response",()->QwenProtocol.decode(reply,List.of(1,1)));
        }
        var duplicate=response(2,2);
        ((ObjectNode)duplicate.at("/data/1")).put("index",0);
        error("invalid_response",()->QwenProtocol.decode(duplicate,List.of(1,1)));
        error("invalid_response",()->QwenProtocol.decode(response(1,2),List.of(1,1)));
        error("invalid_response",()->QwenProtocol.decode(response(3,2),List.of(1,1)));
        error("invalid_response",()->QwenProtocol.decode(response(0,2),List.of(1,1)));
        error("invalid_response",()->QwenProtocol.decode(mapper.createObjectNode(),List.of(1)));
        error("invalid_response",()->QwenProtocol.decode(mapper.createArrayNode(),List.of(1)));
    }
    @Test void rejectMalformedAndNonFiniteVectors() {
        for(Object bad:List.of("0",true,Double.NaN,Double.NEGATIVE_INFINITY,Double.MAX_VALUE,Map.of())) {
            var reply=response(1,2);
            ((ArrayNode)reply.at("/data/0/embedding")).set(15,(JsonNode)mapper.valueToTree(bad));
            error("invalid_response",()->QwenProtocol.decode(reply,List.of(2)));
        }
        for(int n:List.of(0,1,1023,1024,1025)) {
            var reply=response(1,1);
            ((ObjectNode)reply.at("/data/0")).set("embedding",mapper.valueToTree(Collections.nCopies(n,0)));
            error("invalid_response",()->QwenProtocol.decode(reply,List.of(1)));
        }
    }

    @Test void measuredBatchRestoresIdsWithoutSecondTokenizerPass() {
        var result=encoder.documents(List.of("short","length-7000","length-3000"),List.of(1,7000,3000));
        assertThat(tokens).isEmpty();
        assertThat(batches).containsExactly(List.of("length-7000"),List.of("length-3000","short"));
        assertThat(result).hasSize(3);
        assertThat(result.get(0).tokens()).isEqualTo(1);
        assertThat(result.get(1).tokens()).isEqualTo(7000);
        assertThat(result.get(2).tokens()).isEqualTo(3000);
        assertThat(result.get(0).values()[0]).isZero();
        assertThat(result.get(1).values()[0]).isEqualTo(.6f);
        assertThat(result.get(2).values()[0]).isEqualTo(.6f);
    }
    @Test void measuredBatchRejectsImpossibleValuesBeforeInference() {
        for(int count:List.of(0,8193,-1,Integer.MAX_VALUE)) {
            error("input_limit",()->encoder.documents(List.of("test"),List.of(count)));
        }
        error("input_limit",()->encoder.documents(List.of("test"),List.of()));
        error("input_limit",()->encoder.documents(List.of(),List.of(1)));
        error("input_limit",()->encoder.documents(List.of(" "),List.of(2)));
        error("input_limit",()->encoder.documents(Collections.nCopies(20001,"test"),Collections.nCopies(20001,1)));
        assertThat(tokens).isEmpty();
        assertThat(batches).isEmpty();
        error("invalid_response",()->encoder.documents(List.of("test"),List.of(7)));
    }
    @Test void singleWorkerReusedAndClosed() {
        var opens=new AtomicInteger();
        var closes=new AtomicInteger();
        var checks=new AtomicInteger();
        var fixture=new BehaviorEncoder.Worker() {
            public QwenProtocol protocol(){
                return new QwenProtocol((path,body)->path.equals("/props")?
                        mapper.valueToTree(Map.of("default_generation_settings",Map.of("n_ctx",8192))):fake(path,body));
            }
            public void alive(){checks.incrementAndGet();}
            public void close(){closes.incrementAndGet();}
        };
        java.util.function.Supplier<BehaviorEncoder.Worker> factory=()->{
            opens.incrementAndGet();
            return fixture;
        };
        try(var idle=new BehaviorEncoder(factory)) {
            assertThat(opens.get()).isZero();
        }
        assertThat(closes.get()).isZero();
        try(var session=new BehaviorEncoder(factory)) {
            assertThat(session.count("short")).isOne();
            assertThat(session.count("length-8")).isEqualTo(8);
            assertThat(session.encode(List.of("short","length-8"),List.of(1,8))).hasSize(2);
            assertThat(opens.get()).isOne();
            assertThat(checks.get()).isEqualTo(3);
            assertThat(closes.get()).isZero();
        }
        assertThat(closes.get()).isOne();
        assertThat(tokens).containsExactly("short","length-8");
        assertThat(batches).containsExactly(List.of("length-8","short"));
    }
    @Test void lateCancellationBeforeNativeStage() {
        try(var session=new BehaviorEncoder((Runnable)()->{throw new LocalEmbeddings.Failure("cancelled");})) {
            error("cancelled",()->session.count("test"));
            error("cancelled",()->session.encode(List.of("test"),List.of(1)));
        }
    }
}
