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
package io.netty.handler.codec.rtsp;

import io.netty.handler.codec.http.HttpMethod;
import org.junit.Test;

import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.fail;

public class RtspMethodsTest {

    @Test
    public void valueOfRejectsNulPaddedCachedMethodName() {
        assertValueOfRejected("\u0000PLAY");
    }

    @Test
    public void valueOfRejectsNulPaddedCachedMethodNameTrailing() {
        assertValueOfRejected("SETUP\u0000");
    }

    @Test
    public void valueOfRejectsCarriageReturnPaddedCachedMethodName() {
        assertValueOfRejected("\rTEARDOWN");
    }

    @Test
    public void valueOfDoesNotReturnCachedConstantForControlBytePaddedName() {
        try {
            HttpMethod result = RtspMethods.valueOf("\u0000PLAY");
            assertNotSame(RtspMethods.PLAY, result);
        } catch (IllegalArgumentException expected) {
            // Correct outcome.
        }
    }

    private static void assertValueOfRejected(String name) {
        try {
            RtspMethods.valueOf(name);
            fail("Expected IllegalArgumentException for: " + name);
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
