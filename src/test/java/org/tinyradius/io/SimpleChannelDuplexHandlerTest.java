package org.tinyradius.io;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import org.jspecify.annotations.NonNull;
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
}
