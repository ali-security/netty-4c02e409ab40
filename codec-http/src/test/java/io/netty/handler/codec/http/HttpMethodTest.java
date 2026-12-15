/*
 * Copyright 2026 The Netty Project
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
package io.netty.handler.codec.http;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.CharsetUtil;
import io.netty.util.ReferenceCountUtil;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

public class HttpMethodTest {

    private static final String NUL = String.valueOf((char) 0x00);

    @Test
    public void valueOfReturnsCachedInstanceForKnownMethods() {
        assertSame(HttpMethod.GET, HttpMethod.valueOf("GET"));
        assertSame(HttpMethod.POST, HttpMethod.valueOf("POST"));
    }

    @Test
    public void constructorAcceptsCustomMethodName() {
        HttpMethod custom = new HttpMethod("CUSTOM");
        assertEquals("CUSTOM", custom.name());
    }

    @Test
    public void constructorRejectsLeadingAndTrailingSpaces() {
        // SP is not a valid HTTP token character; the name must already be a clean token.
        assertRejected("  GET  ");
    }

    @Test
    public void constructorRejectsLeadingAndTrailingTabs() {
        // HT is not a valid HTTP token character; the name must already be a clean token.
        assertRejected("\tGET\t");
    }

    @Test
    public void constructorRejectsEmptyName() {
        assertRejected("");
    }

    @Test
    public void constructorRejectsLeadingNul() {
        assertRejected(NUL + "GET");
    }

    @Test
    public void constructorRejectsTrailingNul() {
        assertRejected("GET" + NUL);
    }

    @Test
    public void constructorRejectsLeadingAndTrailingNul() {
        assertRejected(NUL + "GET" + NUL);
    }

    @Test
    public void constructorRejectsEmbeddedNul() {
        assertRejected("GE" + NUL + "T");
    }

    @Test
    public void constructorRejectsCarriageReturn() {
        assertRejected("GET\r");
    }

    @Test
    public void constructorRejectsLineFeed() {
        assertRejected("GET\n");
    }

    @Test
    public void constructorRejectsVerticalTab() {
        assertRejected("GET" + (char) 0x0B);
    }

    @Test
    public void constructorRejectsFormFeed() {
        assertRejected("GET\f");
    }

    @Test
    public void constructorRejectsEmbeddedSpace() {
        assertRejected("GE T");
    }

    @Test
    public void constructorRejectsEmptyString() {
        assertRejected("");
    }

    @Test
    public void constructorRejectsBlankString() {
        assertRejected("   ");
    }

    @Test
    public void requestDecoderRejectsNulPaddedMethod() {
        // NUL-padded methods are a known request-smuggling vector if silently stripped, so the decoder must
        // surface a decoder failure rather than producing a valid GET message.
        EmbeddedChannel ch = new EmbeddedChannel(new HttpRequestDecoder());
        try {
            byte[] data = (NUL + "GET" + NUL + " / HTTP/1.1\r\nHost: x\r\n\r\n").getBytes(CharsetUtil.US_ASCII);
            ch.writeInbound(Unpooled.wrappedBuffer(data));
            HttpRequest req = ch.readInbound();
            try {
                assertNotNull(req);
                assertFalse("decoder must reject method names containing NUL bytes", req.decoderResult().isSuccess());
            } finally {
                ReferenceCountUtil.release(req);
            }
        } finally {
            ch.finishAndReleaseAll();
        }
    }

    @Test
    public void requestDecoderAcceptsCleanMethod() {
        // Regression: ordinary GET requests must still parse normally.
        EmbeddedChannel ch = new EmbeddedChannel(new HttpRequestDecoder());
        try {
            byte[] data = "GET / HTTP/1.1\r\nHost: x\r\n\r\n".getBytes(CharsetUtil.US_ASCII);
            ch.writeInbound(Unpooled.wrappedBuffer(data));
            HttpRequest req = ch.readInbound();
            try {
                assertNotNull(req);
                assertEquals(HttpMethod.GET, req.method());
            } finally {
                ReferenceCountUtil.release(req);
            }
        } finally {
            ch.finishAndReleaseAll();
        }
    }

    private static void assertRejected(String name) {
        try {
            new HttpMethod(name);
            fail("Expected IllegalArgumentException for: " + name);
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
