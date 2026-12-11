package io.github.aaronheno.plistviewer.core;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.math.BigInteger;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;

/** XML property lists: read with the JDK's own parser, hardened against external entities; and written back as text. */
public final class XmlPlist {
  public static final String FORMAT = "XML property list";

  private XmlPlist() {}

  private static DocumentBuilder builder() throws Exception {
    // newDefaultInstance: the JDK's parser even when the IDE puts another implementation on the class path
    DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
    f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
    // the standard plist DOCTYPE names Apple's DTD by URL: never fetch it, and allow no external entities at all
    f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
    f.setFeature("http://xml.org/sax/features/external-general-entities", false);
    f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
    f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
    f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
    f.setAttribute("jdk.xml.entityExpansionLimit", "1000");
    f.setAttribute("jdk.xml.maxElementDepth", String.valueOf(2 * Plist.MAX_DEPTH));
    f.setXIncludeAware(false);
    DocumentBuilder db = f.newDocumentBuilder();
    db.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
    db.setErrorHandler(new ErrorHandler() {
      @Override
      public void warning(SAXParseException e) {}

      @Override
      public void error(SAXParseException e) {}

      @Override
      public void fatalError(SAXParseException e) throws SAXParseException {
        throw e;
      }
    });
    return db;
  }

  public static Plist.Result parse(byte[] bytes) {
    Element root;
    try {
      root = builder().parse(new ByteArrayInputStream(bytes)).getDocumentElement();
    } catch (SAXParseException e) {
      return new Plist.Result(null, FORMAT, 0, "XML error at line " + e.getLineNumber() + ", column " + e.getColumnNumber() + ": " + e.getMessage());
    } catch (Exception e) {
      return new Plist.Result(null, FORMAT, 0, "cannot read the XML: " + e.getMessage());
    }
    Reader r = new Reader();
    Object value;
    if (!"plist".equals(root.getTagName())) value = r.bad("root element is <" + root.getTagName() + ">, not <plist>");
    else {
      List<Element> top = elements(root);
      value = top.isEmpty() ? r.bad("<plist> holds no value") : r.value(top.get(0), 0);
    }
    return new Plist.Result(value, FORMAT, r.values, r.problem);
  }

  private static List<Element> elements(Node parent) {
    List<Element> out = new ArrayList<>();
    for (Node c = parent.getFirstChild(); c != null; c = c.getNextSibling()) if (c instanceof Element e) out.add(e);
    return out;
  }

  private static final class Reader {
    int values;
    String problem;

    Plist.Bad bad(String message) {
      if (problem == null) problem = message;
      return new Plist.Bad(message);
    }

    Object value(Element e, int depth) {
      if (depth > Plist.MAX_DEPTH) return bad("nesting deeper than " + Plist.MAX_DEPTH + " levels");
      if (++values > Plist.MAX_VALUES) return bad(String.format("more than %,d values; the rest is not read", Plist.MAX_VALUES));
      String tag = e.getTagName();
      try {
        return switch (tag) {
          case "dict" -> {
            Map<String, Object> map = new LinkedHashMap<>();
            List<Element> kids = elements(e);
            for (int i = 0; i < kids.size() && values <= Plist.MAX_VALUES; i += 2) {
              Element k = kids.get(i);
              String key = "key".equals(k.getTagName()) ? k.getTextContent() : "(<" + k.getTagName() + "> where a <key> belongs)";
              if (!"key".equals(k.getTagName())) bad("<" + k.getTagName() + "> where a <key> belongs, inside <dict>");
              Object v = i + 1 < kids.size() ? value(kids.get(i + 1), depth + 1) : bad("key \"" + key + "\" has no value");
              if (map.containsKey(key)) key += " (duplicate #" + i / 2 + ")";
              map.put(key, v);
            }
            yield map;
          }
          case "array" -> {
            List<Object> list = new ArrayList<>();
            for (Element c : elements(e)) {
              if (values > Plist.MAX_VALUES) break;
              list.add(value(c, depth + 1));
            }
            yield list;
          }
          case "string" -> e.getTextContent();
          case "integer" -> {
            String t = e.getTextContent().trim();
            BigInteger n = t.startsWith("0x") ? new BigInteger(t.substring(2), 16) : new BigInteger(t);
            yield n.bitLength() < 64 ? (Object) n.longValue() : n;
          }
          case "real" -> real(e.getTextContent().trim());
          case "true" -> Boolean.TRUE;
          case "false" -> Boolean.FALSE;
          case "date" -> Instant.parse(e.getTextContent().trim());
          case "data" -> Base64.getMimeDecoder().decode(e.getTextContent());
          default -> bad("unknown element <" + tag + ">");
        };
      } catch (RuntimeException ex) {
        return bad("<" + tag + "> holds an invalid value: \"" + Plist.oneLine(e.getTextContent().trim()) + "\"");
      }
    }
  }

  // ---- writing ----

  private static final class Full extends RuntimeException {
    Full() {
      super(null, null, false, false);
    }
  }

  /** The value as XML plist text, cut at maxChars with a closing comment saying so. */
  public static String write(Object root, int maxChars) {
    StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
        + "<plist version=\"1.0\">\n");
    try {
      write(root, sb, 0, maxChars);
      sb.append("</plist>\n");
      if (sb.length() > maxChars) throw new Full(); // the last value alone can pass the limit
    } catch (Full e) {
      sb.setLength(maxChars);
      sb.append("\n<!-- cut at ").append(String.format("%,d", maxChars)).append(" characters -->\n");
    }
    return sb.toString();
  }

  private static void write(Object v, StringBuilder sb, int depth, int max) {
    if (sb.length() > max) throw new Full();
    String in = "\t".repeat(depth);
    if (v instanceof Map<?, ?> m) {
      sb.append(in).append("<dict>\n");
      for (Map.Entry<?, ?> e : m.entrySet()) {
        sb.append(in).append("\t<key>").append(escape(String.valueOf(e.getKey()))).append("</key>\n");
        write(e.getValue(), sb, depth + 1, max);
      }
      sb.append(in).append("</dict>\n");
    } else if (v instanceof List<?> || v instanceof Plist.PSet) {
      List<?> items = v instanceof List<?> l ? l : ((Plist.PSet) v).items();
      if (v instanceof Plist.PSet) sb.append(in).append("<!-- set: XML plists have no sets, written as an array -->\n");
      sb.append(in).append("<array>\n");
      for (Object o : items) write(o, sb, depth + 1, max);
      sb.append(in).append("</array>\n");
    } else if (v instanceof String s) {
      sb.append(in).append("<string>").append(escape(s)).append("</string>\n");
    } else if (v instanceof Long || v instanceof BigInteger) {
      sb.append(in).append("<integer>").append(v).append("</integer>\n");
    } else if (v instanceof Double d) {
      sb.append(in).append("<real>").append(d).append("</real>\n");
    } else if (v instanceof Boolean b) {
      sb.append(in).append(b ? "<true/>\n" : "<false/>\n");
    } else if (v instanceof Instant t) {
      sb.append(in).append("<date>").append(t.truncatedTo(ChronoUnit.SECONDS)).append("</date>\n");
    } else if (v instanceof byte[] b) {
      sb.append(in).append("<data>\n");
      for (String line : Base64.getMimeEncoder(68, new byte[] {'\n'}).encodeToString(b).split("\n")) sb.append(in).append(line).append('\n');
      sb.append(in).append("</data>\n");
    } else if (v instanceof Plist.Uid u) {
      sb.append(in).append("<dict><key>CF$UID</key><integer>").append(u.value()).append("</integer></dict>\n");
    } else {
      sb.append(in).append("<!-- ").append(Plist.oneLine(Plist.display(v)).replace("--", "- -")).append(" -->\n");
    }
  }

  /** \r as a character reference: an XML parser turns a raw one into \n, and the IDE's documents refuse it. */
  static String escape(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\r", "&#13;");
  }

  /** Real text, including nan, inf and infinity in any case and sign (Python's plistlib writes nan, inf and -inf). */
  static double real(String t) {
    return switch (t.toLowerCase(java.util.Locale.ROOT)) {
      case "nan" -> Double.NaN;
      case "inf", "+inf", "infinity", "+infinity" -> Double.POSITIVE_INFINITY;
      case "-inf", "-infinity" -> Double.NEGATIVE_INFINITY;
      default -> Double.parseDouble(t);
    };
  }
}
