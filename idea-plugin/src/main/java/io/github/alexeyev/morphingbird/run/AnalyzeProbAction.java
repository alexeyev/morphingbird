package io.github.alexeyev.morphingbird.run;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.concurrency.AppExecutorUtil;
import io.github.alexeyev.morphingbird.common.ApertiumTagset;
import io.github.alexeyev.morphingbird.core.ProbModel;
import io.github.alexeyev.morphingbird.index.MorphingbirdIndexService;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.awt.Dimension;
import java.io.IOException;

/** Read-only string inspection. Opening a report never replaces a project file. */
public final class AnalyzeProbAction extends AnAction {
    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }

    @Override public void update(@NotNull AnActionEvent e) {
        VirtualFile file = e.getData(CommonDataKeys.VIRTUAL_FILE);
        e.getPresentation().setEnabledAndVisible(e.getProject() != null && file != null
                && !file.isDirectory() && "prob".equals(file.getExtension()));
    }

    @Override public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        VirtualFile file = e.getData(CommonDataKeys.VIRTUAL_FILE);
        if (project == null || file == null) return;
        ReadAction.nonBlocking(() -> report(project, file))
                .expireWith(project).expireWhen(() -> !file.isValid())
                .finishOnUiThread(ModalityState.defaultModalityState(), html -> new Report(project, file, html).show())
                .submit(AppExecutorUtil.getAppExecutorService());
    }

    private static String report(Project project, VirtualFile file) {
        if (file.getLength() > 32L * 1024 * 1024) return "The file exceeds the 32 MiB string inspection limit.";
        ProbModel m;
        try {
            m = ProbModel.parse(file.contentsToByteArray());
        } catch (IOException e) {
            return "Could not read this model.";
        }
        StringBuilder h = new StringBuilder("<html><body><h2>Tagger file inspection</h2><p>")
                .append(m.byteSize).append(" bytes</p><p>").append(m.note).append("</p>");
        if (!m.tags.isEmpty()) {
            var tags = MorphingbirdIndexService.getInstance(project).getIndex().declaredTags();
            h.append("<p>").append(m.crossCheck(tags).shared.size())
                    .append(" candidate spellings also occur in project declarations.</p>")
                    .append("<table cellpadding='5'><tr><th>Candidate</th><th>String occurrences</th>")
                    .append("<th>Declared</th><th>Gloss</th></tr>");
            int count = 0;
            for (var pair : m.tagsByFrequency()) {
                if (++count > 500) break;
                String t = pair.getKey(); // restricted to [a-z0-9_]
                String gloss = ApertiumTagset.gloss(t);
                h.append("<tr><td>").append(t).append("</td><td>").append(pair.getValue())
                        .append("</td><td>").append(tags.contains("<" + t + ">") ? "Yes" : "—")
                        .append("</td><td>").append(gloss == null ? "" : gloss).append("</td></tr>");
            }
            h.append("</table>");
            if (count > 500) h.append("<p>Showing the first 500 candidates.</p>");
        }
        return h.append("</body></html>").toString();
    }

    private static final class Report extends DialogWrapper {
        private final JEditorPane pane;
        Report(Project project, VirtualFile file, String html) {
            super(project);
            setTitle("Morphingbird — " + file.getName());
            pane = new JEditorPane("text/html", html);
            pane.setEditable(false);
            pane.setCaretPosition(0);
            init();
            setOKButtonText("Close");
        }
        @Override protected Action @NotNull [] createActions() { return new Action[]{getOKAction()}; }
        @Override protected JComponent createCenterPanel() {
            var scroll = new JBScrollPane(pane);
            scroll.setPreferredSize(new Dimension(640, 480));
            return scroll;
        }
    }
}
