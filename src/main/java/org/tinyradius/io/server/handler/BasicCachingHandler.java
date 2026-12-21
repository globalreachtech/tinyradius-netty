package org.tinyradius.io.server.handler;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.Timer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.tinyradius.io.SimpleChannelDuplexHandler;
import org.tinyradius.io.server.RequestCtx;
import org.tinyradius.io.server.ResponseCtx;

import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import static java.util.concurrent.TimeUnit.MILLISECONDS;

/**
 * Simple {@link SimpleChannelDuplexHandler} caching handler backed by {@link ConcurrentHashMap},
 * invalidating cached responses using a {@link Timer}.
 */
public class BasicCachingHandler extends SimpleChannelDuplexHandler<RequestCtx, ResponseCtx> {

    private static final Logger log = LogManager.getLogger(BasicCachingHandler.class);
    private final Timer timer;
    private final int ttlMs;

    private final Map<Packet, ResponseCtx> requests = new ConcurrentHashMap<>();

    /**
     * Constructs a {@code BasicCachingHandler} with the specified {@link Timer} and TTL.
     *
     * @param timer the timer used for cache eviction
     * @param ttlMs the time to live for cached items in milliseconds
     */
    public BasicCachingHandler(@NonNull Timer timer, int ttlMs) {
        super(RequestCtx.class, ResponseCtx.class);
        this.timer = timer;
        this.ttlMs = ttlMs;
    }

    /**
     * Called when an inbound request is not found in the cache.
     *
     * @param ctx        ChannelHandlerContext
     * @param requestCtx inbound request context
     */
    protected void onMiss(@NonNull ChannelHandlerContext ctx, @NonNull RequestCtx requestCtx) {
        ctx.fireChannelRead(requestCtx);
    }

    /**
     * Called when an inbound request is found in the cache.
     *
     * @param ctx         ChannelHandlerContext
     * @param requestCtx  inbound request context
     * @param responseCtx cached outbound response context
     */
    protected void onHit(@NonNull ChannelHandlerContext ctx, @NonNull RequestCtx requestCtx, @NonNull ResponseCtx responseCtx) {
        ctx.writeAndFlush(responseCtx);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void handleInbound(@NonNull ChannelHandlerContext ctx, @NonNull RequestCtx requestCtx) {
        var packet = Packet.from(requestCtx);
        var responseContext = requests.get(packet);

        if (responseContext != null) {
            log.debug("Cache hit, resending response, id: {}, remote address: {}", packet.id, packet.remoteAddress);
            onHit(ctx, requestCtx, responseContext);
        } else {
            log.debug("Cache miss, handling request, id: {}, remote address: {}", packet.id, packet.remoteAddress);
            onMiss(ctx, requestCtx);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void handleOutbound(@NonNull ChannelHandlerContext ctx, @NonNull ResponseCtx msg, @NonNull ChannelPromise promise) {
        var packet = Packet.from(msg);
        requests.put(packet, msg);
        timer.newTimeout(t -> requests.remove(packet), ttlMs, MILLISECONDS);
        ctx.write(msg, promise);
    }

    /**
     * Represents a RADIUS packet for caching purposes.
     *
     * @param id            RADIUS packet identifier
     * @param remoteAddress remote address from which the packet was received
     * @param authenticator packet authenticator to differentiate between retransmissions and new requests
     */
    record Packet(int id, @Nullable InetSocketAddress remoteAddress, byte @Nullable [] authenticator) {

        /**
         * Creates a Packet record from a RequestCtx.
         *
         * @param ctx the request context
         * @return a new Packet record
         */
        private static @NonNull Packet from(@NonNull RequestCtx ctx) {
            return new Packet(ctx.getRequest().getId(), ctx.getEndpoint().address(), ctx.getRequest().getAuthenticator());
        }

        /**
         * {@inheritDoc}
         */
        @Override
        public boolean equals(@Nullable Object o) {
            if (!(o instanceof Packet packet)) return false;
            return id == packet.id
                    && Objects.deepEquals(authenticator, packet.authenticator)
                    && Objects.equals(remoteAddress, packet.remoteAddress);
        }

        /**
         * {@inheritDoc}
         */
        @Override
        public int hashCode() {
            return Objects.hash(id, remoteAddress, Arrays.hashCode(authenticator));
        }

        /**
         * {@inheritDoc}
         */
        @NonNull
        @Override
        public String toString() {
            return "Packet{" +
                    "id=" + id +
                    ", remoteAddress=" + remoteAddress +
                    ", authenticator=" + Arrays.toString(authenticator) +
                    '}';
        }
    }
}
