package io.github.alexeyev.morphingbird.run;

import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.filters.TextConsoleBuilderFactory;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessTerminatedListener;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.execution.ui.RunContentManager;
import com.intellij.execution.ui.RunnerLayoutUi;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Runs the module's Apertium regression tests by invoking
 * {@code apertium-regtest test} in the directory that holds {@code modes.xml},
 * streaming its output into a console (with the Morphingbird filter making any
 * {@code file:line:col} diagnostics clickable). Available when the project
 * contains a {@code test/tests.json}.
 *
 * <p>This connects the test suite Morphingbird already <em>describes</em> to actually
 * <em>running</em> it. It shells the real tool rather than reimplementing the
 * harness, so results match exactly what a maintainer would see on the command
 * line. The module must be compiled first (regtest needs the {@code .bin} /
 * {@code .hfst} artifacts); if it is not, the tool prints a clear
 * "Failed command" message, which appears verbatim in the console.</p>
 */
public final class RunRegtestAction extends AnAction {

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        // Only enable when a tests.json is present in the project.
        Project project = e.getProject();
        e.getPresentation().setEnabledAndVisible(project != null && moduleFor(project, e) != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) return;
        VirtualFile moduleDir = moduleFor(project, e);
        if (moduleDir == null) {
            Messages.showInfoMessage(project,
                    "Open a file in one Apertium module with a test/tests.json file.", "Morphingbird");
            return;
        }

        var status = new java.util.concurrent.atomic.AtomicReference<BuildStatus.Report>();
        boolean complete = ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
            status.set(ReadAction.nonBlocking(() -> BuildStatus.regression(moduleDir))
                    .expireWith(project).executeSynchronously());
        }, "Checking Apertium inputs", true, project);
        if (!complete || status.get() == null) return;
        String warning = status.get().warning();
        String notice = warning + status.get().expectations();
        if (!notice.isEmpty() && Messages.showYesNoDialog(project,
                notice + "Continue with these files?",
                "Apertium Regression Tests", "Run Anyway", "Cancel", Messages.getWarningIcon()) != Messages.YES) return;
        GeneralCommandLine cmd = new GeneralCommandLine("apertium-regtest", "test");
        cmd.setWorkDirectory(moduleDir.getPath());
        cmd.setCharset(StandardCharsets.UTF_8);

        ConsoleView console = TextConsoleBuilderFactory.getInstance()
                .createBuilder(project)
                .filters(new MorphingbirdConsoleFilter(project))
                .getConsole();

        if (!notice.isEmpty()) console.print(notice, ConsoleViewContentType.ERROR_OUTPUT);
        final ProcessHandler handler;
        try {
            handler = new OSProcessHandler(cmd);
        } catch (com.intellij.execution.ExecutionException ex) {
            com.intellij.openapi.util.Disposer.dispose(console);
            Messages.showErrorDialog(project,
                    "Couldn't launch apertium-regtest. Is it on your PATH?\n\n"
                            + ex.getMessage(), "Morphingbird");
            return;
        }
        ProcessTerminatedListener.attach(handler, project, "\nRegression tests finished with exit code $EXIT_CODE$\n" + notice);
        console.attachToProcess(handler);

        showConsole(project, console, handler);
        handler.startNotify();
    }

    private static VirtualFile moduleFor(Project project, AnActionEvent event) {
        var file = event.getData(CommonDataKeys.VIRTUAL_FILE);
        return file == null ? findModuleDir(project) : ModuleFiles.resolve(project, file, true);
    }

    private static VirtualFile findModuleDir(Project project) {
        return ModuleFiles.resolve(project, null, true);
    }

    private static void showConsole(Project project, ConsoleView console,
                                    ProcessHandler handler) {
        RunnerLayoutUi ui = RunnerLayoutUi.Factory.getInstance(project)
                .create("Morphingbird", "Apertium regtest", "Regression tests", project);
        ui.addContent(ui.createContent("morphingbird.regtest", console.getComponent(),
                "Output", null, console.getPreferredFocusableComponent()));

        RunContentDescriptor descriptor =
                new RunContentDescriptor(console, handler, console.getComponent(),
                        "Apertium regtest");
        RunContentManager.getInstance(project)
                .showRunContent(getExecutor(), descriptor);
    }

    private static com.intellij.execution.Executor getExecutor() {
        return com.intellij.execution.executors.DefaultRunExecutor.getRunExecutorInstance();
    }
}
