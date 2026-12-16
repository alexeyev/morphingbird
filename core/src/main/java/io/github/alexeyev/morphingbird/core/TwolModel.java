package io.github.alexeyev.morphingbird.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A lenient scanner + lightweight model extractor for apertium twol
 * (two-level rules: {@code .twol} / {@code .twoc}).
 *
 * <p>We do not need a full twol grammar for the plugin's purposes. What the
 * cross-file index needs from twol is:</p>
 * <ul>
 *   <li>the <b>archiphonemes it resolves</b> — the {@code %{G%}:г} pairs in the
 *       {@code Alphabet} section, which are the bridge from the lexc symbol
 *       declarations to their surface realisation;</li>
 *   <li>the <b>named Sets / Definitions</b> ({@code Cns = …}) and their
 *       references, for intra-file navigation;</li>
 *   <li>the <b>named Rules</b> ({@code "rule name" …}) for the structure view.</li>
 * </ul>
 *
 * <p>The {@code %} escape rules match lexc: {@code %{X%}} is the archiphoneme
 * {@code {X}}, {@code %0} is epsilon/zero, {@code %&nbsp;} a literal space, etc.</p>
 */
public final class TwolModel {

    String coverage = "No Rules section found.";
    List<TwolChecks.Finding> findings = List.of();

    public enum Section { NONE, ALPHABET, SETS, DEFINITIONS, RULES }

    /** A symbol used in the Alphabet, with the canonical archiphoneme if any. */
    public static final class Resolved {
        public final String archiphoneme;  // canonical "{G}"
        public final String surface;       // realisation text, e.g. "г" or "0"
        public final int start;
        public final int end;
        public Resolved(String arch, String surface, int start, int end) {
            this.archiphoneme = arch; this.surface = surface;
            this.start = start; this.end = end;
        }
    }

    /** A named Set or Definition declaration. */
    public static final class Named {
        public final String name;
        public final int start;
        public final int end;
        public Named(String name, int start, int end) {
            this.name = name; this.start = start; this.end = end;
        }
    }

    /** A named rule ("..."). */
    public static final class Rule {
        public final String name;   // without quotes
        public final int start;
        public final int end;
        public Rule(String name, int start, int end) {
            this.name = name; this.start = start; this.end = end;
        }
    }

    public record Center(String archiphoneme, int start, int end, String rule) {}
    public final List<Center> centers = new ArrayList<>();
    public final List<Resolved> resolvedArchiphonemes = new ArrayList<>();
    public final List<LexcModel.SymbolRef> nameRefs = new ArrayList<>();
    public final List<Named> sets = new ArrayList<>();
    public final List<Named> definitions = new ArrayList<>();
    public final List<Rule> rules = new ArrayList<>();
    /** Canonical archiphonemes referenced anywhere (e.g. inside Set bodies). */
    public final List<LexcModel.SymbolRef> archiphonemeRefs = new ArrayList<>();

    // --- parsing -----------------------------------------------------------

    public static TwolModel parse(String src) {
        return parse(src, () -> {});
    }

    public static TwolModel parse(String src, Runnable cancel) {
        TwolModel m = new TwolModel();
        int len = src.length();
        int pos = 0;
        Section section = Section.NONE;
        int rulesStart = -1;
        boolean atLineStart = true;

        while (pos < len) {
            char c = src.charAt(pos);

            // Comments: '!' to end of line (twol uses '!' like lexc).
            if (c == '!') {
                while (pos < len && src.charAt(pos) != '\n') pos++;
                continue;
            }
            if (c == '\n' || c == '\r') { pos++; atLineStart = true; continue; }
            if (c == ' ' || c == '\t') { pos++; continue; }

            // Section keywords (only meaningful at line start).
            if (atLineStart && Character.isLetter(c)) {
                int s = pos;
                while (pos < len && (Character.isLetterOrDigit(src.charAt(pos))
                        || src.charAt(pos) == '_')) pos++;
                String word = src.substring(s, pos);
                Section sec = sectionFor(word);
                if (sec != Section.NONE) {
                    section = sec;
                    if (sec == Section.RULES && rulesStart < 0) rulesStart = pos;
                    atLineStart = false;
                    continue;
                }
                // Not a section keyword: in Sets/Definitions a leading word is a
                // declaration name if followed (after ws) by '='.
                boolean declaration = false;
                if (section == Section.SETS || section == Section.DEFINITIONS) {
                    int save = pos;
                    int q = pos;
                    while (q < len && (src.charAt(q) == ' ' || src.charAt(q) == '\t')) q++;
                    if (q < len && src.charAt(q) == '=') {
                        declaration = true;
                        Named n = new Named(word, s, save);
                        if (section == Section.SETS) m.sets.add(n);
                        else m.definitions.add(n);
                    }
                }
                if (!declaration && section != Section.ALPHABET && section != Section.NONE)
                    m.nameRefs.add(new LexcModel.SymbolRef(word, s, pos));
                atLineStart = false;
                continue;
            }
            atLineStart = false;
            if (section != Section.ALPHABET && section != Section.NONE && Character.isLetter(c)) {
                int s = pos++;
                while (pos < len && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '_')) pos++;
                m.nameRefs.add(new LexcModel.SymbolRef(src.substring(s, pos), s, pos));
                continue;
            }

            // Rule titles and quoted text.
            if (c == '"') {
                int s = pos; pos++;
                StringBuilder sb = new StringBuilder();
                while (pos < len && src.charAt(pos) != '"'
                        && src.charAt(pos) != '\n') {
                    sb.append(src.charAt(pos)); pos++;
                }
                if (pos < len && src.charAt(pos) == '"') pos++;
                if (section == Section.RULES) m.rules.add(new Rule(sb.toString(), s, pos));
                continue;
            }

            // Archiphoneme symbol %{X%}, possibly with ":surface".
            if (c == '%' && pos + 1 < len && src.charAt(pos + 1) == '{') {
                int s = pos;
                String canon = readBraceSymbol(src, pos);
                pos += rawBraceLen(src, pos);
                m.archiphonemeRefs.add(new LexcModel.SymbolRef(canon, s, pos));
                // optional ":surface"
                if (pos < len && src.charAt(pos) == ':') {
                    int colon = pos; pos++;
                    int surfStart = pos;
                    // surface is a single symbol: %X, a char, or %{...%}
                    String surf = readSurface(src, pos);
                    pos += surf.length();
                    if (section == Section.ALPHABET) {
                        m.resolvedArchiphonemes.add(new Resolved(
                                canon, src.substring(surfStart, pos), s, pos));
                    }
                }
                continue;
            }

            // Any other %-escape: skip the escaped pair.
            if (c == '%' && pos + 1 < len) { pos += 2; continue; }

            pos++;
        }
        if (rulesStart >= 0) {
            m.indexCenters(src, rulesStart, cancel);
            m.findings = TwolChecks.analyze(src, rulesStart, m, cancel);
        }
        return m;
    }

    private static final Pattern ARROW = Pattern.compile("<<=>>|<=>|/<=|=>|<=");
    private static final Pattern PAIR = Pattern.compile("([\\p{L}_][\\p{L}\\p{N}_]*)\\s*:");
    private static final Pattern BINDING = Pattern.compile("([\\p{L}_][\\p{L}\\p{N}_]*)\\s+in\\s*\\(([^)]*)\\)");

    // Preserve offsets while hiding escaped punctuation, comments and rule titles.
    // Only symbols on the lexical side of the centre and their 'where' bindings
    // count. In particular, a context mentioning the symbol is not a target.
    private void indexCenters(String src, int start, Runnable cancel) {
        char[] masked = src.toCharArray();
        for (int i = start; i < masked.length; i++) {
            char c = masked[i];
            if (c == '%' && i + 1 < masked.length) {
                masked[i] = masked[i+1] = '~';
                i++;
            } else if (c == '!' || c == '"') {
                masked[i] = c == '"' ? ';' : ' ';
                while (i + 1 < masked.length && masked[i+1] != '\n') {
                    char d = masked[++i];
                    masked[i] = ' ';
                    if (c == '"' && d == '"') break;
                }
            }
        }
        String code = new String(masked);
        var arrows = ARROW.matcher(code).region(start, code.length());
        int title = -1;
        while (arrows.find()) {
            cancel.run();
            while (title + 1 < rules.size() && rules.get(title + 1).start < arrows.start()) title++;
            String rule = title < 0 ? "" : rules.get(title).name;
            int left = Math.max(start, code.lastIndexOf(';', arrows.start()) + 1);
            collectCenters(code, left, arrows.start(), rule);
            var pairs = PAIR.matcher(code).region(left, arrows.start());
            if (!pairs.find()) continue;
            int next = title + 1 < rules.size() ? rules.get(title + 1).start : code.length();
            var following = ARROW.matcher(code).region(arrows.end(), next);
            if (following.find()) next = following.start();
            var bindings = BINDING.matcher(code).region(arrows.end(), next);
            while (bindings.find()) {
                pairs.reset().region(left, arrows.start());
                while (pairs.find()) {
                    if (pairs.group(1).equals(bindings.group(1))) {
                        collectCenters(code, bindings.start(2), bindings.end(2), rule);
                        break;
                    }
                }
            }
        }
    }

    private void collectCenters(String code, int start, int end, String rule) {
        int first = 0, hi = archiphonemeRefs.size();
        while (first < hi) {
            int mid = (first + hi) >>> 1;
            if (archiphonemeRefs.get(mid).start < start) first = mid + 1;
            else hi = mid;
        }
        for (int k = first; k < archiphonemeRefs.size(); k++) {
            var ref = archiphonemeRefs.get(k);
            if (ref.end > end) break;
            int prev = ref.start - 1;
            while (prev >= start && Character.isWhitespace(code.charAt(prev))) prev--;
            if (prev >= start && code.charAt(prev) == ':') continue;
            centers.add(new Center(ref.canonical, ref.start, ref.end, rule));
        }
    }

    private static Section sectionFor(String word) {
        switch (word) {
            case "Alphabet": return Section.ALPHABET;
            case "Sets": return Section.SETS;
            case "Definitions": return Section.DEFINITIONS;
            case "Rules": return Section.RULES;
            default: return Section.NONE;
        }
    }

    /** Reads the canonical {@code {X}} from a {@code %{X%}} at {@code p}. */
    private static String readBraceSymbol(String src, int p) {
        int len = src.length();
        StringBuilder sb = new StringBuilder("{");
        int i = p + 2;  // skip %{
        while (i < len) {
            char c = src.charAt(i);
            if (c == '%' && i + 1 < len) {
                char n = src.charAt(i + 1);
                if (n == '}') { sb.append('}'); break; }
                sb.append(n); i += 2;
            } else if (c == '}') { sb.append('}'); break; }
            else if (c == '\n') break;
            else { sb.append(c); i++; }
        }
        return sb.toString();
    }

    /** Raw character length of a {@code %{...%}} token at {@code p}. */
    private static int rawBraceLen(String src, int p) {
        int len = src.length();
        int i = p + 2;
        while (i < len) {
            char c = src.charAt(i);
            if (c == '%' && i + 1 < len) {
                char n = src.charAt(i + 1);
                if (n == '}') { i += 2; break; }
                i += 2;
            } else if (c == '}') { i++; break; }
            else if (c == '\n') break;
            else i++;
        }
        return i - p;
    }

    /** Reads one surface symbol after a ':' (a %-escape, a %{..%}, or one char). */
    private static String readSurface(String src, int p) {
        int len = src.length();
        if (p >= len) return "";
        char c = src.charAt(p);
        if (c == '%' && p + 1 < len) {
            if (src.charAt(p + 1) == '{') {
                return src.substring(p, p + rawBraceLen(src, p));
            }
            return src.substring(p, p + 2);  // %0, %  etc.
        }
        return String.valueOf(c);
    }
}
