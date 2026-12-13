package io.effective.retrieval.plugin.mybatis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class MyBatisMapperFixture {
    public static final String STANDARD_MAPPER_DOCTYPE = """
            <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
            """;

    private final Path projectRoot;

    private MyBatisMapperFixture(Path projectRoot) {
        this.projectRoot = projectRoot;
    }

    public static MyBatisMapperFixture at(Path projectRoot) {
        return new MyBatisMapperFixture(projectRoot);
    }

    public Path mapper(String relativeMapperPath, String namespace, String body) throws IOException {
        return mapper(relativeMapperPath, namespace, body, false);
    }

    public Path mapperWithStandardDoctype(String relativeMapperPath, String namespace, String body)
            throws IOException {
        String xml = STANDARD_MAPPER_DOCTYPE + """
                <mapper namespace="%s">
                %s
                </mapper>
                """.formatted(namespace, body);
        return mapper(relativeMapperPath, namespace, xml, true);
    }

    public Path unsafeExternalEntityMapper(String relativeMapperPath) throws IOException {
        String xml = """
                <!DOCTYPE mapper [
                  <!ENTITY xxe SYSTEM "file:///etc/passwd">
                ]>
                <mapper namespace="UnsafeMapper">
                  <select id="unsafe">SELECT * FROM &xxe;</select>
                </mapper>
                """;
        return write(relativeMapperPath, xml);
    }

    public Path rawMapper(String relativeMapperPath, String xml) throws IOException {
        return write(relativeMapperPath, xml);
    }

    private Path mapper(String relativeMapperPath, String namespace, String body, boolean bodyContainsRoot)
            throws IOException {
        String xml = bodyContainsRoot ? body : """
                <mapper namespace="%s">
                %s
                </mapper>
                """.formatted(namespace, body);
        return write(relativeMapperPath, xml);
    }

    private Path write(String relativeMapperPath, String xml) throws IOException {
        Path mapper = projectRoot.resolve("src/main/resources").resolve(relativeMapperPath);
        Files.createDirectories(mapper.getParent());
        Files.writeString(mapper, xml);
        return mapper;
    }
}
