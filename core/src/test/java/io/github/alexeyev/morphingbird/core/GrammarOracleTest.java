package io.github.alexeyev.morphingbird.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static io.github.alexeyev.morphingbird.core.SymbolIndex.Diagnostic.Kind.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class GrammarOracleTest {
    /** Exhaust the 12 possible edges on three lexicons and #. Use transitive
     * closure as an independent reference for the two linear traversals. */
    @Test void allThreeLexiconGraphs() {
        var names = List.of("Root", "A", "B", "#");
        for (int bits = 0; bits < 4096; bits++) {
            boolean[][] path = new boolean[4][4];
            StringBuilder src = new StringBuilder();
            for (int a = 0; a < 3; a++) {
                src.append("LEXICON ").append(names.get(a)).append('\n');
                path[a][a] = true;
                for (int b = 0; b < 4; b++) {
                    if ((bits & (1 << (a*4+b))) == 0) continue;
                    src.append(names.get(b)).append(" ;\n");
                    path[a][b] = true;
                }
            }
            for (int k=0; k<3; k++)
                for (int i=0; i<3; i++)
                    for (int j=0; j<4; j++)
                        path[i][j] |= path[i][k] && path[k][j];
            Map<String, SymbolIndex.Diagnostic.Kind> expected = new HashMap<>(), got = new HashMap<>();
            for (int i=0; i<3; i++) {
                if (!path[0][i]) expected.put(names.get(i), UNREACHABLE_LEXICON);
                else if (!path[i][3]) expected.put(names.get(i), DEAD_END);
            }
            var index = new SymbolIndex();
            index.addLexc("g", LexcParser.parse(src.toString()));
            for (var issue : index.validate()) got.put(issue.symbol, issue.kind);
            assertEquals(expected, got, src::toString);
        }
    }

    /** Optional development check. All external calls are confined to this
     * test. Compile the entire matrix once, then enumerate accepted strings. */
    @Test void compareFlagTriplesWithHfst(@TempDir Path dir) throws Exception {
        for (String bin : List.of("hfst-lexc","hfst-fst2strings"))
            assumeTrue(LocalTool.resolve(bin, null) != null);
        var ops = List.of("@P.F.a@", "@P.F.b@", "@N.F.a@", "@U.F.a@", "@U.F.b@", "@C.F@",
                "@D.F@", "@D.F.a@", "@R.F@", "@R.F.a@", "@R.F.b@");
        StringBuilder src = new StringBuilder("Multichar_Symbols\n"+String.join(" ", ops)+"\nLEXICON Root\n");
        var forms = new TreeSet<String>();
        for (int a=0; a<ops.size(); a++)
            for (int b=0; b<ops.size(); b++)
                for (int c=0; c<ops.size(); c++) {
                    String id = "w" + (char)('a'+a) + (char)('a'+b) + (char)('a'+c);
                    forms.add(id);
                    src.append(id).append(ops.get(a)).append(ops.get(b)).append(ops.get(c)).append(" # ;\n");
                }
        Files.writeString(dir.resolve("matrix.lexc"), src);
        MorphologyLookup.run(dir, () -> {}, "hfst-lexc", "-q", "matrix.lexc", "-o", "matrix.hfst");
        var enumeration = MorphologyLookup.run(dir, () -> {}, "hfst-fst2strings", "-X", "obey-flags", "matrix.hfst");
        var expected = new TreeSet<>(enumeration.stdout().lines().toList());
        var index = new SymbolIndex();
        index.addLexc("matrix.lexc", LexcParser.parse(src.toString()));
        for (var issue : index.validate()) {
            assertEquals(FLAG_CONTRADICTION, issue.kind);
            int begin = src.lastIndexOf("\n", issue.loc.start)+1;
            assertTrue(forms.remove(src.substring(begin, begin+4)));
        }
        assertFalse(expected.isEmpty());
        assertEquals(expected, forms);
    }
}
