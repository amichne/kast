package org.traccar.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

// Hidden probes for the natural-task harness. Expected values come from the task statement:
// reports within the 32 KiB large-frame budget survive split reads, larger input is rejected,
// and adjacent reports stay separate frames.
public class Gl200FrameDecoderProbeTest {

    private static final int LARGE_FRAME_BUDGET = 32 * 1024;

    private static String report(int size) {
        StringBuilder text = new StringBuilder("+BUFF:GTFRI,C30303,860000000000000,gl320m");
        while (text.length() < size) {
            text.append(",1");
        }
        text.setLength(size);
        return text.toString();
    }

    private static ByteBuf ascii(String text) {
        return Unpooled.copiedBuffer(text, StandardCharsets.US_ASCII);
    }

    private static String next(EmbeddedChannel channel) {
        ByteBuf frame = channel.readInbound();
        if (frame == null) {
            return null;
        }
        try {
            return frame.toString(StandardCharsets.US_ASCII);
        } finally {
            frame.release();
        }
    }

    @Test
    public void reportSplitAcrossThreeReadsIsOneFrame() {
        String body = report(5000);
        EmbeddedChannel channel = new EmbeddedChannel(new Gl200FrameDecoder());
        channel.writeInbound(ascii(body.substring(0, 1000)));
        assertNull(next(channel));
        channel.writeInbound(ascii(body.substring(1000, 3000)));
        assertNull(next(channel));
        channel.writeInbound(ascii(body.substring(3000) + "$"));
        assertEquals(body, next(channel));
        assertNull(next(channel));
    }

    @Test
    public void inputBeyondTheLargeFrameBudgetIsRejected() {
        EmbeddedChannel channel = new EmbeddedChannel(new Gl200FrameDecoder());
        assertThrows(TooLongFrameException.class,
                () -> channel.writeInbound(ascii(report(LARGE_FRAME_BUDGET + 1))));
    }

    @Test
    public void twoReportsInOneReadStayTwoFrames() {
        String first = report(300);
        String second = report(400);
        EmbeddedChannel channel = new EmbeddedChannel(new Gl200FrameDecoder());
        channel.writeInbound(ascii(first + "$" + second + "$"));
        assertEquals(first, next(channel));
        assertEquals(second, next(channel));
        assertNull(next(channel));
    }

}
