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

    private static void assertValueOfRejected(String text) {
        try {
            HttpVersion.valueOf(text);
            fail("Expected IllegalArgumentException for: " + text);
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
