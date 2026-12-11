package io.github.aaronheno.plistviewer;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileEditorProvider;
import com.intellij.openapi.fileEditor.ex.FileEditorProviderManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.aaronheno.plistviewer.core.BinaryPlist;
import io.github.aaronheno.plistviewer.core.XmlPlist;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import javax.imageio.ImageIO;

public class ViewerEditorTest extends BasePlatformTestCase {
  @Override
  protected String getTestDataPath() {
    return "src/test/resources/fixtures";
  }

  private List<FileEditorProvider> providers(VirtualFile file) {
    return FileEditorProviderManager.getInstance().getProviderList(getProject(), file);
  }

  /** Opens the file through the given provider and waits for the background parse to reach the UI. */
  private Viewer open(VirtualFile file, FileEditorProvider provider, Disposable lifetime) {
    assertTrue(providers(file).stream().anyMatch(p -> p.getClass() == provider.getClass()));
    assertTrue(provider.accept(getProject(), file));
    ViewerEditor editor = (ViewerEditor) provider.createEditor(getProject(), file);
    Disposer.register(lifetime, editor);
    assertNotNull(editor.getComponent());
    PlatformTestUtil.waitForFuture(editor.loading, 30_000);
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    assertNotNull("viewer was not shown", editor.viewer);
    return editor.viewer;
  }

  private VirtualFile create(String name, byte[] content) throws Exception {
    VirtualFile f = myFixture.getTempDirFixture().createFile(name);
    WriteAction.runAndWait(() -> f.setBinaryContent(content));
    return f;
  }

  public void testProfileIsOurFileTypeAndOpens() {
    VirtualFile f = myFixture.copyFileToProject("sample.mobileprovision");
    assertSame(AppleFileType.PROFILE, f.getFileType());
    Disposable lifetime = Disposer.newDisposable();
    try {
      Viewer v = open(f, new ViewerProvider(), lifetime);
      assertNull(v.loaded.error());
      assertEquals("TEST000001.com.example.demo", v.loaded.profile().appId());
      assertTrue(v.loaded.xml().contains("<key>ProvisionedDevices</key>"));
      assertTrue(v.tabs.getTabCount() >= 5);
      assertTrue(v.tree.getRowCount() > 3); // entitlements
    } finally {
      Disposer.dispose(lifetime);
    }
  }

  public void testProvisionProfileExtensionIsAProfile() throws Exception {
    VirtualFile f = create("mac.provisionprofile", Files.readAllBytes(Path.of(getTestDataPath(), "sample.mobileprovision")));
    assertSame(AppleFileType.PROFILE, f.getFileType());
  }

  public void testIpaIsOurFileTypeAndOpens() {
    VirtualFile f = myFixture.copyFileToProject("Sample.ipa");
    assertSame(AppleFileType.IPA, f.getFileType());
    assertNull(f.getFileSystem().getNioPath(f)); // in-memory test file system: read through a temp copy
    Disposable lifetime = Disposer.newDisposable();
    try {
      Viewer v = open(f, new ViewerProvider(), lifetime);
      assertNull(v.loaded.error());
      assertEquals(List.of(), v.loaded.ipa().problems());
      assertEquals("com.example.demo", v.loaded.ipa().bundleId());
      assertEquals("Demo Development Profile", v.loaded.profile().name());
    } finally {
      Disposer.dispose(lifetime);
    }
  }

  public void testBinaryPlistIsTakenOverAndXmlPlistGetsATab() throws Exception {
    VirtualFile bin = myFixture.copyFileToProject("sample.plist");
    VirtualFile xml = myFixture.copyFileToProject("sample-xml.plist");
    assertTrue(new ViewerProvider().accept(getProject(), bin));
    assertFalse(new PlistTabProvider().accept(getProject(), bin));
    assertFalse(new ViewerProvider().accept(getProject(), xml));
    assertTrue(new PlistTabProvider().accept(getProject(), xml));
    Disposable lifetime = Disposer.newDisposable();
    try {
      Viewer b = open(bin, new ViewerProvider(), lifetime);
      assertEquals(BinaryPlist.FORMAT, b.loaded.plist().format());
      assertNull(b.loaded.plist().problem());
      assertEquals(2, b.tabs.getTabCount());
      assertTrue(b.tree.getRowCount() > 10);
      assertTrue(b.loaded.xml().contains("<key>greeting</key>"));
      Viewer x = open(xml, new PlistTabProvider(), lifetime);
      assertEquals(XmlPlist.FORMAT, x.loaded.plist().format());
      assertNull(x.loaded.plist().problem());
    } finally {
      Disposer.dispose(lifetime);
    }
  }

  public void testOtherPlistExtensionsOnlyWhenBinary() throws Exception {
    byte[] bin = Files.readAllBytes(Path.of(getTestDataPath(), "sample.plist"));
    for (String ext : List.of("strings", "stringsdict", "entitlements", "xcprivacy")) {
      assertTrue(ext, new ViewerProvider().accept(getProject(), create("a." + ext, bin)));
      VirtualFile text = create("b." + ext, "\"key\" = \"value\";".getBytes());
      assertFalse(ext, new ViewerProvider().accept(getProject(), text));
      assertFalse(ext, new PlistTabProvider().accept(getProject(), text));
    }
    assertFalse(new ViewerProvider().accept(getProject(), create("c.txt", bin)));
  }

  public void testTruncatedFilesShowAProblem() throws Exception {
    byte[] profile = Files.readAllBytes(Path.of(getTestDataPath(), "sample.mobileprovision"));
    byte[] plist = Files.readAllBytes(Path.of(getTestDataPath(), "sample.plist"));
    Disposable lifetime = Disposer.newDisposable();
    try {
      Viewer p = open(create("cut.mobileprovision", Arrays.copyOf(profile, 900)), new ViewerProvider(), lifetime);
      assertNotNull(p.loaded.profile().problem());
      Viewer b = open(create("cut.plist", Arrays.copyOf(plist, 1000)), new ViewerProvider(), lifetime);
      assertNotNull(b.loaded.plist().problem());
      Viewer i = open(create("cut.ipa", new byte[] {'P', 'K', 3, 4, 0}), new ViewerProvider(), lifetime);
      assertFalse(i.loaded.ipa().problems().isEmpty());
    } finally {
      Disposer.dispose(lifetime);
    }
  }

  /** Lays the viewer out at 1100x700 and paints it to store/renders/*.png for a visual check of the layout. */
  public void testRendersViewer() throws Exception {
    Path out = Path.of("store", "renders").toAbsolutePath();
    Files.createDirectories(out);
    render(Viewer.plist(Files.readAllBytes(Path.of(getTestDataPath(), "sample.plist"))), out.resolve("binary-plist.png"), 4);
    render(Viewer.profile(Files.readAllBytes(Path.of(getTestDataPath(), "sample.mobileprovision"))), out.resolve("profile.png"), 2);
    render(Viewer.ipa(Path.of(getTestDataPath(), "Sample.ipa").toAbsolutePath()), out.resolve("ipa.png"), -1);
  }

  private void render(Viewer.Loaded loaded, Path png, int selectRow) throws Exception {
    Disposable lifetime = Disposer.newDisposable();
    try {
      Viewer panel = new Viewer(getProject(), loaded, lifetime);
      if (selectRow >= 0 && panel.tree != null) panel.tree.setSelectionRow(selectRow);
      panel.setSize(1100, 700);
      layout(panel);
      BufferedImage img = new BufferedImage(1100, 700, BufferedImage.TYPE_INT_RGB);
      Graphics2D g = img.createGraphics();
      panel.printAll(g);
      g.dispose();
      assertTrue(ImageIO.write(img, "png", png.toFile()));
      assertTrue(Files.size(png) > 5_000);
    } finally {
      Disposer.dispose(lifetime);
    }
  }

  private static void layout(Component c) {
    c.doLayout();
    if (c instanceof Container k) for (Component child : k.getComponents()) layout(child);
  }
}
