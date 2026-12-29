package in.roomstage.player.subs;

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;

/**
 * 0.2.8: Media3's subtitle parser factory, except that with "Full ASS styling" it declines ASS/SSA. Media3 then keeps those
 * tracks as raw text/x-ssa samples (muxed: Matroska blocks; side-loaded: the whole file in one sample) for AssRenderer.
 * With "Simple text" it is exactly the default factory (0.2.7 behaviour).
 */
public final class AssParserFactory implements SubtitleParser.Factory {
    private final SubtitleParser.Factory inner = new DefaultSubtitleParserFactory();
    private final boolean full;

    /** @param full Ass.active() when the player is built (the choice is fixed for that player) */
    public AssParserFactory(boolean full) { this.full = full; }

    @Override
    public boolean supportsFormat(Format format) {
        if (full && MimeTypes.TEXT_SSA.equals(format.sampleMimeType)) return false;
        return inner.supportsFormat(format);
    }

    @Override
    public int getCueReplacementBehavior(Format format) { return inner.getCueReplacementBehavior(format); }

    @Override
    public SubtitleParser create(Format format) { return inner.create(format); }
}
