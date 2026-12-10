package com.clementcombier.ipathway;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

public final class Main {
    private static final Set<String> COMMANDS =
            Set.of("compile", "graph", "xml", "debug");

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !COMMANDS.contains(args[0])) {
            System.err.println("Usage: ipathway compile|graph|xml|debug FILE.path");
            System.exit(2);
            return;
        }

        String command = args[0];
        Path file = Path.of(args[1]);

        if (command.equals("debug")) {
            PathwayDebugger.main(new String[] { file.toString() });
            return;
        }

        String source = Files.readString(file);
        var result = PathwayCompiler.compile(source);

        if (result.graph().isEmpty()) {
            for (var diagnostic : result.diagnostics()) {
                System.err.printf(
                        "%s:%d [%s] %s%n",
                        file,
                        diagnostic.line(),
                        diagnostic.code(),
                        diagnostic.message()
                );
            }
            System.exit(1);
            return;
        }

        var graph = result.graph().orElseThrow();

        switch (command) {
            case "compile" -> printSummary(graph);
            case "graph" -> System.out.print(new GraphOutput(graph).toDot());
            case "xml" -> writeXml(graph);
        }
    }

    private static void printSummary(PathwayCompiler.Graph graph) {
        int linkCount = graph.outgoing().values().stream()
                .mapToInt(List::size)
                .sum();

        System.out.printf(
                "Compiled %d pathway nodes and %d contribution links.%n",
                graph.nodes().size(),
                linkCount
        );

        System.out.println(
                "Topological order: " + String.join(", ", graph.topologicalOrder())
        );
    }

    private static void writeXml(PathwayCompiler.Graph graph)
            throws XMLStreamException {
        XMLStreamWriter xml = XMLOutputFactory.newFactory()
                .createXMLStreamWriter(System.out, "UTF-8");

        try {
            xml.writeStartDocument("UTF-8", "1.0");
            xml.writeStartElement("pathway");
            xml.writeAttribute("version", "1");

            for (var declaration : graph.metadata().declarations().values()) {
                xml.writeStartElement(declaration.kind());
                xml.writeAttribute("id", declaration.id());
                xml.writeAttribute("label", declaration.label());
                xml.writeAttribute("line", Integer.toString(declaration.line()));

                if (!declaration.owner().isEmpty()) {
                    xml.writeAttribute("owner", declaration.owner());
                }

                if (declaration.kind().equals("link")) {
                    String[] endpoints = declaration.id().split("->", 2);
                    xml.writeAttribute("from", endpoints[0]);
                    xml.writeAttribute("to", endpoints[1]);
                }

                for (var attribute : declaration.attributes()) {
                    xml.writeStartElement("attribute");
                    xml.writeAttribute("name", attribute.key());
                    xml.writeCharacters(attribute.value());
                    xml.writeEndElement();
                }

                xml.writeEndElement();
            }

            for (var observation : graph.metadata().observations()) {
                xml.writeEmptyElement("observe");
                xml.writeAttribute("block", observation.block());
                xml.writeAttribute("datasource", observation.datasource());
            }

            xml.writeEndElement();
            xml.writeEndDocument();
            xml.flush();
        } finally {
            xml.close();
        }
    }
}