package com.github.beansoft.visualgc.idea;

import com.github.beansoft.idea.ActionInvoker;
import com.intellij.CommonBundle;
import com.intellij.diagnostic.VMOptions;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ApplicationNamesInfo;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.sun.jvmstat.tools.visualgc.resource.Res;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Writes the {@code --add-opens} / {@code --add-exports} flags VisualGC needs on JBR 17+ into the user's custom
 * VM options file (the same file edited by <b>Help | Edit Custom VM Options</b>) and offers to restart the IDE.
 * <p>
 * Modelled on {@code com.intellij.ide.actions.EditCustomVmOptionsAction}, but instead of opening the file in an
 * editor it merges the required lines through the public {@link VMOptions} API so the user does not have to
 * copy/paste anything, then opens the resulting file (via the platform action) for review and offers a restart. Only public, non-internal platform API is used: {@link VMOptions#readOption(String, boolean)},
 * {@link VMOptions#setOptions(List)} and {@link VMOptions#canWriteOptions()}.
 *
 * @author beansoft@126.com
 * @see <a href="https://plugins.jetbrains.com/plugin/14557-visualgc">VisualGC plugin</a>
 */
public class AddVisualGCVmOptionsAction extends DumbAwareAction {
    private static final Logger LOG = Logger.getInstance(AddVisualGCVmOptionsAction.class);

    /** Value every flag ends with; the prefix (up to and including the last '=') is what {@link VMOptions} matches on. */
    private static final String ALL_UNNAMED = "ALL-UNNAMED";

    /** Keep in sync with "JDK 17 Guide.md" and `runIdeJvmArgs` in gradle.properties. */
    public static final List<String> REQUIRED_VM_OPTIONS = Collections.unmodifiableList(List.of(
            "--add-opens=java.desktop/java.awt.event=ALL-UNNAMED",
            "--add-opens=java.desktop/sun.font=ALL-UNNAMED",
            "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
            "--add-opens=java.desktop/sun.awt=ALL-UNNAMED",
            "--add-opens=java.desktop/sun.awt.image=ALL-UNNAMED",
            "--add-opens=java.base/java.lang=ALL-UNNAMED",
            "--add-opens=java.base/java.util=ALL-UNNAMED",
            "--add-opens=java.desktop/javax.swing=ALL-UNNAMED",
            "--add-opens=java.desktop/sun.swing=ALL-UNNAMED",
            "--add-opens=java.desktop/javax.swing.plaf.basic=ALL-UNNAMED",
            "--add-opens=java.desktop/java.awt.peer=ALL-UNNAMED",
            "--add-opens=java.desktop/javax.swing.text.html=ALL-UNNAMED",
            "--add-exports=java.desktop/sun.font=ALL-UNNAMED",
            "--add-exports=java.desktop/com.apple.eawt=ALL-UNNAMED",
            "--add-exports=java.desktop/com.apple.laf=ALL-UNNAMED",
            "--add-exports=java.desktop/com.apple.eawt.event=ALL-UNNAMED",
            "--add-exports=jdk.internal.jvmstat/sun.jvmstat.monitor=ALL-UNNAMED",
            "--add-exports=jdk.internal.jvmstat/sun.jvmstat.monitor.event=ALL-UNNAMED",
            "--add-exports=jdk.internal.jvmstat/sun.jvmstat.perfdata.monitor=ALL-UNNAMED"
    ));

    /** Action id registered in plugin.xml. */
    public static final String ACTION_ID = "VisualGC.AddVmOptions";

    /** Platform action that opens the custom VM options file in an editor (Help | Edit Custom VM Options). */
    private static final String EDIT_CUSTOM_VM_OPTIONS_ACTION_ID = "EditCustomVmOptions";

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setEnabled(VMOptions.canWriteOptions());
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        String title = Res.getString("vmoptions.title");

        // 1. What is still missing from the running JVM, and what is missing from the custom vmoptions file?
        List<String> missingInRuntime = missingOptions(true);
        List<String> missingInFile = missingOptions(false);

        if (missingInRuntime.isEmpty()) {
            Messages.showInfoMessage(project, Res.getString("vmoptions.already.effective"), title);
            return;
        }

        if (missingInFile.isEmpty()) {
            // Everything is already written, the IDE just hasn't been restarted yet.
            // 4. Show the result in the editor (same file the platform's Help | Edit Custom VM Options opens),
            //    then offer a restart so the new flags take effect.
            openOptionsFile(project, e.getDataContext());
            offerRestart(project, title, Res.getString("vmoptions.already.in.file.restart", optionsFileForDisplay()));
            return;
        }

        if (!VMOptions.canWriteOptions()) {
            showManualFallback(project, title, Res.getString("vmoptions.cannot.write"), e.getDataContext());
            return;
        }

        // 2. Confirm.
        String confirmation = Res.getString("vmoptions.confirm", missingInFile.size(), optionsFileForDisplay(),
                String.join("\n", missingInFile));
        int answer = Messages.showYesNoDialog(project, confirmation, title,
                Res.getString("vmoptions.button.add"), CommonBundle.getCancelButtonText(), Messages.getQuestionIcon());
        if (answer != Messages.YES) {
            return;
        }

        // 3. Merge into the custom vmoptions file. VMOptions replaces lines starting with the prefix, appends otherwise,
        //    and creates the file (and its directory) when it does not exist yet.
        List<Pair<String, String>> options = new ArrayList<>(missingInFile.size());
        for (String option : missingInFile) {
            options.add(Pair.create(prefixOf(option), ALL_UNNAMED));
        }
        try {
            VMOptions.setOptions(options);
        } catch (IOException ex) {
            LOG.warn("Failed to write VisualGC VM options", ex);
            showManualFallback(project, title, Res.getString("vmoptions.write.failed", ex.getMessage()), e.getDataContext());
            return;
        }

        // 4. Show the result in the editor (same file the platform's Help | Edit Custom VM Options opens),
        //    then offer a restart so the new flags take effect.
        openOptionsFile(project, e.getDataContext());
        offerRestart(project, title, Res.getString("vmoptions.added.restart", missingInFile.size(), optionsFileForDisplay()));
    }

    /**
     * Opens the custom vmoptions file: with a project as an editor tab, on the Welcome screen as the platform's
     * editor dialog. Delegates to the platform {@code EditCustomVmOptions} action because that is the only
     * non-internal way to reach {@code VMOptions.getUserOptionsFile()}; falls back to the path computed here.
     */
    private static void openOptionsFile(@Nullable Project project, @NotNull DataContext dataContext) {
        AnAction edit = ActionManager.getInstance().getAction(EDIT_CUSTOM_VM_OPTIONS_ACTION_ID);
        if (edit != null) {
            ActionInvoker.invoke(edit, dataContext);
            return;
        }
        if (project == null) {
            return;
        }
        Path file = optionsFile();
        if (file == null) {
            return;
        }
        VirtualFile vFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file);
        if (vFile != null) {
            vFile.refresh(false, false);
            new OpenFileDescriptor(project, vFile, Math.max(0, (int) vFile.getLength())).navigate(true);
        }
    }

    /**
     * @param effective {@code true}: options of the running JVM; {@code false}: options stored in the custom vmoptions file.
     * @return the entries of {@link #REQUIRED_VM_OPTIONS} that are not present there.
     */
    public static @NotNull List<String> missingOptions(boolean effective) {
        List<String> missing = new ArrayList<>();
        for (String option : REQUIRED_VM_OPTIONS) {
            String value = VMOptions.readOption(prefixOf(option), effective);
            if (!ALL_UNNAMED.equals(value)) {
                missing.add(option);
            }
        }
        return missing;
    }

    /** {@code --add-opens=java.base/java.lang=ALL-UNNAMED} -> {@code --add-opens=java.base/java.lang=} */
    private static @NotNull String prefixOf(@NotNull String option) {
        int idx = option.lastIndexOf('=');
        return idx < 0 ? option : option.substring(0, idx + 1);
    }

    private static void offerRestart(@Nullable Project project, @NotNull String title, @NotNull String message) {
        Application app = ApplicationManager.getApplication();
        if (!app.isRestartCapable()) {
            Messages.showInfoMessage(project, message + "\n\n" + Res.getString("vmoptions.restart.manually"), title);
            return;
        }
        int answer = Messages.showYesNoDialog(project, message, title,
                Res.getString("vmoptions.button.restart.now"), Res.getString("vmoptions.button.restart.later"),
                Messages.getQuestionIcon());
        if (answer == Messages.YES) {
            app.restart();
        }
    }

    /**
     * Could not write the file: show the lines so they can be pasted by hand, then open the platform
     * "Edit Custom VM Options" editor if that action is available.
     */
    private static void showManualFallback(@Nullable Project project, @NotNull String title, @NotNull String reason,
                                           @NotNull DataContext dataContext) {
        String message = reason + "\n\n" + Res.getString("vmoptions.manual.hint") + "\n\n" + String.join("\n", REQUIRED_VM_OPTIONS);
        Messages.showErrorDialog(project, message, title);

        AnAction edit = ActionManager.getInstance().getAction(EDIT_CUSTOM_VM_OPTIONS_ACTION_ID);
        if (edit != null) {
            ActionInvoker.invoke(edit, dataContext);
        }
    }

    /**
     * Best-effort location of the custom vmoptions file. The authoritative path lives in
     * {@code VMOptions.getUserOptionsFile()}, which is internal API, so it is rebuilt here from public pieces
     * the same way the platform does: the custom options directory plus the file name of the platform options
     * file ({@code jb.vmOptionsFile}). {@code null} when the IDE has no custom options location.
     */
    private static @Nullable Path optionsFile() {
        String dir = PathManager.getCustomOptionsDirectory();
        String platformFile = System.getProperty("jb.vmOptionsFile");
        if (dir != null && platformFile != null) {
            return Path.of(dir).resolve(Path.of(platformFile).getFileName());
        }
        return null;
    }

    /** {@link #optionsFile()} as text for messages, with a generic fallback name. */
    private static @NotNull String optionsFileForDisplay() {
        Path file = optionsFile();
        return file != null ? file.toString() : ApplicationNamesInfo.getInstance().getScriptName() + ".vmoptions";
    }
}
