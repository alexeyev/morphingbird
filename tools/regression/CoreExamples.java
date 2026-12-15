import io.github.alexeyev.morphingbird.core.*;
import java.util.*;
import java.nio.file.*;

public class CoreExamples {
    static int failures;
    static void check(String label, boolean good, Object actual) {
        if (!good) failures++;
        System.out.println("CORE " + (good ? "PASS " : "FAIL ") + label + " | " + actual);
    }
    public static void main(String[] args) throws Exception {
        var idx = new SymbolIndex();
        idx.addLexc("cycle.lexc", LexcParser.parse(
            "LEXICON Root\ncat:cat # ;\nLEXICON A\na:a B ;\nLEXICON B\nb:b A ;\n"));
        var dead = idx.validate().stream()
            .filter(d -> d.kind == SymbolIndex.Diagnostic.Kind.UNREACHABLE_LEXICON)
            .map(d -> d.symbol).toList();
        check("Report a disconnected cycle", dead.containsAll(List.of("A", "B")), dead);

        var prob = ProbModel.parse(new byte[]{1,3,1,'a',1,'d',1,'j'});
        check("Avoid claiming training from one string", !prob.note.startsWith("Trained tagger model"), prob.note);

        var cg = Cg3Model.parse("LIST X = what ;\nSELECT (nom) ;\n");
        var ud = UdxModel.parse("_\t_\tghost\t_\t_\t_\t_\t_\n");
        var graph = new SymbolIndex();
        graph.addLexc("test.lexc", LexcParser.parse("Multichar_Symbols\n%<nom%>\nLEXICON Root\ncat # ;\n"));
        graph.addCg3("test.rlx", cg);
        graph.addUdx("test.udx", ud);
        var flags = graph.validate().stream().filter(d->d.kind==SymbolIndex.Diagnostic.Kind.UNDECLARED_TAG)
                .map(d->d.symbol).sorted().toList();
        check("CG3 and UDX warnings exist in the core", flags.equals(List.of("<ghost>","<what>")), flags);

        String source = "Alphabet\n a b ;\n\nRules\n\n\"bad rule\"\na:b <=> _ ;\nthis is not valid twol syntax @@@\n";
        var res = CompilerRunner.compile(CompilerRunner.Kind.TWOL,"bad.twol", source, null);
        if (res.toolAvailable) {
            Path dir = Files.createTempDirectory("twol-check-");
            Path in = dir.resolve("bad.twol"), out = dir.resolve("bad.hfst");
            try {
                Files.writeString(in, source);
                var p = new ProcessBuilder("hfst-twolc",in.toString(),"-o",out.toString()).redirectErrorStream(true).start();
                String log = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                int exit = p.waitFor();
                System.out.println("HFST exit " + exit + " | " + log.strip().replace(dir.toString(), "<temp>").replace('\n',' '));
                if (exit != 0 && log.contains("line 8")) {
                    check("Show the TWOL error on line 8",res.diagnostics.stream().anyMatch(d -> d.line == 8),res.diagnostics);
                } else System.out.println("CORE SKIP HFST gave a different response to the reference input.");
            } finally {
                Files.deleteIfExists(out); Files.deleteIfExists(in); Files.deleteIfExists(dir);
            }
        } else System.out.println("CORE SKIP hfst-twolc is absent.");
        if (failures > 0) System.exit(1);
    }
}
