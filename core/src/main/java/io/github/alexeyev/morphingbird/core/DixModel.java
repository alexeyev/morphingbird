package io.github.alexeyev.morphingbird.core;

import java.util.ArrayList;
import java.util.List;

/**
 * A lenient extractor for lttoolbox dictionary XML ({@code .dix} / {@code .lsx}
 * / {@code .metadix}). For the cross-file symbol graph we need:
 * <ul>
 *   <li><b>{@code <sdef n="np"/>}</b> — symbol (tag) <em>definitions</em>;</li>
 *   <li><b>{@code <s n="np"/>}</b> — symbol (tag) <em>uses</em>. These share the
 *       morphological tag vocabulary with the HFST side: {@code n="np"} is the
 *       same logical tag as lexc {@code %<np%>} / CG3 {@code np}, so the index
 *       unifies them as {@code <np>};</li>
 *   <li><b>{@code <pardef n="..">}</b> paradigm definitions and
 *       <b>{@code <par n="..">}</b> uses — lttoolbox-internal cross-references.</li>
 * </ul>
 *
 * <p>The scanner preserves source offsets and tolerates unfinished tags.</p>
 */
public final class DixModel {

    /** A {@code <sdef>} / {@code <pardef>} definition with the name's source range. */
    public static final class Def {
        public final String name;
        public final int start;   // start of the name attribute *value*
        public final int end;
        public Def(String name, int start, int end) {
            this.name = name; this.start = start; this.end = end;
        }
    }

    /** A reference (a {@code <s>} tag use or a {@code <par>} use). */
    public static final class Ref {
        public final String name;
        public final int start;
        public final int end;
        public Ref(String name, int start, int end) {
            this.name = name; this.start = start; this.end = end;
        }
    }

    public final List<Def> sdefs = new ArrayList<>();   // tag definitions
    public final List<Ref> sUses = new ArrayList<>();   // tag uses (<s n="..">)
    public final List<Def> pardefs = new ArrayList<>(); // paradigm definitions
    public final List<Ref> parUses = new ArrayList<>(); // paradigm uses (<par n="..">)


    public static DixModel parse(String src) { return parse(src, () -> {}); }

    /** One forward scan. Never resolve an entity or open a referenced resource. */
    public static DixModel parse(String src, Runnable cancel) {
        var m = new DixModel();
        int count = 0;
        for (int i = 0, n = src.length(); (i = src.indexOf('<', i)) >= 0;) {
            if ((count++ & 1023) == 0) cancel.run();
            if (src.startsWith("<!--", i)) { i = after(src, i + 4, "-->"); continue; }
            if (src.startsWith("<![CDATA[", i)) { i = after(src, i + 9, "]]>"); continue; }
            if (src.startsWith("<?", i)) { i = after(src, i + 2, "?>"); continue; }
            if (src.startsWith("<!", i)) { i = skipDeclaration(src, i + 2); continue; }
            int start = ++i;
            if (i == n || (src.charAt(i) != 's' && src.charAt(i) != 'p')) continue;
            while (i < n && nameChar(src.charAt(i))) i++;
            if (i == n || !Character.isWhitespace(src.charAt(i))) continue;
            String tag = src.substring(start, i);
            if (!tag.equals("s") && !tag.equals("sdef") && !tag.equals("par") && !tag.equals("pardef")) continue;
            while (i < n) {
                i = spaces(src, i);
                if (i >= n || !nameChar(src.charAt(i))) break;
                int attr = i;
                while (i < n && nameChar(src.charAt(i))) i++;
                boolean wanted = i == attr + 1 && src.charAt(attr) == 'n';
                i = spaces(src, i);
                if (i == n || src.charAt(i) != '=') break;
                i = spaces(src, i + 1);
                if (i >= n || (src.charAt(i) != '"' && src.charAt(i) != '\'')) break;
                char quote = src.charAt(i++);
                int offset = i;
                while (i < n && src.charAt(i) != quote && src.charAt(i) != '<') i++;
                if (i == n || src.charAt(i) != quote) break;
                if (wanted && offset < i) {
                    String value = src.substring(offset, i);
                    switch (tag) {
                        case "s" -> m.sUses.add(new Ref(value, offset, i));
                        case "sdef" -> m.sdefs.add(new Def(value, offset, i));
                        case "par" -> m.parUses.add(new Ref(value, offset, i));
                        case "pardef" -> m.pardefs.add(new Def(value, offset, i));
                    }
                    break;
                }
                i++;
            }
        }
        return m;
    }

    private static int spaces(String text, int i) {
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
        return i;
    }

    private static boolean nameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.' || c == ':';
    }

    private static int after(String s, int i, String delimiter) {
        int end = s.indexOf(delimiter, i);
        return end < 0 ? s.length() : end + delimiter.length();
    }

    private static int skipDeclaration(String s, int i) {
        int depth = 0;
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"' || c == '\'') i = after(s, i, String.valueOf(c));
            else if (c == '<' && s.startsWith("!--", i)) i = after(s, i + 3, "-->");
            else if (c == '[') depth++;
            else if (c == ']' && depth > 0) depth--;
            else if (c == '>' && depth == 0) break;
        }
        return i;
    }

    /** Canonical tag form for a lttoolbox symbol name, e.g. {@code np} -> {@code <np>}. */
    public static String tagCanonical(String name) {
        return "<" + name + ">";
    }
}
