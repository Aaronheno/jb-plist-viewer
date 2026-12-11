package io.github.aaronheno.plistviewer;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.UnknownFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.ui.table.JBTable;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import io.github.aaronheno.plistviewer.core.Ipa;
import io.github.aaronheno.plistviewer.core.Plist;
import io.github.aaronheno.plistviewer.core.Profile;
import io.github.aaronheno.plistviewer.core.XmlPlist;
import java.awt.BorderLayout;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTree;
import javax.swing.SwingConstants;
import javax.swing.event.TreeModelListener;
import javax.swing.table.DefaultTableModel;
import javax.swing.tree.TreeModel;
import javax.swing.tree.TreePath;

/** The viewer for one file: a property-list tree with an XML tab, a profile summary, or an app-archive summary. */
final class Viewer extends JPanel {
  // shortcut: XML text is cut at 2M characters to keep the editor responsive, page it if people need the full text
  static final int MAX_XML_CHARS = 2_000_000;
  // shortcut: property lists are read whole (the binary format needs random access), so larger ones are refused; map the file if needed
  static final long MAX_PLIST_BYTES = 32L << 20;
  static final long MAX_PROFILE_BYTES = 16L << 20;
  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

  enum Kind { PLIST, PROFILE, IPA }

  /** Everything parsed off the UI thread; error is set when the file could not be read at all. */
  record Loaded(Kind kind, long size, Plist.Result plist, String xml, Profile profile, Ipa ipa, String error) {}

  final Loaded loaded;
  /** The first tree shown (the property list, or the profile's entitlements); null if there is none. */
  Tree tree;
  final JBTabbedPane tabs = new JBTabbedPane();

  static Loaded load(VirtualFile file) {
    String ext = StringUtil.toLowerCase(StringUtil.notNullize(file.getExtension()));
    Kind kind = ext.equals("ipa") ? Kind.IPA : ext.equals("mobileprovision") || ext.equals("provisionprofile") ? Kind.PROFILE : Kind.PLIST;
    try {
      if (kind == Kind.IPA) {
        Path path = file.getFileSystem().getNioPath(file);
        if (path != null) return ipa(path);
        // shortcut: archives outside the local disk are copied to one temp file (ZipFile needs a file), read the zip directory in place if that matters
        Path tmp = Files.createTempFile("plistviewer", ".ipa");
        try (InputStream in = file.getInputStream()) {
          Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
          return ipa(tmp);
        } finally {
          Files.deleteIfExists(tmp);
        }
      }
      long cap = kind == Kind.PROFILE ? MAX_PROFILE_BYTES : MAX_PLIST_BYTES;
      if (file.getLength() > cap) {
        return new Loaded(kind, file.getLength(), null, "", null, null, "the file is " + StringUtil.formatFileSize(file.getLength())
            + "; this viewer reads files up to " + StringUtil.formatFileSize(cap));
      }
      byte[] bytes;
      // not contentsToByteArray: the IDE refuses that above its own content limit (20 MB by default)
      try (InputStream in = file.getInputStream()) {
        bytes = in.readNBytes((int) cap); // keeps the cap even if the file grew after its length was read
      }
      return kind == Kind.PROFILE ? profile(bytes) : plist(bytes);
    } catch (IOException | RuntimeException e) {
      return new Loaded(kind, file.getLength(), null, "", null, null, "cannot read the file: " + e.getMessage());
    }
  }

  static Loaded plist(byte[] bytes) {
    Plist.Result r = Plist.parse(bytes);
    return new Loaded(Kind.PLIST, bytes.length, r, xml(r), null, null, null);
  }

  static Loaded profile(byte[] bytes) {
    Profile p = Profile.read(bytes);
    return new Loaded(Kind.PROFILE, bytes.length, p.plist(), xml(p.plist()), p, null, null);
  }

  static Loaded ipa(Path path) {
    Ipa a = Ipa.read(path);
    Plist.Result profilePlist = a.profile() != null ? a.profile().plist() : null;
    return new Loaded(Kind.IPA, a.archiveSize(), a.info(), xml(profilePlist), a.profile(), a, null);
  }

  private static String xml(Plist.Result r) {
    return r == null || r.root() == null ? "" : XmlPlist.write(r.root(), MAX_XML_CHARS);
  }

  Viewer(Project project, Loaded l, Disposable parent) {
    super(new BorderLayout());
    this.loaded = l;
    JPanel north = column();
    if (l.error() != null) north.add(banner(EditorNotificationPanel.Status.Error, "Cannot show this file: " + l.error()));
    else if (l.kind() == Kind.PLIST) {
      Plist.Result r = l.plist();
      north.add(header(StringUtil.capitalize(r.format()) + "  ·  " + String.format("%,d values", r.values()) + "  ·  "
          + StringUtil.formatFileSize(l.size())));
      if (r.problem() != null) {
        north.add(banner(EditorNotificationPanel.Status.Error, (r.root() == null ? "Cannot read: " : "Partly read, the rest is marked as errors: ") + r.problem()));
      }
      if (r.root() != null) {
        tabs.addTab("Tree", tree(r.root(), "root"));
        tabs.addTab("XML", text(project, l.xml(), parent));
      }
    } else if (l.kind() == Kind.PROFILE) {
      buildProfile(project, l.profile(), l.xml(), parent, north, tabs);
    } else {
      buildIpa(project, l, parent, north);
    }
    add(north, BorderLayout.NORTH);
    add(tabs, BorderLayout.CENTER);
  }

  // ---- provisioning profile ----

  private void buildProfile(Project project, Profile p, String xml, Disposable parent, JPanel north, JBTabbedPane into) {
    north.add(note("Signature not verified: the contents are shown as stored in the profile."));
    if (p.problem() != null) north.add(banner(EditorNotificationPanel.Status.Error, "Could not read everything: " + p.problem()));
    if (p.plist() == null || !(p.plist().root() instanceof Map<?, ?>)) return;
    Instant now = Instant.now();
    if (p.expires() != null && Profile.expiryLevel(p.expires(), now) > 0) {
      boolean expired = Profile.expiryLevel(p.expires(), now) == 2;
      north.add(banner(expired ? EditorNotificationPanel.Status.Error : EditorNotificationPanel.Status.Warning,
          Profile.expiryText(p.expires(), now) + " (" + date(p.expires()) + ")" + (expired ? ": builds signed with it will not install." : ".")));
    }
    String devices = p.devices() != null ? String.format("%,d", p.devices().size())
        : "none listed" + (p.type() != null && p.type().startsWith("Enterprise") ? " (all devices)" : "");
    north.add(form(
        "Name", p.name(),
        "App ID", join(p.appId(), p.appIdName()),
        "Team", join(p.teamName(), p.teamId()),
        "Type", p.type() + "   (" + p.typeReason() + ")",
        "Platform", p.platform(),
        "Created", p.created() != null ? date(p.created()) : null,
        "Expires", p.expires() != null ? date(p.expires()) + "   (" + Profile.expiryText(p.expires(), now) + ")" : null,
        "UUID", p.uuid(),
        "Devices", devices));
    into.addTab("Entitlements", p.entitlements() != null ? tree(p.entitlements(), "Entitlements") : center("No Entitlements key"));
    if (p.devices() != null) {
      JBList<String> list = new JBList<>(p.devices());
      into.addTab("Devices (" + p.devices().size() + ")", ScrollPaneFactory.createScrollPane(list, true));
    }
    into.addTab("Certificates (" + p.certs().size() + ")", certificates(p.certs(), now));
    into.addTab("All Keys", tree(p.plist().root(), "root"));
    into.addTab("XML", text(project, xml, parent));
  }

  private static JComponent certificates(List<Profile.Cert> certs, Instant now) {
    List<Object[]> rows = new ArrayList<>();
    for (Profile.Cert c : certs) {
      String expires = c.notAfter() == null ? "" : date(c.notAfter()) + "  (" + Profile.expiryText(c.notAfter(), now) + ")";
      rows.add(new Object[] {c.problem() != null ? c.problem() : c.commonName(), expires, c.sha1(), c.sha256(), StringUtil.notNullize(c.subject())});
    }
    return table(new String[] {"Common name", "Expires", "SHA-1", "SHA-256", "Subject"}, rows);
  }

  // ---- app archive ----

  private void buildIpa(Project project, Loaded l, Disposable parent, JPanel north) {
    Ipa a = l.ipa();
    for (String problem : a.problems()) north.add(banner(EditorNotificationPanel.Status.Warning, problem));
    if (!a.oddPaths().isEmpty()) {
      north.add(banner(EditorNotificationPanel.Status.Warning, a.oddPaths().size() + " entries have unusual paths (absolute, \"..\", backslashes or "
          + "control characters); nothing is extracted. First: " + Plist.oneLine(a.oddPaths().get(0))));
    }
    north.add(form(
        "App", a.name(),
        "Bundle ID", a.bundleId(),
        "Version", a.version() == null ? null : a.version() + (a.build() != null ? "   (build " + a.build() + ")" : ""),
        "Minimum OS", a.minOs(),
        "Device families", a.deviceFamilies(),
        "Archive", String.format("%,d entries, %s compressed, %s uncompressed", a.entries(), StringUtil.formatFileSize(Math.max(0, a.archiveSize())),
            size(a.totalSize())))); // size(): sums of hostile zip64 sizes can overflow, and formatFileSize throws on negatives
    if (a.profile() != null) {
      Viewer inner = new Viewer(project, new Loaded(Kind.PROFILE, 0, a.profile().plist(), l.xml(), a.profile(), null, null), parent);
      tabs.addTab("Provisioning Profile", inner);
      if (tree == null) tree = inner.tree;
    } else {
      tabs.addTab("Provisioning Profile", center("No embedded.mobileprovision in the app (normal for App Store downloads)"));
    }
    List<Object[]> fw = a.frameworks().stream().map(i -> new Object[] {i.name(), size(i.size())}).toList();
    tabs.addTab("Frameworks (" + fw.size() + ")", table(new String[] {"Framework or library", "Uncompressed size"}, fw));
    List<Object[]> big = a.largest().stream().map(i -> new Object[] {Plist.oneLine(i.name()), size(i.size()), size(i.compressed())}).toList();
    tabs.addTab("Largest Files", table(new String[] {"Path", "Uncompressed", "Compressed"}, big));
    if (a.info() != null && a.info().root() != null) tabs.addTab("Info.plist", tree(a.info().root(), "Info.plist"));
  }

  private static String size(long n) {
    return n < 0 ? "unknown" : StringUtil.formatFileSize(n);
  }

  // ---- shared pieces ----

  private static JPanel column() {
    return new JPanel(new VerticalLayout(0)); // children fill the width, so labels stay left-aligned
  }

  private static JComponent header(String text) {
    JBLabel l = new JBLabel(text);
    l.setBorder(JBUI.Borders.empty(4, 8));
    return l;
  }

  private static JComponent note(String text) {
    JBLabel l = new JBLabel(text);
    l.setComponentStyle(UIUtil.ComponentStyle.SMALL);
    l.setForeground(UIUtil.getContextHelpForeground());
    l.setBorder(JBUI.Borders.empty(4, 8, 0, 8));
    return l;
  }

  private static JComponent center(String text) {
    JBLabel l = new JBLabel(text, SwingConstants.CENTER);
    l.setForeground(UIUtil.getContextHelpForeground());
    return l;
  }

  private static EditorNotificationPanel banner(EditorNotificationPanel.Status status, String text) {
    EditorNotificationPanel p = new EditorNotificationPanel(status);
    p.setText(text);
    return p;
  }

  /** Label and value pairs; missing values show as a grey dash. */
  private static JComponent form(String... pairs) {
    FormBuilder b = FormBuilder.createFormBuilder();
    for (int i = 0; i < pairs.length; i += 2) {
      JBLabel value = new JBLabel(pairs[i + 1] == null ? "—" : Plist.oneLine(pairs[i + 1])).setCopyable(true);
      if (pairs[i + 1] == null) value.setForeground(UIUtil.getContextHelpForeground());
      b.addLabeledComponent(pairs[i] + ":", value);
    }
    JPanel p = b.getPanel();
    p.setBorder(JBUI.Borders.empty(6, 8));
    return p;
  }

  private static String join(String main, String extra) {
    if (main == null) return extra;
    return extra == null ? main : main + "   (" + extra + ")";
  }

  private static String date(Instant t) {
    return DATE.format(t);
  }

  private static JComponent table(String[] columns, List<Object[]> rows) {
    DefaultTableModel m = new DefaultTableModel(rows.toArray(Object[][]::new), columns) {
      @Override
      public boolean isCellEditable(int row, int column) {
        return false;
      }
    };
    JBTable t = new JBTable(m);
    t.getEmptyText().setText("Nothing here");
    return ScrollPaneFactory.createScrollPane(t, true);
  }

  private JComponent text(Project project, String text, Disposable parent) {
    Document doc = EditorFactory.getInstance().createDocument(text);
    doc.setReadOnly(true);
    Editor editor = EditorFactory.getInstance().createEditor(doc, project, xmlFileType(), true);
    Disposer.register(parent, () -> EditorFactory.getInstance().releaseEditor(editor));
    return editor.getComponent();
  }

  private static FileType xmlFileType() {
    // XML highlighting when the IDE has XML support; plain text otherwise (the plugin depends only on the platform)
    FileType t = FileTypeManager.getInstance().getFileTypeByExtension("xml");
    return t instanceof UnknownFileType ? PlainTextFileType.INSTANCE : t;
  }

  // ---- tree ----

  /** A tree row: a dict key or an array index, and its value. Identity equality, so the tree's paths stay cheap. */
  static final class Item {
    final String key;
    final int index;
    final Object value;

    Item(String key, int index, Object value) {
      this.key = key;
      this.index = index;
      this.value = value;
    }

    @Override
    public String toString() {
      return (key != null ? key : "[" + index + "]") + " " + Plist.display(value);
    }
  }

  private JComponent tree(Object value, String rootName) {
    Item root = new Item(rootName, -1, value);
    Tree t = new Tree(new Model(root));
    t.setCellRenderer(new Renderer());
    t.setShowsRootHandles(true);
    expand(t, new TreePath(root), 2, new int[] {300});
    if (tree == null) tree = t;
    return ScrollPaneFactory.createScrollPane(t, true);
  }

  private static void expand(Tree t, TreePath path, int levels, int[] budget) {
    if (levels <= 0 || budget[0]-- <= 0) return;
    t.expandPath(path);
    Model m = (Model) t.getModel();
    for (Item c : m.kids(path.getLastPathComponent())) {
      if (budget[0] <= 0) return;
      if (!m.isLeaf(c)) expand(t, path.pathByAddingChild(c), levels - 1, budget);
    }
  }

  /** Read-only model straight over the parsed values; child rows are made once per container, on first use. */
  private static final class Model implements TreeModel {
    private final Item root;
    private final Map<Item, List<Item>> kids = new HashMap<>();

    Model(Item root) {
      this.root = root;
    }

    List<Item> kids(Object o) {
      return kids.computeIfAbsent((Item) o, n -> {
        List<Item> out = new ArrayList<>();
        int i = 0;
        for (Map.Entry<String, Object> e : Plist.children(n.value)) {
          out.add(new Item(e.getKey(), e.getKey() == null ? i : -1, e.getValue()));
          i++;
        }
        return out;
      });
    }

    @Override
    public Object getRoot() {
      return root;
    }

    @Override
    public Object getChild(Object parent, int index) {
      return kids(parent).get(index);
    }

    @Override
    public int getChildCount(Object parent) {
      return kids(parent).size();
    }

    @Override
    public boolean isLeaf(Object node) {
      return !Plist.isContainer(((Item) node).value);
    }

    @Override
    public void valueForPathChanged(TreePath path, Object newValue) {}

    @Override
    public int getIndexOfChild(Object parent, Object child) {
      return kids(parent).indexOf(child);
    }

    @Override
    public void addTreeModelListener(TreeModelListener l) {}

    @Override
    public void removeTreeModelListener(TreeModelListener l) {}
  }

  private static final class Renderer extends ColoredTreeCellRenderer {
    @Override
    public void customizeCellRenderer(JTree tree, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean hasFocus) {
      if (!(value instanceof Item n)) return;
      append(n.key != null ? Plist.oneLine(n.key) : "[" + n.index + "]", SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
      append("  " + Plist.oneLine(Plist.display(n.value)),
          n.value instanceof Plist.Bad ? SimpleTextAttributes.ERROR_ATTRIBUTES : SimpleTextAttributes.REGULAR_ATTRIBUTES);
      append("   " + Plist.typeName(n.value), SimpleTextAttributes.GRAYED_ATTRIBUTES);
    }
  }
}
