package android.media;

/** Host-test stand-in (tests only): Media3's CryptoInfo constructor creates a MediaCodec.CryptoInfo; android.jar's throws "Stub!". */
public final class MediaCodec {
    private MediaCodec() { }

    public static final class CryptoInfo {
        public int mode;
        public int numSubSamples;
        public int[] numBytesOfClearData, numBytesOfEncryptedData;
        public byte[] key, iv;
        public CryptoInfo() { }
        public void set(int newNumSubSamples, int[] newNumBytesOfClearData, int[] newNumBytesOfEncryptedData, byte[] newKey, byte[] newIv, int newMode) {
            numSubSamples = newNumSubSamples; numBytesOfClearData = newNumBytesOfClearData; numBytesOfEncryptedData = newNumBytesOfEncryptedData;
            key = newKey; iv = newIv; mode = newMode;
        }
        public void setPattern(Pattern p) { }
        public static final class Pattern { public Pattern(int encrypt, int skip) { } }
    }
}
