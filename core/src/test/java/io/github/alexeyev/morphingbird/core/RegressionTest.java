package io.github.alexeyev.morphingbird.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static io.github.alexeyev.morphingbird.core.MorphologyLookup.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class RegressionTest {
    @Test void indexKeepsTransducersSeparate() {
        String src = "LEXICON Root\nAlpha ;\nLEXICON Alpha\na # ;\n";
        var index = new SymbolIndex();
        for (int i=0; i<4; i++) index.addLexc(i+".lexc", LexcParser.parse(src));
        assertEquals(4, index.lexiconDefinitions("Alpha").size());
        assertNull(index.lexiconDefinition("Alpha"));
        assertTrue(index.lexiconRenameSites("Alpha").isEmpty());
        var sites = index.lexiconRenameSites("Alpha","1.lexc");
        assertEquals(Set.of("1.lexc"), sites.keySet());
        assertEquals(2, sites.get("1.lexc").size());
        assertTrue(sites.get("1.lexc").getFirst().start > sites.get("1.lexc").getLast().start);
        assertTrue(index.validate().isEmpty());
    }

    @Test void graphTraversesFromRootAcrossFragments() {
        var main = new SymbolIndex();
        main.addLexc("main.lexc", LexcParser.parse("LEXICON Root\nPart ;\n"));
        var fragment = new SymbolIndex();
        fragment.addLexc("other.lexc", LexcParser.parse(
                "LEXICON Part\nX ;\nLEXICON X\nY ;\nLEXICON Y\nX ;\nLEXICON A\nB ;\nLEXICON B\nA ;\n"));
        var idx = SymbolIndex.join(List.of(main, fragment));
        assertEquals(List.of("A","B"),idx.validate().stream()
                .filter(d -> d.kind == SymbolIndex.Diagnostic.Kind.UNREACHABLE_LEXICON).map(d->d.symbol).toList());
        assertEquals(List.of("Root","Part","X","Y"),idx.validate().stream()
                .filter(d -> d.kind == SymbolIndex.Diagnostic.Kind.DEAD_END).map(d->d.symbol).toList());
        assertEquals(6, idx.validate().size());
        assertEquals(2, idx.lexiconRenameSites("Part","main.lexc").size());
    }

    @Test void ambiguousFragmentPreventsPartialRename() {
        var idx = new SymbolIndex();
        idx.addLexc("a.lexc",LexcParser.parse("LEXICON Root\nA ;\nLEXICON A\na # ;"));
        idx.addLexc("b.lexc",LexcParser.parse("LEXICON Root\nb # ;"));
        idx.addLexc("c.lexc",LexcParser.parse("LEXICON C\nc A ;"));
        assertTrue(idx.lexiconRenameSites("A","a.lexc").isEmpty());
    }

    @Test void tagFixRequiresUniqueTarget() {
        var idx = new SymbolIndex();
        for (String file : List.of("x.lexc","y.lexc"))
            idx.addLexc(file,LexcParser.parse("Multichar_Symbols\n%<n%>\nLEXICON Root\nx # ;"));
        assertNull(idx.multicharFileFor("unrelated.udx"));
        assertEquals("y.lexc",idx.multicharFileFor("y.rlx"));
    }

    @Test void distinguishCentresBindingsAndContexts() {
        String text = "Alphabet\n%{G%}:g %{A%}:a ;\nRules\n\"Title %{G%} =>\"\n"
                +"! %{A%}:a => _ ;\n%{G%}:0 <=> %{A%}: _ ;\n"
                +"\"Named\"\nCx:Cy <=> _ %{A%}: ;\n where Cx in ( %{G%} ) Cy in ( k ) matched ;\n";
        var parsed = TwolModel.parse(text);
        var idx = new SymbolIndex();
        idx.addTwol("g.twol",parsed);
        assertEquals(List.of(text.indexOf("%{G%}:0"),text.lastIndexOf("%{G%}")),
                idx.ruleCenters("{G}").stream().map(l->l.start).toList());
        assertTrue(idx.ruleCenters("{A}").isEmpty());
        assertEquals(1,idx.alphabetPairs("{G}").size());
        assertEquals(1,idx.archiphonemeResolutions("{A}").size());
    }

    @Test void compilerDiagnosticsPreserveSourceLines() {
        var diagnostics = new ArrayList<CompilerRunner.Diag>();
        CompilerRunner.parseDiagnostics(CompilerRunner.Kind.TWOL,
                "syntax error\r\non line 8:\r\nAborted.\nException in parser.yy on line: 541", "bad.twol", diagnostics);
        CompilerRunner.parseDiagnostics(CompilerRunner.Kind.LEXC,
                "Root...a file.lexc:12.3-5: syntax error", "a file.lexc", diagnostics);
        CompilerRunner.parseDiagnostics(CompilerRunner.Kind.CG3,
                "Warning: missing semicolon near line 7", "a.rlx", diagnostics);
        assertEquals(List.of(8,12,7),diagnostics.stream().map(d->d.line).toList());
        assertEquals("syntax error",diagnostics.getFirst().message);
        assertEquals(3,diagnostics.get(1).column);
        assertEquals(CompilerRunner.Diag.Severity.WARNING, diagnostics.getLast().severity);
    }

    @Test void unrecognizedCompilerErrorGetsFileLevelDiagnostic(@TempDir Path dir) throws Exception {
        assumeTrue(Files.isExecutable(Path.of("/bin/sh")));
        var tool = Files.writeString(dir.resolve("hfst-twolc"),"#!/bin/sh\necho 'could not parse' >&2\nexit 7\n");
        assumeTrue(tool.toFile().setExecutable(true));
        var res = CompilerRunner.compile(CompilerRunner.Kind.TWOL,"bad.twol","...",dir.toString());
        assertEquals(1,res.diagnostics.size());
        var d = res.diagnostics.getFirst();
        assertEquals(0,d.line);
        assertTrue(d.message.contains("7") && d.message.contains("could not parse"));
    }

    @Test void tagShapedBytesSayNothingAboutTraining() {
        var m = ProbModel.parse(new byte[] {1,3,1,'a',1,'d',1,'j'});
        assertEquals(ProbModel.Status.UNKNOWN,m.status);
        assertEquals(Set.of("adj"),m.tags);
        assertEquals(ProbModel.Status.EMPTY,ProbModel.parse(null).status);
        assertEquals(ProbModel.Status.ZERO_FILLED,ProbModel.parse(new byte[128]).status);
        assertEquals(ProbModel.Status.UNKNOWN,ProbModel.parse(new byte[]{12,42,0}).status);
        var text = String.join(" ",BuildGraphRenderer.probHints(m,Set.of("<noun>")));
        assertFalse(text.contains("trained") || text.contains("retrain") || text.contains("disambiguate"));
    }

    @Test void compareSetsAndRejectIncompleteOutput() throws Exception {
        var words = inputs("cat\nkitten\ncat\ndog\n");
        var before = MorphologyLookup.parse("a",Direction.ANALYZE,words,
                "cat\tcat<n>\t1\nkitten\tkitten+?\tinf\ndog\tdog<n>\t0\n");
        var after = MorphologyLookup.parse("b",Direction.ANALYZE,words,
                "cat\tcat<v>\t1\ncat\tcat<n>\t0\ncat\tcat<n>\t2\nkitten\tkitten<n>\t0\ndog\tdog+?\tinf\n");
        var diff = compare(before, after);
        assertEquals(3,diff.size());
        assertTrue(diff.getFirst().newlyAmbiguous());
        assertEquals(Set.of("cat<v>"),diff.getFirst().added());
        assertTrue(diff.getLast().lostAll());
        assertEquals(Set.of("dog<n>"),diff.getLast().lost());
        assertThrows(IOException.class,()-> MorphologyLookup.parse("x",Direction.ANALYZE,words,"cat\tcat<n>\t0\n"));
        assertThrows(IllegalArgumentException.class,()->compare(before,new Snapshot(Direction.GENERATE,"x",before.readings())));
        assertThrows(IllegalArgumentException.class,()->compare(before,new Snapshot(Direction.ANALYZE,"x",Map.of())));
    }

    @Test void sourceTraceHandlesEscapesAndEpsilonCycle() {
        var routes = SourceTrace.routes("LEXICON Root\nLoop ;\nLEXICON Loop\nLoop ;\n"
                + "ice% cream:ice% cream N ;\nLEXICON N\n%<n%>:%{N%} # ;\n","ice cream<n>",()->{});
        assertEquals(1,routes.size());
        assertEquals("ice cream{N}",routes.getFirst().intermediate());
        assertTrue(routes.getFirst().path().contains("N (L7)"));
    }

    @Test void liveHfstRoundTripAndRuleRejection(@TempDir Path temp) throws Exception {
        for (String bin : List.of("hfst-lexc","hfst-twolc","hfst-compose-intersect","hfst-invert",
                "hfst-lookup","hfst-pair-test","hfst-strings2fst")) assumeTrue(LocalTool.resolve(bin,null)!=null);
        var fixture = Path.of("../tools/regression");
        String lexc = Files.readString(fixture.resolve("toy.lexc"));
        String twol = Files.readString(fixture.resolve("toy.twol"));
        Files.writeString(temp.resolve("toy.lexc"),lexc);
        Files.writeString(temp.resolve("toy.twol"),twol);
        Runnable cancel = ()->{};
        run(temp,cancel,"hfst-lexc","toy.lexc","-o","lex.hfst");
        run(temp,cancel,"hfst-twolc","toy.twol","-o","rules.hfst");
        run(temp,cancel,"hfst-compose-intersect","-1","lex.hfst","-2","rules.hfst","-o","gen.hfst");
        run(temp,cancel,"hfst-invert","-i","gen.hfst","-o","ana.hfst");
        var a = lookup(temp.resolve("ana.hfst"),Direction.ANALYZE,"cats\ncatz",cancel);
        assertEquals(Set.of("cat<n><pl>"),a.readings().get("cats"));
        assertTrue(a.readings().get("catz").isEmpty());
        var g = lookup(temp.resolve("gen.hfst"),Direction.GENERATE,"cat<n><pl>",cancel);
        assertEquals(Set.of("cats"),g.readings().get("cat<n><pl>"));
        String trace = SourceTrace.explain("cat<n><pl>","cats",lexc,twol,temp.resolve("rules.hfst"),cancel);
        assertTrue(trace.contains("Verified correspondence   c a t {S}:s"),trace);
        assertTrue(trace.contains("Rejected alternative   c a t {S}:z"),trace);
        assertTrue(trace.contains("• plural after t"),trace);
    }
}
