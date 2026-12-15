/*
 * Copyright 2020 The Netty Project
 *
 * The Netty Project licenses this file to you under the Apache License,
 * version 2.0 (the "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at:
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations
 * under the License.
 */
package io.netty.handler.codec.http.websocketx;

import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public abstract class WebSocketServerHandshakerTest {

    protected abstract WebSocketServerHandshaker newHandshaker(String webSocketURL, String subprotocols);

    @Test
    public void testHandshakeExceptionWhenConnectionHeaderIsAbsent() {
        WebSocketServerHandshaker serverHandshaker = newHandshaker("ws://example.com/chat",
                "chat");
        FullHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET,
                "ws://example.com/chat");
        request.headers()
                .set(HttpHeaderNames.HOST, "server.example.com")
                .set(HttpHeaderNames.UPGRADE, HttpHeaderValues.WEBSOCKET)
                .set(HttpHeaderNames.SEC_WEBSOCKET_KEY, "dGhlIHNhbXBsZSBub25jZQ==")
                .set(HttpHeaderNames.SEC_WEBSOCKET_ORIGIN, "http://example.com")
                .set(HttpHeaderNames.SEC_WEBSOCKET_PROTOCOL, "chat, superchat")
                .set(HttpHeaderNames.SEC_WEBSOCKET_VERSION, "13");
        try {
            serverHandshaker.handshake(null, request, null, null);
            fail("Expected WebSocketHandshakeException");
        } catch (WebSocketHandshakeException exception) {
            assertEquals("not a WebSocket request: a |Connection| header must include a token 'Upgrade'",
                    exception.getMessage());
        }
        assertTrue(request.release());
    }

    @Test
    public void testHandshakeExceptionWhenInvalidConnectionHeader() {
        WebSocketServerHandshaker serverHandshaker = newHandshaker("ws://example.com/chat",
                "chat");
        FullHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET,
                "ws://example.com/chat");
        request.headers()
                .set(HttpHeaderNames.HOST, "server.example.com")
                .set(HttpHeaderNames.CONNECTION, "close")
                .set(HttpHeaderNames.UPGRADE, HttpHeaderValues.WEBSOCKET)
                .set(HttpHeaderNames.SEC_WEBSOCKET_KEY, "dGhlIHNhbXBsZSBub25jZQ==")
                .set(HttpHeaderNames.SEC_WEBSOCKET_ORIGIN, "http://example.com")
                .set(HttpHeaderNames.SEC_WEBSOCKET_PROTOCOL, "chat, superchat")
                .set(HttpHeaderNames.SEC_WEBSOCKET_VERSION, "13");
        try {
            serverHandshaker.handshake(null, request, null, null);
            fail("Expected WebSocketHandshakeException");
        } catch (WebSocketHandshakeException exception) {
            assertEquals("not a WebSocket request: a |Connection| header must include a token 'Upgrade'",
                    exception.getMessage());
        }
        assertTrue(request.release());
    }

    @Test
    public void testHandshakeExceptionWhenInvalidUpgradeHeader() {
        WebSocketServerHandshaker serverHandshaker = newHandshaker("ws://example.com/chat",
                "chat");
        FullHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET,
                "ws://example.com/chat");
        request.headers()
                .set(HttpHeaderNames.HOST, "server.example.com")
                .set(HttpHeaderNames.CONNECTION, HttpHeaderValues.UPGRADE)
                .set(HttpHeaderNames.UPGRADE, "my_websocket")
                .set(HttpHeaderNames.SEC_WEBSOCKET_KEY, "dGhlIHNhbXBsZSBub25jZQ==")
                .set(HttpHeaderNames.SEC_WEBSOCKET_ORIGIN, "http://example.com")
                .set(HttpHeaderNames.SEC_WEBSOCKET_PROTOCOL, "chat, superchat")
                .set(HttpHeaderNames.SEC_WEBSOCKET_VERSION, "13");
        try {
            serverHandshaker.handshake(null, request, null, null);
            fail("Expected WebSocketHandshakeException");
        } catch (WebSocketHandshakeException exception) {
            assertEquals("not a WebSocket request: an |Upgrade| header must containing the value 'websocket'",
                    exception.getMessage());
        }
        assertTrue(request.release());
    }
}
