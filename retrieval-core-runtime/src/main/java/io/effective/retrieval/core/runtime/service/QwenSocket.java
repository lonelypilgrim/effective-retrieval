package io.effective.retrieval.core.runtime.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
import static java.nio.charset.StandardCharsets.*;
import static io.effective.retrieval.core.runtime.service.QwenProtocol.MAX;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;

/** One request per connection. The server must close it. No HTTP client defaults or proxies. */
record QwenSocket(Path socket,Runnable check,long millis) implements QwenProtocol.Exchange {
    private static final ObjectMapper JSON=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int HEADER=16384;
    private static void require(boolean ok) {if (!ok) throw new Failure("invalid_response");}
    private static void bound(boolean ok,boolean measuring) {
        if (!ok) throw new Failure(measuring?"input_limit":"invalid_response");
    }
    static JsonNode parse(byte[] packet,boolean measuring) {
        try {
            String head=new String(packet,0,Math.min(packet.length,HEADER),US_ASCII);
            int end=head.indexOf("\r\n\r\n");
            require(end>0);
            String[] lines=head.substring(0,end).split("\r\n");
            require(lines[0].matches("HTTP/1\\.1 200 [ -~]+"));
            int length=-1;
            for(int i=1;i<lines.length;i++) {
                String line=lines[i];
                require(line.matches("[A-Za-z0-9-]+:[ -~]*"));
                String name=line.substring(0,line.indexOf(':'));
                require(!name.equalsIgnoreCase("Transfer-Encoding"));
                if (name.equalsIgnoreCase("Content-Length")) {
                    String value=line.substring(name.length()+1).stripLeading();
                    require(length<0 && value.matches("[1-9][0-9]{0,8}"));
                    length=Integer.parseInt(value);
                }
            }
            require(length==packet.length-end-4);
            bound(length<=MAX,measuring);
            var body=UTF_8.newDecoder().decode(ByteBuffer.wrap(packet,end+4,length));
            var value=JSON.readTree(body.toString());
            require(value.isObject());
            return value;
        } catch(IOException bad) {throw new Failure("invalid_response");}
    }
    private void poll(long deadline,boolean idle) {
        check.run();
        if (System.nanoTime()-deadline>=0) throw new Failure("timeout");
        if (idle) LockSupport.parkNanos(2_000_000L);
    }
    @Override public JsonNode call(String path,byte[] payload) {
        require(Set.of("/health","/props","/tokenize","/v1/embeddings").contains(path));
        boolean measuring=path.equals("/tokenize");
        byte[] content=payload==null?new byte[0]:payload;
        QwenProtocol.limit(content.length<=MAX);
        String header=(payload==null?"GET ":"POST ")+path+" HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                +"Content-Type: application/json\r\nContent-Length: "+content.length+"\r\n\r\n";
        long deadline=System.nanoTime()+millis*1000000;
        poll(deadline,false);
        try(var channel=SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.configureBlocking(false);
            channel.connect(UnixDomainSocketAddress.of(socket));
            while(!channel.finishConnect()) poll(deadline,true);
            for(var block:List.of(ByteBuffer.wrap(header.getBytes(US_ASCII)),ByteBuffer.wrap(content))) {
                while(block.hasRemaining()) poll(deadline,channel.write(block)==0);
            }
            var reply=new ByteArrayOutputStream();
            var buffer=ByteBuffer.allocate(32768);
            for(int n;(n=channel.read(buffer))!=-1;) {
                poll(deadline,n==0);
                bound(reply.size()+n<=MAX+HEADER,measuring);
                reply.write(buffer.array(),0,n);
                buffer.clear();
            }
            poll(deadline,false);
            return parse(reply.toByteArray(),measuring);
        } catch(IOException e) {
            check.run();
            throw new Failure("unavailable");
        }
    }
}
