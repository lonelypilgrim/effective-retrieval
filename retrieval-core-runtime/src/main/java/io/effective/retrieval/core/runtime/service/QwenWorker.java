package io.effective.retrieval.core.runtime.service;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;

/** A fresh PID and network namespace for one authorized job. */
final class QwenWorker implements BehaviorEncoder.Worker {
    private static final String BIN="llama.cpp/build/bin/";
    record Asset(String source,String name,long size,String digest) {
        private void pinned(boolean ok) {if(!ok) throw new Failure("pin_mismatch");}
        void stage(Path home,Path directory,Runnable check) throws Exception {
            Path dest=directory.resolve(name);
            try(var guard=new LinuxSourceGuard();var input=guard.untrusted(home.resolve(source))) {
                Path path=input.path();
                LinuxSourceGuard.require(Files.isRegularFile(path));
                pinned(Files.size(path)==size);
                try(var in=Files.newInputStream(path);var out=Files.newOutputStream(dest,StandardOpenOption.CREATE_NEW)) {
                    byte[] block=new byte[1<<20];
                    long total=0;
                    for(int n;(n=in.read(block))!=-1;) {
                        if(total%(4<<20)==0) check.run();
                        pinned((total+=n)<=size);
                        out.write(block,0,n);
                    }
                    pinned(total==size);
                }
            }
            var hash=MessageDigest.getInstance("SHA-256");
            try(var in=new DigestInputStream(Files.newInputStream(dest,LinkOption.NOFOLLOW_LINKS),hash)) {
                byte[] block=new byte[1<<20];
                for(int i=0;in.read(block)!=-1;i++) if(i%4==0) check.run();
            }
            pinned(HexFormat.of().formatHex(hash.digest()).equals(digest));
            Files.setPosixFilePermissions(dest,PosixFilePermissions.fromString(name.equals("llama-server")?"r-x------":"r--------"));
        }
    }
    private static Asset lib(String name,int bytes,String pin) {
        return new Asset(BIN+name+".so.1.0.0",name+".so.1",bytes,pin);
    }
    static final List<Asset> ASSETS=List.of(
        new Asset(BIN+"llama-server","llama-server",30840,"6cbb38581332f8563b7301dc9ae21032b9c7f3ad12344e14e254a61539e4d87e"),
        new Asset(BIN+"libllama-server-impl.so","libllama-server-impl.so",7945480,"135763cf4c42bb99a8c035e767da8da515e1832553794b06485bec1bc8a64da8"),
        lib("libllama-common",7037384,"7e6bb517ba30abff0c3db5d97cc3745370fa41019aa4b6f6cc28ecc3694d18ab"),
        lib("libmtmd",3002736,"1dad25a80f0f42c3348e274bfc827a889055807ad5d5c1c0962f3f9e0dcb7628"),
        lib("libllama",5620992,"bef153e56f5640a33d3d276f03705c6864a62e238dac371d4027ab39f27c689b"),
        lib("libggml",55384,"379ad9a4aacd727cef01b4253a368cd2bb81443a6f282f3801a1c5d57171472f"),
        lib("libggml-base",937600,"3c84104cbf9a6fb634a6c1ed8b3c65db9f09f3edaa0822213dc9e2d21bef99fa"),
        lib("libggml-cpu",1606448,"ec21f9c834ee5c9c36ea30ef53e35f4de47bde62391ba0c99f50d1fe859fa6ed"),
        lib("libggml-cuda",79098712,"332c0b397d2365a366cabae3e10e2b91cf84e30b4ebd46f826dc9c52b378cdc8"),
        new Asset("models/g0-488/Qwen3-Embedding-0.6B-Q8_0.gguf","weights.gguf",639150592,
                "06507c7b42688469c4e7298b0a1e16deff06caf291cf0a5b278c308249c3e439"));

    static List<String> command(Path stage,Path ipc) {
        return List.of("/usr/bin/prlimit","--as=17179869184","--core=0","--","/usr/bin/bwrap",
                "--unshare-all","--die-with-parent","--new-session","--clearenv",
                "--ro-bind","/usr","/usr","--symlink","usr/lib","/lib","--symlink","usr/lib64","/lib64",
                "--proc","/proc","--dev","/dev","--tmpfs","/tmp","--setenv","HOME","/tmp","--setenv","USER","offline",
                "--setenv","OPENBLAS_NUM_THREADS","1","--ro-bind",stage.toString(),"/binmodel","--bind",ipc.toString(),"/ipc",
                "--setenv","LD_LIBRARY_PATH","/binmodel:/usr/local/cuda-12.8/lib64","--chdir","/tmp","--",
                "/binmodel/llama-server","-m","/binmodel/weights.gguf","--offline","--device","none","-ngl","0",
                "-t","8","-tb","8","-np","1","-c","8192","-b","8192","-ub","8192",
                "--embedding","--pooling","last","--no-webui","--host","/ipc/embed.sock","--alias","local");
    }

    private final Path scratch;
    private final Runnable check;
    private Process process;
    private QwenWorker(Path scratch,Runnable check) {this.scratch=scratch; this.check=check;}
    static QwenWorker start(Path home,Path parent,Runnable check) {
        try {
            var dir=Files.createTempDirectory(parent,"er-qwen-",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            var worker=new QwenWorker(dir,check);
            boolean ready=false;
            try {
                worker.launch(home);
                ready=true;
                return worker;
            } finally {if(!ready) worker.close();}
        } catch(Failure e) {throw e;}
        catch(Exception e) {throw new Failure("unavailable");}
    }
    private void launch(Path home) throws Exception {
        check.run();
        var stage=Files.createDirectory(scratch.resolve("runtime"));
        var ipc=Files.createDirectory(scratch.resolve("ipc"));
        for(var asset:ASSETS) asset.stage(home,stage,check);
        check.run();
        process=io.effective.retrieval.core.runtime.impact.diff.ProcessLauncher.startWorker(command(stage,ipc),stage);
        await(ipc.resolve("embed.sock"),90000,this::alive);
    }
    public void alive() {alive(process,check);}
    static void alive(Process process,Runnable check) {
        check.run();
        if(!process.isAlive()) throw new Failure("unavailable");
    }
    static void await(Path socket,long millis,Runnable alive) {
        long deadline=System.nanoTime()+millis*1000000;
        while(true) {
            alive.run();
            long left=(deadline-System.nanoTime())/1000000;
            if(left<=0) throw new Failure("timeout");
            if(Files.exists(socket,LinkOption.NOFOLLOW_LINKS)) {
                try {
                    var reply=new QwenSocket(socket,alive,left).call("/health",null);
                    if("ok".equals(reply.path("status").textValue())) return;
                } catch(Failure f) {
                    if(!Set.of("unavailable","invalid_response").contains(f.getMessage())) throw f;
                }
            }
            LockSupport.parkNanos(50_000_000L);
        }
    }
    public QwenProtocol protocol() {
        return new QwenProtocol(new QwenSocket(scratch.resolve("ipc/embed.sock"),this::alive,120000));
    }
    static void erase(Path directory) throws IOException {
        try(var paths=Files.walk(directory)) {
            for(var p:paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
    static void stop(Process process) {
        boolean interrupted=Thread.interrupted();
        try {
            process.destroyForcibly();
            long deadline=System.nanoTime()+5000000000L;
            while(process.isAlive()) {
                long left=deadline-System.nanoTime();
                if(left<=0) throw new Failure("unavailable");
                try {process.waitFor(left,java.util.concurrent.TimeUnit.NANOSECONDS);}
                catch(InterruptedException stop) {interrupted=true;}
            }
        } finally {if(interrupted) Thread.currentThread().interrupt();}
    }
    @Override public void close() {
        try {
            try {if(process!=null) stop(process);}
            finally {erase(scratch);}
        } catch(Exception e) {throw new Failure("unavailable");}
    }
}
