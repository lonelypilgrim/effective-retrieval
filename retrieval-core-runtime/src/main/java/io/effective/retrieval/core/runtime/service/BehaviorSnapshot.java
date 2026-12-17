package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import java.nio.*;
import java.security.*;
import java.util.*;

/** Private cache format. No project text, paths, query embeddings or Java deserialization. */
record BehaviorSnapshot(String authority,String policy,String query,String inventory,List<Entry> entries) {
    private static final int MAGIC=0x45525632, HEADER=168, ROW=105, WIDTH=1024;
    static final int MAX=96<<20;
    BehaviorSnapshot {entries=List.copyOf(entries);}
    @Override public String toString() {return "BehaviorSnapshot";}
    record Entry(String key,String full,String alternative,int tokens,boolean switched,int used,Vector vector) {
        String selected() {return switched?alternative:full;}
        @Override public String toString() {return "Entry";}
        void validate() {
            require(tokens>0 && tokens<=1048576 && used>0 && used<=1048576);
            require(switched || tokens==used);
            require((vector==null)==(used>8192));
            if(vector==null) return;
            float[] data=vector.values();
            require(vector.tokens()==used && data.length==WIDTH);
            double sum=0;
            for(float v:data) sum+=(double)v*v;
            require(Math.abs(sum-1)<0.001);
        }
    }
    private static void require(boolean ok) {if(!ok) throw new Failure("invalid_cache");}
    private static byte[] checksum(byte[] data) {
        try {
            var md=MessageDigest.getInstance("SHA-256");
            md.update(data,36,data.length-36);
            return md.digest();
        } catch(NoSuchAlgorithmException impossible) {throw new AssertionError(impossible);}
    }
    private static void put(ByteBuffer out,String hash) {
        require(hash.length()==71 && hash.startsWith("sha256:"));
        out.put(HexFormat.of().parseHex(hash,7,71));
    }
    private static String read(ByteBuffer in) {
        byte[] value=new byte[32];
        in.get(value);
        return "sha256:"+HexFormat.of().formatHex(value);
    }
    private int size() {
        require(!entries.isEmpty() && entries.size()<=20000);
        Set<String> seen=new HashSet<>();
        int count=0;
        for(var row:entries) {
            require(seen.add(row.key));
            row.validate();
            if(row.vector!=null) count++;
        }
        require(count>0);
        return HEADER+ROW*entries.size()+count*WIDTH*4;
    }
    byte[] encode() {
        var out=ByteBuffer.allocate(size());
        out.putInt(MAGIC).position(36);
        for(String key:List.of(authority,policy,query,inventory)) put(out,key);
        out.putInt(entries.size());
        for(var e:entries) {
            for(String key:List.of(e.key,e.full,e.alternative)) put(out,key);
            out.putInt(e.tokens).put((byte)(e.switched?1:0)).putInt(e.used);
            if(e.vector!=null) for(float v:e.vector.values()) out.putFloat(v);
        }
        byte[] data=out.array();
        out.put(4,checksum(data));
        return data;
    }
    static BehaviorSnapshot decode(byte[] data) {
        try {
            require(data.length>=HEADER && data.length<=MAX);
            var in=ByteBuffer.wrap(data);
            require(in.getInt()==MAGIC && MessageDigest.isEqual(Arrays.copyOfRange(data,4,36),checksum(data)));
            in.position(36);
            String auth=read(in),profile=read(in),prompt=read(in),inventory=read(in);
            int count=in.getInt();
            require(count>0 && count<=20000 && in.remaining()>=count*ROW);
            var entries=new ArrayList<Entry>();
            for(int i=0;i<count;i++) {
                String key=read(in),full=read(in),alt=read(in);
                int tokens=in.getInt(),flag=in.get(),used=in.getInt();
                require(flag==0 || flag==1);
                Vector vector=null;
                if(used<=8192) {
                    float[] values=new float[WIDTH];
                    for(int j=0;j<WIDTH;j++) values[j]=in.getFloat();
                    vector=new Vector(used,values);
                }
                entries.add(new Entry(key,full,alt,tokens,flag==1,used,vector));
            }
            var result=new BehaviorSnapshot(auth,profile,prompt,inventory,entries);
            require(!in.hasRemaining() && result.size()==data.length);
            return result;
        } catch(BufferUnderflowException e) {throw new Failure("invalid_cache");}
    }
}
