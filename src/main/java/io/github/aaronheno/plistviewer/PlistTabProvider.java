package io.github.aaronheno.plistviewer;

import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorPolicy;
import com.intellij.openapi.fileEditor.FileEditorProvider;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

/** Adds a "Plist Tree" tab after the normal editor of text .plist files; the file type stays with whoever owns it. */
public final class PlistTabProvider implements FileEditorProvider, DumbAware {
  @Override
  public boolean accept(@NotNull Project project, @NotNull VirtualFile file) {
    return !file.isDirectory() && "plist".equalsIgnoreCase(file.getExtension()) && !ViewerProvider.isBinaryPlist(file);
  }

  @Override
  public boolean acceptRequiresReadAction() {
    return false;
  }

  @Override
  public @NotNull FileEditor createEditor(@NotNull Project project, @NotNull VirtualFile file) {
    // shortcut: the tree is built once and not refreshed while the text is edited, reopen the tab to refresh; listen to the document if asked
    return new ViewerEditor(project, file, "Plist Tree");
  }

  @Override
  public @NotNull String getEditorTypeId() {
    return "plist-tree-tab";
  }

  @Override
  public @NotNull FileEditorPolicy getPolicy() {
    return FileEditorPolicy.PLACE_AFTER_DEFAULT_EDITOR;
  }
}
