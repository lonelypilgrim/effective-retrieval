package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.plugin.StatementProvider;
import io.effective.retrieval.core.api.plugin.StatementProvider.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class JavaInvocationWindowTest {
    StatementProvider plugin=new JavaSourceRetrievalPlugin();
    String id="java.method:p.Work#run()";
    String ask="Where do we save the image during run?";
    String source(String body) {return "package p;\nclass Work {\n void run(){\n"+body+"\n }\n}";}
    Result query(String body,String query) {return plugin.locate(id,source(body),3,query);}
    Window hit(String body) {
        var result=query(body,ask);
        assertThat(result.kind()).as(body).isEqualTo(Kind.CANDIDATE);
        return result.window();
    }
    void withheld(String body,String query) {
        var result=query(body,query);
        assertThat(result.kind()).as(body).isEqualTo(Kind.WITHHELD);
        assertThat(result.window()).isNull();
    }
    void unsupported(String text) {
        var result=plugin.locate(id,text,3,ask);
        assertThat(result.kind()).isEqualTo(Kind.UNSUPPORTED);
        assertThat(result.window()).isNull();
    }
    @Test void exactIdentityAndOwner() {
        assertThat(plugin.owns(id)).isTrue();
        assertThat(plugin.owns("java.type:p.Work")).isFalse();
        var text=source("cache.save(image);");
        assertThat(plugin.locate(id,text,4,ask).kind()).isEqualTo(Kind.UNSUPPORTED);
        assertThat(plugin.locate(id+"x",text,3,ask).kind()).isEqualTo(Kind.UNSUPPORTED);
        unsupported(text.replace("Work","Work2"));
        unsupported(text.replace("void run","void run(){} void run"));
        unsupported(text.replace("void run","void read"));
        unsupported(text.replace("void run()","void run(int image)"));
        unsupported(text.replace("cache.","= = )"));
        unsupported(text.replace("void run(){","void run(); /*").replace(" }\n}"," */\n}"));
    }
    @Test void overloadsNeverCross() {
        var text=source("cache.store(bitmap);").replace("void run","void run(int x){cache.store(other);}\n void run");
        var result=plugin.locate(id,text,4,ask);
        assertThat(result.kind()).isEqualTo(Kind.CANDIDATE);
        assertThat(result.window().line()).isEqualTo(5);
        assertThat(result.window().name()).isEqualTo("store");
        assertThat(result.window().methodEnd()).isEqualTo(6);
        assertThat(result.window().controls()).isEmpty();
        assertThat(plugin.locate(id,text,3,ask).kind()).isEqualTo(Kind.UNSUPPORTED);
    }
    @Test void physicalSplitCallWithTabs() {
        String body="\tcache\n\t\t.save(\n\t\t image);";
        for(String text:List.of(source(body),source(body).replace("\n","\r\n"))) {
            var result=plugin.locate(id,text,3,ask);
            assertThat(result.kind()).isEqualTo(Kind.CANDIDATE);
            var w=result.window();
            assertThat(w.line()).isEqualTo(5);
            assertThat(w.column()).isEqualTo(4);
            assertThat(w.start()).isEqualTo(4);
            assertThat(w.end()).isEqualTo(6);
            assertThat(w.methodEnd()).isEqualTo(7);
            assertThat(w.name()).isEqualTo("save");
        }
    }
    @Test void commentsStringsAndAssignments() {
        var w=hit("// cache.save(image);\nString s=\"cache.save(image);\";\nvar ok = cache.save(image);");
        assertThat(w.line()).isEqualTo(6);
        assertThat(w.column()).isEqualTo(16);
        assertThat(w.start()).isEqualTo(6);
        assertThat(w.end()).isEqualTo(6);
        assertThat(hit("new Object();\ncache.save(image);").line()).isEqualTo(5);
        assertThat(hit("this.image.save();").name()).isEqualTo("save");
        assertThat(hit("saveImage();").name()).isEqualTo("saveImage");
        assertThat(hit("return cache.save(image);").name()).isEqualTo("save");
        assertThat(hit("wrap(cache.save(image));").name()).isEqualTo("save");
        assertThat(hit("cache.save(this.image);").name()).isEqualTo("save");
    }
    @Test void ambiguityAndUnrelatedOccurrences() {
        for(var body:List.of("cache.save(image);cache.save(image);","// cache.save(image);",
                "cache.save(\"image\");","save(transform(image));","save(image.id);","image.id.save();",
                "cache.save(imageId);","cache.save(thumbnail);","saveImageMetadata();",
                "if(ok)cache.save(image);else other.save(image);","cache.save(/*image*/ value);",
                "var image=load();cache.save(value);","imageStore.save(thumb);","cache.save(images.size());",
                "int saveImage=0;","log(image);","cache.save(image.toString());"))
            withheld(body,ask);
    }
    @Test void controlsInsideOut() {
        var w=hit("try {\nfor (int i=0;i<5;i++) {\nif(ready)\ncache.save(image);\n}\n} finally {}");
        assertThat(w.line()).isEqualTo(7);
        assertThat(w.controls()).containsExactly(new Control("then",6),new Control("for",5),new Control("try",4));
        assertThat(hit("if(active) {} else cache.save(image);").controls()).containsExactly(new Control("else",4));
        assertThat(hit("for(var x:xs) cache.save(image);").controls()).containsExactly(new Control("foreach",4));
        assertThat(hit("while(ok) cache.save(image);").controls()).containsExactly(new Control("while",4));
        assertThat(hit("do {cache.save(image);}while(ok);").controls()).containsExactly(new Control("do",4));
        assertThat(hit("synchronized(this){cache.save(image);}").controls()).containsExactly(new Control("synchronized",4));
        assertThat(hit("try{} catch(Exception e){\ncache.save(image);}").controls()).containsExactly(new Control("catch",4));
        assertThat(hit("try{}\nfinally {\ncache.save(image);}").controls()).containsExactly(new Control("finally",5));
        assertThat(hit("if(a)if(b)if(c)if(d)cache.save(image);").controls()).hasSize(4);
    }
    @Test void conditionalAndNestedExecutionBoundaries() {
        for(var body:List.of("if(cache.save(image)){}","while(cache.save(image)){}",
                "for(;cache.save(image);){}","for(var x:cache.save(image)){}","do {}while(cache.save(image));",
                "synchronized(cache.save(image)){}","assert cache.save(image);",
                "var x=ok && cache.save(image);","var x=ok || cache.save(image);",
                "var x=ok ? cache.save(image):false;","if(a)if(b)if(c)if(d)if(e)cache.save(image);",
                "runLater(()->cache.save(image));","class T {void run(){cache.save(image);}}",
                "new Runnable(){ public void run(){cache.save(image);} };",
                "switch(a){case 1: cache.save(image);break;}","try(var x=cache.save(image)){}"))
            withheld(body,ask);
    }
    @Test void boundedPhysicalLines() {
        assertThat(hit("cache.save(\n\n\nimage);").end()).isEqualTo(7);
        withheld("cache.save(\n\n\n\nimage);",ask);
        withheld(" ".repeat(642)+"cache.save(image);",ask);
        unsupported(source(" //\u202e\ncache.save(image);"));
        unsupported(source(" //\\u0020\ncache.save(image);"));
        unsupported(source(" //\r cache.save(image);"));
        unsupported(source("\n".repeat(400)+"cache.save(image);"));
        unsupported(source("log();".repeat(256)+"cache.save(image);"));
        unsupported(source(" ".repeat(524288)));
    }
    @Test void rejectUnsupportedIntent() {
        for(var q:List.of("save","image","not save image","never save image","do not save image",
                "save image if necessary","save image unless ready","save image without backup",
                "save image only once","save image or remove","save image and write file",
                "save image before opening","save image after run","save image while saving"))
            withheld("cache.save(image);",q);
    }
    @Test void directionIsOnTheSameIdentifier() {
        var q="Where do we release the write lock during run?";
        assertThat(query("writeLock.unlock();",q).kind()).isEqualTo(Kind.CANDIDATE);
        assertThat(query("locks.writeLock().unlock();",q).kind()).isEqualTo(Kind.CANDIDATE);
        assertThat(query("readLock.unlock();writeLock.unlock();",q).window().name()).isEqualTo("unlock");
        for(var bad:List.of("readLock.unlock();","lock.unlock(write);","lock.unlock();","readWriteLock.unlock();",
                "writeBuffer.unlock(lock);","lock.unlock(readBuffer);","a.writeLock.unlock();b.writeLock.unlock();"))
            withheld(bad,q);
    }
    @Test void trailingDirectionMustMatchTheObject() {
        for(var verb:List.of("release","free","unlock")) {
            for(var direction:List.of("read","write")) {
                var gerund=direction.equals("read")?"reading":"writing";
                var wrong=direction.equals("read")?"write":"read";
                var q="Where do we "+verb+" the lock for "+gerund+" during run?";
                var right=direction+"Lock.unlock();";
                var opposite=wrong+"Lock.unlock();";
                assertThat(query(right,q).kind()).isEqualTo(Kind.CANDIDATE);
                assertThat(query(right,q).window().name()).isEqualTo("unlock");
                assertThat(query(right,q).window().line()).isEqualTo(4);
                withheld(opposite,q);
                withheld("lock.unlock();",q);
                withheld("readWriteLock.unlock();",q);
                withheld("lock.unlock("+direction+");",q);
                withheld("lock.unlock("+direction+"Buffer);",q);
                withheld(right,"Where do we "+verb+" the "+direction+" lock for "+wrong+"?");
                withheld(opposite,"Where do we "+verb+" the "+direction+" lock for "+wrong+"?");
                assertThat(query(opposite+"\n"+right,q).window().line()).isEqualTo(5);
                assertThat(query(right+"\n"+opposite,q).window().line()).isEqualTo(4);
            }
        }
    }
    @Test void ambiguousLanguageAndIdentifiers() {
        withheld("cache.save(image);","save the");
        withheld("cache.save(image);","save the read");
        withheld("cache.save(image);","where do we");
        withheld("cache.save(image);","Where do we save the write image?");
        withheld("cache.save(image);","save image instead of memo");
        withheld("cache.save(image);","don't save image");
        withheld("cache.save(image);","save the image only if confirmed");
        withheld("cache.save(image);","save image until full");
        withheld("cache.save(image);","either save image or discard");
        withheld("cache.save(image);","save image provided ready");
        withheld("cache.save(image);","save image when ready");
        withheld("cache.save(image);","save image while online");
        withheld("cache.save(image);","save image not document");
        withheld("cache.save(image);","save image without confirmation");
        withheld("cache.save(image);","save image after prepare");
        withheld("cache.save(image);","save image unless ok");
        withheld("image.saved();",ask);
        withheld("image.isSaved();",ask);
        withheld("saveImageCount();",ask);
        withheld("save(image.name);",ask);
        withheld("save(imageSize);",ask);
        withheld("save(getImage());",ask);
        withheld("save(image+suffix);",ask);
        withheld("send(image.saveName());",ask);
        withheld("save((image));",ask);
        withheld("save(images[0]);",ask);
        withheld("save((Image) x);",ask);
        withheld("save(() -> image);",ask);
        withheld("save(new Image());",ask);
        assertThat(hit("cache.save(bitmap);").name()).isEqualTo("save");
        assertThat(hit("cache.save(bitmap);").controls()).isEmpty();
        assertThat(hit("repository.save(previousImage);").line()).isEqualTo(4);
        assertThat(hit("repository.save(model.image);").start()).isEqualTo(4);
    }
    @Test void controlBoundariesDoNotLeakAcrossAdjacentStatements() {
        assertThat(hit("if(ok) log();\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("if(ok) log(); else log();\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("for(;;) {break;}\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("while(ok) {break;}\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("do {}while(ok);\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("synchronized(this){}\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("try {} catch(Exception e) {}\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("try {} finally {}\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("var x= a ? 3:0;\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("assert ok;\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("var x= () -> audit();\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("new X() {};\ncache.save(image);").controls()).isEmpty();
        assertThat(hit("try {\nif(ok)\ncache.save(image);\n} finally {}").controls())
                .containsExactly(new Control("then",5),new Control("try",4));
        assertThat(hit("if(ok) {\ntry {}catch(Exception e){\ncache.save(image);\n}\n}").controls())
                .containsExactly(new Control("catch",5),new Control("then",4));
    }
    @Test void explicitStreamDirectionNeverMatchesTheOpposite() {
        for(String q:List.of("close input","close input stream","close stream for reading","close stream for input",
                "close read stream","close stream for input during shutdown")) {
            withheld("output.close();",q);
            withheld("outputStream.close();",q);
            withheld("writeStream.close();",q);
            withheld("readWriteStream.close();",q);
            withheld("outputInputStream.close();",q);
            withheld("stream.close();",q);
        }
        for(String q:List.of("close output","close output stream","close stream for writing","close stream for output",
                "close write stream","close stream for output during shutdown")) {
            withheld("input.close();",q);
            withheld("inputStream.close();",q);
            withheld("readStream.close();",q);
            withheld("writeReadStream.close();",q);
            withheld("inputOutputStream.close();",q);
            withheld("stream.close();",q);
        }
        assertThat(query("input.close();","close input").kind()).isEqualTo(Kind.CANDIDATE);
        assertThat(query("output.close();","close output").kind()).isEqualTo(Kind.CANDIDATE);
        assertThat(query("readStream.close();","close stream for reading").kind()).isEqualTo(Kind.CANDIDATE);
        assertThat(query("writeStream.close();","close stream for writing").kind()).isEqualTo(Kind.CANDIDATE);
        assertThat(query("output.close();","close stream").kind()).isEqualTo(Kind.CANDIDATE);
        assertThat(query("input.close();","close stream").kind()).isEqualTo(Kind.CANDIDATE);
        withheld("input.close();","close input for writing");
        withheld("output.close();","close output for reading");
        withheld("inputStream.close();","close input stream for output");
        withheld("outputStream.close();","close output stream for input");
        withheld("buffer.clear();","clear buffer for writing");
        withheld("readBuffer.clear();","clear buffer for writing");
        withheld("buffer.clear(read);","clear buffer for reading");
    }
}
