package io.github.alexeyev.morphingbird.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** One directed lookup against an existing HFST binary. Compare complete readings
 * as sets so a weight or ordering change cannot masquerade as a lost analysis. */
public final class MorphologyLookup {
    private MorphologyLookup() {}

    public enum Direction { ANALYZE, GENERATE }
    public record Snapshot(Direction direction, String binary, Map<String, Set<String>> readings) {
        public Snapshot {
            var copy = new LinkedHashMap<String, Set<String>>();
            readings.forEach((word, set) -> copy.put(word, Collections.unmodifiableSet(new TreeSet<>(set))));
            readings = Collections.unmodifiableMap(copy);
        }
    }
    public record Change(String input, Set<String> added, Set<String> lost, boolean newlyAmbiguous,
                         boolean lostAll) {}

    public static List<Change> compare(Snapshot before, Snapshot after) {
        if (before.direction != after.direction || !before.readings.keySet().equals(after.readings.keySet()))
            throw new IllegalArgumentException("Use the pinned direction and input list, or clear the baseline.");
        List<Change> changes = new ArrayList<>();
        before.readings.forEach((word, old) -> {
            var now = after.readings.get(word);
            if (old.equals(now)) return;
            var added = new TreeSet<>(now);
            added.removeAll(old);
            var lost = new TreeSet<>(old);
            lost.removeAll(now);
            changes.add(new Change(word, added, lost, old.size() <= 1 && now.size() > 1,
                    !old.isEmpty() && now.isEmpty()));
        });
        return List.copyOf(changes);
    }

    public static List<String> inputs(String lines) {
        var words = lines.lines().map(String::strip).filter(s -> !s.isEmpty()).distinct().toList();
        if (words.isEmpty()) throw new IllegalArgumentException("Enter one or more inputs, one per line.");
        if (words.size() > 10000 || words.stream().anyMatch(s -> s.length() > 4096
                || s.indexOf('\t') >= 0 || s.indexOf('\0') >= 0))
            throw new IllegalArgumentException("Use up to 10,000 inputs of up to 4,096 characters without tabs or NUL.");
        return words;
    }

    public static Snapshot lookup(Path binary, Direction direction, String lines, Runnable cancel)
            throws IOException, InterruptedException {
        var words = inputs(lines);
        binary = binary.toAbsolutePath().normalize();
        if (!Files.isRegularFile(binary)) throw new IOException("Select a compiled " +
                (direction == Direction.ANALYZE ? "analyzer" : "generator") + " file.");
        var temp = Files.createTempDirectory("morphingbird-lookup-");
        try {
            Path in = temp.resolve("input.txt");
            Files.writeString(in, String.join("\n", words) + "\n");
            var result = run(temp, cancel, "hfst-lookup", "-q", "-I", in.toString(), "-i", binary.toString());
            return parse(binary.toString(), direction, words, result.stdout());
        } finally {
            LocalTool.clean(temp);
        }
    }

    static LocalTool.Output run(Path temp, Runnable cancel, String name, String... args)
            throws IOException, InterruptedException {
        cancel.run();
        String bin = LocalTool.resolve(name, null);
        if (bin == null) throw new IOException("Could not find " + name + " on PATH. Install the HFST command-line tools.");
        var cmd = new ArrayList<>(List.of(bin));
        cmd.addAll(List.of(args));
        var result = LocalTool.run(new ProcessBuilder(cmd).directory(temp.toFile()), temp, false, cancel);
        if (result.exit() != 0) {
            String detail = (result.stderr() + "\n" + result.stdout()).strip();
            throw new IOException(name + " exited with code " + result.exit() + ". "
                    + detail.substring(0, Math.min(500, detail.length())));
        }
        return result;
    }

    static Snapshot parse(String binary, Direction direction, List<String> words, String output) throws IOException {
        var map = new LinkedHashMap<String, Set<String>>();
        words.forEach(word -> map.put(word, new TreeSet<>()));
        var seen = new HashSet<String>();
        for (String line : output.split("\\R")) {
            if (line.isBlank()) continue;
            String[] row = line.split("\t", -1);
            if (row.length < 2 || row.length > 3 || !map.containsKey(row[0]))
                throw new IOException("Unrecognized HFST result. Check the transducer and input encoding.");
            seen.add(row[0]);
            if (row[1].equals(row[0] + "+?") &&
                    (row.length == 2 || row[2].equalsIgnoreCase("inf"))) continue;
            map.get(row[0]).add(row[1]);
        }
        if (!seen.equals(map.keySet())) throw new IOException("HFST returned incomplete results. Comparison cancelled.");
        return new Snapshot(direction, binary, map);
    }

    public static String describe(Snapshot current, Snapshot before) {
        StringBuilder out = new StringBuilder();
        if (before != null) {
            var changes = compare(before, current);
            out.append(changes.size()).append(" of ").append(current.readings.size()).append(" inputs changed\n");
            for (var c : changes) {
                out.append('\n').append(c.input());
                if (c.lostAll()) out.append("   •  no outputs left");
                if (c.newlyAmbiguous()) out.append(current.direction == Direction.ANALYZE
                        ? "   •  newly ambiguous" : "   •  multiple forms now");
                out.append('\n');
                for (String r : c.lost()) out.append("  − ").append(r).append('\n');
                for (String r : c.added()) out.append("  + ").append(r).append('\n');
            }
            out.append("\nCurrent results\n");
        }
        current.readings.forEach((word, set) -> {
            out.append('\n').append(word).append('\n');
            if (set.isEmpty()) out.append("  (no result)\n");
            for (var r : set) out.append("  ").append(r.isEmpty() ? "ε" : r).append('\n');
        });
        return out.toString();
    }
}
