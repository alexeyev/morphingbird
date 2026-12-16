package io.github.alexeyev.morphingbird.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The cross-file symbol graph — the core asset of the whole plugin. It ingests
 * the per-file models (lexc / twol / CG3) of every source file in a project and
 * answers the navigation, dependency, completion and validation queries that all
 * the IntelliJ features are thin views over.
 *
 * <p>The unifying idea: a morphological <b>tag</b> is one logical node no matter
 * how it is spelled — lexc {@code %<nom%>} (canonical {@code <nom>}), CG3
 * {@code nom} (normalised to {@code <nom>}), or lttoolbox {@code <s n="nom"/>}.
 * Likewise an <b>archiphoneme</b> {@code {G}} is declared in lexc and
 * <em>resolved</em> in twol. This index is where those spellings meet.</p>
 *
 * <p>It is a plain data structure with no IntelliJ dependency; the IntelliJ
 * layer joins immutable per-file contributions and queries the resulting graph.</p>
 */
public final class SymbolIndex {

    /** A location within a specific source file. */
    public static final class Loc {
        public final String file;   // opaque file id (path or URI)
        public final int start;
        public final int end;
        public Loc(String file, int start, int end) {
            this.file = file; this.start = start; this.end = end;
        }
        @Override public String toString() { return file + ":" + start + "-" + end; }
    }

    // tag canonical -> declaration locations (lexc Multichar_Symbols)
    private final Map<String, List<Loc>> tagDecls = new TreeMap<>();
    // tag canonical -> use locations (lexc entries, CG3 lists)
    private final Map<String, List<Loc>> tagUses = new TreeMap<>();
    // archiphoneme canonical -> declaration locations (lexc Multichar_Symbols)
    private final Map<String, List<Loc>> archDecls = new TreeMap<>();
    // archiphoneme canonical -> resolution locations (twol Alphabet)
    private final Map<String, List<Loc>> archResolutions = new TreeMap<>();
    private final Map<String, List<Loc>> ruleCenters = new TreeMap<>();
    private final Map<Loc, List<ContRef>> edges = new LinkedHashMap<>();
    private final Set<String> roots = new LinkedHashSet<>();
    private record Checks(List<Diagnostic> all, Map<String, List<Diagnostic>> byFile, LexcFlow flow) {}
    private volatile Checks diagnostics;
    private final Set<String> unfinished = new HashSet<>();
    private final Map<String, Set<String>> declaredFlags = new LinkedHashMap<>();
    private final Map<String, String> twolCoverage = new LinkedHashMap<>();
    private final Map<String, List<TwolChecks.Finding>> twolFindings = new LinkedHashMap<>();
    private final Map<String, Map<Integer, String>> lexiconSites = new LinkedHashMap<>();
    record Target(String name, Set<String> files) {}
    private final Map<String, List<Target>> units = new LinkedHashMap<>();
    // archiphoneme canonical -> use locations (lexc entries, twol sets)
    private final Map<String, List<Loc>> archUses = new TreeMap<>();
    // LEXICON name -> definition location
    private final Map<String, List<Loc>> lexiconDefs = new LinkedHashMap<>();
    // LEXICON name -> continuation-reference locations (who continues into it)
    private final Map<String, List<Loc>> lexiconUses = new TreeMap<>();
    // continuation references that need checking: name -> ref locations
    private final List<ContRef> continuationRefs = new ArrayList<>();
    // CG3 / twol named defs: name -> location (for intra-file navigation)
    private final Map<String, List<Loc>> namedDefs = new LinkedHashMap<>();
    // named-def uses (e.g. lttoolbox <par n="..">): name -> use locations
    private final Map<String, List<Loc>> namedUses = new TreeMap<>();
    // Per lexc file: best offset to insert a new Multichar_Symbols declaration.
    private final Map<String, Integer> multicharInsert = new LinkedHashMap<>();

    /** A continuation-class reference recorded for validation. */
    public static final class ContRef {
        public final String name;
        public final Loc loc;
        final int start, end;
        final List<FlagOperation> flags;
        final List<LexcModel.SymbolRef> tags;

        public ContRef(String name, Loc loc) { this(name, loc, null); }
        private ContRef(String name, Loc loc, LexcModel.Entry entry) {
            this.name = name;
            this.loc = loc;
            start = entry == null ? loc.start : entry.lineStart;
            end = entry == null ? loc.end : entry.lineEnd;
            flags = entry == null ? List.of() : entry.flags;
            tags = entry == null ? List.of() : List.copyOf(entry.tags);
        }
        Loc entry() { return new Loc(loc.file, start, end); }
    }

    // --- ingestion ---------------------------------------------------------

    /** Adds a parsed lexc file's contributions to the graph. */
    public void addLexc(String file, LexcModel m) {
        diagnostics = null;
        if (!m.complete) unfinished.add(file);
        declaredFlags.put(file, Set.copyOf(m.declaredFlags));
        var sites = lexiconSites.computeIfAbsent(file, key -> new java.util.HashMap<>());
        if (m.multicharInsertOffset >= 0) {
            multicharInsert.put(file, m.multicharInsertOffset);
        }
        for (LexcModel.SymbolDecl d : m.declaredSymbols) {
            Loc loc = new Loc(file, d.start, d.end);
            if (d.isTag) add(tagDecls, d.canonical, loc);
            else add(archDecls, d.canonical, loc);
        }
        for (LexcModel.Lexicon lex : m.lexicons) {
            Loc owner = new Loc(file, lex.nameStart, lex.nameEnd);
            add(lexiconDefs, lex.name, owner);
            sites.put(owner.start, lex.name);
            if ("Root".equals(lex.name)) roots.add(file);
            List<ContRef> outgoing = new ArrayList<>();
            edges.put(owner, outgoing);
            for (LexcModel.Entry e : lex.entries) {
                for (LexcModel.SymbolRef t : e.tags) {
                    add(tagUses, t.canonical, new Loc(file, t.start, t.end));
                }
                for (LexcModel.SymbolRef ar : e.archiphonemes) {
                    add(archUses, ar.canonical, new Loc(file, ar.start, ar.end));
                }
                if (e.continuation != null) {
                    Loc loc = new Loc(file, e.continuationStart, e.continuationEnd);
                    sites.put(loc.start, e.continuation);
                    ContRef edge = new ContRef(e.continuation, loc, e);
                    continuationRefs.add(edge);
                    outgoing.add(edge);
                    add(lexiconUses, e.continuation, loc);
                }
            }
        }
    }

    /** Adds a parsed twol file's contributions. */
    public void addTwol(String file, TwolModel m) {
        for (var ref : m.nameRefs) add(namedUses, ref.canonical, new Loc(file, ref.start, ref.end));
        diagnostics = null;
        twolFindings.put(file, m.findings);
        twolCoverage.put(file, m.coverage);
        for (TwolModel.Center r : m.centers) {
            add(ruleCenters, r.archiphoneme(), new Loc(file, r.start(), r.end()));
        }
        for (TwolModel.Resolved r : m.resolvedArchiphonemes) {
            add(archResolutions, r.archiphoneme, new Loc(file, r.start, r.end));
        }
        for (LexcModel.SymbolRef ar : m.archiphonemeRefs) {
            add(archUses, ar.canonical, new Loc(file, ar.start, ar.end));
        }
        for (TwolModel.Named s : m.sets) {
            add(namedDefs, s.name, new Loc(file, s.start, s.end));
        }
        for (TwolModel.Named d : m.definitions) {
            add(namedDefs, d.name, new Loc(file, d.start, d.end));
        }
    }

    /** Adds a parsed CG3 file's contributions. */
    public void addCg3(String file, Cg3Model m) {
        for (var ref : m.nameRefs) add(namedUses, ref.canonical, new Loc(file, ref.start, ref.end));
        diagnostics = null;
        for (Cg3Model.Def d : m.definitions) {
            add(namedDefs, d.name, new Loc(file, d.start, d.end));
        }
        for (LexcModel.SymbolRef t : m.tagRefs) {
            add(tagUses, t.canonical, new Loc(file, t.start, t.end));
        }
    }

    /**
     * Adds a parsed lexd lexicon ({@code .lexd}) to the graph. lexd declares the
     * morphological tags ({@code <np>}, {@code <s_1sg>}) and archiphonemes that
     * the rest of the project references, so ingesting it lets a udx/rlx/dix tag
     * resolve to its lexd site and stops those tags being reported as
     * "used but never declared". LEXICON/PATTERN names are recorded as named
     * defs with their in-pattern references as named uses.
     */
    public void addLexd(String file, LexdModel m) {
        diagnostics = null;
        // lexd tags are declarations of the morphological vocabulary.
        for (LexcModel.SymbolRef t : m.tagRefs) {
            add(tagDecls, t.canonical, new Loc(file, t.start, t.end));
        }
        for (LexcModel.SymbolRef ar : m.archiphonemeRefs) {
            add(archUses, ar.canonical, new Loc(file, ar.start, ar.end));
        }
        for (LexdModel.Def d : m.definitions) {
            add(namedDefs, d.name, new Loc(file, d.start, d.end));
        }
        for (LexcModel.SymbolRef ref : m.nameRefs) {
            add(namedUses, ref.canonical, new Loc(file, ref.start, ref.end));
        }
    }

    /**
     * Adds a parsed {@code .udx} (Apertium->Universal Dependencies tag mapping).
     * The Apertium tags it matches on join the shared tag vocabulary, so a
     * {@code .udx} tag links to its lexc {@code Multichar_Symbols} declaration
     * and Find Usages on a tag spans the UD mapping too. The UD POS/feature
     * outputs are not symbols in the graph (they belong to UD, not Apertium).
     */
    public void addUdx(String file, UdxModel m) {
        diagnostics = null;
        for (LexcModel.SymbolRef t : m.tagRefs) {
            add(tagUses, t.canonical, new Loc(file, t.start, t.end));
        }
    }

    /**
     * Adds a parsed lttoolbox dictionary ({@code .dix}/{@code .lsx}) to the graph.
     * Its {@code <sdef>}/{@code <s>} symbol names join the <em>shared tag
     * vocabulary</em> (so {@code <s n="np"/>} unifies with lexc {@code %<np%>}),
     * and its {@code <pardef>}/{@code <par>} are recorded as named defs/uses for
     * lttoolbox-internal navigation.
     */
    public void addDix(String file, DixModel m) {
        diagnostics = null;
        // sdef = a tag definition that also lives in the dix; we treat lexc's
        // Multichar_Symbols as the canonical declaration, but a dix sdef is also
        // a declaration site, so record it as one.
        for (DixModel.Def sdef : m.sdefs) {
            String canon = DixModel.tagCanonical(sdef.name);
            add(tagDecls, canon, new Loc(file, sdef.start, sdef.end));
        }
        // <s n=".."> are tag uses, unified with the HFST side.
        for (DixModel.Ref s : m.sUses) {
            String canon = DixModel.tagCanonical(s.name);
            add(tagUses, canon, new Loc(file, s.start, s.end));
        }
        // pardef/par are lttoolbox-internal named defs/uses.
        for (DixModel.Def pardef : m.pardefs) {
            add(namedDefs, pardef.name, new Loc(file, pardef.start, pardef.end));
        }
        for (DixModel.Ref par : m.parUses) {
            // record the par use under a synthetic key space so namedUses works
            add(namedUses, par.name, new Loc(file, par.start, par.end));
        }
    }

    public void addMakefile(String directory, String text) {
        BuildGraphModel.lexcTargets(text).forEach((files, name) -> {
            var paths = new LinkedHashSet<String>();
            for (String file : files) paths.add(directory + "/" + file);
            var target = new Target(name, Set.copyOf(paths));
            for (String path : paths) add(units, path, target);
        });
        diagnostics = null;
    }

    private boolean complete(Target target) {
        return lexiconSites.keySet().containsAll(target.files);
    }

    /** Join already parsed file contributions. Locations are immutable, so the
     * expensive scan, parse and offset allocation are done once per edit. */
    public static SymbolIndex join(Iterable<SymbolIndex> files) {
        SymbolIndex result = new SymbolIndex();
        for (var part : files) {
            merge(result.tagDecls, part.tagDecls);
            merge(result.tagUses, part.tagUses);
            merge(result.archDecls, part.archDecls);
            merge(result.archUses, part.archUses);
            merge(result.archResolutions, part.archResolutions);
            merge(result.ruleCenters, part.ruleCenters);
            merge(result.lexiconDefs, part.lexiconDefs);
            merge(result.lexiconUses, part.lexiconUses);
            merge(result.namedDefs, part.namedDefs);
            merge(result.namedUses, part.namedUses);
            result.lexiconSites.putAll(part.lexiconSites);
            merge(result.units, part.units);
            result.edges.putAll(part.edges);
            result.continuationRefs.addAll(part.continuationRefs);
            result.roots.addAll(part.roots);
            result.declaredFlags.putAll(part.declaredFlags);
            result.unfinished.addAll(part.unfinished);
            result.twolFindings.putAll(part.twolFindings);
            result.twolCoverage.putAll(part.twolCoverage);
            result.multicharInsert.putAll(part.multicharInsert);
        }
        return result;
    }

    private static <T> void merge(Map<String, List<T>> dst, Map<String, List<T>> src) {
        src.forEach((key, values) -> dst.computeIfAbsent(key, k -> new ArrayList<>()).addAll(values));
    }

    // --- queries (navigation / dependency) ---------------------------------

    /** Definition site(s) of a tag (lexc Multichar_Symbols). */
    public List<Loc> tagDeclarations(String canonical) {
        return tagDecls.getOrDefault(canonical, List.of());
    }

    /** Every place a tag is used (lexc entries + CG3 lists). */
    public List<Loc> tagUsages(String canonical) {
        return tagUses.getOrDefault(canonical, List.of());
    }

    /** twol rule(s) that resolve an archiphoneme (the lexc->twol bridge). */
    public List<Loc> archiphonemeResolutions(String canonical) {
        List<Loc> rules = ruleCenters(canonical);
        return rules.isEmpty() ? alphabetPairs(canonical) : rules;
    }

    public List<Loc> ruleCenters(String symbol) {
        return ruleCenters.getOrDefault(symbol, List.of());
    }

    public List<Loc> alphabetPairs(String symbol) {
        return archResolutions.getOrDefault(symbol, List.of());
    }

    /** Every place an archiphoneme is used (lexc entries + twol set bodies). */
    public List<Loc> archiphonemeUsages(String canonical) {
        return archUses.getOrDefault(canonical, List.of());
    }

    /** Declaration of an archiphoneme (lexc). */
    public List<Loc> archiphonemeDeclarations(String canonical) {
        return archDecls.getOrDefault(canonical, List.of());
    }

    /** Follow a literal stem to its continuation without making the stem a rename reference. */
    public Loc classForEntry(String file, int offset, CharSequence source) {
        for (var site : continuationRefs) {
            if (!site.loc.file.equals(file) || offset < site.start || offset >= site.loc.start) continue;
            if (site.loc.start > source.length() || site.loc.start - site.start > 512) return null;
            String raw = source.subSequence(site.start, site.loc.start).toString().stripTrailing();
            int split = SourceTrace.separator(raw);
            if (split == -2 || offset >= site.start + raw.length() || !site.tags.isEmpty()) return null;
            return lexiconDefinition(site.name, file);
        }
        return null;
    }

    /** Definition location of a LEXICON, or null. */
    public Loc lexiconDefinition(String name) {
        return lexiconDefinition(name, null);
    }

    public List<Loc> lexiconDefinitions(String name) {
        return lexiconDefs.getOrDefault(name, List.of());
    }

    /** A shared reference can have one valid destination per compiler invocation.
     * Editing a single declaration is safe only when those destinations agree. */
    public Loc lexiconDefinition(String name, String from) {
        var hits = lexiconDefinitions(name, from);
        return hits.size() == 1 ? hits.getFirst() : null;
    }

    public List<Loc> lexiconDefinitions(String name, String from) {
        return resolve(name, from).hits;
    }

    private record Resolution(List<Loc> hits, String problem) {}
    private Resolution resolve(String name, String from) {
        var choices = lexiconDefinitions(name);
        var targets = units.get(from);
        if (targets == null) {
            Loc hit = looseDefinition(choices, from);
            return hit == null ? new Resolution(List.of(), "no unique LEXICON in this transducer")
                    : new Resolution(List.of(hit), null);
        }
        var hits = new LinkedHashSet<Loc>();
        var problems = new ArrayList<String>();
        for (var target : targets) {
            Loc hit = null;
            for (var d : choices) {
                if (!target.files.contains(d.file)) continue;
                if (hit != null) { hit = null; break; }
                hit = d;
            }
            if (hit == null || !complete(target)) problems.add(target.name);
            else hits.add(hit);
        }
        if (problems.isEmpty()) return new Resolution(List.copyOf(hits), null);
        String where = targets.size() == 1 ? "this transducer" : String.join(", ", problems);
        return new Resolution(List.of(), "no unique LEXICON in " + where);
    }

    private Loc looseDefinition(List<Loc> choices, String from) {
        Loc local = null;
        for (Loc d : choices) {
            if (!d.file.equals(from)) continue;
            if (local != null) return null;
            local = d;
        }
        if (local != null) return local;
        if (choices.size() != 1 || (from != null && roots.size() > 1)) return null;
        if (from != null && units.containsKey(choices.getFirst().file)) return null;
        return choices.getFirst();
    }

    public boolean isLexiconSite(String name, String file, int offset) {
        if (LexcModel.isBuiltinContinuation(name)) return false;
        var sites = lexiconSites.get(file);
        return sites != null && name.equals(sites.get(offset));
    }

    public List<Loc> lexiconUsages(String name, Loc definition) {
        if (definition == null) return List.of();
        return lexiconUsages(name).stream()
                .filter(l -> lexiconDefinitions(name, l.file).contains(definition)).toList();
    }

    /** Locations that continue into a given LEXICON (Find Usages). */
    public List<Loc> lexiconUsages(String name) {
        return lexiconUses.getOrDefault(name, List.of());
    }

    /** Definition of a twol Set / Definition or CG3 LIST / SET, or null. */
    public Loc namedDefinition(String name) {
        return namedDefinition(name, null);
    }

    public Loc namedDefinition(String name, String file) {
        List<Loc> options = namedDefs.getOrDefault(name, List.of());
        if (file != null) {
            Loc local = null;
            for (Loc l : options) if (l.file.equals(file)) {
                if (local != null) return null;
                local = l;
            }
            if (local != null) return local;
            int dot = file.lastIndexOf('.');
            if (dot >= 0) options = options.stream().filter(l -> l.file.endsWith(file.substring(dot))).toList();
        }
        return options.size() == 1 ? options.getFirst() : null;
    }

    /** Uses of a named def (e.g. lttoolbox {@code <par n="..">} paradigm uses). */
    public List<Loc> namedUsages(String name) {
        return namedUses.getOrDefault(name, List.of());
    }

    /** Insert offset for the {@code Multichar_Symbols} block of a given lexc file, or -1. */
    public int multicharInsertOffset(String file) {
        Integer v = multicharInsert.get(file);
        return v == null ? -1 : v;
    }

    public String primaryMulticharFile() {
        return multicharFileFor(null);
    }

    /** Never send a quick-fix to a dictionary based on size or traversal order. */
    public String multicharFileFor(String source) {
        if (units.containsKey(source)) {
            String block = null;
            for (var target : units.get(source)) {
                if (!complete(target)) return null;
                var files = target.files.stream().filter(multicharInsert::containsKey).toList();
                if (files.size() != 1 || block != null && !block.equals(files.getFirst())) return null;
                block = files.getFirst();
            }
            return block;
        }
        if (multicharInsert.containsKey(source)) return source;
        if (source != null && source.endsWith(".lexc") && roots.size() > 1) return null;
        if (source != null && source.lastIndexOf('.') >= 0) {
            String peer = source.substring(0, source.lastIndexOf('.')) + ".lexc";
            if (multicharInsert.containsKey(peer)) return peer;
        }
        if (multicharInsert.size() != 1 || roots.size() > 1) return null;
        return multicharInsert.keySet().iterator().next();
    }

    public Map<String, List<Loc>> lexiconRenameSites(String name) {
        return lexiconRenameSites(name, null);
    }

    public Map<String, List<Loc>> lexiconRenameSites(String name, String source) {
        Map<String, List<Loc>> byFile = new LinkedHashMap<>();
        Loc def = lexiconDefinition(name, source);
        if (def == null || "Root".equals(name)) return Map.of();
        if (units.getOrDefault(def.file, List.of()).stream().anyMatch(t -> !complete(t))) return Map.of();
        // Decline a partial rename if fragments have no unique owner.
        if (lexiconUsages(name).stream().anyMatch(l -> lexiconDefinition(name, l.file) == null)) return Map.of();
        byFile.computeIfAbsent(def.file, k -> new ArrayList<>()).add(def);
        for (Loc use : lexiconUsages(name, def)) {
            byFile.computeIfAbsent(use.file, k -> new ArrayList<>()).add(use);
        }
        // Sort each file's edits by descending start so applying them in order
        // keeps earlier offsets valid.
        for (List<Loc> locs : byFile.values()) {
            locs.sort((a, b) -> Integer.compare(b.start, a.start));
        }
        return byFile;
    }

    /** All known LEXICON names (for completion / Go to Symbol). */
    public Set<String> lexiconNames() {
        return new LinkedHashSet<>(lexiconDefs.keySet());
    }

    /** All declared tags (for completion). */
    public Set<String> declaredTags() {
        return new LinkedHashSet<>(tagDecls.keySet());
    }

    /** All declared archiphonemes (for completion). */
    public Set<String> declaredArchiphonemes() {
        return new LinkedHashSet<>(archDecls.keySet());
    }

    /** All named definitions (twol Sets/Definitions, CG3 LIST/SET) for completion. */
    public Set<String> namedDefinitionNames() {
        return new LinkedHashSet<>(namedDefs.keySet());
    }

    /** All tags referenced anywhere (declared or used) — for CG3 tag completion. */
    public Set<String> allTags() {
        Set<String> tags = new LinkedHashSet<>(tagDecls.keySet());
        tags.addAll(tagUses.keySet());
        return tags;
    }

    // --- validation (Tier-1, compiler-free) --------------------------------

    /** A diagnostic produced by the index's consistency checks. */
    public static final class Diagnostic {
        public enum Severity { ERROR, WARNING }
        /**
         * The category of a diagnostic, so the IDE can offer a targeted quick-fix
         * without parsing the human-readable message.
         */
        public enum Kind {
            UNDECLARED_TAG,         // tag used but not in any Multichar_Symbols
            UNRESOLVED_ARCHIPHONEME,// archiphoneme never resolved by twol
            UNRESOLVED_CONTINUATION,// continuation class names no LEXICON
            UNREACHABLE_LEXICON,    // nothing continues into this LEXICON
            DEAD_END, FLAG_CONTRADICTION, TWOL_CONFLICT, IMPOSSIBLE_CONTEXT,
            OTHER
        }
        public final Severity severity;
        public final String message;
        public final Loc loc;
        public final Kind kind;
        /** The symbol the diagnostic is about (canonical tag, archiphoneme, or name). */
        public final String symbol;
        public final boolean condensed;

        public Diagnostic(Severity sev, String message, Loc loc) {
            this(sev, message, loc, Kind.OTHER, null);
        }
        public Diagnostic(Severity sev, String message, Loc loc, Kind kind, String symbol) {
            this(sev, message, loc, kind, symbol, false);
        }
        Diagnostic(Severity sev, String message, Loc loc, Kind kind, String symbol, boolean condensed) {
            this.condensed = condensed;
            this.severity = sev; this.message = message; this.loc = loc;
            this.kind = kind; this.symbol = symbol;
        }
        @Override public String toString() {
            return severity + " " + loc + ": " + message;
        }
    }

    /**
     * Runs the cheap, build-free consistency checks across the whole project:
     * <ul>
     *   <li>continuation classes that name no LEXICON (and aren't built-ins);</li>
     *   <li>tags used (in lexc or CG3) that were never declared;</li>
     *   <li>archiphonemes used but never resolved by any twol rule;</li>
     *   <li>LEXICONs unreachable from a known Root.</li>
     * </ul>
     */
    public List<Diagnostic> validate() {
        return checks(() -> {}).all;
    }

    public List<Diagnostic> validateFile(String file, Runnable cancel) {
        return checks(cancel).byFile.getOrDefault(file, List.of());
    }

    public List<Diagnostic> inlineDiagnostics(String file, Runnable cancel) {
        return FileDiagnostics.inline(validateFile(file, cancel), cancel);
    }

    public FileDiagnostics inspectFile(String file, Runnable cancel) {
        String note = declaredFlags.containsKey(file) ? checks(cancel).flow.coverage(file) : "";
        note = twolCoverage.getOrDefault(file, note);
        return FileDiagnostics.of(validateFile(file, cancel), note, cancel);
    }

    public GrammarReport explain(String file, int offset, Runnable cancel) {
        var rules = twolFindings.get(file);
        if (rules != null) return TwolChecks.explain(file, offset, rules);
        return checks(cancel).flow.explain(file, offset, cancel);
    }

    private Target looseScope(String file) {
        if (roots.size() > 1) return roots.contains(file) ? new Target(file, Set.of()) : null;
        return new Target("loose", Set.of());
    }

    private Checks checks(Runnable cancel) {
        Checks existing = diagnostics;
        if (existing != null) return existing;
        List<Diagnostic> out = new ArrayList<>();

        // 1. Unresolved continuation classes.
        int count = 0;
        String source = null;
        Map<String, Resolution> resolved = new HashMap<>();
        for (ContRef ref : continuationRefs) {
            if ((count++ & 1023) == 0) cancel.run();
            if (LexcModel.isBuiltinContinuation(ref.name)) continue;
            if (!ref.loc.file.equals(source)) {
                source = ref.loc.file;
                resolved.clear();
            }
            var result = resolved.computeIfAbsent(ref.name, name -> resolve(name, ref.loc.file));
            if (result.problem != null) {
                out.add(new Diagnostic(Diagnostic.Severity.ERROR,
                        "Unresolved continuation class '" + ref.name + "': " + result.problem, ref.loc,
                        Diagnostic.Kind.UNRESOLVED_CONTINUATION, ref.name));
            }
        }

        // 2. Tags used but never declared.
        for (Map.Entry<String, List<Loc>> e : tagUses.entrySet()) {
            if (!tagDecls.containsKey(e.getKey())) {
                for (Loc loc : e.getValue()) {
                    if ((count++ & 1023) == 0) cancel.run();
                    out.add(new Diagnostic(Diagnostic.Severity.WARNING,
                            "Tag '" + e.getKey()
                                    + "' is used but never declared in any"
                                    + " Multichar_Symbols block", loc,
                            Diagnostic.Kind.UNDECLARED_TAG, e.getKey()));
                }
            }
        }

        // 3. Archiphonemes used but never resolved by twol.
        for (Map.Entry<String, List<Loc>> e : archUses.entrySet()) {
            if (!archResolutions.containsKey(e.getKey()) && !ruleCenters.containsKey(e.getKey())) {
                for (Loc loc : e.getValue()) {
                    if ((count++ & 1023) == 0) cancel.run();
                    out.add(new Diagnostic(Diagnostic.Severity.WARNING,
                            "Archiphoneme '" + e.getKey()
                                    + "' has no alphabet pair or explicit twol center. It"
                                    + " may leak into surface forms", loc,
                            Diagnostic.Kind.UNRESOLVED_ARCHIPHONEME, e.getKey()));
                }
            }
        }

        var flow = new LexcFlow();
        declaredFlags.forEach((file, flags) -> {
            var targets = units.get(file);
            if (targets == null) flow.file(file, looseScope(file), flags, unfinished.contains(file), true);
            else for (var target : targets)
                flow.file(file, target, flags, unfinished.contains(file), complete(target));
        });
        edges.forEach((loc, refs) -> flow.add(loc, lexiconSites.get(loc.file).get(loc.start), refs));
        flow.analyze(out, cancel);
        twolFindings.forEach((file, findings) -> {
            for (var finding : findings) out.add(finding.diagnostic(file));
        });
        Map<String, List<Diagnostic>> byFile = new HashMap<>();
        for (var diagnostic : out)
            byFile.computeIfAbsent(diagnostic.loc.file, k -> new ArrayList<>()).add(diagnostic);
        byFile.replaceAll((k, v) -> List.copyOf(v));
        return diagnostics = new Checks(List.copyOf(out), byFile, flow);
    }

    // --- stats / debugging -------------------------------------------------

    public Map<String, Integer> stats() {
        Map<String, Integer> s = new LinkedHashMap<>();
        s.put("lexicons", lexiconDefs.values().stream().mapToInt(List::size).sum());
        s.put("declaredTags", tagDecls.size());
        s.put("declaredArchiphonemes", archDecls.size());
        s.put("resolvedArchiphonemes", archResolutions.size());
        s.put("namedDefs", namedDefs.size());
        s.put("continuationRefs", continuationRefs.size());
        int tagUseCount = tagUses.values().stream().mapToInt(List::size).sum();
        s.put("tagUses", tagUseCount);
        return s;
    }

    private static <T> void add(Map<String, List<T>> map, String key, T loc) {
        map.computeIfAbsent(key, k -> new ArrayList<>()).add(loc);
    }
}
