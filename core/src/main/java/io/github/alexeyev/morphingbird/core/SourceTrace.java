package io.github.alexeyev.morphingbird.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** Bounded replay of literal lexc entries. A compiled, minimized HFST file alone
 * has no source locations. Keep inferred source paths separate from HFST tests. */
public final class SourceTrace {
    private SourceTrace() {}
    public record Route(String path, String intermediate) {}
    private record State(String lexicon, int offset) {}
    private static final Pattern ARCH = Pattern.compile("\\{[^{}\\s]+}");
    private static final Pattern LINE = Pattern.compile("\\(L(\\d+)\\) → ");
    private static final int MAX_ROUTES = 12;

    public static List<Route> routes(String source, String analysis, Runnable cancel) {
        var graph = new LinkedHashMap<String, List<LexcModel.Entry>>();
        for (var lex : LexcParser.parse(source, cancel).lexicons)
            graph.computeIfAbsent(lex.name, k -> new ArrayList<>()).addAll(lex.entries);
        var result = new ArrayList<Route>();
        List<Integer> starts = new ArrayList<>(List.of(0));
        for (int i = 0; i < source.length(); i++) if (source.charAt(i) == '\n') starts.add(i + 1);
        class Walk {
            int budget = 500_000;
            final Set<State> active = new HashSet<>();
            void visit(String lex, int pos, String path, String lower) {
                if (lex.equals("#")) {
                    if (pos == analysis.length()) result.add(new Route(path + "#", lower));
                    return;
                }
                var state = new State(lex, pos);
                if (active.size() >= 128 || !active.add(state)) return;
                for (var entry : graph.getOrDefault(lex, List.of())) {
                    if (--budget <= 0 || result.size() >= MAX_ROUTES) break;
                    if ((budget & 255) == 0) cancel.run();
                    if (entry.continuation == null) continue;
                    String raw = source.substring(entry.lineStart, entry.continuationStart).stripTrailing();
                    int colon = separator(raw);
                    if (colon == -2) continue;
                    String upper = decode(colon < 0 ? raw : raw.substring(0, colon));
                    if (!analysis.startsWith(upper, pos)) continue;
                    String surface = colon < 0 ? upper : decode(raw.substring(colon + 1));
                    int i = Collections.binarySearch(starts, entry.lineStart);
                    int line = i >= 0 ? i + 1 : -i - 1;
                    visit(entry.continuation, pos + upper.length(), path + lex + " (L" + line + ") → ",
                            lower + surface);
                }
                active.remove(state);
            }
        }
        new Walk().visit("Root", 0, "", "");
        return List.copyOf(result);
    }

    static int separator(String raw) {
        int colon = -1;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '%' && i + 1 < raw.length()) i++;
            else if (c == ':' && colon < 0) colon = i;
            else if (Character.isWhitespace(c) || "<@!\":".indexOf(c) >= 0) return -2;
        }
        return colon;
    }

    static String decode(String text) {
        if (text.equals("0")) return "";
        var out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '%' && i + 1 < text.length()) i++;
            out.append(text.charAt(i));
        }
        return out.toString();
    }

    public static String explain(String analysis, String surface, String lexc, String twol,
                                 Path compiledRules, Runnable cancel) throws InterruptedException {
        return explain(analysis, surface, lexc, twol, compiledRules, Map.of(), cancel);
    }

    public static String explain(String analysis, String surface, String lexc, String twol,
                                 Path compiledRules, Map<String,List<String>> filters,
                                 Runnable cancel) throws InterruptedException {
        StringBuilder out = new StringBuilder(analysis).append(" → ").append(surface).append("\n\n");
        if (!filters.isEmpty()) {
            // grep acts on entire physical lines, including the comment after the semicolon.
            // Preserve line numbers and run the same bounded traversal on the surviving entries.
            var filtered = new StringBuilder(lexc.length());
            int n = 0;
            Map<Integer, String> dropped = new LinkedHashMap<>();
            for (int start = 0; start < lexc.length();) {
                if ((n++ & 511) == 0) cancel.run();
                int end = lexc.indexOf('\n', start);
                if (end < 0) end = lexc.length();
                String line = lexc.substring(start, end);
                for (var step : filters.entrySet()) {
                    for (String literal : step.getValue()) if (line.contains(literal)) {
                        dropped.putIfAbsent(n, step.getKey() + " excludes L" + n + " containing " + literal);
                    }
                }
                if (!dropped.containsKey(n)) filtered.append(line);
                filtered.append('\n');
                start = end + 1;
            }
            if (!dropped.isEmpty()) {
                var reasons = new LinkedHashSet<String>();
                for (Route raw : routes(lexc, analysis, cancel)) {
                    var lines = LINE.matcher(raw.path());
                    while (lines.find()) {
                        String reason = dropped.get(Integer.parseInt(lines.group(1)));
                        if (reason != null) reasons.add(reason);
                    }
                }
                if (!reasons.isEmpty()) {
                    out.append("Build filters removed candidate entries\n");
                    reasons.forEach(reason -> out.append("  ").append(reason).append('\n'));
                    out.append('\n');
                }
                lexc = filtered.toString();
            }
        }
        var matches = routes(lexc, analysis, cancel);
        out.append("Candidate paths through the current lexc source\n");
        if (matches.isEmpty()) return out.append("No literal path found within the search limit. ")
                .append("Check the selected source, flags, regular expressions and split lexicons.").toString();
        Set<String> forms = new LinkedHashSet<>();
        for (var r : matches) {
            out.append(r.path()).append("\n  ").append(r.intermediate()).append('\n');
            forms.add(r.intermediate());
        }
        if (matches.size() == MAX_ROUTES) out.append("Showing the first 12 paths.\n");
        var rules = TwolModel.parse(twol, cancel);
        Set<String> symbols = new LinkedHashSet<>();
        for (String form : forms) ARCH.matcher(form).results().forEach(m -> symbols.add(m.group()));
        if (!twol.isEmpty() && !symbols.isEmpty()) {
            out.append("\nPossible rule centres in the selected TWOL source\n");
            for (var symbol : symbols) {
                var names = new LinkedHashSet<String>();
                for (var c : rules.centers) if (symbol.equals(c.archiphoneme())) {
                    long line = twol.substring(0, c.start()).chars().filter(i -> i == '\n').count() + 1;
                    names.add("L" + line + "  " + c.rule());
                }
                out.append(symbol).append("  ").append(names.isEmpty() ? "No explicit centre found"
                        : String.join("\n     ", names)).append('\n');
            }
        }
        if (compiledRules != null) {
            out.append("\nHFST checks against ").append(compiledRules.getFileName()).append('\n');
            try {
                verify(forms, surface, rules, compiledRules.toAbsolutePath(), cancel, out);
            } catch (IOException e) {
                out.append("Verification unavailable. ").append(e.getMessage()).append('\n');
            }
        } else out.append("\nSelect a compiled TWOL rule file to test the intermediate forms with HFST.\n");
        return out.toString();
    }

    /** Compose only the possible intermediate words with the compiled rules.
     * Test alternatives one position at a time and attribute rejection only when
     * hfst-pair-test explicitly identifies the rejecting rule. */
    private static void verify(Set<String> forms, String surface, TwolModel rules, Path compiled,
                               Runnable cancel, StringBuilder out) throws IOException, InterruptedException {
        if (!Files.isRegularFile(compiled)) throw new IOException("Select a compiled TWOL rule file.");
        var usable = new LinkedHashMap<String, String>();
        for (String form : forms) {
            if (form.isEmpty() || form.matches(".*[\\s:!0\\\\].*")) continue;
            var tokens = new StringJoiner(" ");
            Pattern.compile("\\{[^{}]+}|.").matcher(form).results().forEach(m -> tokens.add(m.group()));
            usable.put(form, tokens.toString());
        }
        if (usable.isEmpty()) throw new IOException("No supported intermediate word to align.");
        Path temp = Files.createTempDirectory("morphingbird-trace-");
        try {
            Files.write(temp.resolve("symbols.txt"), usable.values());
            Files.write(temp.resolve("words.txt"), usable.keySet());
            MorphologyLookup.run(temp, cancel, "hfst-strings2fst", "-j", "-S", "-i", "symbols.txt", "-o", "words.hfst");
            MorphologyLookup.run(temp, cancel, "hfst-compose-intersect", "-1", "words.hfst", "-2",
                    compiled.toString(), "-o", "surfaces.hfst");
            var response = MorphologyLookup.run(temp, cancel, "hfst-lookup", "-q", "-X", "print-pairs",
                    "-X", "print-space", "-e", "0", "-I", "words.txt", "-i", "surfaces.hfst");
            boolean matched = false;
            for (String row : response.stdout().split("\\R")) {
                String[] cells = row.split("\t");
                if (cells.length < 2 || !usable.containsKey(cells[0])) continue;
                List<String> pairs = new ArrayList<>();
                var upper = new StringBuilder();
                var lower = new StringBuilder();
                for (String pair : cells[1].strip().split(" +")) {
                    if (pair.equals("0:0")) continue;
                    String[] sides = pair.split(":", -1);
                    if (sides.length != 2) continue;
                    if (!sides[0].equals("0")) upper.append(sides[0]);
                    if (!sides[1].equals("0")) lower.append(sides[1]);
                    pairs.add(sides[0].equals(sides[1]) ? sides[0] : pair);
                }
                if (!surface.contentEquals(lower) || !cells[0].contentEquals(upper)) continue;
                matched = true;
                out.append("Verified correspondence   ").append(String.join(" ", pairs)).append('\n');
                testAlternatives(pairs, rules, compiled, temp, cancel, out);
                break;
            }
            if (!matched) out.append("No matching alignment recovered for this surface. Check the selected build.\n");
        } finally {
            LocalTool.clean(temp);
        }
    }

    private static void testAlternatives(List<String> pairs, TwolModel rules, Path compiled,
                                         Path temp, Runnable cancel, StringBuilder out)
            throws IOException, InterruptedException {
        Set<String> alternatives = new LinkedHashSet<>();
        for (int i = 0; i < pairs.size() && alternatives.size() < 16; i++) {
            String[] pair = pairs.get(i).split(":");
            if (pair.length != 2 || !ARCH.matcher(pair[0]).matches()) continue;
            for (var allowed : rules.resolvedArchiphonemes) {
                if (!allowed.archiphoneme.equals(pair[0]) || allowed.surface.isBlank()
                        || allowed.surface.equals(pair[1]) || allowed.surface.contains("%")) continue;
                var trial = new ArrayList<>(pairs);
                trial.set(i, pair[0] + ":" + allowed.surface);
                alternatives.add(String.join(" ", trial));
                if (alternatives.size() >= 16) break;
            }
        }
        if (alternatives.isEmpty()) return;
        String tool = LocalTool.resolve("hfst-pair-test", null);
        if (tool == null) throw new IOException("Install hfst-pair-test to check alternative pairs.");
        Path in = temp.resolve("test.txt");
        Files.write(in, alternatives);
        var cmd = new ProcessBuilder(tool, "-i", compiled.toString(), "-I", in.toString()).directory(temp.toFile());
        var result = LocalTool.run(cmd, temp, true, cancel);
        if (result.exit() != 0 && !result.stdout().contains("REJECTED"))
            throw new IOException("hfst-pair-test could not evaluate the proposed alternatives.");
        // HFST may omit the closing quote on longer rule names.
        var reject = Pattern.compile("^Rule \"?(.*?)\"?\\s+fails:");
        var names = new LinkedHashSet<String>();
        for (String line : result.stdout().split("\\R")) {
            var m = reject.matcher(line);
            if (m.find()) names.add(m.group(1));
            if (line.startsWith("FAIL: ") && line.endsWith(" REJECTED")) {
                out.append("Rejected alternative   ").append(line, 6, line.length() - 9).append('\n');
                for (String name : names) out.append("  • ").append(name).append('\n');
                names.clear();
            }
        }
        if (result.exit() == 0) out.append("HFST allowed the tested alternatives.\n");
    }
}
