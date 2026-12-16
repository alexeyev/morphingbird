package io.github.alexeyev.morphingbird.core;

import java.io.IOException;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tier-2 validation: actually compile a single apertium source file with the
 * real toolchain and parse the diagnostics. This is IntelliJ-free (plain
 * {@link ProcessBuilder}) so it is unit-testable against an installed toolchain;
 * the IntelliJ layer wraps it in an {@code ExternalAnnotator}.
 *
 * <p>Isolation (Refalcon's lesson): the file is copied to a fresh temp directory
 * and compiled there, so a half-written buffer never corrupts the real build and
 * concurrent runs don't collide.</p>
 */
public final class CompilerRunner {

    /** A compiler diagnostic with a source position (1-based line/col). */
    public static final class Diag {
        public enum Severity { ERROR, WARNING }
        public final Severity severity;
        public final int line;     // 1-based; 0 if unknown
        public final int column;   // 1-based; 0 if unknown
        public final String message;
        public Diag(Severity sev, int line, int column, String message) {
            this.severity = sev; this.line = line; this.column = column;
            this.message = message;
        }
        @Override public String toString() {
            return severity + " " + line + ":" + column + " " + message;
        }
    }

    /** The kind of source, which determines the compiler invoked. */
    public enum Kind { LEXC, TWOL, CG3 }

    /** Result: the diagnostics plus whether the tool was found/ran. */
    public static final class Result {
        public final List<Diag> diagnostics;
        public final boolean toolAvailable;
        public final String toolName;
        public Result(List<Diag> d, boolean avail, String tool) {
            this.diagnostics = d; this.toolAvailable = avail; this.toolName = tool;
        }
    }


    /** Picks the compiler kind from a filename, or null if unsupported. */
    public static Kind kindForFile(String name) {
        if (name.endsWith(".lexc")) return Kind.LEXC;
        if (name.endsWith(".twol") || name.endsWith(".twoc") || name.endsWith(".twolc")) return Kind.TWOL;
        if (name.endsWith(".rlx")) return Kind.CG3;
        return null;
    }

    /**
     * Compiles {@code content} (the in-editor text) of the given kind in an
     * isolated temp dir and returns diagnostics. {@code toolOverrideDir} may hold
     * an explicit directory to find binaries in (else PATH is used).
     */
    public static Result compile(Kind kind, String fileName, String content,
                                 String toolOverrideDir) {
        return compile(kind, fileName, content, toolOverrideDir, () -> {});
    }

    public static Result compile(Kind kind, String fileName, String content,
                                 String toolOverrideDir, Runnable checkCancelled) {
        List<Diag> diags = new ArrayList<>();
        String tool = toolFor(kind);
        String bin = LocalTool.resolve(tool, toolOverrideDir);
        if (bin == null) {
            return new Result(diags, false, tool);
        }

        Path tmp = null;
        try {
            tmp = Files.createTempDirectory("apertium-tier2-");
            Path src = tmp.resolve(safeName(fileName, kind));
            Files.write(src, content.getBytes(StandardCharsets.UTF_8));
            Path out = tmp.resolve("out.hfst");

            List<String> cmd = command(kind, bin, src, out);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(tmp.toFile());
            // Full TWOL grammars can take several minutes, even for a small source file.
            var result = LocalTool.run(pb, tmp, true, checkCancelled, kind == Kind.TWOL ? 300 : 30);
            String output = result.stdout().replace(tmp.toString() + File.separator, "");
            parseDiagnostics(kind, output, src.getFileName().toString(), diags);
            if (result.exit() != 0 && diags.stream().noneMatch(d -> d.severity == Diag.Severity.ERROR)) {
                String details = output.strip().replaceAll("\\s+", " ");
                if (details.length() > 500) details = details.substring(0, 500) + "…";
                diags.add(new Diag(Diag.Severity.ERROR, 0, 0,
                        "Compiler exited with code " + result.exit() + ". " + details));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            diags.add(new Diag(Diag.Severity.WARNING, 0, 0, "Compilation interrupted"));
        } catch (IOException e) {
            diags.add(new Diag(Diag.Severity.ERROR, 0, 0, "Compilation failed. " + e.getMessage()));
        } finally {
            LocalTool.clean(tmp);
        }
        return new Result(diags, true, tool);
    }

    private static String toolFor(Kind kind) {
        switch (kind) {
            case LEXC: return "hfst-lexc";
            case TWOL: return "hfst-twolc";
            case CG3:  return "cg-comp";
            default:   return null;
        }
    }

    private static List<String> command(Kind kind, String bin, Path src, Path out) {
        List<String> cmd = new ArrayList<>();
        cmd.add(bin);
        switch (kind) {
            case LEXC:
                // hfst-lexc <file> -o <out>
                cmd.add(src.toString());
                cmd.add("-o");
                cmd.add(out.toString());
                break;
            case TWOL:
                // hfst-twolc <file> -o <out>
                cmd.add(src.toString());
                cmd.add("-o");
                cmd.add(out.toString());
                break;
            case CG3:
                // cg-comp <file> <out>
                cmd.add(src.toString());
                cmd.add(out.toString());
                break;
        }
        return cmd;
    }

    /** File name in temp dir; keep extension so the tool recognises it. */
    private static String safeName(String fileName, Kind kind) {
        String base = new File(fileName).getName();
        if (base.isBlank() || base.equals(".") || base.equals("..")) {
            switch (kind) {
                case LEXC: return "buffer.lexc";
                case TWOL: return "buffer.twol";
                case CG3:  return "buffer.rlx";
            }
        }
        return base;
    }

    // --- diagnostic parsing ------------------------------------------------

    // hfst-twolc / hfst-lexc style:  file:line:col: message   OR  file:line.col-...
    private static final Pattern TWOL_LINE = Pattern.compile("(?i)^on\\s+line\\s+(\\d+)\\s*:?\\s*(.*)$");
    private static final Pattern CG_LINE = Pattern.compile("(?i)\\b(error|warning)\\b.*?\\bline\\s+(\\d+)\\b");

    static void parseDiagnostics(Kind kind, String output, String srcName, List<Diag> out) {
        // A progress message like "Root..." may precede the file name without whitespace.
        Pattern sourceLine = Pattern.compile(Pattern.quote(srcName)
                + ":(\\d+)(?:[:.](\\d+))?(?:-[\\d.]+)?:?\\s*(.*)$");
        String previous = "";
        for (String raw : output.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty()) continue;
            Matcher twol = TWOL_LINE.matcher(line);
            Matcher cg = CG_LINE.matcher(line);
            Matcher where = sourceLine.matcher(line);
            if (kind == Kind.TWOL && twol.matches()) {
                // A later "Exception ... parser.yy on line: 541" names the compiler's own source.
                String message = previous.isEmpty() ? line : (previous + " " + twol.group(2)).strip();
                out.add(new Diag(Diag.Severity.ERROR, parseInt(twol.group(1)), 0, message));
            } else if (kind == Kind.CG3 && cg.find()) {
                out.add(new Diag(cg.group(1).equalsIgnoreCase("warning")
                        ? Diag.Severity.WARNING : Diag.Severity.ERROR, parseInt(cg.group(2)), 0, line));
            } else if (where.find()) {
                var severity = line.toLowerCase(java.util.Locale.ROOT).contains("warning")
                        ? Diag.Severity.WARNING : Diag.Severity.ERROR;
                out.add(new Diag(severity, parseInt(where.group(1)), parseInt(where.group(2)),
                        where.group(3).isBlank() ? line : where.group(3).strip()));
            }
            previous = line;
        }
    }

    private static int parseInt(String s) {
        if (s == null) return 0;
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }
    }

    // --- binary resolution -------------------------------------------------
}
