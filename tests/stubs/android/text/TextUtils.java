// Host-test stand-in for an Android framework class (minimal behaviour needed by Media3 extractors). Not shipped in the APK.
package android.text;
public class TextUtils { public static boolean isEmpty(CharSequence s){return s==null||s.length()==0;}
  public static boolean equals(CharSequence a,CharSequence b){return a==b||(a!=null&&b!=null&&a.toString().equals(b.toString()));}
  public static String join(CharSequence d,Iterable<?> t){StringBuilder sb=new StringBuilder();boolean f=true;for(Object o:t){if(!f)sb.append(d);sb.append(o);f=false;}return sb.toString();}
  // 0.2.8: Media3's SsaParser (Simple text mode of ASS); Android's split: regex, trailing empty strings kept
  public static String[] split(String text,String expression){if(text.length()==0)return new String[0];return text.split(expression,-1);}
  // 0.4.6: compile-only (UI classes referenced by V46 host tests)
  public enum TruncateAt { START, MIDDLE, END, MARQUEE, END_SMALL } }
