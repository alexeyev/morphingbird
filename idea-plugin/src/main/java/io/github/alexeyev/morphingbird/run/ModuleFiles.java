package io.github.alexeyev.morphingbird.run;

import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import io.github.alexeyev.morphingbird.core.LexcExamples;
import io.github.alexeyev.morphingbird.core.LexcParser;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootModificationTracker;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.openapi.util.Key;
import com.intellij.psi.util.CachedValue;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VfsUtilCore;
import io.github.alexeyev.morphingbird.core.BuildGraphModel;
import io.github.alexeyev.morphingbird.core.TestSuiteModel;

import java.io.IOException;
import java.util.*;

/** Read one module. A helper Makefile below the module must not steal its modes or tests. */
public final class ModuleFiles {
    private ModuleFiles() {}

    public static VirtualFile build(VirtualFile dir) {
        var file = dir.findChild("Makefile.am");
        return file != null ? file : dir.findChild("Makefile");
    }

    static boolean module(VirtualFile dir) {
        return dir.findChild("modes.xml") != null || dir.findFileByRelativePath("test/tests.json") != null;
    }

    public static VirtualFile containing(Project project, VirtualFile file) {
        if (file == null) return null;
        var root = ProjectFileIndex.getInstance(project).getContentRootForFile(file);
        if (root == null) return null;
        VirtualFile fallback = null;
        for (VirtualFile d = file.isDirectory() ? file : file.getParent(); d != null; d = d.getParent()) {
            if (module(d)) return d;
            if (build(d) != null) fallback = d;
            if (d.equals(root)) break;
        }
        return fallback;
    }

    private record Roots(VirtualFile module, VirtualFile suite) {}
    private static final Key<CachedValue<Roots>> ROOTS = Key.create("morphingbird.module.roots");

    static VirtualFile resolve(Project project, VirtualFile file, boolean tests) {
        var dir = containing(project, file);
        if (dir != null) return !tests || dir.findFileByRelativePath("test/tests.json") != null ? dir : null;
        var roots = CachedValuesManager.getManager(project).getCachedValue(project, ROOTS,
                () -> CachedValueProvider.Result.create(discover(project), ProjectRootModificationTracker.getInstance(project),
                        VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS), false);
        return tests ? roots.suite : roots.module;
    }

    private static Roots discover(Project project) {
        Set<VirtualFile> roots = new LinkedHashSet<>(), builds = new LinkedHashSet<>(), suites = new LinkedHashSet<>();
        ProjectFileIndex.getInstance(project).iterateContent(f -> {
            ProgressManager.checkCanceled();
            if (f.isDirectory()) return true;
            var parent = f.getParent();
            if ("tests.json".equals(f.getName()) && "test".equals(parent.getName())) {
                roots.add(parent.getParent());
                suites.add(parent.getParent());
            }
            if ("modes.xml".equals(f.getName())) roots.add(parent);
            if (f.getName().equals("Makefile.am") || f.getName().equals("Makefile")) builds.add(parent);
            return suites.size() < 2;
        });
        if (roots.isEmpty()) roots.addAll(builds);
        return new Roots(roots.size() == 1 ? roots.iterator().next() : null,
                suites.size() == 1 ? suites.iterator().next() : null);
    }

    public static String text(VirtualFile f) {
        if (f == null || f.isDirectory()) return "";
        var mgr = FileDocumentManager.getInstance();
        var doc = mgr.getCachedDocument(f);
        if (doc != null && !mgr.isPartialPreviewOfALargeFile(doc)) return doc.getImmutableCharSequence().toString();
        try { return VfsUtilCore.loadText(f); }
        catch (IOException ignored) { return ""; }
    }

    static BuildGraphModel graph(VirtualFile dir, List<String> sources) {
        return BuildGraphModel.build(text(dir.findChild("modes.xml")), text(build(dir)), sources);
    }

    static TestSuiteModel tests(VirtualFile dir) {
        return TestSuiteModel.parse(text(dir.findFileByRelativePath("test/tests.json")));
    }

    /** Suggestions must be unambiguous. Never select a generated lexc or a segmentation variant at random. */
    static VirtualFile unique(VirtualFile dir, String suffix) {
        if (dir == null) return null;
        VirtualFile result = null;
        for (var f : dir.getChildren()) {
            if (f.isDirectory() || !f.getName().endsWith(suffix)) continue;
            if (result != null) return null;
            result = f;
        }
        return result;
    }

    static VirtualFile sourceFor(VirtualFile dir, String suffix, String mode) {
        var only = unique(dir, suffix);
        if (only != null || dir == null) return only;
        var graph = graph(dir, List.of());
        var names = new LinkedHashSet<String>();
        for (String m : graph.modePipelines.keySet()) {
            if (mode != null ? !m.equals(mode) : !m.endsWith("-morph")) continue;
            for (var bin : graph.filesForMode(m)) {
                for (var name : graph.inputsFor(bin)) {
                    if (name.endsWith(suffix) && !name.startsWith(".deps/") && !name.contains("/")
                            && dir.findChild(name) != null) names.add(name);
                }
            }
        }
        return names.size() == 1 ? dir.findChild(names.iterator().next()) : null;
    }

    /** Only look at the suite declaring this input. Include expectations and gold, never run the modes. */
    public static List<PsiElement> testTargets(PsiFile psi, String input) {
        var f = psi.getVirtualFile();
        if (f == null || !f.getName().endsWith(".txt") || f.getParent() == null
                || !"test".equals(f.getParent().getName())) return List.of();
        var root = f.getParent().getParent();
        if (root == null || root.findFileByRelativePath("test/tests.json") == null) return List.of();
        var suite = tests(root);
        var groups = suite.tests.stream().filter(t -> f.getName().equals(t.inputFile)).toList();
        if (groups.isEmpty()) return List.of();
        var hits = new LinkedHashSet<PsiElement>();
        for (var test : groups) {
            VirtualFile source = sourceFor(root, ".lexc", test.mode);
            if (source == null) continue;
            var lemmas = LexcExamples.testLemmas(input, "");
            if (lemmas.isEmpty()) {
                for (var candidate : f.getParent().getChildren()) {
                    String file = candidate.getName();
                    if (!file.startsWith(test.name + "-") || !(file.endsWith("-expected.txt") || file.endsWith("-gold.txt"))
                            || candidate.getLength() > 4 * 1024 * 1024) continue;
                    if (suite.tests.stream().anyMatch(other -> other.name.length() > test.name.length()
                            && file.startsWith(other.name + "-"))) continue;
                    ProgressManager.checkCanceled();
                    lemmas.addAll(LexcExamples.testLemmas(input, text(candidate)));
                }
            }
            var target = PsiManager.getInstance(psi.getProject()).findFile(source);
            if (target == null || lemmas.isEmpty()) continue;
            String content = text(source);
            var model = LexcParser.parse(content, ProgressManager::checkCanceled);
            int scanned = 0;
            for (var section : model.lexicons) for (var e : section.entries) {
                if ((scanned++ & 1023) == 0) ProgressManager.checkCanceled();
                if (e.continuationStart <= e.lineStart) continue;
                int end = content.indexOf(":", e.lineStart, e.continuationStart);
                if (end < 0) end = e.continuationStart;
                if (!lemmas.contains(content.substring(e.lineStart, end).strip())) continue;
                var leaf = target.findElementAt(e.lineStart);
                if (leaf != null) hits.add(leaf);
                if (hits.size() >= 40) return List.copyOf(hits);
            }
        }
        return List.copyOf(hits);
    }
}
