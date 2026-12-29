package in.roomstage.player.subs;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.datasource.DataSource;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.source.SingleSampleMediaSource;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.extractor.text.SubtitleParser;

import java.util.ArrayList;
import java.util.List;

/**
 * 0.2.8: with "Full ASS styling", side-loaded .ass/.ssa files (external subtitle file, subtitles passed by the calling app)
 * are taken off the MediaItem and merged back as SingleSampleMediaSource: the whole file arrives as one text/x-ssa sample
 * for AssRenderer. (Media3 itself would turn a format its parser factory declines into "text/x-unknown" and drop it.) This is
 * the same merge DefaultMediaSourceFactory does for side-loaded subtitles; ids and labels come from the configuration, so
 * the track list and "select the external subtitle" work as before. Everything else goes to the inner factory unchanged.
 */
public final class AssSourceFactory implements MediaSource.Factory {
    private final MediaSource.Factory inner;
    private final DataSource.Factory dataSourceFactory;
    private final boolean full;
    private LoadErrorHandlingPolicy loadPolicy;

    public AssSourceFactory(MediaSource.Factory inner, DataSource.Factory dataSourceFactory, boolean full) {
        this.inner = inner;
        this.dataSourceFactory = dataSourceFactory;
        this.full = full;
    }

    @Override
    public MediaSource.Factory setDrmSessionManagerProvider(DrmSessionManagerProvider p) { inner.setDrmSessionManagerProvider(p); return this; }

    @Override
    public MediaSource.Factory setLoadErrorHandlingPolicy(LoadErrorHandlingPolicy p) { inner.setLoadErrorHandlingPolicy(p); loadPolicy = p; return this; }

    @Override
    public MediaSource.Factory setSubtitleParserFactory(SubtitleParser.Factory f) { inner.setSubtitleParserFactory(f); return this; }

    @Override
    public MediaSource.Factory experimentalParseSubtitlesDuringExtraction(boolean b) { inner.experimentalParseSubtitlesDuringExtraction(b); return this; }

    @Override
    public int[] getSupportedTypes() { return inner.getSupportedTypes(); }

    /** Side-loaded subtitle configurations that go to libass in this mode. */
    public static boolean isAss(MediaItem.SubtitleConfiguration s) { return s != null && MimeTypes.TEXT_SSA.equals(s.mimeType); }

    @Override
    public MediaSource createMediaSource(MediaItem item) {
        if (!full || item.localConfiguration == null || item.localConfiguration.subtitleConfigurations.isEmpty()) return inner.createMediaSource(item);
        List<MediaItem.SubtitleConfiguration> keep = new ArrayList<>(), ass = new ArrayList<>();
        for (MediaItem.SubtitleConfiguration s : item.localConfiguration.subtitleConfigurations) (isAss(s) ? ass : keep).add(s);
        if (ass.isEmpty()) return inner.createMediaSource(item);
        MediaSource[] sources = new MediaSource[1 + ass.size()];
        sources[0] = inner.createMediaSource(item.buildUpon().setSubtitleConfigurations(keep).build());
        for (int i = 0; i < ass.size(); i++) {
            SingleSampleMediaSource.Factory f = new SingleSampleMediaSource.Factory(dataSourceFactory).setTreatLoadErrorsAsEndOfStream(true);
            if (loadPolicy != null) f.setLoadErrorHandlingPolicy(loadPolicy);
            sources[i + 1] = f.createMediaSource(ass.get(i), C.TIME_UNSET);
        }
        return new MergingMediaSource(sources);
    }
}
