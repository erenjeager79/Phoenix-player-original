// Host-test stand-in for an Android framework class (minimal behaviour needed by Media3 extractors). Not shipped in the APK.
package android.util;
import java.util.*;
public class SparseArray<E> implements Cloneable {
  private final TreeMap<Integer,E> m=new TreeMap<>();
  public SparseArray(){} public SparseArray(int c){}
  public E get(int k){return m.get(k);} public E get(int k,E d){E v=m.get(k);return v==null?d:v;}
  public void put(int k,E v){m.put(k,v);} public void append(int k,E v){m.put(k,v);}
  public void remove(int k){m.remove(k);} public void delete(int k){m.remove(k);}
  public void removeAt(int i){m.remove(keyAt(i));}
  public int size(){return m.size();} public void clear(){m.clear();}
  public int keyAt(int i){int j=0;for(Integer k:m.keySet()){if(j++==i)return k;}throw new ArrayIndexOutOfBoundsException(i);}
  public E valueAt(int i){return m.get(keyAt(i));}
  public void setValueAt(int i,E v){m.put(keyAt(i),v);}
  public int indexOfKey(int k){int j=0;for(Integer x:m.keySet()){if(x==k)return j;j++;}return -1;}
  public boolean contains(int k){return m.containsKey(k);}
}
