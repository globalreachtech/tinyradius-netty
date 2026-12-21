package org.tinyradius.io;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SimpleChannelDuplexHandlerTest {

    @Mock
    private ChannelHandlerContext ctx;

    @Mock
    private ChannelPromise channelPromise;

    @Test
    void dispatchesMatchingAndForwardsNonMatchingMessages() throws Exception {
        var handledInbound = new ArrayList<String>();
        var handledOutbound = new ArrayList<Integer>();

        var handler = new SimpleChannelDuplexHandler<>(String.class, Integer.class) {
            @Override
            protected void handleInbound(@NonNull ChannelHandlerContext ctx, @NonNull String msg) {
                handledInbound.add(msg);
            }

            @Override
            protected void handleOutbound(@NonNull ChannelHandlerContext ctx, @NonNull Integer msg, @NonNull ChannelPromise promise) {
                handledOutbound.add(msg);
                ctx.write(msg, promise);
            }
        };

        assertTrue(handler.acceptInboundMessage("hello"));
        assertFalse(handler.acceptInboundMessage(123));
        assertFalse(handler.acceptInboundMessage(null));

        assertTrue(handler.acceptOutboundMessage(42));
        assertFalse(handler.acceptOutboundMessage("notAnInt"));
        assertFalse(handler.acceptOutboundMessage(null));

        // matching inbound -> handleInbound
        handler.channelRead(ctx, "hello");
        assertEquals(List.of("hello"), handledInbound);
        verify(ctx, never()).fireChannelRead(any());

        // non-matching inbound -> forwarded
        int otherInbound = 99;
        handler.channelRead(ctx, otherInbound);
        assertEquals(List.of("hello"), handledInbound);
        verify(ctx).fireChannelRead(otherInbound);

        // matching outbound -> handleOutbound
        handler.write(ctx, 42, channelPromise);
        assertEquals(List.of(42), handledOutbound);
        verify(ctx).write(42, channelPromise);

        // non-matching outbound -> forwarded
        var otherOutbound = "passThrough";
        handler.write(ctx, otherOutbound, channelPromise);
        assertEquals(List.of(42), handledOutbound);
        verify(ctx).write(otherOutbound, channelPromise);

        verifyNoMoreInteractions(ctx);
    }

    @Test
    void overriddenAcceptMethodsFilterMatchingTypes() throws Exception {
        var handledInbound = new ArrayList<String>();
        var handledOutbound = new ArrayList<Integer>();

        var handler = new SimpleChannelDuplexHandler<>(String.class, Integer.class) {
            @Override
            protected boolean acceptInboundMessage(@Nullable Object msg) {
                return super.acceptInboundMessage(msg) && !((String) msg).isEmpty();
            }

            @Override
            protected boolean acceptOutboundMessage(@Nullable Object msg) {
                return super.acceptOutboundMessage(msg) && ((Integer) msg) > 0;
            }

            @Override
            protected void handleInbound(@NonNull ChannelHandlerContext ctx, @NonNull String msg) {
                handledInbound.add(msg);
            }

            @Override
            protected void handleOutbound(@NonNull ChannelHandlerContext ctx, @NonNull Integer msg, @NonNull ChannelPromise promise) {
                handledOutbound.add(msg);
                ctx.write(msg, promise);
            }
        };

        // accepted vs rejected inbound of type I
        handler.channelRead(ctx, "ok");
        handler.channelRead(ctx, "");
        assertEquals(List.of("ok"), handledInbound);
        verify(ctx).fireChannelRead("");

        // accepted vs rejected outbound of type O
        handler.write(ctx, 1, channelPromise);
        handler.write(ctx, 0, channelPromise);
        assertEquals(List.of(1), handledOutbound);
        verify(ctx).write(1, channelPromise);
        verify(ctx).write(0, channelPromise);

        verifyNoMoreInteractions(ctx);
    }

    @Test
    void constructorRejectsNullTypes() {
        assertThrows(NullPointerException.class, () -> new SimpleChannelDuplexHandler<String, Integer>(null, Integer.class) {
            @Override
            protected void handleInbound(@NonNull ChannelHandlerContext ctx, @NonNull String msg) {
                // no-op
            }

            @Override
            protected void handleOutbound(@NonNull ChannelHandlerContext ctx, @NonNull Integer msg, @NonNull ChannelPromise promise) {
                // no-op
            }
        });

        assertThrows(NullPointerException.class, () -> new SimpleChannelDuplexHandler<String, Integer>(String.class, null) {
            @Override
            protected void handleInbound(@NonNull ChannelHandlerContext ctx, @NonNull String msg) {
                // no-op
            }

            @Override
            protected void handleOutbound(@NonNull ChannelHandlerContext ctx, @NonNull Integer msg, @NonNull ChannelPromise promise) {
                // no-op
            }
        });
    }

    @Test
    void worksInEmbeddedChannelPipeline() {
        var handledInbound = new ArrayList<String>();
        var handledOutbound = new ArrayList<Integer>();

        var handler = new SimpleChannelDuplexHandler<>(String.class, Integer.class) {
            @Override
            protected void handleInbound(@NonNull ChannelHandlerContext ctx, @NonNull String msg) {
                handledInbound.add(msg);
                ctx.fireChannelRead("handled:" + msg);
            }

            @Override
            protected void handleOutbound(@NonNull ChannelHandlerContext ctx, @NonNull Integer msg, @NonNull ChannelPromise promise) {
                handledOutbound.add(msg);
                ctx.write(msg * 2, promise);
            }
        };

        var channel = new EmbeddedChannel(handler);
        try {
            // matching inbound -> handled & transformed
            assertTrue(channel.writeInbound("hello"));
            assertEquals("handled:hello", channel.readInbound());
            assertEquals(List.of("hello"), handledInbound);

            // non-matching inbound -> forwarded unchanged
            assertTrue(channel.writeInbound(99));
            assertEquals(99, channel.<Integer>readInbound());
            assertEquals(List.of("hello"), handledInbound);

            // matching outbound -> handled & transformed
            assertTrue(channel.writeOutbound(21));
            assertEquals(42, channel.<Integer>readOutbound());
            assertEquals(List.of(21), handledOutbound);

            // non-matching outbound -> forwarded unchanged
            assertTrue(channel.writeOutbound("passThrough"));
            assertEquals("passThrough", channel.readOutbound());
            assertEquals(List.of(21), handledOutbound);
        } finally {
            assertFalse(channel.finish());
        }
    }
}
