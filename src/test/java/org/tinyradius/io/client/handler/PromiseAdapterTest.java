package org.tinyradius.io.client.handler;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.ImmediateEventExecutor;
import io.netty.util.concurrent.Promise;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.tinyradius.core.RadiusPacketException;
import org.tinyradius.core.dictionary.DefaultDictionary;
import org.tinyradius.core.dictionary.Dictionary;
import org.tinyradius.core.packet.request.*;
import org.tinyradius.core.packet.response.AccessResponse;
import org.tinyradius.core.packet.response.RadiusResponse;
import org.tinyradius.io.RadiusEndpoint;
import org.tinyradius.io.client.PendingRequestCtx;

import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.tinyradius.core.attribute.AttributeTypes.PROXY_STATE;
import static org.tinyradius.core.packet.PacketType.*;

@SuppressWarnings("OptionalGetWithoutIsPresent")
@ExtendWith(MockitoExtension.class)
class PromiseAdapterTest {

    private final Dictionary dictionary = DefaultDictionary.INSTANCE;
    private final SecureRandom random = new SecureRandom();
    private final EventExecutor eventExecutor = ImmediateEventExecutor.INSTANCE;
    private final Promise<RadiusResponse> promise = eventExecutor.newPromise();

    private final InetSocketAddress address = new InetSocketAddress(0);

    @Mock
    private ChannelHandlerContext ctx;

    @Mock
    private ChannelPromise channelPromise;

    private final PromiseAdapter handler = new PromiseAdapter();

    @Test
    void encodeAppendProxyState() throws Exception {
        var secret = "test";
        byte id = (byte) random.nextInt(256);

        var originalRequest = (AccountingRequest)
                RadiusRequest.create(dictionary, ACCOUNTING_REQUEST, id, null, Collections.emptyList()).encodeRequest(secret);
        var endpoint = new RadiusEndpoint(address, secret);

        // process once
        var captor1 = ArgumentCaptor.forClass(PendingRequestCtx.class);
        handler.write(ctx, new PendingRequestCtx(originalRequest, endpoint, promise), channelPromise);
        verify(ctx).write(captor1.capture(), eq(channelPromise));

        var processedPacket1 = captor1.getValue().getRequest();
        var attributes1 = processedPacket1.getAttributes();

        // check proxy-state added
        assertEquals(1, attributes1.size());
        byte[] proxyState1 = processedPacket1.getAttribute(PROXY_STATE).get().getValue();
        var requestId1 = UUID.fromString(new String(proxyState1, UTF_8));

        // process again
        clearInvocations(ctx);
        var captor2 = ArgumentCaptor.forClass(PendingRequestCtx.class);
        handler.write(ctx, new PendingRequestCtx(processedPacket1, endpoint, promise), channelPromise);
        verify(ctx).write(captor2.capture(), eq(channelPromise));

        var processedPacket2 = captor2.getValue().getRequest();

        // check another proxy-state added
        var attributes2 = processedPacket2.getAttributes();
        assertEquals(1, attributes1.size());
        assertEquals(2, attributes2.size());

        var attributes = processedPacket2.getAttributes(PROXY_STATE);
        assertEquals(requestId1, UUID.fromString(new String(attributes.get(0).getValue(), UTF_8)));
        assertNotEquals(requestId1, UUID.fromString(new String(attributes.get(1).getValue(), UTF_8)));
    }

    @Test
    void decodeNoProxyState() throws Exception {
        var response = (AccessResponse.Accept)
                RadiusResponse.create(dictionary, (byte) 2, (byte) 1, null, Collections.emptyList());

        handler.channelRead(ctx, response);

        verifyNoInteractions(ctx);
    }

    @Test
    void decodeProxyStateNotFound() throws Exception {
        var response = (AccessResponse.Accept)
                RadiusResponse.create(dictionary, (byte) 2, (byte) 1, null,
                        Collections.singletonList(dictionary.createAttribute(-1, PROXY_STATE, "123abc")));

        handler.channelRead(ctx, response);

        verifyNoInteractions(ctx);
    }

    @Test
    void encodeDecodeIdMismatch() throws Exception {
        var secret = "mySecret";
        byte[] requestAuth = random.generateSeed(16);

        // using id 1
        var request = (AccessRequestPap)
                ((AccessRequest) RadiusRequest.create(dictionary, ACCESS_REQUEST, (byte) 1, requestAuth, Collections.emptyList()))
                        .withPapPassword("myPw");
        var requestEndpoint = new RadiusEndpoint(address, secret);

        var requestPromise = eventExecutor.<RadiusResponse>newPromise();

        // add address-secret and id mapping to handler
        var captor = ArgumentCaptor.forClass(PendingRequestCtx.class);
        handler.write(ctx, new PendingRequestCtx(request, requestEndpoint, requestPromise), channelPromise);
        verify(ctx).write(captor.capture(), eq(channelPromise));

        var preparedRequest = captor.getValue().getRequest();
        byte[] requestProxyState = preparedRequest.getAttribute(PROXY_STATE).get().getValue();

        // using id 99
        var response = RadiusResponse.create(dictionary, ACCESS_ACCEPT, (byte) 99, null,
                Collections.singletonList(dictionary.createAttribute(-1, PROXY_STATE, requestProxyState)));

        handler.channelRead(ctx, response.encodeResponse(secret, requestAuth));

        verify(ctx, never()).fireChannelRead(any());
        assertFalse(requestPromise.isDone());
    }

    @Test
    void decodeAuthCheckFail() throws Exception {
        var secret = "mySecret";

        var request = (AccessRequestPap)
                ((AccessRequest) RadiusRequest.create(dictionary, ACCESS_REQUEST, (byte) 1, null, Collections.emptyList()))
                        .withPapPassword("myPw");
        var requestEndpoint = new RadiusEndpoint(address, secret);

        var requestPromise = eventExecutor.<RadiusResponse>newPromise();

        // add address-secret and id mapping to handler
        var captor = ArgumentCaptor.forClass(PendingRequestCtx.class);
        handler.write(ctx, new PendingRequestCtx(request, requestEndpoint, requestPromise), channelPromise);
        verify(ctx).write(captor.capture(), eq(channelPromise));

        var preparedRequest = captor.getValue().getRequest();
        byte[] requestProxyState = preparedRequest.getAttribute(PROXY_STATE).get().getValue();

        var response = RadiusResponse.create(dictionary, ACCESS_ACCEPT, (byte) 1, null,
                Collections.singletonList(dictionary.createAttribute(-1, PROXY_STATE, requestProxyState)));

        // response uses different auth
        byte[] randomAuth = random.generateSeed(16);
        handler.channelRead(ctx, response.encodeResponse(secret, randomAuth));

        verify(ctx, never()).fireChannelRead(any());
        assertFalse(requestPromise.isDone());
    }

    @Test
    void encodeDecodeSuccess() throws Exception {
        var secret = "mySecret";
        var pw = "myPw";

        var requestPromise = eventExecutor.<RadiusResponse>newPromise();

        var request = (AccessRequestNoAuth) RadiusRequest.create(dictionary, ACCESS_REQUEST, (byte) 1, null, Collections.emptyList())
                .addAttribute("Tunnel-Password", pw);
        var requestEndpoint = new RadiusEndpoint(address, secret);
        assertEquals(pw, new String(request.getAttribute("Tunnel-Password").get().getValue(), UTF_8));

        // process packet out
        var captor = ArgumentCaptor.forClass(PendingRequestCtx.class);
        handler.write(ctx, new PendingRequestCtx(request, requestEndpoint, requestPromise), channelPromise);
        verify(ctx).write(captor.capture(), eq(channelPromise));

        var encodedRequest = captor.getValue().getRequest();
        assertNotEquals(pw, new String(encodedRequest.getAttribute("Tunnel-Password").get().getValue(), UTF_8));

        // capture request details
        byte[] requestProxyState = encodedRequest.getAttribute(PROXY_STATE).get().getValue();
        byte[] requestAuthenticator = encodedRequest.getAuthenticator();
        assert requestAuthenticator != null;

        assertFalse(requestPromise.isDone());

        // channel read correct proxyState returns packet
        var encodedResponse = RadiusResponse.create(dictionary, ACCESS_ACCEPT, (byte) 1, null, Collections.emptyList())
                .addAttribute(dictionary.createAttribute(-1, PROXY_STATE, requestProxyState))
                .addAttribute(dictionary.createAttribute(-1, 69, pw.getBytes(UTF_8)))
                .encodeResponse(secret, requestAuthenticator);

        assertFalse(requestPromise.isDone());
        assertNotEquals(pw, new String(encodedResponse.getAttribute("Tunnel-Password").get().getValue(), UTF_8));

        // decode response
        handler.channelRead(ctx, encodedResponse);
        verify(ctx, never()).fireChannelRead(any());

        // check promise is done
        var decodedResponse = requestPromise.getNow();
        assertTrue(requestPromise.isDone());
        assertEquals(encodedResponse.getId(), decodedResponse.getId());
        assertEquals(encodedResponse.getType(), decodedResponse.getType());
        assertArrayEquals(encodedResponse.getAuthenticator(), decodedResponse.getAuthenticator());
        assertEquals(pw, new String(decodedResponse.getAttribute("Tunnel-Password").get().getValue(), UTF_8));

        // check proxyState is removed after reading
        assertEquals(2, decodedResponse.getAttributes().size());
    }

    @Test
    void encodeRadiusException() throws Exception {
        var secret = UUID.randomUUID().toString();
        var username = "myUsername";
        var password = "myPassword";
        int id = random.nextInt(256);

        var packet = ((AccessRequest) RadiusRequest.create(dictionary, ACCESS_REQUEST, (byte) id, null, Collections.emptyList()))
                .withPapPassword(password)
                .addAttribute(1, username);
        assertInstanceOf(AccessRequestPap.class, packet);
        var endpoint = new RadiusEndpoint(address, secret);

        // make packet too long to force encoder error
        for (int i = 0; i < 337; i++) {
            packet = packet.addAttribute(dictionary.createAttribute(-1, 1, username));
        }

        // process
        handler.write(ctx, new PendingRequestCtx(packet, endpoint, promise), channelPromise);

        // check
        assertTrue(promise.isDone());
        assertFalse(promise.isSuccess());
        assertEquals(RadiusPacketException.class, promise.cause().getClass());
        assertTrue(promise.cause().getMessage().contains("Packet too long"));
        verify(channelPromise).tryFailure(promise.cause());
        verifyNoInteractions(ctx);
    }

    @Test
    void passThroughNonRadiusMessages() throws Exception {
        var outboundMsg = "outboundMessage";
        var inboundMsg = "inboundMessage";

        handler.write(ctx, outboundMsg, channelPromise);
        verify(ctx).write(outboundMsg, channelPromise);

        handler.channelRead(ctx, inboundMsg);
        verify(ctx).fireChannelRead(inboundMsg);
        verifyNoMoreInteractions(ctx);
    }

    @Test
    void requestRecordEqualsHashCodeAndToString() {
        byte[] auth1 = new byte[]{1, 2, 3};
        byte[] auth1Copy = new byte[]{1, 2, 3};
        byte[] auth2 = new byte[]{4, 5, 6};
        var p1 = eventExecutor.<RadiusResponse>newPromise();
        var p2 = eventExecutor.<RadiusResponse>newPromise();

        var req1 = new PromiseAdapter.Request("secret1", auth1, 1, p1);
        var req1Same = new PromiseAdapter.Request("secret1", auth1Copy, 1, p1);
        var reqDiffId = new PromiseAdapter.Request("secret1", auth1, 2, p1);
        var reqDiffAuth = new PromiseAdapter.Request("secret1", auth2, 1, p1);
        var reqDiffSecret = new PromiseAdapter.Request("secret2", auth1, 1, p1);
        var reqDiffPromise = new PromiseAdapter.Request("secret1", auth1, 1, p2);

        assertEquals(req1, req1Same);
        assertEquals(req1.hashCode(), req1Same.hashCode());
        assertThat(req1)
                .isNotEqualTo("not a Request")
                .isNotEqualTo(null);
        assertNotEquals(req1, reqDiffId);
        assertNotEquals(req1, reqDiffAuth);
        assertNotEquals(req1, reqDiffSecret);
        assertNotEquals(req1, reqDiffPromise);
        assertTrue(req1.toString().contains("id=1"));
        assertTrue(req1.toString().contains("auth=[1, 2, 3]"));
        assertFalse(req1.toString().contains("secret1"));
    }
}
