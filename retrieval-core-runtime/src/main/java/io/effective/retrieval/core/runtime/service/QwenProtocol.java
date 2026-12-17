package io.effective.retrieval.core.runtime.service;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;

/** Same pinned llama.cpp tokenizer for preflight and inference. No implicit truncation. */
record QwenProtocol(Exchange wire) implements EmbeddingRuntime.Session {
    interface Exchange {JsonNode call(String path,byte[] payload);}
    static final String PREFIX="Instruct: Retrieve Java code implementing the requested behavior\nQuery: ";
    static final int MAX=1<<20;
    static final int WINDOW=8192;
    static final int WIDTH=1024;
    private static final ObjectMapper JSON=new ObjectMapper();
    private static void valid(boolean ok) {if (!ok) throw new Failure("invalid_response");}
    static void limit(boolean ok) {if (!ok) throw new Failure("input_limit");}
    private static byte[] json(Object value) {
        try {return JSON.writeValueAsBytes(value);}
        catch(Exception e) {throw new Failure("input_limit");}
    }
    private static int integer(JsonNode n) {
        valid(n.isIntegralNumber() && n.canConvertToInt());
        return n.intValue();
    }
    public void context() {
        valid(integer(wire.call("/props",null).at("/default_generation_settings/n_ctx"))>=WINDOW);
    }
    private static int bytes(String text,int max) {
        limit(text!=null && !text.isBlank() && text.length()<=max && UTF_8.newEncoder().canEncode(text));
        int length=text.getBytes(UTF_8).length;
        limit(length<=max);
        return length;
    }
    public int count(String text) {
        bytes(text,262144);
        byte[] input=json(Map.of("content",text,"parse_special",true,"add_special",true));
        limit(input.length<=MAX);
        JsonNode tokens=wire.call("/tokenize",input).path("tokens");
        valid(tokens.isArray() && !tokens.isEmpty());
        for(var token:tokens) valid(integer(token)>=0);
        return tokens.size();
    }
    public List<Vector> encode(List<String> documents,List<String> queries) {
        limit(documents.size()<=20000 && queries.size()<=128);
        int left=64<<20;
        var inputs=new ArrayList<String>();
        var lengths=new ArrayList<Integer>();
        for(String text:documents) {
            int size=bytes(text,262144);
            limit((left-=size)>=0);
            lengths.add(size);
            inputs.add(text);
        }
        for(String text:queries) {
            bytes(text,4096);
            inputs.add(PREFIX+text);
        }
        var counts=new ArrayList<Integer>();
        for(String text:inputs) {
            int n=count(text);
            limit(n<=WINDOW);
            counts.add(n);
        }
        return measured(inputs,counts,documents.size(),lengths);
    }
    private List<Vector> measured(List<String> inputs,List<Integer> counts,int documents,List<Integer> lengths) {
        Vector[] result=new Vector[inputs.size()];
        List<Integer> order=new ArrayList<>();
        for(int i=0;i<documents;i++) order.add(i);
        order.sort(Comparator.<Integer>comparingInt(lengths::get).reversed());
        for(int start=0;start<documents;) {
            int end=start,size=0;
            while(end<documents && end-start<16) {
                int next=json(inputs.get(order.get(end))).length+1;
                if (end>start && size+next>524160) break;
                size+=next;
                end++;
            }
            send(inputs,counts,order.subList(start,end),result);
            start=end;
        }
        for(int i=documents;i<inputs.size();i++) send(inputs,counts,List.of(i),result);
        return List.of(result);
    }
    private void send(List<String> inputs,List<Integer> counts,List<Integer> indexes,Vector[] result) {
        var prompts=indexes.stream().map(inputs::get).toList();
        var sizes=indexes.stream().map(counts::get).toList();
        byte[] payload=json(Map.of("model","local","input",prompts));
        if (sizes.stream().mapToInt(Integer::intValue).sum()>WINDOW || payload.length>MAX) {
            limit(indexes.size()>1);
            int mid=indexes.size()/2;
            send(inputs,counts,indexes.subList(0,mid),result);
            send(inputs,counts,indexes.subList(mid,indexes.size()),result);
            return;
        }
        var batch=decode(wire.call("/v1/embeddings",payload),sizes);
        for(int i=0;i<batch.size();i++) result[indexes.get(i)]=batch.get(i);
    }
    static List<Vector> decode(JsonNode reply,List<Integer> sizes) {
        valid(integer(reply.at("/usage/prompt_tokens"))==sizes.stream().mapToInt(Integer::intValue).sum());
        var rows=reply.path("data");
        valid(rows.isArray() && rows.size()==sizes.size());
        var result=new ArrayList<Vector>();
        for(int i=0;i<sizes.size();i++) {
            var row=rows.get(i);
            var values=row.path("embedding");
            valid(integer(row.path("index"))==i && values.isArray() && values.size()==WIDTH);
            double sum=0;
            for(var value:values) {
                valid(value.isNumber() && Double.isFinite(value.doubleValue()));
                sum+=value.doubleValue()*value.doubleValue();
            }
            valid(sum>0 && Double.isFinite(sum));
            double norm=Math.sqrt(sum);
            var data=new float[WIDTH];
            double check=0;
            for(int j=0;j<WIDTH;j++) {
                data[j]=(float)(values.get(j).doubleValue()/norm);
                check+=data[j]*data[j];
            }
            valid(Math.abs(check-1)<0.001);
            result.add(new Vector(sizes.get(i),data));
        }
        return result;
    }
    public List<Vector> documents(List<String> docs,List<Integer> counts) {
        limit(docs.size()==counts.size() && docs.size()<=20000);
        var lengths=new ArrayList<Integer>();
        int remaining=64<<20;
        for(int i=0;i<docs.size();i++) {
            int n=bytes(docs.get(i),262144);
            limit((remaining-=n)>=0 && counts.get(i)>0 && counts.get(i)<=WINDOW);
            lengths.add(n);
        }
        return measured(docs,counts,docs.size(),lengths);
    }
}
