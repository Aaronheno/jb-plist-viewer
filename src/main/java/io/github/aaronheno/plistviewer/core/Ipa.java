package io.github.aaronheno.plistviewer.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** An app archive read from its zip directory; only Info.plist and the embedded profile are decompressed, into memory. */
public record Ipa(
    String appDir,
    Plist.Result info,
    String bundleId,
    String name,
    String version,
    String build,
    String minOs,
    String deviceFamilies,
    Profile profile,
    List<Item> frameworks,
    List<Item> largest,
    int entries,
    long totalSize,
    long archiveSize,
    List<String> oddPaths,
    List<String> problems) {

  /** A file or a framework folder; size is the uncompressed size the zip declares (-1 when unknown). */
  public record Item(String name, long size, long compressed) {}

  /** Most bytes decompressed for Info.plist or the profile: real ones are a few KB, so more is a zip bomb or junk. */
  public static final int MAX_MEMBER_BYTES = 8 << 20;
  // shortcut: archives with more entries are listed only up to this count, page the listing if real apps exceed it
  public static final int MAX_ENTRIES = 200_000;
  static final int LARGEST = 15;
  private static final Pattern INFO = Pattern.compile("Payload/([^/]+\\.app)/Info\\.plist");
  private static final Map<Long, String> FAMILIES = Map.of(1L, "iPhone", 2L, "iPad", 3L, "Apple TV", 4L, "Apple Watch", 6L, "Mac", 7L, "Apple Vision");

  public static Ipa read(Path path) {
    List<String> problems = new ArrayList<>();
    List<String> odd = new ArrayList<>();
    List<Item> all = new ArrayList<>();
    long archiveSize = -1;
    long total = 0;
    int count = 0;
    String appDir = null;
    Plist.Result info = null;
    Profile profile = null;
    try (ZipFile z = new ZipFile(path.toFile(), ZipFile.OPEN_READ, StandardCharsets.UTF_8)) {
      archiveSize = Files.size(path);
      for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
        ZipEntry e = en.nextElement();
        if (++count > MAX_ENTRIES) {
          problems.add(String.format("only the first %,d entries are listed", MAX_ENTRIES));
          count = MAX_ENTRIES;
          break;
        }
        String n = e.getName();
        if (isOdd(n) && odd.size() < 50) odd.add(n);
        if (e.isDirectory()) continue;
        all.add(new Item(n, e.getSize(), e.getCompressedSize()));
        if (e.getSize() > 0) total += e.getSize();
        Matcher m = INFO.matcher(n);
        if (m.matches()) {
          if (appDir == null) appDir = "Payload/" + m.group(1) + "/";
          else problems.add("more than one app in Payload/; showing " + appDir);
        }
      }
      if (appDir == null) problems.add("no Payload/<name>.app/Info.plist: not an app archive");
      else {
        byte[] b = member(z, appDir + "Info.plist", problems);
        if (b != null) info = Plist.parse(b);
        if (info != null && info.problem() != null) problems.add("Info.plist: " + info.problem());
        if (z.getEntry(appDir + "embedded.mobileprovision") != null) {
          byte[] p = member(z, appDir + "embedded.mobileprovision", problems);
          if (p != null) profile = Profile.read(p);
        }
      }
    } catch (IOException | RuntimeException e) {
      problems.add("cannot read the archive (not a zip file, or damaged): " + e.getMessage());
    }

    Map<String, Long> fw = new LinkedHashMap<>();
    if (appDir != null) {
      String prefix = appDir + "Frameworks/";
      for (Item i : all) {
        if (!i.name().startsWith(prefix)) continue;
        String rest = i.name().substring(prefix.length());
        int slash = rest.indexOf('/');
        fw.merge(slash < 0 ? rest : rest.substring(0, slash), Math.max(0, i.size()), Long::sum);
      }
    }
    List<Item> frameworks = fw.entrySet().stream().map(e -> new Item(e.getKey(), e.getValue(), -1))
        .sorted(Comparator.comparingLong(Item::size).reversed()).toList();
    List<Item> largest = all.stream().sorted(Comparator.comparingLong(Item::size).reversed()).limit(LARGEST).toList();

    Map<?, ?> d = info != null && info.root() instanceof Map<?, ?> m ? m : Map.of();
    String families = d.get("UIDeviceFamily") instanceof List<?> l
        ? String.join(", ", l.stream().map(o -> FAMILIES.getOrDefault(o, String.valueOf(o))).toList()) : null;
    String minOs = str(d.get("MinimumOSVersion"));
    if (minOs == null) minOs = str(d.get("LSMinimumSystemVersion"));
    String name = str(d.get("CFBundleDisplayName"));
    if (name == null) name = str(d.get("CFBundleName"));
    return new Ipa(appDir, info, str(d.get("CFBundleIdentifier")), name, str(d.get("CFBundleShortVersionString")),
        str(d.get("CFBundleVersion")), minOs, families, profile, frameworks, largest, count, total, archiveSize, odd, problems);
  }

  /** Reads one member into memory, refusing more than MAX_MEMBER_BYTES however small the zip says it is. */
  static byte[] member(ZipFile z, String name, List<String> problems) {
    ZipEntry e = z.getEntry(name);
    if (e == null) return null;
    try (InputStream in = z.getInputStream(e)) {
      byte[] b = in.readNBytes(MAX_MEMBER_BYTES + 1);
      if (b.length <= MAX_MEMBER_BYTES) return b;
      problems.add(name + " is over " + (MAX_MEMBER_BYTES >> 20) + " MB uncompressed; not read (a real one is a few KB)");
    } catch (IOException | RuntimeException ex) {
      problems.add("cannot read " + name + ": " + ex.getMessage());
    }
    return null;
  }

  /** Paths that would escape or confuse an extractor: absolute, drive letters, backslashes, "..", control characters. */
  static boolean isOdd(String n) {
    if (n.startsWith("/") || n.contains("\\") || n.contains(":")) return true;
    for (String seg : n.split("/")) if (seg.equals("..")) return true;
    return n.chars().anyMatch(c -> c < 0x20 || c == 0x7f);
  }

  private static String str(Object o) {
    return o instanceof String s ? s : null;
  }
}
