# iPathway language

Build with JDK 17 or later by running `./build.sh`. The library is
`build/ipathway-core.jar`. The iPathway CLI is `build/ipathway.jar`.

    java -jar build/ipathway.jar compile programme.path
    java -jar build/ipathway.jar graph programme.path > programme.dot
    java -jar build/ipathway.jar xml programme.path > programme.xml
    java -jar build/ipathway.jar debug programme.path

Use `why community` to follow contributions upstream, `effects teams` to trace
downstream, or `show team_count` to inspect the indicator declaration.
Use `help` for stepping, breakpoints, and shortest-path queries.

## Language

Declare a node with its kind, unique identifier, and optional quoted label.
The four kinds in contribution order are activity, output, outcome, and
impact. Write `link a -> b` when a contributes to b. Links connect adjacent
kinds. Every node must reach an impact, and multiple impacts may share a node.
An impact may stand alone. Forward references are resolved after parsing.

A trailing colon opens a block. Indent siblings with the same number of
spaces. Use a separate line per declaration or property. A hash starts a
comment outside quotes. See programme.path for a complete example.

Nodes and links accept rationale, precondition, and validation_question.
Preconditions and questions may repeat. Under a node, declare an indicator
with an ID, optional label, and optional properties source, field,
calculation, unit, and validation_question. Declare datasources at the top
level, optionally with type, connection, db, and table. Attach a datasource
to an output, outcome, or impact with `observe ID using SOURCE`.
Measurements and source attachments are metadata outside the contribution DAG.
Calculation values describe intended measurements. The debugger inspects
structure and declarations.

## Library

Call `com.clementcombier.ipathway.PathwayCompiler.compile(String)`. On success,
the result contains a graph with incoming/outgoing indexes, topological order,
and metadata. On failure it contains diagnostics with a source line and code.
The XML export uses the language's pathway schema, version 1.
