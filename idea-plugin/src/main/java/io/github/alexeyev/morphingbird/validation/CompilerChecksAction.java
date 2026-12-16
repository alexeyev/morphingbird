package io.github.alexeyev.morphingbird.validation;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ToggleAction;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

/** The editor remains fully in-process unless this project opts in. */
public final class CompilerChecksAction extends ToggleAction {
    private static final String KEY = "morphingbird.background.compilers";

    static boolean enabled(Project project) {
        return project != null && PropertiesComponent.getInstance(project).getBoolean(KEY, false);
    }

    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }
    @Override public boolean isSelected(@NotNull AnActionEvent e) { return enabled(e.getProject()); }

    @Override public void update(@NotNull AnActionEvent e) {
        super.update(e);
        e.getPresentation().setEnabled(e.getProject() != null);
    }

    @Override public void setSelected(@NotNull AnActionEvent e, boolean state) {
        Project p = e.getProject();
        if (p == null) return;
        PropertiesComponent.getInstance(p).setValue(KEY, state, false);
        // The restart(reason) overload is unavailable on the 243 baseline.
        DaemonCodeAnalyzer.getInstance(p).restart();
    }
}
