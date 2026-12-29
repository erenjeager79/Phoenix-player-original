// Host-test stand-in for an Android framework class (minimal behaviour needed by Media3 extractors). Not shipped in the APK.
package android.util;
import java.util.*;
public class SparseIntArray {
  private final TreeMap<Integer,Integer> m=new TreeMap<>();
  public SparseIntArray(){} public SparseIntArray(int c){}
  public int get(int k){return get(k,0);} public int get(int k,int d){Integer v=m.get(k);return v==null?d:v;}
  public void put(int k,int v){m.put(k,v);} public void append(int k,int v){m.put(k,v);} public void delete(int k){m.remove(k);}
  public int size(){return m.size();} public void clear(){m.clear();}
  public int keyAt(int i){int j=0;for(Integer k:m.keySet()){if(j++==i)return k;}throw new ArrayIndexOutOfBoundsException(i);}
  public int valueAt(int i){return m.get(keyAt(i));}
  public int indexOfKey(int k){int j=0;for(Integer x:m.keySet()){if(x==k)return j;j++;}return -1;}
}
