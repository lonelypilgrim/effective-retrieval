package io.effective.retrieval.plugin.spring;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamReader;

final class SpringXmlParserUtils {

    private SpringXmlParserUtils() {
    }

    static String attribute(XMLStreamReader reader, String localName) {
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            if (localName.equals(reader.getAttributeLocalName(i))) {
                return reader.getAttributeValue(i);
            }
        }
        return null;
    }

    static XMLInputFactory xmlInputFactory() {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        setParserProperty(factory, XMLInputFactory.SUPPORT_DTD, false);
        setParserProperty(factory, XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        setParserProperty(factory, XMLConstants.ACCESS_EXTERNAL_DTD, "");
        setParserProperty(factory, XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory;
    }

    static List<Path> xmlFiles(Path root, Path projectRoot) {
        if (!Files.exists(root)) {
            return List.of();
        }
        try (var stream = Files.walk(root)) {
            return stream.filter(path -> path.toString().endsWith(".xml"))
                    .filter(path -> !isGeneratedPath(projectRoot.relativize(path)))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }

    static String relativize(Path root, Path path) {
        Path absoluteRoot = root.toAbsolutePath().normalize();
        Path absolutePath = path.toAbsolutePath().normalize();
        if (absolutePath.startsWith(absoluteRoot)) {
            return absoluteRoot.relativize(absolutePath).toString();
        }
        return path.toString();
    }

    static boolean isGeneratedPath(Path relativePath) {
        for (Path part : relativePath) {
            if ("target".equals(part.toString())) {
                return true;
            }
        }
        return false;
    }

    static int line(XMLStreamReader reader) {
        return Math.max(1, reader.getLocation().getLineNumber());
    }

    /**
     * Reads a Spring XML file, failing as {@code Files.readAllLines} did before feature 504 on bytes
     * that are not strict UTF-8 ({@code MalformedInputException}, an {@code IOException}).
     */
    static byte[] readStrictUtf8(Path file) throws IOException {
        byte[] content = Files.readAllBytes(file);
        StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(content));
        return content;
    }

    private static void setParserProperty(XMLInputFactory factory, String name, Object value) {
        try {
            factory.setProperty(name, value);
        } catch (IllegalArgumentException ignored) {
            // Some JDK/parser combinations do not support every hardening flag.
        }
    }
}
