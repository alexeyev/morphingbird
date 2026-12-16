package io.github.alexeyev.morphingbird.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read flat apertium-regtest groups, including input-free custom commands. */
public final class TestSuiteModel {
    public static final class Test {
        public final String name, inputFile, mode, command;
        public Test(String name, String inputFile, String mode) {
            this(name, inputFile, mode, null);
        }
        public Test(String name, String inputFile, String mode, String command) {
            this.name = name;
            this.inputFile = inputFile;
            this.mode = mode;
            this.command = command;
        }
    }

    public final List<Test> tests = new ArrayList<>();
    // Read JSON strings as tokens so quoted shell braces or escaped quotes cannot end a group.
    private static final Pattern TOKEN = Pattern.compile("\"(?:[^\"\\\\]++|\\\\.)*+\"|[{}\\[\\]:,]|[^\\s\"{}\\[\\]:,]++");
    private static String unquote(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 1; i < s.length()-1; i++) {
            char c = s.charAt(i);
            if (c == '\\' && i+1 < s.length()-1) {
                c = s.charAt(++i);
                if (c == 'u' && i+4 < s.length()-1) {
                    try { c = (char) Integer.parseInt(s, i+1, i+5, 16); i += 4; }
                    catch (NumberFormatException ignored) { return ""; }
                } else if ("nrtbf".indexOf(c) >= 0) c = ' ';
            }
            out.append(c);
        }
        return out.toString();
    }

    public static TestSuiteModel parse(String json) {
        TestSuiteModel m = new TestSuiteModel();
        if (json == null) return m;
        Matcher tokens = TOKEN.matcher(json);
        String group = null, field = null;
        Map<String,String> props = new LinkedHashMap<>();
        boolean value = false;
        int depth = 0;
        while (tokens.find()) {
            String token = tokens.group();
            switch (token) {
                case "{", "[" -> {
                    if (++depth == 2) {
                        props.clear();
                        if (token.equals("[")) group = null;
                    }
                    value = false;
                }
                case "}", "]" -> {
                    if (depth == 2 && group != null && !"settings".equals(group)
                            && (props.containsKey("mode") || props.containsKey("command") || props.containsKey("input")))
                        m.tests.add(new Test(group, props.get("input"), props.get("mode"), props.get("command")));
                    if (--depth < 0) return m;
                    value = false;
                }
                case ":" -> value = true;
                case "," -> { value = false; field = null; }
                default -> {
                    if (!token.startsWith("\"")) continue;
                    if (depth == 1 && !value) group = unquote(token);
                    if (depth == 2) {
                        if (!value) field = unquote(token);
                        else if (field != null) props.put(field, unquote(token));
                    }
                }
            }
        }
        return m;
    }

    /** Tests grouped by the mode they exercise. */
    public Map<String, List<String>> byMode() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Test t : tests) {
            if (t.mode == null) continue;
            out.computeIfAbsent(t.mode, k -> new ArrayList<>()).add(t.name);
        }
        return out;
    }
}
