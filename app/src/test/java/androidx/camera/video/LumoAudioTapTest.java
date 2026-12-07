package androidx.camera.video;

import androidx.camera.video.internal.encoder.InputBuffer;
import com.google.common.util.concurrent.ListenableFuture;
import java.nio.ByteBuffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class LumoAudioTapTest {
    @Test public void observesOnlyValidPcmWithoutChangingPositionOrTimestamp() {
        FakeBuffer input = new FakeBuffer();
        input.pcm.position(2).limit(6);
        LumoAudioTap.TappedBuffer buffer = new LumoAudioTap.TappedBuffer(input, (pcm, rate, channels) -> {
            assertTrue(pcm.isReadOnly());
            assertEquals(4, pcm.remaining());
            assertEquals(48_000, rate);
            assertEquals(2, channels);
            assertEquals(2, pcm.get());
        }, 48_000, 2);
        buffer.setPresentationTimeUs(123);
        assertTrue(buffer.submit());
        assertEquals(1, input.submitted);
        assertEquals(2, input.pcm.position());
        assertEquals(6, input.pcm.limit());
        assertEquals(123, input.timestamp);
    }

    @Test public void captionsCannotBreakEncoderAndNeverReadEosOrCanceledBuffers() {
        FakeBuffer input = new FakeBuffer();
        int[] tapped = {0};
        LumoAudioTap.TappedBuffer buffer = new LumoAudioTap.TappedBuffer(input, (pcm, rate, channels) -> {
            tapped[0]++;
            throw new IllegalStateException("caption sink failed");
        }, 16_000, 1);
        assertTrue(buffer.submit());
        buffer.setEndOfStream(true);
        assertTrue(buffer.submit());
        assertTrue(buffer.cancel());
        assertEquals(1, tapped[0]);
        assertEquals(2, input.submitted);
        assertTrue(input.eos);
    }

    private static final class FakeBuffer implements InputBuffer {
        final ByteBuffer pcm = ByteBuffer.wrap(new byte[] {0, 1, 2, 3, 4, 5, 6, 7});
        int submitted;
        long timestamp;
        boolean eos;
        @Override public ByteBuffer getByteBuffer() { return pcm; }
        @Override public void setPresentationTimeUs(long time) { timestamp = time; }
        @Override public void setEndOfStream(boolean endOfStream) { eos = endOfStream; }
        @Override public boolean submit() { submitted++; return true; }
        @Override public boolean cancel() { return true; }
        @Override public ListenableFuture<Void> getTerminationFuture() { throw new AssertionError("not used"); }
    }
}
