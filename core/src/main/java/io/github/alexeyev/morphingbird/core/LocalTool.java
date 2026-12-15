package io.github.alexeyev.morphingbird.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** Shared runner for HFST and CG3. Commands are argument vectors, never a shell. */
final class LocalTool {
    record Output(int exit, String stdout, String stderr) {}
    private static final long LIMIT = 8L * 1024 * 1024;

    static Output run(ProcessBuilder command, Path temp, boolean merge, Runnable checkCancelled)
            throws IOException, InterruptedException {
        return run(command, temp, merge, checkCancelled, 30);
    }

    static Output run(ProcessBuilder command, Path temp, boolean merge, Runnable checkCancelled, int seconds)
            throws IOException, InterruptedException {
        Path stdout = Files.createTempFile(temp, "out-", ".txt");
        Path stderr = Files.createTempFile(temp, "err-", ".txt");
        Process p = command.redirectErrorStream(merge).redirectOutput(stdout.toFile())
                .redirectError(stderr.toFile()).start();
        try {
            p.getOutputStream().close();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (true) {
                boolean done = p.waitFor(100, TimeUnit.MILLISECONDS);
                checkCancelled.run();
                if (Files.size(stdout) + Files.size(stderr) > LIMIT) throw new IOException("Tool output exceeded 8 MiB");
                if (done) break;
                if (System.nanoTime() - deadline >= 0) throw new IOException("Timed out after " + seconds + " seconds");
            }
            return new Output(p.exitValue(), text(stdout), text(stderr));
        } finally {
            if (p.isAlive()) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
                p.waitFor(2, TimeUnit.SECONDS);
            }
        }
    }

    private static String text(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    static String resolve(String tool, String directory) {
        if (directory != null && !directory.isBlank()) {
            String exe = executable(directory, tool);
            if (exe != null) return exe;
        }
        String path = System.getenv("PATH");
        if (path != null) for (String dir : path.split(File.pathSeparator)) {
            if (dir.isBlank()) continue;
            String exe = executable(dir, tool);
            if (exe != null) return exe;
        }
        if (File.separatorChar == '/') for (String dir : new String[]{
                "/usr/local/bin", "/usr/bin", "/opt/homebrew/bin", "/opt/local/bin"}) {
            String exe = executable(dir, tool);
            if (exe != null) return exe;
        }
        return null;
    }

    private static String executable(String directory, String tool) {
        String suffix = File.separatorChar == '\\' ? ".exe" : "";
        var file = new File(directory, tool + suffix);
        return file.isFile() && file.canExecute() ? file.getAbsolutePath() : null;
    }

    static void clean(Path temp) {
        if (temp == null) return;
        try (var files = Files.walk(temp)) {
            for (var f : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(f);
        } catch (IOException ignored) { /* best effort after a failed external process */ }
    }
}
