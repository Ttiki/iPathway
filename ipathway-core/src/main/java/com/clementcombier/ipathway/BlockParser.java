package com.clementcombier.ipathway;

import java.util.*;
import java.util.regex.Pattern;
import static com.clementcombier.ipathway.PathwayMetadata.*;
import static com.clementcombier.ipathway.PathwayCompiler.*;

final class BlockParser {
    static final String ID = "[A-Za-z_][A-Za-z0-9_-]*";
    static final String QUOTED = "\"((?:[^\"\\\\]|\\\\[\"\\\\])*)\"";
    static final Pattern DECL = Pattern.compile("(activity|output|outcome|impact|datasource|indicator)\\s+("+ID+")(?:\\s+"+QUOTED+")?");
    static final Pattern LINK = Pattern.compile("link\\s+("+ID+")\\s*->\\s*("+ID+")");
    static final Pattern OBSERVE = Pattern.compile("observe\\s+("+ID+")\\s+using\\s+("+ID+")");
    static final Pattern PROPERTY = Pattern.compile("("+ID+")\\s*:\\s*(?:"+QUOTED+"|([^\\s\"]+))");
    static final Set<String> THEORY = Set.of("precondition","rationale","validation_question");
    static final Set<String> SOURCE = Set.of("type","connection","db","table");
    static final Set<String> MEASURE = Set.of("source","field","calculation","unit","validation_question");
    final Map<String,Node> nodes = new LinkedHashMap<>();
    final List<Edge> edges = new ArrayList<>();
    final List<Diagnostic> errors = new ArrayList<>();
    final Map<String,Declaration> declarations = new LinkedHashMap<>();
    final List<Observation> observations = new ArrayList<>();
    final Map<String,List<Attribute>> attributes = new HashMap<>();

    private static final class Frame {
        final Declaration declaration;
        final int indent;
        int childIndent = -1;
        Frame(Declaration declaration, int indent) {
            this.declaration = declaration;
            this.indent = indent;
        }
    }

    BlockParser(String source) {
        var stack = new ArrayDeque<Frame>();
        String[] lines = source.split("\\R",-1);
        for (int i=0; i<lines.length; i++) {
            String raw = stripComment(lines[i]).stripTrailing();
            if (raw.isBlank()) continue;
            String text = raw.stripLeading();
            int indent = raw.length()-text.length();
            int line = i+1;
            if (raw.substring(0,indent).contains("\t")) {
                error(line,"INDENT","Use spaces for indentation.");
                continue;
            }
            while (!stack.isEmpty() && indent <= stack.peek().indent) stack.pop();
            Frame parent = stack.peek();
            if (parent == null && indent != 0) {
                error(line,"INDENT","Indented statement needs an enclosing block.");
                continue;
            }
            if (parent != null) {
                if (parent.childIndent < 0) parent.childIndent = indent;
                if (parent.childIndent != indent) {
                    error(line,"INDENT","Align siblings at the same indentation.");
                    continue;
                }
            }
            boolean opens = text.endsWith(":");
            String head = opens ? text.substring(0,text.length()-1).stripTrailing() : text;
            Declaration declaration = null;
            var named = DECL.matcher(head);
            var link = LINK.matcher(head);
            var observe = OBSERVE.matcher(head);
            if (head.equals("accountability_ceiling") && opens && parent == null) {
                if (declarations.containsKey("@ceiling")) {
                    error(line, "DUPLICATE_CEILING", "Only one programme ceiling can be declared.");
                    continue;
                }
                declaration = new Declaration("accountability_ceiling", "@ceiling",
                        "Accountability ceiling", "", line, List.of());
            } else if (named.matches()) {
                String kind = named.group(1), id = named.group(2);
                boolean indicator = kind.equals("indicator");
                if (indicator && (parent == null || !nodes.containsKey(parent.declaration.id()))
                        || !indicator && parent != null) {
                    error(line,"OWNER","Indicators belong under nodes. Other named declarations belong at the top level.");
                    continue;
                }
                String label = named.group(3)==null ? id : decode(named.group(3));
                declaration = new Declaration(kind,id,label,parent==null ? "" : parent.declaration.id(),line,List.of());
                if (declarations.containsKey(id)) {
                    error(line,"DUPLICATE_ID","Duplicate identifier "+id);
                    continue;
                }
                if (!indicator && !kind.equals("datasource")) nodes.put(id,new Node(id,Kind.parse(kind),label,line));
            } else if (parent == null && link.matches()) {
                edges.add(new Edge(link.group(1),link.group(2),line));
                String key = link.group(1)+"->"+link.group(2);
                declaration = new Declaration("link",key,key,"",line,List.of());
            } else if (parent == null && observe.matches() && !opens) {
                observations.add(new Observation(observe.group(1),observe.group(2),line));
            } else if (parent != null && !opens) {
                readProperty(parent.declaration,text,line);
            } else {
                error(line,"SYNTAX","Expected a declaration, contribution link, or observation.");
            }
            if (declaration != null) {
                declarations.put(declaration.id(),declaration);
                attributes.put(declaration.id(),new ArrayList<>());
                if (opens) stack.push(new Frame(declaration,indent));
            }
        }
        declarations.replaceAll((id,d) -> new Declaration(d.kind(),id,d.label(),d.owner(),d.line(),attributes.get(id)));
        resolveReferences();
    }

    private void readProperty(Declaration owner,String text,int line) {
        if (text.equals("not_accountable")) {
            var entries = attributes.get(owner.id());
            if (!nodes.containsKey(owner.id())) {
                error(line, "FLAG_OWNER", "not_accountable belongs under a pathway node.");
            } else if (entries.stream().anyMatch(a -> a.key().equals("not_accountable"))) {
                error(line, "DUPLICATE_PROPERTY", "Repeated not_accountable on " + owner.id());
            } else {
                entries.add(new Attribute("not_accountable", "true", line));
            }
            return;
        }
        var property = PROPERTY.matcher(text);
        if (!property.matches()) {
            error(line,"PROPERTY","Expected key: value. Quote text containing spaces.");
            return;
        }
        String key = property.group(1);
        String value = property.group(2)==null ? property.group(3) : decode(property.group(2));
        Set<String> allowed = switch(owner.kind()) {
            case "accountability_ceiling" -> Set.of("through", "rationale");
            case "datasource" -> SOURCE;
            case "indicator" -> MEASURE;
            default -> THEORY;
        };
        var entries = attributes.get(owner.id());
        if (!allowed.contains(key) || value.isBlank()) {
            error(line,"PROPERTY","Invalid or empty property "+key+" on "+owner.kind());
        } else if (!Set.of("precondition","validation_question","through").contains(key)
                && entries.stream().anyMatch(a -> a.key().equals(key))) {
            error(line,"DUPLICATE_PROPERTY","Repeated "+key+" on "+owner.id());
        } else {
            entries.add(new Attribute(key,value,line));
        }
    }

    private void resolveReferences() {
        var ceiling = declarations.get("@ceiling");
        if (ceiling != null) {
            var endpoints = new HashSet<String>();
            for (var entry : ceiling.attributes()) {
                if (!entry.key().equals("through")) continue;
                if (!nodes.containsKey(entry.value()))
                    error(entry.line(), "CEILING_TARGET", "Expected a pathway node: " + entry.value());
                if (!endpoints.add(entry.value()))
                    error(entry.line(), "CEILING_TARGET", "Repeated ceiling endpoint: " + entry.value());
            }
            if (endpoints.isEmpty())
                error(ceiling.line(), "CEILING_TARGET", "Specify at least one through endpoint.");
        }
        var seen = new HashSet<List<String>>();
        for (var observation : observations) {
            var block = nodes.get(observation.block());
            if (block == null || block.kind()==Kind.ACTIVITY)
                error(observation.line(),"OBSERVE_TARGET","Expected an output, outcome, or impact: "+observation.block());
            checkSource(observation.datasource(),observation.line());
            if (!seen.add(List.of(observation.block(),observation.datasource())))
                error(observation.line(),"DUPLICATE_OBSERVATION","Repeated block/source attachment.");
        }
        for (var d : declarations.values()) {
            for (var a : d.attributes()) {
                if (ceiling != null && a.key().equals("not_accountable"))
                    error(a.line(), "CEILING_CONFLICT", "Use either node flags or a through ceiling.");
                if (a.key().equals("source")) checkSource(a.value(),a.line());
            }
        }
    }

    private void checkSource(String id,int line) {
        var d = declarations.get(id);
        if (d==null || !d.kind().equals("datasource"))
            error(line,"DATASOURCE","Expected a declared datasource: "+id);
    }

    private void error(int line,String code,String message) {
        errors.add(new Diagnostic(line,code,message));
    }

    private static String decode(String s) {
        return s.replace("\\\"","\"").replace("\\\\","\\");
    }

    private static String stripComment(String s) {
        boolean quoted=false;
        for (int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            if (quoted && c=='\\') i++;
            else if (c=='"') quoted=!quoted;
            else if (c=='#' && !quoted) return s.substring(0,i);
        }
        return s;
    }
}
