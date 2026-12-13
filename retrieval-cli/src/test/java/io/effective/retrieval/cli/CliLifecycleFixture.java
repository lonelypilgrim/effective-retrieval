package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.lucene.index.DirectoryReader;

/** Real producer/persisted generation plus one bounded observer; no post-release read oracle. */
final class CliLifecycleFixture {
    static final String SUBJECT = "java.method:example.Orders#submit()";
    final Path root;
    final RetrievalRuntimeFactory factory;
    final String generation;

    CliLifecycleFixture(Path root) throws Exception {
        this.root = root.toAbsolutePath().normalize();
        Files.createDirectories(this.root.resolve("src/main/java/example"));
        Files.writeString(this.root.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><groupId>example</groupId>
                <artifactId>lifecycle</artifactId><version>1</version></project>
                """);
        Files.writeString(this.root.resolve("src/main/java/example/Orders.java"), """
                package example;
                public class Orders {
                    public String submit() { return normalize(); }
                    public String normalize() { return "submitted"; }
                }
                """);
        factory = RetrievalRuntimeFactory.withPlugins(List.of(new JavaSourceRetrievalPlugin()));
        RetrievalService writer = factory.create(this.root);
        try {
            var indexed = writer.indexProject(this.root);
            assertThat(indexed.freshness()).as("real fixture publishes a usable generation").isEqualTo("FRESH");
            generation = indexed.artifactGenerationId();
            assertThat(writer.getArtifact(SUBJECT)).get().extracting(a -> a.id()).isEqualTo(SUBJECT);
        } finally {
            writer.release();
        }
    }

    RetrievalCliFacade facade() {
        return RetrievalCliFacade.withRuntimeFactory(factory);
    }

    RetrievalService loadedService() {
        RetrievalService service = factory.create(root);
        try {
            assertThat(service.loadStoredIndex(root).artifactGenerationId()).isEqualTo(generation);
            return service;
        } catch (RuntimeException | Error failure) {
            service.release();
            throw failure;
        }
    }

    static RetrievalService active(RetrievalCliFacade facade) {
        return (RetrievalService) field(RetrievalCliFacade.class, facade, "activeService");
    }

    static Path activeRoot(RetrievalCliFacade facade) {
        return (Path) field(RetrievalCliFacade.class, facade, "activeReadRoot");
    }

    static DirectoryReader openReader(RetrievalService service) {
        assertThat(service.getArtifact(SUBJECT)).get().extracting(a -> a.id()).isEqualTo(SUBJECT);
        DirectoryReader reader = reader(service);
        assertThat(reader).as("known-artifact read materializes a cached reader").isNotNull();
        assertThat(reader.getRefCount()).as("the captured resource is open before the action").isPositive();
        return reader;
    }

    static DirectoryReader reader(RetrievalService service) {
        LuceneArtifactSearch search = (LuceneArtifactSearch) field(RetrievalService.class, service, "artifactSearch");
        try {
            Method observer = LuceneArtifactSearch.class.getDeclaredMethod("peekCachedReader");
            observer.setAccessible(true);
            return (DirectoryReader) observer.invoke(search);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("existing Lucene reader observer must remain accessible", failure);
        }
    }

    static void closeFacade(RetrievalCliFacade facade) throws Exception {
        assertThat(facade).as("the facade must expose its explicit owning lifecycle").isInstanceOf(AutoCloseable.class);
        ((AutoCloseable) facade).close();
    }

    static void releaseActiveAfterAssertion(RetrievalCliFacade facade) {
        RetrievalService active = active(facade);
        if (active != null) active.release();
    }

    private static Object field(Class<?> owner, Object instance, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(instance);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("lifecycle observation field: " + name, failure);
        }
    }
}
