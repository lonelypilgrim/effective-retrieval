package io.effective.retrieval.core.runtime.service;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import java.util.*;
import java.io.*;
import org.junit.jupiter.api.*;

class StreamedSourceTest {
    private final StreamedSource scan=new StreamedSource();

    private StreamedSource.Observation read(byte[] bytes,int step) throws Exception {
        var input=new ByteArrayInputStream(bytes) {
            @Override public synchronized int read(byte[] b,int off,int len) {
                assertThat(len).isBetween(1,8192);
                return super.read(b,off,Math.min(step,len));
            }
        };
        var result=scan.read(input,bytes.length);
        assertThat(input.available()).isZero();
        assertThat(result.hash()).isEqualTo(FileFactCache.contentHash(bytes));
        return result;
    }
    @Test void codePointsSurviveEverySplitAndSafetyChecksRemainExact() throws Exception {
        for(int size:List.of(1,2,3,7,8192)) {
            for(String value:List.of("A","€","π","🚀","　","A\t\r\nB","\u0301é")) {
                var result=read(value.getBytes(UTF_8),size);
                assertThat(result.safe()).isTrue();
                assertThat(result.unsupported()).isFalse();
            }
            for(String value:List.of("\0","A\b","x\u2028","x\u2029","\u200d","\u202e","x\uDB40\uDC01y")) {
                var result=read(value.getBytes(UTF_8),size);
                assertThat(result.safe()).as(value).isFalse();
            }
        }
    }

    @Test void malformedTextDoesNotStopExactByteDigest() throws Exception {
        for(byte[] prefix:List.of(new byte[]{(byte)0xc0,(byte)0x80},new byte[]{-1},new byte[]{-30,-126},
                new byte[]{(byte)0xed,(byte)0xa0,(byte)0x80},new byte[]{(byte)0xf4,(byte)0x90,(byte)0x80,(byte)0x80})) {
            assertThat(read(prefix,1).safe()).isFalse();
            byte[] input=Arrays.copyOf(prefix,90001);
            Arrays.fill(input,prefix.length,input.length,(byte)'x');
            assertThat(read(input,8192).safe()).isFalse();
            input[input.length-1]=(byte)'y';
            assertThat(read(input,8192).safe()).isFalse();
            assertThat(read("recovered".getBytes(UTF_8),2).safe()).isTrue();
        }
    }

    @Test void rawStatementWindowLimitAndCrKnowledgeCrossChunkBoundaries() throws Exception {
        for(int count:List.of(8190,8191,8192,16383)) {
            String head="a".repeat(count);
            var crlf=read((head+"\r\nx").getBytes(UTF_8),8192);
            assertThat(crlf.unsupported()).isFalse();
            assertThat(crlf.hash()).isNotEqualTo(FileFactCache.contentHash((head+"\nx").getBytes(UTF_8)));
            for(String end:List.of("\r","\rX","\r\r\n")) {
                var result=read((head+end).getBytes(UTF_8),8192);
                assertThat(result.safe()).isTrue();
                assertThat(result.unsupported()).isTrue();
            }
            assertThat(read((head+"🚀").getBytes(UTF_8),8192).safe()).isTrue();
        }
        String text="🚀".repeat(262143)+"\r\n";
        assertThat(text.length()).isEqualTo(524288);
        assertThat(read(text.getBytes(UTF_8),8192).unsupported()).isFalse();
        assertThat(read((text+"!").getBytes(UTF_8),8192).unsupported()).isTrue();
    }

    @Test void chargeExactlySixtyFourMiBAndRejectTheNextByte() throws Exception {
        var bytes="a".repeat(2<<20).getBytes(UTF_8);
        for(int i=0;i<32;i++) {
            var result=read(bytes,8192);
            assertThat(result.safe()).isTrue();
            assertThat(result.unsupported()).isTrue();
        }
        assertThat(read(new byte[0],1).safe()).isTrue();
        var one=new ByteArrayInputStream(new byte[]{1});
        assertThatThrownBy(()->scan.read(one,1)).isInstanceOf(IOException.class);
        assertThat(one.available()).isOne();
    }

    @Test void rejectShortEmptyAndOversizeAndDoNotConsumeGrowth() throws Exception {
        var input=new ByteArrayInputStream("abcd".getBytes(UTF_8));
        for(long n:List.of(0L,-1L,1L+(2<<20),Long.MAX_VALUE)) {
            assertThatThrownBy(()->scan.read(input,n)).isInstanceOf(IOException.class);
            assertThat(input.available()).isEqualTo(4);
        }
        var first=scan.read(input,3);
        assertThat(first.hash()).isEqualTo(FileFactCache.contentHash("abc".getBytes(UTF_8)));
        assertThat(input.available()).isOne();
        assertThatThrownBy(()->scan.read(input,2)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->scan.read(new InputStream(){
            public int read(){return -1;}
            public int read(byte[] b,int off,int len){return 0;}
        },1)).isInstanceOf(IOException.class);
    }

    @Test void matchWholeTextSafetyOracleAcrossMixedChunkSizes() throws Exception {
        var random=new Random(639L);
        var tokens=List.of("A","z","ß","é","λ","カ","🚀","\r","\n","\t"," ","🧑");
        for(int sample=0;sample<72;sample++) {
            var text=new StringBuilder();
            for(int i=0;i<3400;i++) text.append(tokens.get(random.nextInt(tokens.size())));
            if(sample%4==0)text.append("\u2028");
            if(sample%5==0)text.append("\u0001");
            var value=text.toString();
            var actual=read(value.getBytes(UTF_8),1024+random.nextInt(7000));
            assertThat(actual.safe()).isEqualTo(ReferenceTree.safe(value));
            if(actual.safe()) assertThat(actual.unsupported()).isEqualTo(value.replace("\r\n","\n").contains("\r"));
        }
    }

    @Test void emptyReadsStillProveEofAndCheckThePreviousDigest() throws Exception {
        var empty=read(new byte[0],1);
        assertThat(empty.safe()).isTrue();
        assertThat(empty.unsupported()).isFalse();
        assertThat(scan.read(InputStream.nullInputStream(),0,empty)).isSameAs(empty);
        var other=read(new byte[]{65},1);
        assertThatThrownBy(()->scan.read(InputStream.nullInputStream(),0,other)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->scan.read(InputStream.nullInputStream(),1)).isInstanceOf(IOException.class);
        assertThatThrownBy(()->scan.read(InputStream.nullInputStream(),-1)).isInstanceOf(IOException.class);
        var hidden=new InputStream(){ public int read(){return 0;} };
        assertThatThrownBy(()->scan.read(hidden,0,empty)).isInstanceOf(IOException.class);
    }
}
