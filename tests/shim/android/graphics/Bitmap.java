// SPDX-License-Identifier: Apache-2.0
package android.graphics;

import java.io.OutputStream;

/**
 * Host-test shim: a real, in-memory bitmap so {@code ClipMatte} can be EXECUTED on the JVM instead of only read.
 * {@code compress()} writes a marker file rather than a PNG — the tests assert on pixels and frame counts.
 */
public final class Bitmap {
    public enum Config { ARGB_8888 }
    public enum CompressFormat { PNG }

    private final int width, height;
    private final int[] pixels;
    private boolean recycled;

    private Bitmap(int w, int h) {
        width = w;
        height = h;
        pixels = new int[w * h];
    }

    public static Bitmap createBitmap(int w, int h, Config c) { return new Bitmap(w, h); }

    public int getWidth() { return width; }
    public int getHeight() { return height; }

    public void setPixels(int[] px, int offset, int stride, int x, int y, int w, int h) {
        for (int row = 0; row < h; row++) {
            for (int col = 0; col < w; col++) {
                int di = (y + row) * width + (x + col);
                int si = offset + (row * stride) + col;
                if (di >= 0 && di < pixels.length && si >= 0 && si < px.length) pixels[di] = px[si];
            }
        }
    }

    public void getPixels(int[] px, int offset, int stride, int x, int y, int w, int h) {
        for (int row = 0; row < h; row++) {
            for (int col = 0; col < w; col++) {
                int si = (y + row) * width + (x + col);
                int di = offset + (row * stride) + col;
                if (si >= 0 && si < pixels.length && di >= 0 && di < px.length) px[di] = pixels[si];
            }
        }
    }

    public void recycle() { recycled = true; }
    public boolean isRecycled() { return recycled; }

    public boolean compress(CompressFormat format, int quality, OutputStream out) {
        try {
            out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G'});   // marker, not a real PNG
            out.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
