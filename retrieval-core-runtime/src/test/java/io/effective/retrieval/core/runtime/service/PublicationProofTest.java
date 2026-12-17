package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.*;
import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class PublicationProofTest {
    @TempDir Path temp;
    Path facts;
    String digest;
    String hash;
    @BeforeEach void cache() throws Exception {
        facts=temp.toRealPath().resolve("facts.gz");
        hash=FileFactCache.contentHash("class A {}".getBytes());
        var header=Map.of("ownerGenerationId","v1","cacheSchemaVersion",FileFactCache.CACHE_SCHEMA_VERSION);
        var record=Map.of("contentHash",hash,"artifactIds",List.of("id"));
        try(var out=new GZIPOutputStream(Files.newOutputStream(facts))) {
            new ObjectMapper().writeValue(out,Map.of("header",header,"entries",Map.of("A.java",record)));
        }
        digest=IncomingEvidence.digest(facts);
    }
    @Test void eachPurposeDecodesExactlyOncePerPair() throws Exception {
        for(String purpose:List.of("strict","caller","file")) {
            var decodes=new AtomicInteger();
            for(int request=1;request<=3;request++) {
                var pair=new PublicationProof();
                for(int pass=1;pass<=2;pass++) {
                    pair.check(purpose,digest,()->{
                        if (purpose.equals("file")) {
                            var all=IncomingEvidence.verifiedFacts(facts,"v1",null,digest);
                            assertThat(all).containsOnlyKeys("A.java");
                            var entry=all.get("A.java");
                            assertThat(entry.hash()).isEqualTo(hash);
                            assertThat(entry.ids()).containsExactly("id");
                            assertThat(entry.raw()).isEmpty();
                        } else {
                            var inventory=new TreeMap<String,String>();
                            var files=IncomingEvidence.verifiedFacts(facts,"v1",inventory::put,digest);
                            assertThat(files).isEmpty();
                            assertThat(inventory).containsExactly(entry("A.java",hash));
                        }
                        decodes.incrementAndGet();
                    });
                    assertThat(decodes.get()).isEqualTo(request);
                }
                assertThatThrownBy(()->pair.check(purpose,digest,decodes::incrementAndGet)).isInstanceOf(IOException.class);
                assertThat(decodes.get()).isEqualTo(request);
            }
        }
    }

    @Test void mismatchConsumesProofWithoutRepeatingOrRetrying() throws Exception {
        for(var changed:List.of(List.of("a","bc"),List.of("ab","x"),List.of("other","c"))) {
            var pair=new PublicationProof();
            var seen=new AtomicInteger();
            pair.check("ab","c",seen::incrementAndGet);
            assertThatThrownBy(()->pair.check(changed.getFirst(),changed.getLast(),seen::incrementAndGet))
                    .isInstanceOf(IOException.class);
            assertThatThrownBy(()->pair.check("ab","c",seen::incrementAndGet)).isInstanceOf(IOException.class);
            assertThat(seen.get()).isOne();
        }
    }

    @Test void errorsNeverEstablishAProof() throws Exception {
        var pair=new PublicationProof();
        IOException failure=new IOException("synthetic");
        assertThatThrownBy(()->pair.check("file",digest,()->{throw failure;})).isSameAs(failure);
        assertThatThrownBy(()->pair.check("file",digest,()->fail("poisoned"))).isInstanceOf(IOException.class);
        var other=new PublicationProof();
        assertThatThrownBy(()->other.check("strict",digest,()->other.check("strict",digest,()->fail("reentered"))))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(()->other.check("strict",digest,()->fail("retry"))).isInstanceOf(IOException.class);
    }

    @Test void concurrentOperationsDoNotAuthorizeEachOther() throws Exception {
        var count=new AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(4)) {
            var gate=new CyclicBarrier(4);
            var futures=new ArrayList<Future<Boolean>>();
            for(String purpose:List.of("strict","file","file","strict")) {
                futures.add(pool.submit(()->{
                    var local=new PublicationProof();
                    local.check(purpose,digest,()->{
                        gate.await(10,TimeUnit.SECONDS);
                        assertThat(IncomingEvidence.verifiedFacts(facts,"v1",null,digest)).containsKey("A.java");
                        count.incrementAndGet();
                    });
                    local.check(purpose,digest,()->fail("repeated decode"));
                    return true;
                }));
            }
            for(var f:futures) assertThat(f.get(15,TimeUnit.SECONDS)).isTrue();
        }
        assertThat(count.get()).isEqualTo(4);
    }

    @Test void hashBindsAllCompressedBytesIncludingUnreadTail() throws Exception {
        var original=Files.readAllBytes(facts);
        var time=Files.getLastModifiedTime(facts);
        Files.write(facts,new byte[140000],StandardOpenOption.APPEND);
        assertThatThrownBy(()->IncomingEvidence.verifiedFacts(facts,"v1",null,digest)).isInstanceOf(Exception.class);
        String padded=IncomingEvidence.digest(facts);
        assertThat(padded).isNotEqualTo(digest);
        assertThat(IncomingEvidence.verifiedFacts(facts,"v1",null,padded)).containsKey("A.java");
        var bytes=Files.readAllBytes(facts);
        bytes[bytes.length-1]=42;
        Files.write(facts,bytes);
        Files.setLastModifiedTime(facts,time);
        assertThatThrownBy(()->IncomingEvidence.verifiedFacts(facts,"v1",null,padded)).isInstanceOf(Exception.class);
        assertThatThrownBy(()->IncomingEvidence.verifiedFacts(facts,"wrong",null,IncomingEvidence.digest(facts)))
                .isInstanceOf(Exception.class);
        try(var file=new RandomAccessFile(facts.toFile(),"rw")) {
            file.setLength((192L<<20)+1);
        }
        assertThatThrownBy(()->IncomingEvidence.verifiedFacts(facts,"v1",null,padded)).isInstanceOf(IOException.class);
        Files.write(facts,original);
        assertThat(IncomingEvidence.verifiedFacts(facts,"v1",null,digest)).containsKey("A.java");
    }

    @Test void parseFailureCannotLeakSuccessOrRetainOpenFile() throws Exception {
        var bytes=Files.readAllBytes(facts);
        for(byte[] bad:List.of(new byte[0],new byte[]{1,2,3},Arrays.copyOf(bytes,bytes.length-2))) {
            Files.write(facts,bad);
            var observed=IncomingEvidence.digest(facts);
            var pair=new PublicationProof();
            assertThatThrownBy(()->pair.check("strict",observed,
                    ()->IncomingEvidence.verifiedFacts(facts,"v1",null,observed))).isInstanceOf(Exception.class);
            assertThatThrownBy(()->pair.check("strict",observed,()->fail("no second attempt"))).isInstanceOf(IOException.class);
            Files.delete(facts);
            Files.write(facts,bytes);
            assertThat(IncomingEvidence.digest(facts)).isEqualTo(digest);
        }
    }
}
