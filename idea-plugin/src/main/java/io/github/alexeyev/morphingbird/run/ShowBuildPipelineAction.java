package io.github.alexeyev.morphingbird.run;

import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.actionSystem.AnActionEvent;
import io.github.alexeyev.morphingbird.index.MorphingbirdIndexService;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.alexeyev.morphingbird.core.BuildGraphModel;
import io.github.alexeyev.morphingbird.core.BuildGraphRenderer;
import io.github.alexeyev.morphingbird.core.ProbModel;
import io.github.alexeyev.morphingbird.core.TestSuiteModel;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * "Show Build Pipeline": scans the module for {@code modes.xml}, a Makefile and
 * the source files, reconstructs the build/runtime graph, and opens a generated
 * Markdown document containing a Mermaid flowchart of the pipeline plus
 * plain-language tips. Markdown + Mermaid render natively in IntelliJ's preview,
 * so this gives a real diagram without a bespoke UI.
 */
public final class ShowBuildPipelineAction extends AnAction {

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) return;

        var context = e.getData(CommonDataKeys.VIRTUAL_FILE);
        com.intellij.openapi.application.ReadAction.nonBlocking(() -> render(project, context))
                .expireWith(project)
                .finishOnUiThread(com.intellij.openapi.application.ModalityState.defaultModalityState(), markdown -> {
                    var file = new com.intellij.testFramework.LightVirtualFile("morphingbird-build-pipeline.md", markdown);
                    file.setWritable(false);
                    new OpenFileDescriptor(project, file).navigate(true);
                }).submit(com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService());
    }

    private static String render(Project project) {
        return render(project, null);
    }

    private static String render(Project project, VirtualFile context) {
        var dir = ModuleFiles.resolve(project, context, false);
        if (dir == null) return "Open a file in one Apertium module and run Show Build Pipeline again.";
        var build = ModuleFiles.build(dir);
        List<String> sources = new ArrayList<>();
        ProjectFileIndex.getInstance(project).iterateContentUnderDirectory(dir, file -> {
            com.intellij.openapi.progress.ProgressManager.checkCanceled();
            if (file.isDirectory() || !BuildGraphModel.looksLikeSource(file.getName())) return true;
            String path = VfsUtilCore.getRelativePath(file, dir, '/');
            if (path == null || path.startsWith(".deps/") || path.contains("/.deps/")) return true;
            for (var d = file.getParent(); d != null && !d.equals(dir); d = d.getParent())
                if (ModuleFiles.module(d) || ModuleFiles.build(d) != null) return true;
            sources.add(path);
            return true;
        });
        sources.sort(String::compareTo);
        BuildGraphModel graph = ModuleFiles.graph(dir, sources);
        var probFile = ModuleFiles.unique(dir, ".prob");
        ProbModel prob = null;
        try {
            if (probFile != null && probFile.getLength() <= 32L * 1024 * 1024)
                prob = ProbModel.parse(probFile.contentsToByteArray());
        } catch (IOException ignored) {}
        var tags = prob == null || build == null ? java.util.Set.<String>of()
                : MorphingbirdIndexService.getInstance(project).getIndex(build).declaredTags();
        return renderMarkdown(graph, sources, dir.getName(), ModuleFiles.tests(dir), prob, tags,
                build == null ? "No local build file found" : build.getName());
    }

    private static String renderMarkdown(BuildGraphModel graph, List<String> sources,
                                         String projectName, TestSuiteModel suite,
                                         ProbModel prob, java.util.Set<String> morphologyTags, String buildName) {
        StringBuilder md = new StringBuilder();
        md.append("# Build pipeline — ").append(projectName).append("\n\n");
        md.append("_Module build file — `").append(buildName).append("`. ");
        md.append("Sources flow left-to-right through the compiler tools into the ");
        md.append("binaries that each mode runs._\n\n");

        md.append("## How it fits together\n\n");
        for (String tip : BuildGraphRenderer.tips(graph, sources, suite)) {
            md.append("- ").append(tip).append("\n");
        }
        if (!graph.filters().isEmpty()) {
            md.append("\n## Source filters\n\n");
            var inputs = new java.util.HashMap<String, java.util.Set<String>>();
            graph.filters().forEach((file, literals) -> {
                md.append("- `").append(file).append("` drops lines containing `")
                        .append(String.join("` or `", literals)).append("`");
                var used = graph.modePipelines.keySet().stream().filter(mode -> graph.filesForMode(mode)
                        .stream().anyMatch(bin -> inputs.computeIfAbsent(bin, graph::inputsFor).contains(file))).toList();
                if (!used.isEmpty()) md.append(" · ").append(String.join(", ", used));
                md.append('\n');
            });
        }
        md.append("\n## Pipeline diagram\n\n");
        md.append("```mermaid\n");
        md.append(BuildGraphRenderer.toMermaid(graph));
        md.append("```\n\n");

        // A compact per-mode reference.
        if (!graph.modePipelines.isEmpty()) {
            md.append("## Modes\n\n");
            md.append("Each mode is a pipeline you can run with `apertium -d . <mode>`:\n\n");
            graph.modePipelines.forEach((mode, steps) -> {
                md.append("- **").append(mode).append("** — ");
                md.append(String.join(" → ", steps)).append("\n");
            });
            md.append("\n");
        }

        // Tests (apertium-regtest), linked to the modes they exercise.
        if (!suite.tests.isEmpty()) {
            md.append("## Tests\n\n");
            md.append("`test/tests.json` defines ").append(suite.tests.size());
            md.append(suite.tests.size() == 1 ? " regression test group.\n\n" : " regression test groups.\n\n");
            for (TestSuiteModel.Test t : suite.tests) {
                md.append("- **").append(t.name).append("**");
                if (t.inputFile != null) md.append(" — `").append(t.inputFile).append("`");
                if (t.mode != null) md.append(" → mode `").append(t.mode).append("`");
                if (t.command != null) md.append(" → command `").append(t.command.replace('`', '\'')).append("`");
                md.append('\n');
            }
            md.append("\n");
        }

        // Tagger model (.prob) hints, decoded without running apertium-tagger.
        if (prob != null) {
            md.append("## Tagger model\n\n");
            for (String hint : BuildGraphRenderer.probHints(prob, morphologyTags)) {
                md.append("- ").append(hint).append("\n");
            }
            md.append("\n");
        }

        md.append("---\n_Legend: rounded = source file, slanted = compiler tool, ");
        md.append("box = built artifact, hexagon = mode._\n");
        return md.toString();
    }
}
