package io.github.alexeyev.morphingbird.core;

import java.util.Locale;
import java.util.Set;

/** Shared, restartable tokenization for the index and the IDE. LIST values are tags.
 * SET operands and rule targets name sets, even when entirely lowercase. */
public final class Cg3Scanner {
    public enum Kind { SPACE, COMMENT, STRING, KEYWORD, SECTION, LIST_NAME, SET_NAME, REFERENCE, TAG, OTHER }
    private static final Set<String> KEYWORDS = Set.of("SELECT", "REMOVE", "IFF", "ADD", "MAP",
            "SUBSTITUTE", "APPEND", "DELIMITERS", "SOFT-DELIMITERS", "TEMPLATE", "BARRIER", "TARGET",
            "IF", "TO", "FROM", "OR", "AND", "NOT", "LINK", "NEGATE", "BEFORE", "AFTER", "WITHIN",
            "STATIC", "CONSTRAINTS", "MAPPINGS", "CORRECTIONS", "SUBREADINGS", "SETCHILD", "SETPARENT");
    private static final int START = 0, LIST_NAME = 1, SET_NAME = 2, LIST = 3, RULE = 4;
    private final CharSequence text;
    private final int end;
    private int pos, start, state;
    private int mode, literalDepth;

    public Cg3Scanner(CharSequence text, int start, int end, int initialState) {
        this.text = text;
        this.pos = start;
        this.end = end;
        mode = initialState & 7;
        literalDepth = initialState >>> 3;
    }

    public int start() { return start; }
    public int end() { return pos; }
    public int state() { return state; }
    public String word() { return text.subSequence(start, pos).toString(); }
    private char at(int i) { return i < end ? text.charAt(i) : '\0'; }
    private static boolean flag(char c) { return c == 'i' || c == 'r' || c == 'v' || c == 'l'; }
    private static boolean separator(char c) {
        return Character.isWhitespace(c) || "()=;\"".indexOf(c) >= 0;
    }

    public Kind next() {
        state = mode | (literalDepth << 3);
        start = pos;
        if (pos >= end) return null;
        char c = at(pos++);
        if (Character.isWhitespace(c)) {
            while (pos < end && Character.isWhitespace(at(pos))) pos++;
            return Kind.SPACE;
        }
        if (c == '#') {
            while (pos < end && at(pos) != '\n' && at(pos) != '\r') pos++;
            return Kind.COMMENT;
        }
        if (c == ';') {
            mode = START;
            literalDepth = 0;
            return Kind.OTHER;
        }
        if (c == '=') {
            if (mode == LIST_NAME) mode = LIST;
            if (mode == SET_NAME) mode = RULE;
            return Kind.OTHER;
        }
        if (c == '"') {
            while (pos < end && at(pos) != '\n' && at(pos) != '\r') {
                char ch = at(pos++);
                if (ch == '\\' && pos < end) pos++;
                else if (ch == '"') break;
            }
            while (flag(at(pos))) pos++;
            int q = pos;
            while (at(q) == ' ' || at(q) == '\t') q++;
            if (flag(at(q)) && (q + 1 == end || separator(at(q + 1)))) pos = q + 1;
            return Kind.STRING;
        }
        if (c == '(') {
            if (literalDepth > 0 || mode == LIST || !positionFollows()) literalDepth++;
            return Kind.OTHER;
        }
        if (c == ')') {
            if (literalDepth > 0) literalDepth--;
            return Kind.OTHER;
        }
        // Read punctuation, combining marks, percent signs and slashes as part
        // of a name. Backslash escapes a delimiter in CG, unlike lexc.
        if (c == '\\' && pos < end) pos++;
        while (pos < end && !separator(at(pos))) {
            if (at(pos++) == '\\' && pos < end) pos++;
        }
        if (mode == LIST_NAME) { mode = LIST; return Kind.LIST_NAME; }
        if (mode == SET_NAME) { mode = RULE; return Kind.SET_NAME; }
        String word = word();
        if (mode == LIST || literalDepth != 0) {
            if (c == '<' && word.length() > 2 && word.endsWith(">") && Character.isLetter(word.charAt(1)))
                return Kind.TAG;
            return tag(word) ? Kind.TAG : Kind.OTHER;
        }
        String keyword = word.toUpperCase(Locale.ROOT);
        if (mode == START) {
            if (keyword.equals("LIST")) { mode = LIST_NAME; return Kind.KEYWORD; }
            if (keyword.equals("SET")) { mode = SET_NAME; return Kind.KEYWORD; }
            if (keyword.equals("SECTION") || keyword.endsWith("-SECTIONS") || keyword.equals("MAPPINGS")
                    || keyword.equals("CONSTRAINTS") || keyword.equals("CORRECTIONS")) return Kind.SECTION;
            mode = RULE;
        }
        int colon = keyword.indexOf(':');
        if (KEYWORDS.contains(colon < 0 ? keyword : keyword.substring(0, colon))) return Kind.KEYWORD;
        if (Character.isDigit(c) || "+-*?|".indexOf(c) >= 0) return Kind.OTHER;
        return Kind.REFERENCE;
    }

    // A positional test such as (-1 noun) contains a set reference. The
    // inner list in (-1 (n sg)) and a target such as SELECT (n) contain tags.
    private boolean positionFollows() {
        int i = pos;
        while (i < end && Character.isWhitespace(at(i))) i++;
        char c = at(i);
        if (Character.isDigit(c) || "*+-?".indexOf(c) >= 0) return true;
        if (!Character.isUpperCase(c)) return false;
        int first = i;
        while (i < end && !separator(at(i))) i++;
        String head = text.subSequence(first, i).toString();
        return head.equals("NOT") || head.equals("NEGATE") || head.equals("ALL") || head.equals("NONE")
                || head.startsWith("T:") || head.equals("PARENT") || head.equals("CHILD");
    }

    private static boolean tag(String word) {
        boolean letter = false;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (Character.isLowerCase(c)) letter = true;
            else if (!Character.isDigit(c) && c != '-' && c != '_') return false;
        }
        return letter;
    }
}
