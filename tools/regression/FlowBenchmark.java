import io.github.alexeyev.morphingbird.core.*;
import java.nio.file.*;
import java.util.*;

/** Informational timings. Input text is loaded beforehand. No wall-clock assertions. */
public class FlowBenchmark {
    private static volatile Object sink;

    public static void main(String[] args) throws Exception {
        for (String path : args) {
            String src = Files.readString(Path.of(path));
            String twol = Files.readString(Path.of(path.replaceFirst("\\.lexc$", ".twol")));
            var model = LexcParser.parse(src);
            var root = Objects.requireNonNull(model.lexicon("Root"));
            int offset = root.nameStart;
            int count = model.lexicons.stream().mapToInt(l -> l.entries.size()).sum();
            int samples = 20;
            long[][] times = new long[4][samples];
            for (int i = -8; i < samples; i++) {
                long start = System.nanoTime();
                var index = new SymbolIndex();
                index.addLexc(path, LexcParser.parse(src));
                index.addTwol("rules.twol", TwolModel.parse(twol));
                long built = System.nanoTime();
                var checks = index.validate();
                long checked = System.nanoTime();
                var report = index.explain(path, offset, () -> {});
                long explained = System.nanoTime();
                for (int j = 0; j < 1000; j++) sink = index.validateFile(path, () -> {});
                long queried = System.nanoTime();
                if (report.steps().isEmpty()) throw new AssertionError(report);
                if (i == 0) {
                    var stats = new TreeMap<SymbolIndex.Diagnostic.Kind,Integer>();
                    checks.forEach(d -> stats.merge(d.kind, 1, Integer::sum));
                    System.out.printf("%s  %d entries  %s%n", Path.of(path).getFileName(), count, stats);
                }
                if (i >= 0) {
                    times[0][i] = built - start;
                    times[1][i] = checked - built;
                    times[2][i] = explained - checked;
                    times[3][i] = queried - explained;
                }
            }
            int k = 0;
            for (String name : List.of("parse and index", "validate", "explain Root", "1000 cached reads")) {
                long[] values = times[k++];
                Arrays.sort(values);
                System.out.printf(Locale.ROOT, "  %-18s median %8.3f ms   p95 %8.3f ms%n",
                        name, (values[9] + values[10]) / 2e6, values[18] / 1e6);
            }
        }
    }
}
