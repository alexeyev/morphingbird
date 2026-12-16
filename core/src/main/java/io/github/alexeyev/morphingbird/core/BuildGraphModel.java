package io.github.alexeyev.morphingbird.core;

import java.io.StringReader;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reconstructs the Apertium build / runtime pipeline for a language module, so
 * the IDE can show how the pieces fit together. Two sources are combined:
 *
 * <ul>
 *   <li><b>{@code modes.xml}</b> — the <em>runtime</em> pipelines. Each
 *       {@code <mode>} is an ordered chain of {@code <program>} steps, and each
 *       step names the compiled artifact it consumes ({@code kaz.automorf.bin},
 *       {@code .deps/kaz.lexc.hfst}). This is the data flow a user actually
 *       runs with {@code apertium -d . <mode>}.</li>
 *   <li><b>{@code Makefile.am}</b> — the <em>build</em> dependencies. Rules of
 *       the form {@code target: prereqs} with a tool on the recipe line
 *       ({@code hfst-lexc}, {@code hfst-twolc}, {@code lt-comp}, {@code cg-comp})
 *       show how source files become those artifacts.</li>
 * </ul>
 *
 * <p>The result is a typed node/edge graph: {@link NodeType#SOURCE} files →
 * {@link NodeType#TOOL} compilers → {@link NodeType#ARTIFACT} binaries →
 * {@link NodeType#MODE} pipelines. It is data only (no rendering, no IntelliJ
 * dependency), so it is unit-testable against real repositories and can be
 * emitted as Mermaid/DOT or summarised as plain-language tips by callers.</p>
 */
public final class BuildGraphModel {

    public enum NodeType { SOURCE, TOOL, ARTIFACT, MODE }

    public static final class Node {
        public final String id;       // stable id (usually the file/mode name)
        public final String label;    // display label
        public final NodeType type;
        public Node(String id, String label, NodeType type) {
            this.id = id; this.label = label; this.type = type;
        }
        @Override public boolean equals(Object o) {
            return o instanceof Node && ((Node) o).id.equals(id);
        }
        @Override public int hashCode() { return id.hashCode(); }
    }

    public static final class Edge {
        public final String from;
        public final String to;
        public final String label;    // optional (e.g. the tool, or "")
        public Edge(String from, String to, String label) {
            this.from = from; this.to = to; this.label = label;
        }
    }

    public final Map<String, Node> nodes = new LinkedHashMap<>();
    public final List<Edge> edges = new ArrayList<>();
    /** Mode name -> ordered list of program step labels, for tips/summaries. */
    public final Map<String, List<String>> modePipelines = new LinkedHashMap<>();

    private void addNode(String id, String label, NodeType type) {
        nodes.putIfAbsent(id, new Node(id, label, type));
    }
    private void addEdge(String from, String to, String label) {
        if (connections.computeIfAbsent(from, k -> new LinkedHashSet<>()).add(to)) edges.add(new Edge(from, to, label));
    }

    /**
     * Builds the graph from the two declaration files. Either argument may be
     * empty/blank; whatever is available is used.
     *
     * @param modesXml   contents of {@code modes.xml}
     * @param makefile   contents of {@code Makefile.am} (or {@code Makefile})
     * @param sourceFiles bare names of the source files present in the module
     *                    (e.g. {@code apertium-kaz.kaz.lexc}); used to anchor the
     *                    build side onto real files.
     */
    public static BuildGraphModel build(String modesXml, String makefile,
                                        List<String> sourceFiles) {
        BuildGraphModel g = new BuildGraphModel();
        if (sourceFiles != null) {
            for (String s : sourceFiles) {
                // Use the same "src:" key scheme the Makefile parser uses, so a
                // pre-seeded source and a Makefile-referenced source are the
                // SAME node (otherwise "unused source" checks misfire).
                g.addNode("src:" + s, s, NodeType.SOURCE);
            }
        }
        if (makefile != null && !makefile.isBlank()) {
            g.parseMakefile(makefile);
        }
        if (modesXml != null && !modesXml.isBlank()) {
            g.parseModes(modesXml);
        }
        return g;
    }

    // ---- modes.xml -------------------------------------------------------

    private final Map<String, Set<String>> connections = new LinkedHashMap<>();
    private final Map<String, Set<String>> prerequisites = new LinkedHashMap<>();
    private final Map<String, Set<String>> modeFiles = new LinkedHashMap<>();
    private final Map<String, List<String>> exclusions = new LinkedHashMap<>();
    public final List<String> notes = new ArrayList<>();

    public Set<String> filesForMode(String mode) {
        return Set.copyOf(modeFiles.getOrDefault(mode, Set.of()));
    }

    /** Physical prerequisites, with each tool invocation kept separate. */
    public Set<String> inputsFor(String target) {
        var pending = new ArrayDeque<String>();
        var seen = new LinkedHashSet<String>();
        pending.add(target);
        while (!pending.isEmpty()) {
            for (String p : prerequisites.getOrDefault(pending.removeFirst(), Set.of()))
                if (seen.add(p)) pending.add(p);
        }
        seen.remove(target);
        return seen;
    }

    /** Only assert filters on an unavoidable preprocessing step. */
    public Map<String, List<String>> filtersFor(String target, String source) {
        var result = new LinkedHashMap<String, List<String>>();
        var inputs = inputsFor(target);
        for (var entry : exclusions.entrySet()) {
            String step = entry.getKey();
            if (!inputs.contains(step) || !prerequisites.get(step).contains(source)) continue;
            var todo = new ArrayDeque<String>();
            var seen = new LinkedHashSet<String>();
            todo.add(target);
            while (!todo.isEmpty()) {
                String name = todo.removeFirst();
                if (name.equals(step) || !seen.add(name)) continue;
                todo.addAll(prerequisites.getOrDefault(name, Set.of()));
            }
            if (!seen.contains(source)) result.put(step, entry.getValue());
        }
        return result;
    }

    public Map<String, List<String>> filters() { return java.util.Collections.unmodifiableMap(exclusions); }

    private void parseModes(String xml) {
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        var pipelines = new LinkedHashMap<String,List<String>>();
        var files = new LinkedHashMap<String,Set<String>>();
        try {
            var reader = factory.createXMLStreamReader(new StringReader(xml));
            String mode = null;
            boolean program = false;
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.END_ELEMENT) {
                    if ("program".equals(reader.getLocalName())) program = false;
                    if ("mode".equals(reader.getLocalName())) mode = null;
                }
                if (event != XMLStreamConstants.START_ELEMENT) continue;
                String name = reader.getAttributeValue(null, "name");
                if (name == null || name.isBlank()) continue;
                switch (reader.getLocalName()) {
                    case "mode" -> {
                        mode = name;
                        pipelines.put(mode, new ArrayList<>());
                        files.put(mode, new LinkedHashSet<>());
                    }
                    case "program" -> {
                        if (mode != null) pipelines.get(mode).add(name.trim());
                        program = true;
                    }
                    case "file" -> {
                        if (mode != null && program) files.get(mode).add(normalizeArtifact(name));
                    }
                }
            }
            reader.close();
        } catch (XMLStreamException e) {
            notes.add("Could not parse modes.xml. Runtime links are unavailable.");
            return;
        }
        modePipelines.putAll(pipelines);
        modeFiles.putAll(files);
        files.forEach((name, paths) -> {
            String id = "mode:" + name;
            addNode(id, name, NodeType.MODE);
            for (String path : paths) {
                var type = looksLikeSource(path) ? NodeType.SOURCE : NodeType.ARTIFACT;
                addNode(nodeKey(type, path), path, type);
                addEdge(nodeKey(type, path), id, "");
            }
        });
    }

    // ---- Makefile.am -----------------------------------------------------

    // A make rule "target: prereq1 prereq2". We capture the target and prereqs.
    private static final Pattern RULE =
            Pattern.compile("^([^\\s:#][^:#\\r\\n]*?):[ \\t]*([^\\r\\n=]*)$", Pattern.MULTILINE);
    // Tools we recognise on recipe lines.
    private static final String[] TOOLS = {
            "hfst-lexc", "hfst-twolc", "lt-comp", "cg-comp",
            "hfst-compose-intersect", "hfst-invert", "lt-proc", "hfst-proc",
            "hfst-strings2fst", "hfst-fst2strings"
    };

    // Only a plain concatenation preserves all inputs. A filter in the pipe
    // can remove declarations, so do not infer a compiler unit through it.
    private static final Pattern LEXC_RECIPE = Pattern.compile(
            "[@+-]*(?:cat\\s+([^|;&<>]+?)\\s*\\|\\s*)?(?:[\\w./+-]+/)?hfst-lexc(?:\\s+([^|;&<>]*))?");

    private static final Pattern DYNAMIC_INPUT = Pattern.compile("[$*?\\[\\]{}`\\\\]");

    public static List<Set<String>> lexcUnits(String makefile) {
        return List.copyOf(lexcTargets(makefile).keySet());
    }

    /** Compiler inputs come from the recipe. A prerequisite alone need not be compiled. */
    static Map<Set<String>, String> lexcTargets(String makefile) {
        String mk = makefile.replace("\r\n", "\n").replace("\\\n", " ");
        var vars = collectVars(mk);
        vars.putIfAbsent("srcdir", ".");
        var targets = new LinkedHashMap<Set<String>, String>();
        String name = "", prerequisites = "";
        for (String line : mk.split("\\R")) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            if (!line.startsWith("\t") && !line.startsWith("    ")) {
                var rule = RULE.matcher(line);
                name = rule.matches() ? expandVars(rule.group(1).trim(), vars) : "";
                prerequisites = name.isEmpty() ? "" : expandVars(rule.group(2).split("#",2)[0].trim(), vars);
                continue;
            }
            if (name.isEmpty() || name.contains("$") || name.contains("%") || name.contains(" ")) continue;
            String command = expandVars(line.strip().split("#",2)[0].strip(), vars);
            if (!command.contains("hfst-lexc")) continue;
            if (prerequisites.isEmpty() && (command.contains("$^") || command.contains("$<"))) continue;
            command = command.replace("$^", prerequisites).replace("$<", prerequisites.split("\\s+",2)[0]);
            var cmd = LEXC_RECIPE.matcher(command);
            if (!cmd.matches()) continue;
            String cat = cmd.group(1), args = cmd.group(2);
            var members = new LinkedHashSet<String>();
            if (args != null && !inputs(args, members, true)) continue;
            if (cat != null && (!members.isEmpty() || !inputs(cat, members, false))) continue;
            // Two rules compiling the same sources share a single structural graph.
            if (!members.isEmpty()) targets.merge(Set.copyOf(members), name,
                    (a, b) -> a.equals(b) ? a : a + ", " + b);
        }
        return targets;
    }

    // HFST accepts both --option=value and --option value.
    private static final Set<String> LEXC_VALUE_OPTIONS = Set.of(
            "-o", "--output", "-f", "--format", "-x", "--xerox-composition", "-X", "--xfst");

    private static boolean inputs(String args, Set<String> members, boolean compiler) {
        boolean optionValue = false;
        for (String arg : args.split("\\s+")) {
            if (optionValue) { optionValue = false; continue; }
            if (compiler && LEXC_VALUE_OPTIONS.contains(arg)) { optionValue = true; continue; }
            if (arg.equals("--") || compiler && arg.startsWith("-")) continue;
            String file = normalizeArtifact(arg.replace("\"", "").replace("'", ""));
            if (!file.endsWith(".lexc") || file.startsWith("/") || file.contains("../")
                    || DYNAMIC_INPUT.matcher(file).find()) return false;
            members.add(file);
        }
        return !optionValue;
    }

    private void parseMakefile(String mk) {
        mk = mk.replace("\r\n", "\n").replace("\\\n", " ");
        // Resolve the common automake variables (LANG1, BASENAME, ...) so targets
        // and prereqs map onto real-looking filenames instead of $(VAR) noise.
        Map<String, String> vars = collectVars(mk);

        Matcher rm = RULE.matcher(mk);
        while (rm.find()) {
            String rawTarget = expandVars(rm.group(1).trim(), vars);
            String rawPrereqs = expandVars(rm.group(2).split("#",2)[0].trim(), vars);
            if (rawTarget.isEmpty()) continue;
            // skip phony/internal targets without a useful artifact shape
            if (rawTarget.startsWith(".") && !rawTarget.contains("/")) continue;

            String target = normalizeArtifact(rawTarget);
            // Identify the recipe (the indented lines after the rule) to find a tool.
            String tool = findToolForRule(mk, rm.end(), vars);

            // Only model rules that produce a build artifact (have an extension
            // we care about) and have at least one prereq.
            if (!looksLikeArtifact(target) && !looksLikeSource(target)) continue;

            NodeType tType = looksLikeSource(target) ? NodeType.SOURCE : NodeType.ARTIFACT;
            addNode(nodeKey(tType, target), target, tType);

            if (target.endsWith(".lexc")) parseFilters(target, mk, rm.end());
            for (String prereq : rawPrereqs.split("\\s+")) {
                String p = normalizeArtifact(prereq.trim());
                if (p.isEmpty() || p.equals("\\")) continue;
                if (!looksLikeArtifact(p) && !looksLikeSource(p)) continue;
                prerequisites.computeIfAbsent(target, k -> new LinkedHashSet<>()).add(p);
                NodeType pType = looksLikeSource(p) ? NodeType.SOURCE : NodeType.ARTIFACT;
                addNode(nodeKey(pType, p), p, pType);

                if (tool != null) {
                    String toolId = "tool:" + tool + ":" + target;
                    addNode(toolId, tool, NodeType.TOOL);
                    addEdge(nodeKey(pType, p), toolId, "");
                    addEdge(toolId, nodeKey(tType, target), "");
                } else {
                    addEdge(nodeKey(pType, p), nodeKey(tType, target), "");
                }
            }
        }
    }

    private static String nodeKey(NodeType t, String name) {
        return (t == NodeType.SOURCE ? "src:" : "art:") + name;
    }

    private static final Pattern DROP = Pattern.compile(
            "\\s*grep\\s+-(?:F?v|vF)\\s+(['\"]?)([\\w/-]+)\\1\\s*");

    /** Only the simple, literal cat $< | grep -v ... > $@ convention. */
    private void parseFilters(String target, String mk, int end) {
        if (end >= mk.length()) return;
        int next = mk.indexOf('\n', end + 1);
        String line = mk.substring(end + 1, next < 0 ? mk.length() : next).strip();
        if (!line.matches("@?cat\\s+\\$<\\s*\\|[^>]+>\\s*\\$@")) return;
        String[] segments = line.substring(0, line.indexOf('>')).split("\\|");
        List<String> literals = new ArrayList<>();
        for (int i = 1; i < segments.length; i++) {
            Matcher m = DROP.matcher(segments[i]);
            if (!m.matches()) return;
            literals.add(m.group(2));
        }
        if (!literals.isEmpty()) exclusions.put(target, List.copyOf(literals));
    }

    /** Looks at the indented recipe lines after a rule for a known tool name. */
    private static String findToolForRule(String mk, int from, Map<String, String> vars) {
        int lineStart = from;
        // Move to the next line.
        int nl = mk.indexOf('\n', from);
        if (nl < 0) return null;
        lineStart = nl + 1;
        // Recipe lines begin with a tab; scan a few.
        for (int i = 0; i < 6 && lineStart < mk.length(); i++) {
            int lineEnd = mk.indexOf('\n', lineStart);
            if (lineEnd < 0) lineEnd = mk.length();
            String line = mk.substring(lineStart, lineEnd);
            if (!line.startsWith("\t") && !line.startsWith("    ")) break; // recipe ended
            line = expandVars(line, vars);
            for (String tool : TOOLS) {
                if (line.contains(tool)) return tool;
            }
            lineStart = lineEnd + 1;
        }
        return null;
    }

    // ---- helpers ---------------------------------------------------------

    private static final Pattern VAR_DEF =
            Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)\\s*[:?]?=\\s*(.+)$", Pattern.MULTILINE);
    private static final Pattern VAR_USE =
            Pattern.compile("\\$\\(([A-Za-z_][A-Za-z0-9_]*)\\)");

    /** Collects {@code VAR = value} definitions from a Makefile. */
    private static Map<String, String> collectVars(String mk) {
        Map<String, String> vars = new LinkedHashMap<>();
        Matcher m = VAR_DEF.matcher(mk);
        while (m.find()) {
            // Ignore lines that are actually rules (target: prereq) — those have
            // no '=' so VAR_DEF won't match them anyway. Strip trailing comments.
            String val = m.group(2);
            int hash = val.indexOf('#');
            if (hash >= 0) val = val.substring(0, hash);
            vars.put(m.group(1), val.trim());
        }
        return vars;
    }

    /** Recursively expands {@code $(VAR)} references using the collected map. */
    private static String expandVars(String s, Map<String, String> vars) {
        String cur = s;
        for (int depth = 0; depth < 8; depth++) {
            Matcher m = VAR_USE.matcher(cur);
            if (!m.find()) break;
            StringBuilder sb = new StringBuilder();
            m.reset();
            boolean any = false;
            while (m.find()) {
                String name = m.group(1);
                String rep = vars.get(name);
                if (rep == null) rep = m.group(0);   // leave unknown vars intact
                else any = true;
                if (sb.length() + rep.length() > 262144) return s;
                m.appendReplacement(sb, Matcher.quoteReplacement(rep));
            }
            m.appendTail(sb);
            cur = sb.toString();
            if (!any) break;   // nothing expanded this round; stop
        }
        return cur;
    }

    /** Retain .deps/ so generated files cannot shadow distinct module sources. */
    private static String normalizeArtifact(String s) {
        String t = s.trim();
        if (t.startsWith("./")) t = t.substring(2);
        return t;
    }

    private static boolean looksLikeArtifact(String s) {
        return s.endsWith(".hfst") || s.endsWith(".bin") || s.endsWith(".att") || s.endsWith(".att.gz")
                || s.endsWith(".rlx.bin") || s.endsWith(".zhfst") || s.endsWith(".prob");
    }

    public static boolean looksLikeSource(String s) {
        return s.endsWith(".lexc") || s.endsWith(".lexd") || s.endsWith(".twol")
                || s.endsWith(".twoc") || s.endsWith(".twolc") || s.endsWith(".rlx") || s.endsWith(".dix")
                || s.endsWith(".lsx") || s.endsWith(".metadix") || s.endsWith(".udx")
                || s.endsWith(".spellrelax");
    }

    /** All nodes of a given type, in insertion order. */
    public List<Node> nodesOfType(NodeType type) {
        List<Node> out = new ArrayList<>();
        for (Node n : nodes.values()) if (n.type == type) out.add(n);
        return out;
    }

    /** Distinct tool names used anywhere in the build. */
    public Set<String> tools() {
        Set<String> out = new LinkedHashSet<>();
        for (Node n : nodes.values()) if (n.type == NodeType.TOOL) out.add(n.label);
        return out;
    }
}
