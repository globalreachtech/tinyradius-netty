package org.tinyradius.io;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * Type-safe {@link ChannelDuplexHandler} that filters inbound and outbound messages by runtime type,
 * delegating matching messages to {@link #handleInbound(ChannelHandlerContext, Object)} and
 * {@link #handleOutbound(ChannelHandlerContext, Object, ChannelPromise)} while forwarding non-matching
 * messages along the pipeline unchanged.
 *
 * @param <I> inbound message type handled by this handler
 * @param <O> outbound message type handled by this handler
 */
public abstract class SimpleChannelDuplexHandler<I, O> extends ChannelDuplexHandler {

    private final Class<I> inboundType;
    private final Class<O> outboundType;

    /**
     * Constructs a new {@code SimpleChannelDuplexHandler} matching the given inbound and outbound message types.
     *
     * @param inboundType  the inbound message class to handle
     * @param outboundType the outbound message class to handle
     */
    protected SimpleChannelDuplexHandler(@NonNull Class<I> inboundType, @NonNull Class<O> outboundType) {
        this.inboundType = Objects.requireNonNull(inboundType, "inboundType");
        this.outboundType = Objects.requireNonNull(outboundType, "outboundType");
    }

    /**
     * Returns {@code true} if the given inbound message should be handled by
     * {@link #handleInbound(ChannelHandlerContext, Object)}.
     *
     * @param msg the inbound message
     * @return {@code true} if {@code msg} is an instance of {@code I}
     */
    protected boolean acceptInboundMessage(@Nullable Object msg) {
        return inboundType.isInstance(msg);
    }

    /**
     * Returns {@code true} if the given outbound message should be handled by
     * {@link #handleOutbound(ChannelHandlerContext, Object, ChannelPromise)}.
     *
     * @param msg the outbound message
     * @return {@code true} if {@code msg} is an instance of {@code O}
     */
    protected boolean acceptOutboundMessage(@Nullable Object msg) {
        return outboundType.isInstance(msg);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void channelRead(@NonNull ChannelHandlerContext ctx, @NonNull Object msg) throws Exception {
        if (acceptInboundMessage(msg)) {
            handleInbound(ctx, inboundType.cast(msg));
        } else {
            ctx.fireChannelRead(msg);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void write(@NonNull ChannelHandlerContext ctx, @NonNull Object msg, @NonNull ChannelPromise promise) throws Exception {
        if (acceptOutboundMessage(msg)) {
            handleOutbound(ctx, outboundType.cast(msg), promise);
        } else {
            ctx.write(msg, promise);
        }
    }

    /**
     * Handles an inbound message of type {@code I}.
     * <p>
     * Unlike {@link io.netty.channel.SimpleChannelInboundHandler}, this handler does not
     * automatically release {@code msg}; implementations that forward {@code msg} may pass it
     * directly to {@link ChannelHandlerContext#fireChannelRead(Object)}, while implementations
     * that consume a {@link io.netty.util.ReferenceCounted} message without forwarding it are
     * responsible for releasing it.
     *
     * @param ctx the {@link ChannelHandlerContext}
     * @param msg the inbound message to handle
     * @throws Exception if an error occurs while handling the message
     */
    protected abstract void handleInbound(@NonNull ChannelHandlerContext ctx, @NonNull I msg) throws Exception;

    /**
     * Handles an outbound message of type {@code O}.
     * <p>
     * Implementations do not have {@code msg} automatically released and are responsible for
     * forwarding or completing {@code promise} (for example, by passing it to
     * {@link ChannelHandlerContext#write(Object, ChannelPromise)} or failing it on error).
     *
     * @param ctx     the {@link ChannelHandlerContext}
     * @param msg     the outbound message to handle
     * @param promise the {@link ChannelPromise} to notify once the operation completes
     * @throws Exception if an error occurs while handling the message
     */
    protected abstract void handleOutbound(@NonNull ChannelHandlerContext ctx, @NonNull O msg, @NonNull ChannelPromise promise) throws Exception;
}
