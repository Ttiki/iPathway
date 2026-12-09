package com.clementcombier.ipathway;

import java.nio.file.*;
import javax.xml.stream.*;

public final class Main {
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !java.util.Set.of("compile","graph","xml","debug").contains(args[0])) {
            System.err.println("Usage: ipathway compile|graph|xml|debug FILE.path");
            System.exit(2);
        }
        if (args[0].equals("debug")) {
            PathwayDebugger.main(new String[]{args[1]});
            return;
        }
        var result = PathwayCompiler.compile(Files.readString(Path.of(args[1])));
        if (result.graph().isEmpty()) {
            for (var d : result.diagnostics())
                System.err.printf("%s:%d [%s] %s%n", args[1],d.line(),d.code(),d.message());
            System.exit(1);
        }
        var g = result.graph().orElseThrow();
        if (args[0].equals("compile")) {
            int links = g.outgoing().values().stream().mapToInt(java.util.List::size).sum();
            System.out.printf("Compiled %d pathway nodes and %d contribution links.%n",
                    g.nodes().size(), links);
            System.out.println("Topological order: " + String.join(", ", g.topologicalOrder()));
            return;
        }
        if (args[0].equals("graph")) {
            System.out.println("digraph pathway {");
            for (String id : g.topologicalOrder()) {
                var node=g.nodes().get(id);
                String label=node.label().replace("\\","\\\\").replace("\"","\\\"");
                System.out.printf("  \"%s\" [label=\"%s\"];%n",id,label);
                for (var edge:g.outgoing().get(id))
                    System.out.printf("  \"%s\" -> \"%s\";%n",id,edge.to());
            }
            System.out.println("}");
            return;
        }
        var x=XMLOutputFactory.newFactory().createXMLStreamWriter(System.out,"UTF-8");
        x.writeStartDocument("UTF-8","1.0");
        x.writeStartElement("pathway");
        x.writeAttribute("version","1");
        for (var d:g.metadata().declarations().values()) {
            x.writeStartElement(d.kind());
            x.writeAttribute("id",d.id());
            x.writeAttribute("label",d.label());
            x.writeAttribute("line",Integer.toString(d.line()));
            if (!d.owner().isEmpty()) x.writeAttribute("owner",d.owner());
            if (d.kind().equals("link")) {
                var ends=d.id().split("->",2);
                x.writeAttribute("from",ends[0]);
                x.writeAttribute("to",ends[1]);
            }
            for (var a:d.attributes()) {
                x.writeStartElement("attribute");
                x.writeAttribute("name",a.key());
                x.writeCharacters(a.value());
                x.writeEndElement();
            }
            x.writeEndElement();
        }
        for (var o:g.metadata().observations()) {
            x.writeEmptyElement("observe");
            x.writeAttribute("block",o.block());
            x.writeAttribute("datasource",o.datasource());
        }
        x.writeEndElement();
        x.writeEndDocument();
        x.close();
    }
}
