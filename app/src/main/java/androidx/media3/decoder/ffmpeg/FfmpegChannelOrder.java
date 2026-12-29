// SPDX-License-Identifier: Apache-2.0
package androidx.media3.decoder.ffmpeg;

import androidx.media3.common.C;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * H1 (0.13.5) -- FFmpeg audio decoders emit PCM in the canonical order of the {@code AVChannelLayout} they
 * declare, while this app's sink derives the Android positional mask from the channel count alone: the stock
 * renderer's {@code getOutputFormat} sets {@code channelCount} only (verified in the shipped
 * {@code media3-ffmpeg-decoder-1.9.0+1} AAR's bytecode), so {@code DefaultAudioSink} builds the AudioTrack mask
 * with {@code Util.getAudioTrackChannelConfig(count)} -- 6 = 5POINT1, 7 = 6POINT1, 8 = 7POINT1_SURROUND. For any
 * layout whose FFmpeg canonical order differs from that Android order, channels land on the wrong speakers: the
 * same defect class as GOAL G's D1 (6.1 DSP order), at the decoder boundary instead of the DSP. This class holds
 * the corrections, each with its source evidence, and applies them in place on the decoded buffer.
 *
 * <p>Ground truth -- FFmpeg n6.0 (the version embedded in media3-ffmpeg-decoder-1.9.0+1; jellyfin fork's
 * build.sh pins release/6.0), {@code libavutil/channel_layout.h}:
 * <ul>
 *   <li>{@code AV_CH_LAYOUT_5POINT1} = FL FR FC LFE <b>SL SR</b> (side pair); {@code 5POINT1_BACK} = FL FR FC LFE
 *       BL BR; {@code 6POINT1} = 5POINT1 + BC (ascending bits: FL FR FC LFE <b>BC SL SR</b>);
 *       {@code 6POINT1_BACK} = FL FR FC LFE BL BR BC; {@code 7POINT1} = 5POINT1 + BL BR (FL FR FC LFE
 *       <b>SL SR BL BR</b>); {@code 7POINT1_WIDE_BACK} = FL FR FC LFE BL BR FLC FRC.</li>
 *   <li>Android ({@code javap -constants android.media.AudioFormat}, GOAL G): 5POINT1 = FL FR FC LFE <b>BL BR</b>;
 *       6POINT1 = FL FR FC LFE BL BR <b>BC</b>; 7POINT1_SURROUND = FL FR FC LFE BL BR <b>SL SR</b>. A positional
 *       AudioTrack plays buffer sample i at the i-th bit of its mask, ascending.</li>
 * </ul>
 *
 * <p>Per-decoder emission order (FFmpeg n6.0 sources, the codecs the fork enables -- flac alac pcm mp3 aac ac3
 * eac3 dca mlp truehd):
 * <ul>
 *   <li><b>dca</b> -- {@code dcadec.c ff_dca_set_channel_layout}: default {@code CHANNEL_ORDER_DEFAULT} exports in
 *       WAV order via {@code dca2wav_norm}: DCA Ls/Rs (bit 3/4) map to AV <b>side</b> bits 9/10, Cs (bit 6) to
 *       back-centre bit 8, Lsr/Rsr (bit 7/8) to back bits 4/5. So DTS-ES 6.1 emits FL FR FC LFE <b>BC SL SR</b>
 *       and DTS 7.1 (Ls Rs Lsr Rsr) emits FL FR FC LFE <b>SL SR BL BR</b>. The rare wide variant (Lw/Rw) already
 *       emits Android order -- it shares the (mime, count) pair, so the 8-channel swap is applied to it too; the
 *       common 7.1 content is correct, the rare wide case takes a same-side error (accepted, documented).</li>
 *   <li><b>ac3 / eac3</b> -- {@code ff_ac3_channel_layout_tab[7]} = {@code AV_CH_LAYOUT_5POINT0} (side); the
 *       decoder scatters coded channels by name into the declared layout, so AC-3 5.1 emits FL FR FC LFE SL SR --
 *       a same-side angle difference at the sink's BL/BR slots, with no correct target position in the 5.1 mask
 *       (no swap possible, accepted). E-AC-3 7.1 = independent 5.1 (side, source-verified) + the dependent frame's
 *       2 channels appended after it (inferred: they occupy buffer positions 6-7), so the back/side swap below
 *       applies.</li>
 *   <li><b>flac</b> -- no name-based scatter: coded channel i goes to buffer position i (identity), so the emitted
 *       order is the <i>file's</i> order, and the FLAC container order equals Android's for every count (the
 *       bundled channel-test FLAC files decode correctly through this path). No correction; the declared
 *       {@code 7POINT1} label only mislabels them inside FFmpeg, which the sink never sees.</li>
 *   <li><b>aac</b> -- {@code aacdectab.h}: config 6 (5.1) = {@code 5POINT1_BACK} (correct); config 7 (8 ch) =
 *       {@code 7POINT1_WIDE_BACK}: buffer positions 4/5 already match Android's BL/BR, positions 6/7 carry front
 *       wides where the mask says SL/SR -- a same-side error with no correct target (no swap, accepted).</li>
 *   <li><b>alac</b> -- {@code alac_data.c}: 6 ch = 5POINT1_BACK, 7 ch = 6POINT1_BACK (both correct); 8 ch =
 *       7POINT1_WIDE_BACK, same accepted wide case as AAC.</li>
 *   <li><b>truehd/mlp</b> -- {@code mlp.c}: up to 6 ch = 5POINT1_BACK (correct); 8 ch is wide-back, same accepted
 *       case.</li>
 *   <li><b>mp3, pcm_*</b> -- mono/stereo or container-ordered; nothing to do.</li>
 * </ul>
 *
 * <p>The permutation answers "Android slot i takes the FFmpeg sample that stood at position {@code perm[i]}".
 * Pure, allocation-free per block, and host-tested (V273Tests). Nothing here knows about the DSP: the correction
 * is a decoder-boundary truth, applied identically in RoomStage and Direct modes.
 */
public final class FfmpegChannelOrder {

    private FfmpegChannelOrder() {}

    /** Returns null when no correction exists; see the class javadoc for the per-codec evidence. */
    public static int[] reorder(String mime, int channels) {
        if (mime == null || channels < 5) return null;               // mono..quad: orders coincide everywhere
        boolean dts = "audio/dts".equals(mime);
        boolean eac3 = "audio/eac3".equals(mime);
        if (dts && channels == 7) return new int[]{0, 1, 2, 3, 5, 6, 4};       // FF FL FR FC LFE BC SL SR -> Android FL FR FC LFE BL BR BC
        if ((dts || eac3) && channels == 8) return new int[]{0, 1, 2, 3, 6, 7, 4, 5}; // FF FL FR FC LFE SL SR BL BR -> Android FL FR FC LFE BL BR SL SR
        // Everything else: correct (aac/alac/truehd up to 6 ch, flac all counts, pcm, mp3), or a same-side
        // difference no permutation can fix (5.1 side layouts; 8 ch wide-back) -- see the class javadoc.
        return null;
    }

    /**
     * 0.13.7 (GOAL I, H1b): the same permutation over an interleaved 16-bit sample array — the export path
     * ({@code AudioConvert}) decodes FfmpegExpose buffers into {@code short[]} before writing WAV/FLAC, so the
     * playback correction must be applied there too, or an exported E-AC-3 7.1 / DTS 6.1 file has its side and
     * back channels swapped relative to the standard container order. A null permutation is a no-op.
     */
    public static void applyShorts(short[] data, int channels, int[] perm) {
        if (data == null || perm == null || channels < 2 || data.length < channels) return;
        short[] frame = new short[channels];
        for (int base = 0; base + channels <= data.length; base += channels) {
            for (int c = 0; c < channels; c++) frame[c] = data[base + perm[c]];
            System.arraycopy(frame, 0, data, base, channels);
        }
    }

    /**
     * Permutes interleaved PCM in place across {@code [data.position(), data.limit())}: Android slot i receives
     * the sample that stood at FFmpeg position {@code perm[i]}. {@code pcmEncoding} is
     * {@link C#ENCODING_PCM_FLOAT} or {@link C#ENCODING_PCM_16BIT}; {@code scratch} must be at least
     * {@code channels} long and belongs to the caller (one decoder, one thread).
     */
    public static void apply(ByteBuffer data, int channels, int pcmEncoding, int[] perm, float[] scratch) {
        int bytesPerSample = pcmEncoding == C.ENCODING_PCM_FLOAT ? 4 : 2;
        int frameBytes = channels * bytesPerSample;
        int pos = data.position(), lim = data.limit();
        int frames = (lim - pos) / frameBytes;
        if (frames <= 0 || perm == null || scratch.length < channels) return;
        data.order(ByteOrder.nativeOrder());
        for (int f = 0; f < frames; f++) {
            int base = pos + f * frameBytes;
            for (int c = 0; c < channels; c++) scratch[c] = bytesPerSample == 4
                ? data.getFloat(base + 4 * perm[c])
                : data.getShort(base + 2 * perm[c]);
            for (int c = 0; c < channels; c++) {
                if (bytesPerSample == 4) data.putFloat(base + 4 * c, scratch[c]);
                else data.putShort(base + 2 * c, (short) scratch[c]);
            }
        }
    }
}
