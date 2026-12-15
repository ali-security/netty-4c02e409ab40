/*
 * Copyright 2025 The Netty Project
 *
 * The Netty Project licenses this file to you under the Apache License,
 * version 2.0 (the "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at:
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations
 * under the License.
 */
package io.netty.handler.codec.http;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class HttpVersionParsingTest {

    @Test
    public void testLeadingNulInValueOfIsRejected() {
        assertValueOfRejected((char) 0x00 + "HTTP/1.1");
    }

    @Test
    public void testTrailingNulInValueOfIsRejected() {
        assertValueOfRejected("HTTP/1.1" + (char) 0x00);
    }

    @Test
    public void testLeadingControlCharInValueOfIsRejected() {
        // CR, LF, VT and FF must all be rejected in the version token.
        for (int control : new int[] {0x0D, 0x0A, 0x0B, 0x0C}) {
            assertValueOfRejected((char) control + "HTTP/1.1");
        }
    }

    @Test
    public void testLeadingSpaceInValueOfIsRejected() {
        assertValueOfRejected(" HTTP/1.1");
    }

    @Test
    public void testLeadingNulInCustomVersionIsRejected() {
        assertValueOfRejected((char) 0x00 + "ICAP/1.0");
    }

    @Test
    public void testValidVersionsResolveCorrectly() {
        assertSame(HttpVersion.HTTP_1_1, HttpVersion.valueOf("HTTP/1.1"));
        assertSame(HttpVersion.HTTP_1_0, HttpVersion.valueOf("HTTP/1.0"));
        assertEquals("ICAP", HttpVersion.valueOf("icap/1.0").protocolName());
    }

    @Test
    public void testStandardVersions() {
        HttpVersion v10 = HttpVersion.valueOf("HTTP/1.0");
        HttpVersion v11 = HttpVersion.valueOf("HTTP/1.1");

        assertSame(HttpVersion.HTTP_1_0, v10);
        assertSame(HttpVersion.HTTP_1_1, v11);

        assertEquals("HTTP", v10.protocolName());
        assertEquals(1, v10.majorVersion());
        assertEquals(0, v10.minorVersion());

        assertEquals("HTTP", v11.protocolName());
        assertEquals(1, v11.majorVersion());
        assertEquals(1, v11.minorVersion());
    }

    @Test
    public void testLowerCaseProtocolNameNonStrict() {
        HttpVersion version = HttpVersion.valueOf("http/1.1");
        assertEquals("HTTP", version.protocolName());
        assertEquals(1, version.majorVersion());
        assertEquals(1, version.minorVersion());
        assertEquals("HTTP/1.1", version.text());
    }

    @Test
    public void testMixedCaseProtocolNameNonStrict() {
        HttpVersion version = HttpVersion.valueOf("hTtP/1.0");
        assertEquals("HTTP", version.protocolName());
        assertEquals(1, version.majorVersion());
        assertEquals(0, version.minorVersion());
        assertEquals("HTTP/1.0", version.text());
    }

    @Test
    public void testCustomLowerCaseProtocolNonStrict() {
        HttpVersion version = HttpVersion.valueOf("mqtt/5.0");
        assertEquals("MQTT", version.protocolName());
        assertEquals(5, version.majorVersion());
        assertEquals(0, version.minorVersion());
        assertEquals("MQTT/5.0", version.text());
    }

    @Test
    public void testCustomVersionNonStrict() {
        HttpVersion version = HttpVersion.valueOf("MyProto/2.3");
        assertEquals("MYPROTO", version.protocolName()); // uppercased
        assertEquals(2, version.majorVersion());
        assertEquals(3, version.minorVersion());
        assertEquals("MYPROTO/2.3", version.text());
    }

    @Test
    public void testCustomVersionKeepAlive() {
        HttpVersion version = new HttpVersion("HTTP/1.1", true);
        assertEquals("HTTP", version.protocolName());
        assertEquals(1, version.majorVersion());
        assertEquals(1, version.minorVersion());
    }

    @Test
    public void testInvalidFormatEmptyText() {
        assertValueOfRejected("");
    }

    @Test
    public void testInvalidFormatMissingSlash() {
        assertValueOfRejected("HTTP1.1");
    }

    @Test
    public void testInvalidFormatWhitespaceInProtocol() {
        assertValueOfRejected("HT TP/1.1");
    }

    @Test
    public void httpVersionMustRejectIllegalTokens() {
        String[] protocols = {
                "HTTP ",
                " HTTP",
                "H TTP",
                " HTTP ",
                "HTTP\r",
                "HTTP\n",
                "HTTP\r\n",
                "HTT\rP",
                "HTT\nP",
                "HTT\r\nP",
                "\rHTTP",
                "\nHTTP",
                "\r\nHTTP",
                " \r\nHTTP",
                "\r \nHTTP",
                "\r\n HTTP",
                "\r\nHTTP ",
                "\nHTTP ",
                "\rHTTP ",
                "\r HTTP",
                " \rHTTP",
                "\nHTTP ",
                "\n HTTP",
                " \nHTTP",
                "HTTP \n",
                "HTTP \r",
                " HTTP\r",
                " HTTP\r",
                "HTTP \n",
                " HTTP\n",
                " HTTP\n",
                "HTT\nTP",
                "HTT\rTP",
                " HTT\rP",
                " HTT\rP",
                "HTT\nTP",
                " HTT\nP",
                " HTT\nP",
        };
        for (String protocol : protocols) {
            try {
                HttpVersion httpVersion = new HttpVersion(protocol, 1, 0, true);
                // If no exception is thrown, then the version must have been sanitized and made safe.
                assertTrue(protocol, HttpUtil.isEncodingSafeStartLineToken(httpVersion.text()));
            } catch (IllegalArgumentException ignore) {
                // Throwing is good.
            }
        }
    }

    private static void assertValueOfRejected(String text) {
        try {
            HttpVersion.valueOf(text);
            fail("Expected IllegalArgumentException for: " + text);
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
