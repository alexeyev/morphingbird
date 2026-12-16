package io.github.alexeyev.morphingbird.run;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.alexeyev.morphingbird.core.BuildGraphModel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** On-demand checks of the selected artifacts. Never starts a build or edits expectations. */
final class BuildStatus {
    private BuildStatus() {}
    record Report(List<String> warnings, List<String> unseeded) {
        String warning() {
            if (warnings.isEmpty()) return "";
            var sample = String.join("\n", warnings.stream().limit(5).toList());
            return "Build or saved inputs may be out of date.\n" + sample
                    + (warnings.size() > 5 ? "\nMore affected files: " + (warnings.size()-5) : "")
                    + "\nSave and rebuild before relying on these results.\n\n";
        }
        String expectations() {
            if (unseeded.isEmpty()) return "";
            return "No saved expectations found for " + String.join(", ", unseeded.stream().limit(8).toList())
                    + (unseeded.size() > 8 ? " and " + (unseeded.size() - 8) + " more groups" : "")
                    + ". The runner may record current output on its first run. "
                    + "Establish expectations on a known-good build before interpreting a pass.\n\n";
        }
    }

    private static Set<Path> unsaved() {
        var docs = FileDocumentManager.getInstance();
        Set<Path> result = new HashSet<>();
        for (var doc : docs.getUnsavedDocuments()) {
            var f = docs.getFile(doc);
            if (f != null && f.isInLocalFileSystem()) result.add(f.toNioPath().toAbsolutePath().normalize());
        }
        return result;
    }

    private static void check(Path dir, String file, BuildGraphModel graph, Set<Path> unsaved,
                              Set<String> problems) {
        if (file.contains("$") || file.startsWith("/") || file.contains("..")) return;
        Path target = dir.resolve(file).normalize();
        if (!target.startsWith(dir)) return;
        if (unsaved.contains(target)) problems.add("Unsaved input " + file);
        if (!Files.isRegularFile(target)) {
            problems.add("Missing " + file);
            return;
        }
        var inputs = graph.inputsFor(file);
        long built = target.toFile().lastModified();
        Path make = dir.resolve("Makefile.am");
        if (!Files.isRegularFile(make)) make = dir.resolve("Makefile");
        if (!inputs.isEmpty() && make.toFile().lastModified() > built)
            problems.add(make.getFileName() + " is newer than " + file);
        for (var name : inputs) {
            if (name.contains("$") || name.contains("..") || name.startsWith("/")) continue;
            Path input = dir.resolve(name).normalize();
            if (unsaved.contains(input)) problems.add("Unsaved input " + name);
            else if (input.toFile().lastModified() > built) problems.add(name + " is newer than " + file);
            else if (BuildGraphModel.looksLikeSource(name) && !name.startsWith(".deps/")
                    && graph.inputsFor(name).isEmpty() && !Files.isRegularFile(input))
                problems.add("Missing source " + name + " for " + file);
        }
    }

    static Report regression(VirtualFile module) {
        var dirty = unsaved();
        var root = module.toNioPath().toAbsolutePath().normalize();
        var graph = ModuleFiles.graph(module, List.of());
        var tests = ModuleFiles.tests(module);
        var warnings = new LinkedHashSet<String>();
        for (var f : dirty) {
            if (f.startsWith(root.resolve("test")) || root.equals(f.getParent())
                    && (f.getFileName().toString().equals("modes.xml")
                    || f.getFileName().toString().startsWith("Makefile")))
                warnings.add("Unsaved input " + root.relativize(f));
        }
        var expected = new HashSet<String>();
        var groups = new HashSet<String>();
        tests.tests.forEach(t -> groups.add(t.name));
        var testDir = module.findChild("test");
        if (testDir != null) for (var item : testDir.getChildren()) {
            String name = item.getName();
            if (!name.endsWith("-expected.txt")) continue;
            name = name.substring(0, name.length() - "-expected.txt".length());
            for (int i = name.lastIndexOf('-'); i > 0; i = name.lastIndexOf('-',i-1)) {
                String prefix = name.substring(0,i);
                if (groups.contains(prefix)) { expected.add(prefix); break; }
            }
        }
        var unseeded = new ArrayList<String>();
        var binaries = new LinkedHashSet<String>();
        for (var test : tests.tests) {
            ProgressManager.checkCanceled();
            if (test.mode != null) binaries.addAll(graph.filesForMode(test.mode));
            if (!expected.contains(test.name)) unseeded.add(test.name);
        }
        for (String file : binaries) check(root, file, graph, dirty, warnings);
        return new Report(List.copyOf(warnings), unseeded);
    }

    static String lookup(Path path, String lexc) {
        Path binary = path.toAbsolutePath().normalize();
        Path root = binary.getParent();
        if (root == null) return "";
        if (root.endsWith(".deps")) root = root.getParent();
        if (root == null) return "";
        var warnings = new LinkedHashSet<String>();
        Set<Path> dirty = ReadAction.nonBlocking(BuildStatus::unsaved).executeSynchronously();
        // Lookup files may be external snapshots. Do not index them or register their directory in the IDE.
        Path make = root.resolve("Makefile.am");
        if (!Files.isRegularFile(make)) make = root.resolve("Makefile");
        if (dirty.contains(make)) warnings.add("Unsaved " + make.getFileName());
        try {
            if (Files.isRegularFile(make) && Files.size(make) < 4 * 1024 * 1024) {
                var graph = BuildGraphModel.build("", Files.readString(make), List.of());
                check(root, root.relativize(binary).toString().replace('\\', '/'), graph, dirty, warnings);
            }
        } catch (java.io.IOException ignored) { warnings.add("Could not read local build rules"); }
        if (!lexc.isBlank()) {
            var src = Path.of(lexc).toAbsolutePath().normalize();
            if (dirty.contains(src)) warnings.add("Unsaved source " + src.getFileName());
            else if (src.toFile().lastModified() > binary.toFile().lastModified())
                warnings.add(src.getFileName() + " is newer than " + binary.getFileName());
        }
        return new Report(List.copyOf(warnings), List.of()).warning();
    }

    /** Use the chosen source module, even when comparing a second copy of its binary. */
    static Map<String,List<String>> filters(String lexc, String binary) {
        return ReadAction.<Map<String,List<String>>>nonBlocking(() -> {
            var f = LocalFileSystem.getInstance().findFileByNioFile(Path.of(lexc).toAbsolutePath().normalize());
            if (f == null) return Map.of();
            String source = f.getName();
            for (var dir = f.getParent(); dir != null; dir = dir.getParent()) {
                if (ModuleFiles.build(dir) != null) {
                    var graph = ModuleFiles.graph(dir, List.of());
                    var target = Path.of(binary).getFileName().toString();
                    var found = graph.filtersFor(target, source);
                    if (!found.isEmpty() || ModuleFiles.module(dir)) return found;
                }
                if (ModuleFiles.module(dir)) break;
                source = dir.getName() + "/" + source;
            }
            return Map.of();
        }).executeSynchronously();
    }
}
