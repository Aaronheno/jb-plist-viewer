package io.github.aaronheno.plistviewer;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBLoadingPanel;
import java.awt.BorderLayout;
import java.beans.PropertyChangeListener;
import java.util.concurrent.Future;
import javax.swing.JComponent;
import org.jetbrains.annotations.NotNull;

/** Read-only editor: parses the file on a pooled thread, then shows the viewer. */
// shortcut: the view is not refreshed when the file changes on disk (reopen it), add a VFS listener if users ask
public final class ViewerEditor extends UserDataHolderBase implements FileEditor {
  private final Project project;
  private final VirtualFile file;
  private final String name;
  private final JBLoadingPanel panel;
  final Future<?> loading;
  /** Set on the EDT once parsing has finished. */
  Viewer viewer;
  private volatile boolean disposed;

  ViewerEditor(Project project, VirtualFile file, String name) {
    this.project = project;
    this.file = file;
    this.name = name;
    panel = new JBLoadingPanel(new BorderLayout(), this);
    panel.setLoadingText("Reading " + file.getName() + "\u2026");
    panel.startLoading();
    ModalityState modality = ModalityState.current();
    loading = ApplicationManager.getApplication().executeOnPooledThread(() -> {
      Viewer.Loaded loaded = Viewer.load(file);
      ApplicationManager.getApplication().invokeLater(() -> show(loaded), modality, o -> disposed);
    });
  }

  private void show(Viewer.Loaded loaded) {
    viewer = new Viewer(project, loaded, this);
    panel.add(viewer, BorderLayout.CENTER);
    panel.stopLoading();
    panel.revalidate();
  }

  @Override
  public @NotNull JComponent getComponent() {
    return panel;
  }

  @Override
  public JComponent getPreferredFocusedComponent() {
    return viewer != null ? viewer : panel;
  }

  @Override
  public @NotNull String getName() {
    return name;
  }

  @Override
  public void setState(@NotNull FileEditorState state) {}

  @Override
  public boolean isModified() {
    return false;
  }

  @Override
  public boolean isValid() {
    return file.isValid();
  }

  @Override
  public void addPropertyChangeListener(@NotNull PropertyChangeListener listener) {}

  @Override
  public void removePropertyChangeListener(@NotNull PropertyChangeListener listener) {}

  @Override
  public VirtualFile getFile() {
    return file;
  }

  @Override
  public void dispose() {
    disposed = true;
    loading.cancel(true);
  }
}
