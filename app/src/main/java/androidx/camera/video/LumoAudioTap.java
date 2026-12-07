package androidx.camera.video;

import android.annotation.SuppressLint;
import androidx.camera.core.impl.Observable.Observer;
import androidx.camera.core.impl.utils.futures.Futures;
import androidx.camera.video.internal.BufferProvider.State;
import androidx.camera.video.internal.encoder.AudioEncoderConfig;
import androidx.camera.video.internal.encoder.Encoder;
import androidx.camera.video.internal.encoder.EncoderImpl;
import androidx.camera.video.internal.encoder.InputBuffer;
import com.google.common.util.concurrent.ListenableFuture;
import java.nio.ByteBuffer;
import java.util.concurrent.Executor;

/** CameraX 1.3.4 bridge: observe PCM after AudioSource's mute/silence handling, before AAC.
 * Keep the original encoder, recording, timestamps and muxer. CameraX has no public PCM callback.
 * Its audio-encoder factory is package-private; keep all pinned API use in this one adapter.
 */
@SuppressLint("RestrictedApi")
public final class LumoAudioTap {
    public interface Sink {
        /** The view is valid only during this call. Return promptly without blocking the encoder. */
        void accept(ByteBuffer pcm, int rate, int channels);
    }

    public static Recorder.Builder install(Recorder.Builder builder, Sink sink) {
        return builder.setAudioEncoderFactory((executor, config) -> {
            AudioEncoderConfig audio = (AudioEncoderConfig) config;
            return new EncoderImpl(executor, config) {
                @Override public EncoderInput getInput() {
                    EncoderInput input = super.getInput();
                    if (!(input instanceof Encoder.ByteBufferInput)) return input;
                    Encoder.ByteBufferInput delegate = (Encoder.ByteBufferInput) input;
                    return new Encoder.ByteBufferInput() {
                        @Override public ListenableFuture<InputBuffer> acquireBuffer() {
                            return Futures.transform(delegate.acquireBuffer(), buffer ->
                                new TappedBuffer(buffer, sink, audio.getSampleRate(), audio.getChannelCount()), Runnable::run);
                        }
                        @Override public ListenableFuture<State> fetchData() { return delegate.fetchData(); }
                        @Override public void addObserver(Executor executor, Observer<? super State> observer) {
                            delegate.addObserver(executor, observer);
                        }
                        @Override public void removeObserver(Observer<? super State> observer) {
                            delegate.removeObserver(observer);
                        }
                    };
                }
            };
        });
    }

    static final class TappedBuffer implements InputBuffer {
        private final InputBuffer buffer;
        private final Sink sink;
        private final int rate;
        private final int channels;
        private boolean eos;

        TappedBuffer(InputBuffer buffer, Sink sink, int rate, int channels) {
            this.buffer = buffer;
            this.sink = sink;
            this.rate = rate;
            this.channels = channels;
        }
        @Override public ByteBuffer getByteBuffer() { return buffer.getByteBuffer(); }
        @Override public void setPresentationTimeUs(long time) { buffer.setPresentationTimeUs(time); }
        @Override public void setEndOfStream(boolean end) { eos = end; buffer.setEndOfStream(end); }
        @Override public boolean submit() {
            if (!eos) {
                try {
                    ByteBuffer pcm = buffer.getByteBuffer().asReadOnlyBuffer();
                    if (pcm.hasRemaining()) sink.accept(pcm, rate, channels);
                } catch (RuntimeException ignored) { /* Captions must never interrupt audio recording. */ }
            }
            return buffer.submit();
        }
        @Override public boolean cancel() { return buffer.cancel(); }
        @Override public ListenableFuture<Void> getTerminationFuture() { return buffer.getTerminationFuture(); }
    }

    private LumoAudioTap() {}
}
