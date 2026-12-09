package com.clementcombier.ipathway;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PathwayDebugger {
    private final PathwayCompiler.Graph graph;
    private final String[] sourceLines;
    private final PrintStream out;
    private final Set<String> breakpoints = new LinkedHashSet<>();

    // Index of the next node to visit. Inspection commands leave it unchanged.
    private int cursor;

    public PathwayDebugger(PathwayCompiler.Graph graph, String source, PrintStream out) {
        this.graph = graph;
        this.sourceLines = source.split("\\R", -1);
        this.out = out;
    }

    public static void main(String[] args) {
        if (args.length != 1) {
            System.err.println("Usage: java PathwayDebugger FILE");
            System.exit(2);
        }

        try {
            Path file = Path.of(args[0]);
            String source = Files.readString(file, StandardCharsets.UTF_8);
            var result = PathwayCompiler.compile(source);

            if (result.graph().isEmpty()) {
                for (var diagnostic : result.diagnostics()) {
                    String location = diagnostic.line() > 0
                            ? file + ":" + diagnostic.line()
                            : file.toString();
                    System.err.printf("%s [%s] %s%n",
                            location, diagnostic.code(), diagnostic.message());
                }
                System.exit(1);
                return;
            }

            var debugger = new PathwayDebugger(
                    result.graph().orElseThrow(), source, System.out);
            var input = new BufferedReader(
                    new InputStreamReader(System.in, StandardCharsets.UTF_8));
            debugger.run(input);
        } catch (IOException | java.nio.file.InvalidPathException error) {
            System.err.println(error.getMessage());
            System.exit(2);
        }
    }

    public void run(BufferedReader input) throws IOException {
        out.printf("Loaded %d nodes. Type 'help' for commands.%n", graph.nodes().size());

        while (true) {
            out.print("ipathway> ");
            out.flush();

            String line = input.readLine();
            if (line == null) return;
            if (line.isBlank()) continue;

            try {
                if (!execute(line.strip().split("\\s+"))) return;
            } catch (IllegalArgumentException error) {
                out.println(error.getMessage());
            }
        }
    }

    private boolean execute(String[] words) {
        switch (words[0]) {
            case "help" -> {
                expect(words, 1, "help");
                out.println("""
                        nodes                    List nodes in topological order
                        show ID                  Inspect a node and its direct links
                        source ID                Show the original node declaration
                        why ID                   Trace all upstream contributions
                        effects ID               Trace all downstream contributions
                        path FROM TO             Find one shortest contribution chain
                        step                     Inspect the next node
                        break ID                 Pause when traversal reaches this node
                        clear ID                 Remove a breakpoint
                        breaks                   List breakpoints
                        continue                 Advance to the next breakpoint or the end
                        restart                  Restart traversal and keep breakpoints
                        quit                     Exit""");
            }
            case "nodes" -> {
                expect(words, 1, "nodes");
                for (String id : graph.topologicalOrder()) printNode(node(id));
            }
            case "show" -> {
                expect(words, 2, "show ID");
                var declaration = graph.metadata().declarations().get(words[1]);
                if (declaration == null) throw new IllegalArgumentException("Unknown ID: " + words[1]);
                if (graph.nodes().containsKey(words[1])) inspect(node(words[1]));
                else describe(declaration);
            }
            case "source" -> {
                expect(words, 2, "source ID");
                var selected = node(words[1]);
                int line = selected.line();
                out.printf("%4d | %s%n", line, sourceLines[line - 1]);
            }
            case "why", "effects" -> {
                expect(words, 2, words[0] + " ID");
                var selected = node(words[1]);
                boolean upstream = words[0].equals("why");
                printEdges(graph.trace(selected.id(), upstream),
                        upstream ? "No upstream contributions." : "No downstream contributions.");
            }
            case "path" -> {
                expect(words, 3, "path FROM TO");
                showPath(node(words[1]).id(), node(words[2]).id());
            }
            case "step" -> {
                expect(words, 1, "step");
                if (cursor == graph.topologicalOrder().size()) {
                    out.println("End of traversal. Use 'restart' to begin again.");
                } else {
                    inspect(node(graph.topologicalOrder().get(cursor++)));
                }
            }
            case "break" -> {
                expect(words, 2, "break ID");
                String id = node(words[1]).id();
                out.println(breakpoints.add(id)
                        ? "Breakpoint set at " + id
                        : "Breakpoint already set at " + id);
            }
            case "clear" -> {
                expect(words, 2, "clear ID");
                String id = node(words[1]).id();
                out.println(breakpoints.remove(id)
                        ? "Breakpoint removed from " + id
                        : "No breakpoint at " + id);
            }
            case "breaks" -> {
                expect(words, 1, "breaks");
                out.println(breakpoints.isEmpty()
                        ? "No breakpoints."
                        : String.join(", ", breakpoints));
            }
            case "continue" -> {
                expect(words, 1, "continue");
                continueTraversal();
            }
            case "restart" -> {
                expect(words, 1, "restart");
                cursor = 0;
                out.println("Traversal restarted.");
            }
            case "quit" -> {
                expect(words, 1, "quit");
                return false;
            }
            default -> throw new IllegalArgumentException(
                    "Unknown command '" + words[0] + "'. Type 'help'.");
        }
        return true;
    }

    private void continueTraversal() {
        var order = graph.topologicalOrder();
        while (cursor < order.size()) {
            String id = order.get(cursor++);
            if (breakpoints.contains(id)) {
                out.println("Paused at " + id);
                inspect(node(id));
                return;
            }
        }
        out.println("End of traversal. Use 'restart' to begin again.");
    }

    private void inspect(PathwayCompiler.Node selected) {
        printNode(selected);
        describe(graph.metadata().declarations().get(selected.id()));
        for (var declaration : graph.metadata().declarations().values()) {
            if (declaration.owner().equals(selected.id())) describe(declaration);
        }
        for (var observation : graph.metadata().observations()) {
            if (observation.block().equals(selected.id())) out.println("  observed using " + observation.datasource());
        }
        out.println("Direct contributions into this node");
        printEdges(graph.incoming().get(selected.id()), "None.");
        out.println("Direct contributions from this node");
        printEdges(graph.outgoing().get(selected.id()), "None.");
    }

    private void describe(PathwayMetadata.Declaration declaration) {
        out.printf("%s %s (%s, line %d)%n", declaration.kind(), declaration.id(), declaration.label(), declaration.line());
        if (!declaration.owner().isEmpty()) out.println("  owner: " + declaration.owner());
        for (var attribute : declaration.attributes())
            out.printf("  %s: %s (line %d)%n", attribute.key(), attribute.value(), attribute.line());
    }

    private void printNode(PathwayCompiler.Node node) {
        out.printf("%-9s %-20s %s  (line %d)%n",
                node.kind().keyword, node.id(), node.label(), node.line());
    }

    private void printEdges(List<PathwayCompiler.Edge> edges, String emptyMessage) {
        if (edges.isEmpty()) {
            out.println("  " + emptyMessage);
            return;
        }

        for (var edge : edges) {
            out.printf("  %s -> %s  (line %d)%n",
                    edge.from(), edge.to(), edge.line());
            var link = graph.metadata().declarations().get(edge.from() + "->" + edge.to());
            for (var attribute : link.attributes())
                out.printf("    %s: %s%n", attribute.key(), attribute.value());
        }
    }

    /**
     * Breadth-first search returns a shortest path by link count.
     * Each node is queued once, even when several branches reach it.
     */
    private void showPath(String from, String to) {
        if (from.equals(to)) {
            out.println(from + " (same node, zero links)");
            return;
        }

        var queue = new ArrayDeque<String>();
        Map<String, PathwayCompiler.Edge> predecessor = new HashMap<>();
        queue.addLast(from);
        predecessor.put(from, null);

        while (!queue.isEmpty() && !predecessor.containsKey(to)) {
            String current = queue.removeFirst();
            for (var edge : graph.outgoing().get(current)) {
                if (predecessor.containsKey(edge.to())) continue;
                predecessor.put(edge.to(), edge);
                queue.addLast(edge.to());
            }
        }

        if (!predecessor.containsKey(to)) {
            out.printf("No directed contribution path from %s to %s.%n", from, to);
            return;
        }

        var path = new ArrayList<PathwayCompiler.Edge>();
        for (String current = to; !current.equals(from); ) {
            var edge = predecessor.get(current);
            path.add(edge);
            current = edge.from();
        }

        Collections.reverse(path);
        printEdges(path, "No links.");
    }

    private PathwayCompiler.Node node(String id) {
        var selected = graph.nodes().get(id);
        if (selected == null) throw new IllegalArgumentException("Unknown node: " + id);
        return selected;
    }

    private static void expect(String[] words, int count, String usage) {
        if (words.length != count) throw new IllegalArgumentException("Usage: " + usage);
    }
}