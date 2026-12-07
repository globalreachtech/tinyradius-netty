package org.tinyradius.io.server.handler;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.HashedWheelTimer;
import io.netty.util.Timer;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.tinyradius.core.dictionary.DefaultDictionary;
import org.tinyradius.core.dictionary.Dictionary;
import org.tinyradius.core.packet.request.RadiusRequest;
import org.tinyradius.core.packet.response.RadiusResponse;
import org.tinyradius.io.RadiusEndpoint;
import org.tinyradius.io.server.RequestCtx;

import java.net.InetSocketAddress;
import java.util.Collections;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.tinyradius.core.packet.PacketType.ACCESS_ACCEPT;
import static org.tinyradius.core.packet.PacketType.ACCOUNTING_REQUEST;

@ExtendWith(MockitoExtension.class)
class BasicCachingHandlerTest {

    private final Dictionary dictionary = DefaultDictionary.INSTANCE;

    @AutoClose("stop")
    private final Timer timer = new HashedWheelTimer();

    @Mock
    private ChannelHandlerContext ctx;

    @Mock
    private ChannelPromise channelPromise;

    @Test
    void cacheHitAndTimeout() throws Exception {
        var basicCachingHandler = new BasicCachingHandler(timer, 500);

        var request = RadiusRequest.create(dictionary, ACCOUNTING_REQUEST, (byte) 100, null, Collections.emptyList()).encodeRequest("test");
        var requestCtx = new RequestCtx(request, new RadiusEndpoint(new InetSocketAddress(0), "foo"));
        var responseContext = requestCtx.withResponse(RadiusResponse.create(dictionary, ACCESS_ACCEPT, (byte) 100, null, Collections.emptyList()));

        // cache miss
        basicCachingHandler.channelRead(ctx, requestCtx);
        verify(ctx, times(1)).fireChannelRead(requestCtx);

        // cache miss again if no response
        basicCachingHandler.channelRead(ctx, requestCtx);
        verify(ctx, times(2)).fireChannelRead(requestCtx);

        // response
        basicCachingHandler.write(ctx, responseContext, channelPromise);
        verify(ctx).write(responseContext, channelPromise);
        verifyNoMoreInteractions(ctx);

        // cache hit
        basicCachingHandler.channelRead(ctx, requestCtx);

        // cache hit again
        basicCachingHandler.channelRead(ctx, requestCtx);

        // check 2 cache hits and no additional fireChannelRead calls
        verify(ctx, times(2)).writeAndFlush(responseContext);
        verify(ctx, times(2)).fireChannelRead(requestCtx);

        clearInvocations(ctx);

        // assert cache miss, but only after 500ms (cache timeout)
        await().atLeast(500, MILLISECONDS).untilAsserted(() -> {
            basicCachingHandler.channelRead(ctx, requestCtx);
            verify(ctx).fireChannelRead(requestCtx);
        });

        // cache miss again if no response
        basicCachingHandler.channelRead(ctx, requestCtx);
        verify(ctx, times(2)).fireChannelRead(requestCtx);
    }

    @Test
    void cacheMissOnDifferentPacketFields() throws Exception {
        var basicCachingHandler = new BasicCachingHandler(timer, 5000);

        var req1 = RadiusRequest.create(dictionary, ACCOUNTING_REQUEST, (byte) 100, null, Collections.emptyList()).encodeRequest("test");
        var reqDiffId = RadiusRequest.create(dictionary, ACCOUNTING_REQUEST, (byte) 101, null, Collections.emptyList()).encodeRequest("test");
        var reqDiffAuth = RadiusRequest.create(dictionary, ACCOUNTING_REQUEST, (byte) 100, null, Collections.emptyList()).encodeRequest("test2");

        var ep1 = new RadiusEndpoint(new InetSocketAddress(1000), "foo");
        var ep2 = new RadiusEndpoint(new InetSocketAddress(2000), "foo");

        var ctx1 = new RequestCtx(req1, ep1);
        var resp1 = ctx1.withResponse(RadiusResponse.create(dictionary, ACCESS_ACCEPT, (byte) 100, null, Collections.emptyList()));
        basicCachingHandler.write(ctx, resp1, channelPromise);
        verify(ctx).write(resp1, channelPromise);

        // diff id -> miss
        var reqDiffIdCtx = new RequestCtx(reqDiffId, ep1);
        basicCachingHandler.channelRead(ctx, reqDiffIdCtx);
        verify(ctx).fireChannelRead(reqDiffIdCtx);

        // diff auth -> miss
        var reqDiffAuthCtx = new RequestCtx(reqDiffAuth, ep1);
        basicCachingHandler.channelRead(ctx, reqDiffAuthCtx);
        verify(ctx).fireChannelRead(reqDiffAuthCtx);

        // diff remoteAddress -> miss
        var reqDiffAddrCtx = new RequestCtx(req1, ep2);
        basicCachingHandler.channelRead(ctx, reqDiffAddrCtx);
        verify(ctx).fireChannelRead(reqDiffAddrCtx);

        verify(ctx, never()).writeAndFlush(any());
    }

    @Test
    void passThroughNonRadiusMessages() throws Exception {
        var basicCachingHandler = new BasicCachingHandler(timer, 5000);
        var inboundMsg = "inboundMessage";
        var outboundMsg = "outboundMessage";

        basicCachingHandler.channelRead(ctx, inboundMsg);
        verify(ctx).fireChannelRead(inboundMsg);

        basicCachingHandler.write(ctx, outboundMsg, channelPromise);
        verify(ctx).write(outboundMsg, channelPromise);
        verifyNoMoreInteractions(ctx);
    }

    @Test
    void packetRecordEqualsHashCodeAndToString() {
        var addr1 = new InetSocketAddress(1000);
        var addr2 = new InetSocketAddress(2000);
        byte[] auth1 = new byte[]{1, 2, 3};
        byte[] auth1Copy = new byte[]{1, 2, 3};
        byte[] auth2 = new byte[]{4, 5, 6};

        var p1 = new BasicCachingHandler.Packet(1, addr1, auth1);
        var p1Same = new BasicCachingHandler.Packet(1, addr1, auth1Copy);
        var pDiffId = new BasicCachingHandler.Packet(2, addr1, auth1);
        var pDiffAuth = new BasicCachingHandler.Packet(1, addr1, auth2);
        var pDiffAddr = new BasicCachingHandler.Packet(1, addr2, auth1);

        assertEquals(1, p1.id());
        assertEquals(addr1, p1.remoteAddress());
        assertArrayEquals(auth1, p1.authenticator());
        assertEquals(p1, p1Same);
        assertEquals(p1.hashCode(), p1Same.hashCode());
        assertThat(p1)
                .isNotEqualTo("not a Packet")
                .isNotEqualTo(null);
        assertNotEquals(p1, pDiffId);
        assertNotEquals(p1, pDiffAuth);
        assertNotEquals(p1, pDiffAddr);
        assertTrue(p1.toString().contains("Packet{id=1"));
    }
}