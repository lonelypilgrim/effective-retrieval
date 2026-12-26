package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.LinuxSourceGuard.require;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.io.*;
import java.nio.*;
import java.security.MessageDigest;
import java.util.HexFormat;

/** One bounded scan. Validate text with fixed scratch space while hashing every original byte. */
final class StreamedSource {
    record Observation(String hash,boolean safe,boolean unsupported) {}
    private int remaining=64<<20;
    private final ByteBuffer bytes=ByteBuffer.allocate(8192);
    private final CharBuffer chars=CharBuffer.allocate(8192);
    private final java.nio.charset.CharsetDecoder decoder=UTF_8.newDecoder();

    Observation read(InputStream input,long size) throws IOException {
        return read(input,size,null);
    }

    Observation read(InputStream input,long size,Observation previous) throws IOException {
        require(size>=0 && size<=Math.min(remaining,2<<20));
        if(size==0) require(input.available()==0 && input.read()==-1);
        remaining-=(int)size;
        int left=(int)size,units=0;
        boolean safe=true,bare=false,cr=false;
        MessageDigest hash;
        try { hash=MessageDigest.getInstance("SHA-256"); }
        catch(java.security.NoSuchAlgorithmException unavailable) { throw new IOException(unavailable); }
        decoder.reset();
        bytes.clear();
        while(left>0) {
            int offset=bytes.position();
            int n=input.read(bytes.array(),offset,Math.min(left,bytes.remaining()));
            require(n>0);
            hash.update(bytes.array(),offset,n);
            left-=n;
            if(previous!=null || !safe) continue;
            bytes.position(offset+n).flip();
            var result=decoder.decode(bytes,chars.clear(),left==0);
            require(!result.isOverflow());
            bytes.compact();
            if (result.isError()) {
                safe=false;
                bytes.clear();
                continue;
            }
            chars.flip();
            units+=chars.remaining();
            while(chars.hasRemaining()) {
                int code=Character.codePointAt(chars,0);
                chars.position(chars.position()+Character.charCount(code));
                if(cr && code!='\n') bare=true;
                cr=code=='\r';
                if(!ReferenceTree.safeCodePoint(code)) safe=false;
            }
        }
        String digest="sha256:"+HexFormat.of().formatHex(hash.digest());
        if (previous!=null) {
            require(digest.equals(previous.hash()));
            return previous;
        }
        return new Observation(digest,safe,bare || cr || units>524288);
    }
}
