// Host-test stand-in for an Android framework class (minimal behaviour needed by Media3 extractors). Not shipped in the APK.
package android.util;
import java.util.*;
public class SparseBooleanArray {
  private final TreeMap<Integer,Boolean> m=new TreeMap<>();
  public SparseBooleanArray(){} public SparseBooleanArray(int c){}
  public boolean get(int k){return get(k,false);} public boolean get(int k,boolean d){Boolean v=m.get(k);return v==null?d:v;}
  public void put(int k,boolean v){m.put(k,v);} public void append(int k,boolean v){m.put(k,v);} public void delete(int k){m.remove(k);}
  public int size(){return m.size();} public void clear(){m.clear();}
  public int keyAt(int i){int j=0;for(Integer k:m.keySet()){if(j++==i)return k;}throw new ArrayIndexOutOfBoundsException(i);}
  public boolean valueAt(int i){return m.get(keyAt(i));}
  public int indexOfKey(int k){int j=0;for(Integer x:m.keySet()){if(x==k)return j;j++;}return -1;}
}
