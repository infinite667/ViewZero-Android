package io.github.infinite667.viewzero;

import android.content.*;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Consumer;

/** Films the page as an MP4 without sound. It only ever sees ViewZero, so the phone does not have to ask. */
final class Record {
    private static final int RATE = 24;
    private final Main main;
    private final Rect from;
    private final Bitmap frame;
    private final HandlerThread thread = new HandlerThread("record");
    private final Handler hand;
    private final Consumer<Uri> done;
    private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
    private MediaCodec codec;
    private Surface to;
    private MediaMuxer mux;
    private ParcelFileDescriptor out;
    private Uri uri;
    private int track = -1, frames;
    private boolean ending;
    final long began = SystemClock.elapsedRealtime();

    /** `done` gets the film, or null when it failed. */
    Record(Main main, Rect from, Consumer<Uri> done) throws IOException {
        this.main = main;
        this.from = from;
        this.done = done;
        float scale = Math.min(1f, 720f / Math.min(from.width(), from.height()));
        // Encoders want sizes that divide by 16.
        int w = Math.max(16, Math.round(from.width() * scale / 16) * 16), h = Math.max(16, Math.round(from.height() * scale / 16) * 16);
        frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        ContentValues v = new ContentValues();
        v.put(MediaStore.Video.Media.DISPLAY_NAME, "ViewZero " + new SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.ROOT).format(new Date()) + ".mp4");
        v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        v.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ViewZero");
        v.put(MediaStore.Video.Media.IS_PENDING, 1);
        uri = main.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("no file");
        try {
            out = main.getContentResolver().openFileDescriptor(uri, "rw");
            mux = new MediaMuxer(out.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(2_000_000, w * h * 5));
            f.setInteger(MediaFormat.KEY_FRAME_RATE, RATE);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            to = codec.createInputSurface();
            codec.start();
        } catch (IOException | RuntimeException e) { close(false); throw new IOException(e); }
        thread.start();
        hand = new Handler(thread.getLooper());
        hand.post(this::shoot);
    }
    private void shoot() {
        if (ending) return;
        long at = SystemClock.uptimeMillis();
        hand.postAtTime(this::shoot, at + 1000 / RATE);
        // Passwords never get into a film.
        if (main.hiding()) return;
        try {
            PixelCopy.request(main.getWindow(), from, frame, r -> {
                if (ending || r != PixelCopy.SUCCESS) return;
                try {
                    Canvas c = to.lockHardwareCanvas();
                    try { c.drawBitmap(frame, 0, 0, smooth); } finally { to.unlockCanvasAndPost(c); }
                    frames++;
                    drain(false);
                } catch (RuntimeException e) { finish(false); }
            }, hand);
        } catch (IllegalArgumentException e) { /* The window is away for a moment. */ }
    }
    private void drain(boolean last) {
        MediaCodec.BufferInfo i = new MediaCodec.BufferInfo();
        long until = SystemClock.uptimeMillis() + 3000;
        while (true) {
            int n = codec.dequeueOutputBuffer(i, last ? 20_000 : 0);
            if (n == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = mux.addTrack(codec.getOutputFormat()); mux.start(); }
            else if (n >= 0) {
                ByteBuffer b = codec.getOutputBuffer(n);
                if (track >= 0 && i.size > 0 && (i.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) mux.writeSampleData(track, b, i);
                codec.releaseOutputBuffer(n, false);
                if ((i.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
            } else if (!last || SystemClock.uptimeMillis() > until) return;
        }
    }
    void stop() { hand.post(() -> finish(true)); }
    private void finish(boolean good) {
        if (ending) return;
        ending = true;
        boolean ok = good && frames > 0;
        if (ok) try { codec.signalEndOfInputStream(); drain(true); } catch (RuntimeException e) { ok = false; }
        ok = close(ok && track >= 0);
        thread.quitSafely();
        Uri u = ok ? uri : null;
        main.hand.post(() -> done.accept(u));
    }
    private boolean close(boolean ok) {
        try { if (codec != null) { codec.stop(); } } catch (RuntimeException e) { /* It never started. */ }
        if (codec != null) codec.release();
        if (to != null) to.release();
        try { if (mux != null) { if (track >= 0) mux.stop(); mux.release(); } } catch (RuntimeException e) { ok = false; }
        try { if (out != null) out.close(); } catch (IOException e) { ok = false; }
        if (ok) { ContentValues v = new ContentValues(); v.put(MediaStore.Video.Media.IS_PENDING, 0); main.getContentResolver().update(uri, v, null, null); }
        else main.getContentResolver().delete(uri, null, null);
        return ok;
    }
}
