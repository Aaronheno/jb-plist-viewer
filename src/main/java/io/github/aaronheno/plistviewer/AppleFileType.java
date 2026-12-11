package io.github.aaronheno.plistviewer;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.fileTypes.FileType;
import javax.swing.Icon;

/** The binary file types this plugin owns; each instance is registered in plugin.xml with its extensions. */
public final class AppleFileType implements FileType {
  public static final AppleFileType PROFILE = new AppleFileType("Provisioning Profile", "mobileprovision",
      "Provisioning profile (.mobileprovision, .provisionprofile)", AllIcons.FileTypes.Config);
  public static final AppleFileType IPA = new AppleFileType("IPA App Archive", "ipa", "App archive (.ipa)", AllIcons.FileTypes.Archive);

  private final String name;
  private final String extension;
  private final String description;
  private final Icon icon;

  private AppleFileType(String name, String extension, String description, Icon icon) {
    this.name = name;
    this.extension = extension;
    this.description = description;
    this.icon = icon;
  }

  @Override
  public String getName() {
    return name;
  }

  @Override
  public String getDescription() {
    return description;
  }

  @Override
  public String getDefaultExtension() {
    return extension;
  }

  @Override
  public Icon getIcon() {
    return icon;
  }

  @Override
  public boolean isBinary() {
    return true;
  }

  @Override
  public boolean isReadOnly() {
    return true;
  }
}
