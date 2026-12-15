package io.github.alexeyev.morphingbird.run;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;
import io.github.alexeyev.morphingbird.core.MorphologyLookup;
import io.github.alexeyev.morphingbird.core.MorphologyLookup.*;
import io.github.alexeyev.morphingbird.core.SourceTrace;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** Session-local comparison. The dialog can stay open while a dictionary is rebuilt. */
public final class MorphologyLookupAction extends AnAction {
    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }
    @Override public void update(@NotNull AnActionEvent e) { e.getPresentation().setEnabled(e.getProject() != null); }
    @Override public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project != null) new Workbench(project, e.getData(CommonDataKeys.VIRTUAL_FILE)).show();
    }

    private record Reading(String analysis, String form) {
        @Override public String toString() { return form + "   ↔   " + analysis; }
    }

    private static final class Workbench extends DialogWrapper {
        private final Project project;
        private final TextFieldWithBrowseButton analyzer = new TextFieldWithBrowseButton();
        private final TextFieldWithBrowseButton generator = new TextFieldWithBrowseButton();
        private final TextFieldWithBrowseButton lexc = new TextFieldWithBrowseButton();
        private final TextFieldWithBrowseButton twol = new TextFieldWithBrowseButton();
        private final TextFieldWithBrowseButton rules = new TextFieldWithBrowseButton();
        private final JComboBox<String> mode = new JComboBox<>(new String[]{"Analyze", "Generate"});
        private final JComboBox<Reading> readings = new JComboBox<>();
        private final JBTextArea inputs = new JBTextArea(8, 22);
        private final JBTextArea output = new JBTextArea();
        private final JBTextArea trace = new JBTextArea();
        private final JLabel status = new JLabel("Choose a compiled analyzer or generator. Enter one input per line.");
        private final JButton run = new JButton("Run");
        private final JButton pin = new JButton("Pin results");
        private final JButton reset = new JButton("Clear baseline");
        private final JButton explain = new JButton("Trace reading");
        private final JTabbedPane tabs = new JTabbedPane();
        private Snapshot current, pinned;
        private boolean running;

        Workbench(Project project, VirtualFile selected) {
            super(project);
            this.project = project;
            setTitle("Morphingbird — Analyze and Compare");
            setModal(false);
            for (var field : List.of(analyzer, generator, lexc, twol, rules)) {
                field.addBrowseFolderListener(project, FileChooserDescriptorFactory.createSingleFileDescriptor());
            }
            if (selected != null && !selected.isDirectory() && selected.isInLocalFileSystem()) {
                var name = selected.getName();
                if (name.endsWith(".lexc")) lexc.setText(selected.getPath());
                else if (name.endsWith(".twol") || name.endsWith(".twoc")) twol.setText(selected.getPath());
                else if (name.endsWith(".twol.hfst")) rules.setText(selected.getPath());
                else if (name.endsWith(".hfst") || name.endsWith(".hfstol")) {
                    if (name.contains("autogen") || name.contains("gen.")) {
                        generator.setText(selected.getPath());
                        mode.setSelectedIndex(1);
                    } else analyzer.setText(selected.getPath());
                }
            }
            mode.addActionListener(e -> {
                if (current != null && pinned == null && current.direction().ordinal() != mode.getSelectedIndex()) {
                    current = null;
                    readings.removeAllItems();
                    output.setText("");
                    trace.setText("");
                    status.setText("Enter inputs for the selected direction, then click Run.");
                    controls();
                }
            });
            run.addActionListener(e -> lookup());
            pin.addActionListener(e -> {
                pinned = current;
                inputs.setText(String.join("\n", pinned.readings().keySet()));
                mode.setSelectedIndex(pinned.direction().ordinal());
                output.setText(MorphologyLookup.describe(current, null));
                output.setCaretPosition(0);
                status.setText("Pinned " + pinned.readings().size() + " inputs. Rebuild or select a new binary, then compare.");
                controls();
            });
            reset.addActionListener(e -> {
                pinned = null;
                if (current != null) output.setText(MorphologyLookup.describe(current, null));
                output.setCaretPosition(0);
                status.setText("Baseline cleared.");
                controls();
            });
            explain.addActionListener(e -> traceReading());
            controls();
            init();
            setResizable(true);
        }

        @Override protected Action @NotNull [] createActions() { return new Action[]{getCancelAction()}; }
        @Override public JComponent getPreferredFocusedComponent() { return inputs; }

        private static JPanel fields(Object... items) {
            var panel = new JPanel(new GridBagLayout());
            for (int i = 0; i < items.length; i += 2) {
                GridBagConstraints c = new GridBagConstraints();
                c.gridy = i / 2;
                c.anchor = GridBagConstraints.WEST;
                c.insets = JBUI.insets(3, 4);
                var label = new JLabel(items[i].toString());
                label.setLabelFor((Component) items[i+1]);
                panel.add(label, c);
                c.weightx = 1;
                c.fill = GridBagConstraints.HORIZONTAL;
                panel.add((Component) items[i+1], c);
            }
            return panel;
        }

        @Override protected JComponent createCenterPanel() {
            var root = new JPanel(new BorderLayout(0, 8));
            root.setPreferredSize(JBUI.size(820, 525));
            var lookup = new JPanel(new BorderLayout(0, 6));
            lookup.add(fields("Analyzer", analyzer, "Generator", generator), BorderLayout.NORTH);
            var inputPanel = new JPanel(new BorderLayout(0, 4));
            inputPanel.add(new JLabel("Inputs, one per line"), BorderLayout.NORTH);
            inputPanel.add(new JBScrollPane(inputs));
            var results = new JPanel(new BorderLayout(0, 4));
            results.add(new JLabel("Results and changes"), BorderLayout.NORTH);
            results.add(new JBScrollPane(output));
            var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, inputPanel, results);
            split.setResizeWeight(0.3);
            split.setDividerLocation(JBUI.scale(225));
            lookup.add(split);
            var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
            for (var item : List.of(mode, run, pin, reset)) actions.add(item);
            lookup.add(actions, BorderLayout.SOUTH);
            tabs.addTab("Lookup and comparison", lookup);

            var context = new JPanel(new BorderLayout(0, 6));
            readings.setPrototypeDisplayValue(new Reading("lemma<n><sg><nom>", "sample"));
            context.add(fields("Reading", readings, "Lexc source", lexc, "TWOL source (optional)", twol,
                    "Compiled TWOL rules (optional)", rules), BorderLayout.NORTH);
            for (var area : List.of(output, trace)) {
                area.setEditable(false);
                area.setLineWrap(true);
                area.setWrapStyleWord(true);
                area.setMargin(JBUI.insets(6));
            }
            trace.setText("Run a lookup, select a reading, then choose its lexc source. "
                    + "A TWOL source lists possible rule centres. A compiled rule file enables HFST verification.");
            context.add(new JBScrollPane(trace));
            var bottom = new JPanel(new FlowLayout(FlowLayout.LEADING));
            bottom.add(explain);
            context.add(bottom, BorderLayout.SOUTH);
            tabs.addTab("Source trace", context);
            root.add(tabs);
            root.add(status, BorderLayout.SOUTH);
            setCancelButtonText("Close");
            return root;
        }

        private void controls() {
            for (var f : List.of(analyzer, generator, lexc, twol, rules)) f.setEnabled(!running);
            run.setEnabled(!running);
            run.setText(pinned == null ? "Run" : "Compare");
            pin.setEnabled(!running && current != null);
            reset.setEnabled(!running && pinned != null);
            inputs.setEditable(!running && pinned == null);
            mode.setEnabled(!running && pinned == null);
            readings.setEnabled(!running);
            explain.setEnabled(!running && readings.getItemCount() > 0);
        }

        private void lookup() {
            Direction direction = Direction.values()[mode.getSelectedIndex()];
            String path = (direction == Direction.ANALYZE ? analyzer : generator).getText().strip();
            String list = inputs.getText();
            Snapshot baseline = pinned;
            background("Looking up forms", () -> {
                var snapshot = MorphologyLookup.lookup(Path.of(path), direction, list, this::cancel);
                return new LookupResult(snapshot, MorphologyLookup.describe(snapshot, baseline));
            }, result -> {
                current = result.snapshot;
                output.setText(result.text);
                output.setCaretPosition(0);
                var choices = new DefaultComboBoxModel<Reading>();
                current.readings().forEach((word, entries) -> {
                    for (var entry : entries) choices.addElement(direction == Direction.ANALYZE
                            ? new Reading(entry, word) : new Reading(word, entry));
                });
                readings.setModel(choices);
                trace.setText("Choose the lexc source for this reading, then click Trace reading.");
                status.setText(current.readings().size() + " inputs, " + choices.getSize() + " outputs. "
                        + (baseline == null ? "Pin results to compare a later build." : "Compared with the pinned results."));
            });
        }
        private record LookupResult(Snapshot snapshot, String text) {}

        private void traceReading() {
            Reading item = (Reading) readings.getSelectedItem();
            if (item == null) return;
            String lex = lexc.getText().strip(), tw = twol.getText().strip(), compiled = rules.getText().strip();
            background("Tracing the selected reading", () -> {
                if (lex.isEmpty()) throw new IOException("Choose the lexc source for this reading.");
                return SourceTrace.explain(item.analysis, item.form, source(lex), tw.isEmpty() ? "" : source(tw),
                        compiled.isEmpty() ? null : Path.of(compiled), this::cancel);
            }, text -> {
                trace.setText(text);
                trace.setCaretPosition(0);
                status.setText("Source paths are candidates. Verified correspondences come from HFST.");
            });
        }

        private static String source(String path) throws IOException {
            Path file = Path.of(path).toAbsolutePath().normalize();
            String live = ReadAction.compute(() -> {
                var vf = LocalFileSystem.getInstance().findFileByNioFile(file);
                var doc = vf == null ? null : FileDocumentManager.getInstance().getCachedDocument(vf);
                return doc == null ? null : doc.getText();
            });
            return live == null ? Files.readString(file).replace("\r\n", "\n") : live;
        }

        private void cancel() {
            ProgressManager.checkCanceled();
            if (isDisposed() || project.isDisposed()) throw new ProcessCanceledException();
        }

        private <T> void background(String title, Callable<T> operation, Consumer<T> display) {
            running = true;
            controls();
            status.setText(title + "…");
            new Task.Backgroundable(project, title, true) {
                T result;
                String failure;
                @Override public void run(@NotNull ProgressIndicator indicator) {
                    try { result = operation.call(); }
                    catch (ProcessCanceledException cancelled) { throw cancelled; }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        failure = "Operation interrupted.";
                    } catch (Exception e) { failure = e.getMessage() == null ? e.toString() : e.getMessage(); }
                }
                @Override public void onSuccess() {
                    if (isDisposed() || project.isDisposed()) return;
                    if (failure == null) display.accept(result);
                    else {
                        status.setText("Operation failed. Previous results are unchanged.");
                        com.intellij.openapi.ui.Messages.showErrorDialog(project, failure, "Morphingbird");
                    }
                }
                @Override public void onCancel() { if (!isDisposed()) status.setText("Cancelled."); }
                @Override public void onFinished() {
                    if (!isDisposed()) { running = false; controls(); }
                }
            }.queue();
        }
    }
}
