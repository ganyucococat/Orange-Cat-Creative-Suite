package com.orangecat.pngtuber;

import android.graphics.Canvas;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.os.ParcelFileDescriptor;
import android.view.Surface;

import java.nio.ByteBuffer;

// Records internally: renders green backdrop + model straight into an H.264
// encoder surface and encodes mic audio to AAC, muxed to MP4. No screen
// capture, no system prompt, buttons never in frame. The same mic PCM drives
// mouth detection, so the mouth keeps moving while recording.
public class InternalRecorder {
    public interface FrameDrawer { void draw(Canvas canvas, int width, int height); }
    public interface LevelListener { void onLevel(double rms, short[] pcm, int count); }

    private final int width, height;
    private final FrameDrawer drawer;
    private final LevelListener levelListener;
    private MediaCodec videoCodec, audioCodec;
    private MediaMuxer muxer;
    private Surface inputSurface;
    private AudioRecord mic;
    private AudioDeviceInfo preferredDevice;
    private volatile boolean running;
    private Thread videoThread, audioThread;
    private int videoTrack = -1, audioTrack = -1;
    private boolean muxerStarted;
    private final Object muxerLock = new Object();
    private long startNs;
    private long firstVideoPts = -1, firstAudioPts = -1;
    private long lastVideoPts = -1, lastAudioPts = -1;

    public InternalRecorder(int width, int height, FrameDrawer drawer, LevelListener level) {
        // encoders want even dimensions
        this.width = width % 2 == 0 ? width : width - 1;
        this.height = height % 2 == 0 ? height : height - 1;
        this.drawer = drawer;
        this.levelListener = level;
    }

    public void setPreferredDevice(AudioDeviceInfo device) { preferredDevice = device; }

    public void start(ParcelFileDescriptor pfd) throws Exception {
        MediaFormat vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        vf.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        vf.setInteger(MediaFormat.KEY_BIT_RATE, (int) Math.min(16_000_000L, (long) width * height * 6));
        vf.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
        vf.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        videoCodec.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = videoCodec.createInputSurface();
        videoCodec.start();

        MediaFormat af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 44100, 1);
        af.setInteger(MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        af.setInteger(MediaFormat.KEY_BIT_RATE, 192_000);
        af.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
        audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        audioCodec.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        audioCodec.start();

        muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

        int bufSize = AudioRecord.getMinBufferSize(44100,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        mic = new AudioRecord(MediaRecorder.AudioSource.MIC, 44100,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(bufSize, 44100));
        try { if (preferredDevice != null) mic.setPreferredDevice(preferredDevice); }
        catch (Exception ignored) {}
        mic.startRecording();

        running = true;
        startNs = System.nanoTime();
        videoThread = new Thread(this::videoLoop, "ocp-video");
        audioThread = new Thread(this::audioLoop, "ocp-audio");
        videoThread.start();
        audioThread.start();
    }

    private long ptsUs() { return (System.nanoTime() - startNs) / 1000; }

    private void videoLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long frameIntervalNs = 1_000_000_000L / 30;
        long nextFrame = System.nanoTime();
        while (running) {
            long now = System.nanoTime();
            if (now >= nextFrame) {
                Canvas canvas = null;
                try {
                    canvas = inputSurface.lockCanvas(null);
                    if (canvas != null) drawer.draw(canvas, width, height);
                } catch (Exception ignored) {
                } finally {
                    if (canvas != null) {
                        try { inputSurface.unlockCanvasAndPost(canvas); }
                        catch (Exception ignored) {}
                    }
                }
                nextFrame += frameIntervalNs;
                if (nextFrame < now) nextFrame = now + frameIntervalNs;
            }
            drain(videoCodec, info, true, 2000);
        }
        try { videoCodec.signalEndOfInputStream(); } catch (Exception ignored) {}
        drainUntilEos(videoCodec, info, true);
    }

    private void audioLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        byte[] pcm = new byte[4096];
        while (running) {
            int n = mic.read(pcm, 0, pcm.length);
            if (n > 0) {
                double sum = 0;
                short[] samples = new short[n / 2];
                for (int i = 0; i + 1 < n; i += 2) {
                    int s = (pcm[i] & 0xff) | (pcm[i + 1] << 8);
                    samples[i / 2] = (short) s;
                    sum += (double) s * s;
                }
                if (levelListener != null)
                    levelListener.onLevel(Math.sqrt(sum / Math.max(1, n / 2)) / 32768.0,
                            samples, samples.length);
                int idx = audioCodec.dequeueInputBuffer(10000);
                if (idx >= 0) {
                    ByteBuffer buf = audioCodec.getInputBuffer(idx);
                    buf.clear();
                    buf.put(pcm, 0, Math.min(n, buf.remaining()));
                    audioCodec.queueInputBuffer(idx, 0, Math.min(n, 4096), ptsUs(), 0);
                }
            }
            drain(audioCodec, info, false, 0);
        }
        int idx = audioCodec.dequeueInputBuffer(10000);
        if (idx >= 0) audioCodec.queueInputBuffer(idx, 0, 0, ptsUs(),
                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        drainUntilEos(audioCodec, info, false);
    }


    // Surface frames carry boot-clock timestamps; audio carries ours.
    // Normalise each track to start at 0 so duration/timeline are sane.
    private void normalisePts(MediaCodec.BufferInfo info, boolean video) {
        if (video) {
            if (firstVideoPts < 0) firstVideoPts = info.presentationTimeUs;
            info.presentationTimeUs -= firstVideoPts;
            if (info.presentationTimeUs <= lastVideoPts)
                info.presentationTimeUs = lastVideoPts + 1000;
            lastVideoPts = info.presentationTimeUs;
        } else {
            if (firstAudioPts < 0) firstAudioPts = info.presentationTimeUs;
            info.presentationTimeUs -= firstAudioPts;
            if (info.presentationTimeUs <= lastAudioPts)
                info.presentationTimeUs = lastAudioPts + 1000;
            lastAudioPts = info.presentationTimeUs;
        }
        if (info.presentationTimeUs < 0) info.presentationTimeUs = 0;
    }

    private void drain(MediaCodec codec, MediaCodec.BufferInfo info, boolean video, long timeoutUs) {
        int idx;
        while ((idx = codec.dequeueOutputBuffer(info, timeoutUs)) != MediaCodec.INFO_TRY_AGAIN_LATER) {
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (muxerLock) {
                    if (video) videoTrack = muxer.addTrack(codec.getOutputFormat());
                    else audioTrack = muxer.addTrack(codec.getOutputFormat());
                    if (videoTrack >= 0 && audioTrack >= 0 && !muxerStarted) {
                        muxer.start();
                        muxerStarted = true;
                        muxerLock.notifyAll();
                    }
                }
            } else if (idx >= 0) {
                ByteBuffer buf = codec.getOutputBuffer(idx);
                if (buf != null && info.size > 0 &&
                        (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    synchronized (muxerLock) {
                        long deadline = System.currentTimeMillis() + 3000;
                        while (!muxerStarted && System.currentTimeMillis() < deadline) {
                            try { muxerLock.wait(100); } catch (InterruptedException ignored) {}
                        }
                        if (muxerStarted) {
                            normalisePts(info, video);
                            buf.position(info.offset);
                            buf.limit(info.offset + info.size);
                            muxer.writeSampleData(video ? videoTrack : audioTrack, buf, info);
                        }
                    }
                }
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(idx, false);
                if (eos) return;
            }
            timeoutUs = 0;
        }
    }

    private void drainUntilEos(MediaCodec codec, MediaCodec.BufferInfo info, boolean video) {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            int idx = codec.dequeueOutputBuffer(info, 100000);
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                synchronized (muxerLock) {
                    if (video && videoTrack < 0) videoTrack = muxer.addTrack(codec.getOutputFormat());
                    if (!video && audioTrack < 0) audioTrack = muxer.addTrack(codec.getOutputFormat());
                    if (videoTrack >= 0 && audioTrack >= 0 && !muxerStarted) {
                        muxer.start(); muxerStarted = true; muxerLock.notifyAll();
                    }
                }
            } else if (idx >= 0) {
                ByteBuffer buf = codec.getOutputBuffer(idx);
                if (buf != null && info.size > 0 &&
                        (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    synchronized (muxerLock) {
                        if (muxerStarted) {
                            normalisePts(info, video);
                            buf.position(info.offset);
                            buf.limit(info.offset + info.size);
                            muxer.writeSampleData(video ? videoTrack : audioTrack, buf, info);
                        }
                    }
                }
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                codec.releaseOutputBuffer(idx, false);
                if (eos) return;
            }
        }
    }

    public boolean stop() {
        running = false;
        try { if (videoThread != null) videoThread.join(6000); } catch (Exception ignored) {}
        try { if (audioThread != null) audioThread.join(6000); } catch (Exception ignored) {}
        boolean ok = muxerStarted;
        try { if (mic != null) { mic.stop(); mic.release(); } } catch (Exception ignored) {}
        try { if (videoCodec != null) { videoCodec.stop(); videoCodec.release(); } } catch (Exception ignored) {}
        try { if (audioCodec != null) { audioCodec.stop(); audioCodec.release(); } } catch (Exception ignored) {}
        try { if (inputSurface != null) inputSurface.release(); } catch (Exception ignored) {}
        try {
            if (muxer != null) {
                if (muxerStarted) muxer.stop();
                muxer.release();
            }
        } catch (Exception e) { ok = false; }
        return ok;
    }
}
