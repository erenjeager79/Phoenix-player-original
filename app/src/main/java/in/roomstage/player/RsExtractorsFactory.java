// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.net.Uri;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.ts.TsExtractor;
import java.util.List;
import java.util.Map;

/**
 * Media3's DefaultExtractorsFactory, unchanged for every file, except that for sources AppDataSource detected as
 * 192-byte-packet Blu-ray/AVCHD streams the TsExtractor uses {@link BdTs.PayloadReaderFactory} (0.2.3).
 * Text-track settings set by DefaultMediaSourceFactory are forwarded and applied to the replacement TsExtractor
 * exactly as DefaultExtractorsFactory applies them.
 */
public final class RsExtractorsFactory implements ExtractorsFactory {
    private final DefaultExtractorsFactory inner = new DefaultExtractorsFactory();
    private SubtitleParser.Factory subtitleParserFactory = new DefaultSubtitleParserFactory();
    private boolean textTrackTranscoding = true;

    @Override public Extractor[] createExtractors() { return wrapAll(inner.createExtractors()); }

    /**
     * 0.2.6: every extractor goes through VideoProbe (DV profile 7 relabel + HDR10+/RPU scan of the first frames).
     * 0.4.5: MKV goes through MkvTolerant (files still downloading, damaged parts, seeking without an index), with the same
     * MatroskaExtractor settings DefaultExtractorsFactory uses.
     */
    private Extractor[] wrapAll(Extractor[] e) {
        for (int i = 0; i < e.length; i++) {
            if (e[i] instanceof MatroskaExtractor) e[i] = new MkvTolerant(mkvFactory(subtitleParserFactory, textTrackTranscoding));
            e[i] = VideoProbe.wrap(e[i]);
        }
        return e;
    }

    /** 0.4.5: MatroskaExtractor exactly as DefaultExtractorsFactory makes it (+ FLAG_DISABLE_SEEK_FOR_CUES when asked). */
    public static MkvTolerant.Factory mkvFactory(SubtitleParser.Factory spf, boolean transcode) {
        return noCues -> new MatroskaExtractor(spf, (transcode ? 0 : MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA)
            | (noCues ? MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES : 0));
    }

    @Override
    public Extractor[] createExtractors(Uri uri, Map<String, List<String>> responseHeaders) {
        Extractor[] e = inner.createExtractors(uri, responseHeaders);
        if (AppDataSource.isM2ts(uri)) {
            for (int i = 0; i < e.length; i++) {
                if (e[i] instanceof TsExtractor) e[i] = createBdTsExtractor(subtitleParserFactory, textTrackTranscoding);
            }
        }
        return wrapAll(e);
    }

    /** The TsExtractor used for BD/AVCHD streams (same mode/flags as DefaultExtractorsFactory, BD payload readers). */
    public static TsExtractor createBdTsExtractor(SubtitleParser.Factory spf, boolean transcode) {
        return new TsExtractor(TsExtractor.MODE_SINGLE_PMT, transcode ? 0 : TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA, spf,
            new TimestampAdjuster(0), new BdTs.PayloadReaderFactory(), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES);
    }

    @Override
    public ExtractorsFactory setSubtitleParserFactory(SubtitleParser.Factory f) {
        subtitleParserFactory = f;
        inner.setSubtitleParserFactory(f);
        return this;
    }

    @SuppressWarnings("deprecation")
    @Override
    public ExtractorsFactory experimentalSetTextTrackTranscodingEnabled(boolean enabled) {
        textTrackTranscoding = enabled;
        inner.experimentalSetTextTrackTranscodingEnabled(enabled);
        return this;
    }

    @Override
    public ExtractorsFactory experimentalSetCodecsToParseWithinGopSampleDependencies(int codecs) {
        inner.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs);
        return this;
    }
}
