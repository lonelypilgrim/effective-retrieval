package io.effective.retrieval.core.runtime.service;

import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;

class QwenSocketTest {
    static final String OK="HTTP/1.1 200 OK\r\n";
    static final String LENGTH="Content-Length: ";
    static final String END="\r\n\r\n";

    byte[] envelope(String body) {
        return (OK+LENGTH+body.getBytes(UTF_8).length+END+body).getBytes(UTF_8);
    }
    void bad(String reply) {
        var error=assertThrows(Failure.class,()->QwenSocket.parse(reply.getBytes(UTF_8),false));
        assertThat(error.getMessage()).isEqualTo("invalid_response");
        assertThat(error.getCause()).isNull();
    }
    @Test void lengthIsBytesAndCaseInsensitive() {
        var msg=OK+"X-header: test\r\ncontent-length: 10"+END+"{\"x\":\"π\"}";
        var tree=QwenSocket.parse(msg.getBytes(UTF_8),false);
        assertThat(tree.path("x").textValue()).isEqualTo("π");
    }
    @Test void strictHeaders() {
        bad("");
        bad(OK);
        bad(OK+END+"{}");
        bad(OK+"Content-Length: 2\r\nContent-Length: 2"+END+"{}");
        bad(OK+"Content-Length: 2\r\nTransfer-Encoding: chunked"+END+"{}");
        bad(OK+"Content-Length: 2\r\n bad: header"+END+"{}");
        bad(OK+"Content-Length: 2\r\nbad"+END+"{}");
        bad(OK+"Content-Length: 2\r\nX: "+"a".repeat(16384)+END+"{}");
        bad("HTTP/1.1 2000 OK\r\nContent-Length: 2"+END+"{}");
        bad("HTTP/1.1 302 Found\r\nContent-Length: 2"+END+"{}");
        bad("HTTP/1.1 503 Busy\r\nContent-Length: 2"+END+"{}");
        for(String length:List.of("1","3","2 ","+2","-2","x","0002","","999999999999999")) {
            bad(OK+LENGTH+length+END+"{}");
        }
    }
    @Test void jsonMustBeOneStrictObject() {
        for(String json:List.of("null","[]","7"," ","{}{}","{}", "false","{\"x\":0,\"x\":1}","{\"k\": {\"a\":1,\"a\":2}}")) {
            if (json.equals("{}")) {
                assertThat(QwenSocket.parse(envelope(json),false).isObject()).isTrue();
                continue;
            }
            var error=assertThrows(Failure.class,()->QwenSocket.parse(envelope(json),false));
            assertThat(error.getMessage()).isEqualTo("invalid_response");
        }
        var malformed=envelope("{\"key\":\"?\"}");
        malformed[malformed.length-3]=(byte)0xff;
        assertThrows(Failure.class,()->QwenSocket.parse(malformed,true));
    }
    @Test void oversizedTokenizerResponseHasSpecificCode() {
        var oversized=envelope("{\"x\":\""+"z".repeat(1<<20)+"\"}");
        assertThat(assertThrows(Failure.class,()->QwenSocket.parse(oversized,true)).getMessage()).isEqualTo("input_limit");
        assertThat(assertThrows(Failure.class,()->QwenSocket.parse(oversized,false)).getMessage()).isEqualTo("invalid_response");
    }

    @Nested @EnabledOnOs(OS.LINUX)
    class LocalTransport {
        Path folder,path;
        ServerSocketChannel server;
        @BeforeEach void setUp() throws Exception {
            folder=Files.createTempDirectory(Path.of("/tmp"),"wire");
            path=folder.resolve("unix");
            server=ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            server.bind(UnixDomainSocketAddress.of(path));
        }
        @AfterEach void cleanup() throws Exception {
            server.close();
            Files.deleteIfExists(path);
            Files.delete(folder);
        }
        String answer(String suffix,byte[] response) throws Exception {
            try(var channel=server.accept()) {
                var data=ByteBuffer.allocate(1024);
                while(channel.read(data)>0) {
                    var text=new String(data.array(),0,data.position(),UTF_8);
                    if (text.endsWith(suffix)) {
                        for(byte b:response) channel.write(ByteBuffer.wrap(new byte[]{b}));
                        return text;
                    }
                }
                throw new AssertionError("no request");
            }
        }
        @Test void readinessContinuesPastAStartingServer() throws Exception {
            try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var responses=pool.submit(()->{
                    var status=answer(END,("HTTP/1.1 503 Starting\r\nContent-Length: 2"+END+"{}").getBytes(UTF_8));
                    var loading=answer(END,envelope("{\"status\":\"loading\"}"));
                    var ok=answer(END,envelope("{\"status\":\"ok\"}"));
                    return List.of(status,loading,ok);
                });
                var checks=new AtomicInteger();
                QwenWorker.await(path,5000,checks::incrementAndGet);
                assertThat(responses.get(1,TimeUnit.SECONDS)).hasSize(3).allMatch(s->s.startsWith("GET /health "));
                assertThat(checks.get()).isGreaterThan(3);
            } finally {server.close();}
        }
        @Test void missingSocketReportsStartupTimeout() {
            var absent=folder.resolve("missing.sock");
            var error=assertThrows(Failure.class,()->QwenWorker.await(absent,12,()->{}));
            assertThat(error.getMessage()).isEqualTo("timeout");
        }
        @Test void lossOfAuthorityDuringReadinessIsTerminal() {
            var calls=new AtomicInteger();
            var failure=assertThrows(Failure.class,()->QwenWorker.await(path,5000,()->{
                if(calls.incrementAndGet()==3) throw new Failure("revoked");
            }));
            assertThat(failure.getMessage()).isEqualTo("revoked");
            assertThat(calls.get()).isEqualTo(3);
        }
        @Test void immediateCancellationDoesNotOpenConnection() throws Exception {
            var error=assertThrows(Failure.class,()->QwenWorker.await(path,1000,()->{throw new Failure("cancelled");}));
            assertThat(error.getMessage()).isEqualTo("cancelled");
            server.configureBlocking(false);
            assertThat(server.accept()).isNull();
        }
        @Test void readinessFailurePropagatesDeadWorker() throws Exception {
            var process=new ProcessBuilder("/usr/bin/true").start();
            assertThat(process.waitFor(5,TimeUnit.SECONDS)).isTrue();
            var failure=assertThrows(Failure.class,()->QwenWorker.await(path,1000,()->QwenWorker.alive(process,()->{})));
            assertThat(failure.getMessage()).isEqualTo("unavailable");
        }
        @Test void stopReapsActiveWorker() throws Exception {
            var process=new ProcessBuilder("/usr/bin/sleep","30").start();
            try {
                assertThat(process.isAlive()).isTrue();
                QwenWorker.alive(process,()->{});
                var cancelled=assertThrows(Failure.class,()->QwenWorker.alive(process,()->{throw new Failure("cancelled");}));
                assertThat(cancelled.getMessage()).isEqualTo("cancelled");
                Thread.currentThread().interrupt();
                try {
                    QwenWorker.stop(process);
                    assertThat(Thread.currentThread().isInterrupted()).isTrue();
                } finally {Thread.interrupted();}
                assertThat(process.isAlive()).isFalse();
                QwenWorker.stop(process);
                assertThat(process.isAlive()).isFalse();
            } finally {process.destroyForcibly();}
        }
        @Test void rawPostHasNoAuthorizationOrProxy() throws Exception {
            try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var future=pool.submit(()->answer(END+"ä",envelope("{\"tokens\":[12]}")));
                var transport=new QwenSocket(path,()->{},5000);
                var result=transport.call("/tokenize","ä".getBytes(UTF_8));
                assertThat(result.at("/tokens/0").intValue()).isEqualTo(12);
                assertThat(future.get(1,TimeUnit.SECONDS)).startsWith("POST /tokenize HTTP/1.1\r\n")
                        .contains("Connection: close","Content-Length: 2","Host: localhost")
                        .doesNotContainIgnoringCase("authorization");
            }
        }
        @Test void readHealthWithoutPayload() throws Exception {
            try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var future=pool.submit(()->answer(END,envelope("{\"status\":\"ok\"}")));
                var transport=new QwenSocket(path,()->{},5000);
                var result=transport.call("/health",null);
                assertThat(result.path("status").textValue()).isEqualTo("ok");
                assertThat(future.get()).startsWith("GET /health HTTP/1.1\r\n");
            }
        }
        @Test void disconnectedSocketFailsClosed() throws Exception {
            server.close();
            var transport=new QwenSocket(path,()->{},5000);
            assertThat(assertThrows(Failure.class,()->transport.call("/props",null)).getMessage())
                    .isEqualTo("unavailable");
        }
        @Test void deadlineStopsHungServer() {
            var transport=new QwenSocket(path,()->{},20);
            assertThat(assertThrows(Failure.class,()->transport.call("/props",null)).getMessage())
                    .isEqualTo("timeout");
        }
        @Test void noProgressStillChecksGrant() {
            var checks=new AtomicInteger();
            Runnable check=()->{if(checks.incrementAndGet()==8) throw new Failure("revoked");};
            var transport=new QwenSocket(path,check,5000);
            assertThat(assertThrows(Failure.class,()->transport.call("/props",null)).getMessage())
                    .isEqualTo("revoked");
            assertThat(checks.get()).isEqualTo(8);
        }
        @Test void cannotInjectHeadersOrOtherPaths() {
            var transport=new QwenSocket(path,()->{},50);
            for(String endpoint:List.of("/","/tokenize\r\n","/v1/chat/completions")) {
                assertThat(assertThrows(Failure.class,()->transport.call(endpoint,null)).getMessage())
                        .isEqualTo("invalid_response");
            }
            assertThat(assertThrows(Failure.class,()->transport.call("/tokenize",new byte[1048577])).getMessage())
                    .isEqualTo("input_limit");
        }
    }
}
