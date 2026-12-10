package org.goten.app;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import java.util.Arrays;

final class VoiceCodec {
    static final int RATE = 8000;
    static final int MAX_BYTES = 1501;
    static final int CURRENT_MODE = 2;
    private static final int BURST_SAMPLES = RATE * 5;
    static final boolean AVAILABLE;

    static {
        boolean loaded;
        try {
            System.loadLibrary("gotenvoice");
            loaded = true;
        } catch (UnsatisfiedLinkError unavailable) {
            loaded = false;
        }
        AVAILABLE = loaded;
    }

    private VoiceCodec() {}

    static native byte[] encode(short[] pcm, int mode);
    static native short[] decode(byte[] encoded);

    static int durationMs(byte[] audio) {
        if (audio == null || audio.length < 7 || audio.length > MAX_BYTES) return 0;
        int stride = audio[0] == CURRENT_MODE ? 8 : 6;
        if ((audio.length - 1) % stride != 0) return 0;
        int frames = (audio.length - 1) / stride;
        if (audio[0] == 0 && frames <= 159) return frames * 40;
        if (audio[0] == 1 && frames <= 250) return frames * 20;
        if (audio[0] == CURRENT_MODE && frames <= 125) return frames * 40;
        return 0;
    }

    static final class Recording {
        volatile boolean released;
        volatile boolean canceled;

        byte[] record() {
            int minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0 || canceled || released) return null;
            AudioRecord input = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(1280, minimum));
            try {
                if (input.getState() != AudioRecord.STATE_INITIALIZED) return null;
                short[] pcm = new short[BURST_SAMPLES];
                input.startRecording();
                int count = 0;
                while (count < pcm.length && !released && !canceled) {
                    int read = input.read(pcm, count, Math.min(320, pcm.length - count));
                    if (read <= 0) break;
                    count += read;
                }
                input.stop();
                if (canceled || count < RATE / 5) return null;
                return encode(Arrays.copyOf(pcm, count), CURRENT_MODE);
            } finally {
                input.release();
            }
        }
    }
}
