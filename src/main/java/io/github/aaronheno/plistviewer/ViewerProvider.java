package io.github.aaronheno.plistviewer;

import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorPolicy;
import com.intellij.openapi.fileEditor.FileEditorProvider;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.aaronheno.plistviewer.core.BinaryPlist;
import java.io.InputStream;
import java.util.Set;
import org.jetbrains.annotations.NotNull;

/** Replaces the text editor for profiles, app archives and binary property lists, which show as garbage as text. */
public final class ViewerProvider implements FileEditorProvider, DumbAware {
  /** Extensions that hold property lists; taken over only when the content is a binary plist. */
  static final Set<String> PLIST_EXTENSIONS = Set.of("plist", "strings", "stringsdict", "entitlements", "xcprivacy");

  @Override
  public boolean accept(@NotNull Project project, @NotNull VirtualFile file) {
    if (file.isDirectory()) return false;
    return file.getFileType() instanceof AppleFileType || isBinaryPlist(file);
  }

  static boolean isBinaryPlist(VirtualFile file) {
    String ext = file.getExtension();
    if (ext == null || !PLIST_EXTENSIONS.contains(ext.toLowerCase()) || file.getLength() < 8) return false;
    try (InputStream in = file.getInputStream()) {
      return BinaryPlist.isBinary(in.readNBytes(8));
    } catch (Exception e) {
      return false;
    }
  }

  @Override
  public boolean acceptRequiresReadAction() {
    return false;
  }

  @Override
  public @NotNull FileEditor createEditor(@NotNull Project project, @NotNull VirtualFile file) {
    return new ViewerEditor(project, file, "Viewer");
  }

  @Override
  public @NotNull String getEditorTypeId() {
    return "plist-profile-ipa-viewer";
  }

  @Override
  public @NotNull FileEditorPolicy getPolicy() {
    return FileEditorPolicy.HIDE_DEFAULT_EDITOR;
  }
}
