// Host-test stand-in for an Android framework class (minimal behaviour needed by Media3 / AppDataSource). Not shipped in the APK.
package android.net;
public class Uri implements Comparable<Uri> {
  public static final Uri EMPTY = new Uri("");
  private final String s;
  private Uri(String s) { this.s = s; }
  public static Uri parse(String s) { return new Uri(s); }
  public static Uri fromFile(java.io.File f) { return new Uri("file://" + f.getAbsolutePath()); }
  public static String decode(String s) { return s == null ? null : java.net.URLDecoder.decode(s.replace("+", "%2B")); }
  public String getScheme() { int i = s.indexOf(':'); return i <= 0 ? null : s.substring(0, i); }
  public String getPath() { int i = s.indexOf("://"); String p = i < 0 ? s : s.substring(i + 3); int j = p.indexOf('/'); return j < 0 ? "" : p.substring(j); }
  public String getLastPathSegment() { String p = getPath(); int i = p.lastIndexOf('/'); return i < 0 ? p : p.substring(i + 1); }
  public String getQueryParameter(String k) { return null; }
  public boolean isHierarchical() { return true; }
  @Override public String toString() { return s; }
  @Override public boolean equals(Object o) { return o instanceof Uri && ((Uri) o).s.equals(s); }
  @Override public int hashCode() { return s.hashCode(); }
  public int compareTo(Uri o) { return s.compareTo(o.s); }
}
