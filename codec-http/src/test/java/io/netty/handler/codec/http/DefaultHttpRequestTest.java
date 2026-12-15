/*
 * Copyright 2012 The Netty Project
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
import io.netty.util.AsciiString;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Random;

import static io.netty.handler.codec.http.HttpHeadersTestUtils.of;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DefaultHttpRequestTest {
    public static Collection<String> invalidUris() {
        return Arrays.asList(
                "http://localhost/\r\n",
                "/r\r\n?q=1",
                "http://localhost/\r\n?q=1",
                "/r\r\n/?q=1",
                "http://localhost/\r\n/?q=1",
                "/r\r\n",
                "http://localhost/ HTTP/1.1\r\n\r\nPOST /p HTTP/1.1\r\n\r\n",
                "/r HTTP/1.1\r\n\r\nPOST /p HTTP/1.1\r\n\r\n",
                "/ path",
                "/path ",
                " /path",
                "http://localhost/ ",
                " http://localhost/",
                "http://local host/"
        );
    }

    public static Collection<String> invalidMethods() {
        return Arrays.asList(
                "GET ",
                " GET",
                "G ET",
                " GET ",
                "GET\r",
                "GET\n",
                "GET\r\n",
                "GE\rT",
                "GE\nT",
                "GE\r\nT",
                "\rGET",
                "\nGET",
                "\r\nGET",
                " \r\nGET",
                "\r \nGET",
                "\r\n GET",
                "\r\nGET ",
                "\nGET ",
                "\rGET ",
                "\r GET",
                " \rGET",
                "\nGET ",
                "\n GET",
                " \nGET",
                "GET \n",
                "GET \r",
                " GET\r",
                " GET\r",
                "GET \n",
                " GET\n",
                " GET\n",
                "GE\nT ",
                "GE\rT ",
                " GE\rT",
                " GE\rT",
                "GE\nT ",
                " GE\nT",
                " GE\nT"
        );
    }

    public static Collection<String> validUris() {
        List<String> uris = new ArrayList<String>(Arrays.asList(
                "/",
                "/path",
                "/path?query=value",
                "http://localhost/",
                "http://localhost/path",
                "*"
        ));
        Random seeds = new Random();
        for (int i = 0; i < 1000; i++) {
            uris.add(randomValidUri(new Random(seeds.nextLong())));
        }
        return uris;
    }

    private static String randomValidUri(Random rng) {
        final String pdigit = "123456789";
        final String digit = '0' + pdigit;
        final String digitcolon = digit + ':';
        final String alpha = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
        final String alphanum = alpha + digit;
        final String alphanumdot = alphanum + '.';
        final String unreserved = alphanumdot + "-_~";
        final String subdelims = "$&%=!+,;'()";
        final String userinfochars = unreserved + subdelims + ':';
        final String pathchars = unreserved + '/';
        final String querychars = pathchars + subdelims + '?';
        String start;
        String path;
        String query;
        String fragment;
        if (rng.nextBoolean()) {
            String scheme = rng.nextBoolean() ? "http://" : "HTTP://";
            String userinfo = rng.nextBoolean() ? "" : pick(rng, userinfochars, 1, 8) + '@';
            String host;
            String port;
            switch (rng.nextInt(3)) {
                case 0:
                    host = pick(rng, alphanum, 1, 1) + pick(rng, alphanumdot, 1, 5);
                    break;
                case 1:
                    host = pick(rng, pdigit, 1, 1) + pick(rng, digit, 0, 2) + '.' +
                            pick(rng, pdigit, 1, 1) + pick(rng, digit, 0, 2) + '.' +
                            pick(rng, pdigit, 1, 1) + pick(rng, digit, 0, 2) + '.' +
                            pick(rng, pdigit, 1, 1) + pick(rng, digit, 0, 2);
                    break;
                default:
                    host = '[' + pick(rng, digitcolon, 1, 8) + ']';
                    break;
            }
            if (rng.nextBoolean()) {
                port = ':' + pick(rng, pdigit, 1, 1) + pick(rng, digit, 0, 4);
            } else {
                port = "";
            }
            start = scheme + userinfo + host + port;
        } else {
            start = "";
        }
        path = '/' + pick(rng, pathchars, 0, 8);
        if (rng.nextBoolean()) {
            query = '?' + pick(rng, querychars, 0, 8);
        } else {
            query = "";
        }
        if (rng.nextBoolean()) {
            fragment = '#' + pick(rng, querychars, 0, 8);
        } else {
            fragment = "";
        }
        return start + path + query + fragment;
    }

    private static String pick(Random rng, String cs, int lowerBound, int upperBound) {
        int length = lowerBound + rng.nextInt(upperBound - lowerBound + 1);
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(cs.charAt(rng.nextInt(cs.length())));
        }
        return sb.toString();
    }

    public static Collection<String> validMethods() {
        return Arrays.asList(
                "GET",
                "POST",
                "PUT",
                "HEAD",
                "DELETE",
                "OPTIONS",
                "CONNECT",
                "TRACE",
                "PATCH",
                "QUERY"
        );
    }

    private static HttpMethod methodWithAsciiName(final String method) {
        return new HttpMethod("GET") {
            @Override
            public AsciiString asciiName() {
                return new AsciiString(method);
            }
        };
    }

    @Test
    public void constructorMustRejectIllegalUrisByDefault() {
        for (String uri : invalidUris()) {
            try {
                new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, uri);
                fail("Expected IllegalArgumentException for URI: " + uri);
            } catch (IllegalArgumentException expected) {
                // expected
            }
            try {
                new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, uri, false);
                fail("Expected IllegalArgumentException for URI: " + uri);
            } catch (IllegalArgumentException expected) {
                // expected
            }
            try {
                new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, uri, new DefaultHttpHeaders());
                fail("Expected IllegalArgumentException for URI: " + uri);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
    }

    @Test
    public void fullRequestConstructorsMustRejectIllegalUrisByDefault() {
        for (String uri : invalidUris()) {
            try {
                new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, uri);
                fail("Expected IllegalArgumentException for URI: " + uri);
            } catch (IllegalArgumentException expected) {
                // expected
            }
            try {
                new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, uri, false);
                fail("Expected IllegalArgumentException for URI: " + uri);
            } catch (IllegalArgumentException expected) {
                // expected
            }
            try {
                new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, uri, Unpooled.EMPTY_BUFFER,
                        new DefaultHttpHeaders(), new DefaultHttpHeaders());
                fail("Expected IllegalArgumentException for URI: " + uri);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
    }

    @Test
    public void setUriMustRejectIllegalUrisByDefault() {
        for (String uri : invalidUris()) {
            DefaultHttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/");
            try {
                request.setUri(uri);
                fail("Expected IllegalArgumentException for URI: " + uri);
            } catch (IllegalArgumentException expected) {
                // expected
            }
            assertTrue("/".equals(request.uri()));

            DefaultFullHttpRequest fullRequest =
                    new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/");
            try {
                fullRequest.setUri(uri);
                fail("Expected IllegalArgumentException for URI: " + uri);
            } catch (IllegalArgumentException expected) {
                // expected
            } finally {
                fullRequest.release();
            }
        }
    }

    @Test
    public void setUriOnFullRequestMustRejectIllegalUrisByDefault() {
        for (String uri : invalidUris()) {
            DefaultFullHttpRequest request =
                    new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/safe");
            try {
                request.setUri(uri);
                fail("Expected IllegalArgumentException for URI: " + uri);
            } catch (IllegalArgumentException expected) {
                // expected
            }
            try {
                // A rejected URI must not have been stored.
                assertEquals("/safe", request.uri());
            } finally {
                request.release();
            }
        }
    }

    @Test
    public void constructorMustAcceptValidUris() {
        for (String uri : validUris()) {
            new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, uri);
        }
    }

    @Test
    public void setUriMustAcceptValidUris() {
        for (String uri : validUris()) {
            new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/").setUri(uri);
        }
    }

    @Test
    public void constructorMustRejectIllegalHttpMethodByDefault() {
        for (String method : invalidMethods()) {
            try {
                new DefaultHttpRequest(HttpVersion.HTTP_1_1, methodWithAsciiName(method), "/");
                fail("Expected IllegalArgumentException for method: " + method);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
    }

    @Test
    public void setMethodMustRejectIllegalHttpMethodByDefault() {
        for (String method : invalidMethods()) {
            DefaultHttpRequest request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/");
            try {
                request.setMethod(methodWithAsciiName(method));
                fail("Expected IllegalArgumentException for method: " + method);
            } catch (IllegalArgumentException expected) {
                // expected
            }
            assertTrue(HttpMethod.GET == request.method());
        }
    }

    @Test
    public void constructorMustAcceptAllHttpMethods() {
        for (String method : validMethods()) {
            new DefaultHttpRequest(HttpVersion.HTTP_1_0, methodWithAsciiName(method), "/");

            new DefaultHttpRequest(HttpVersion.HTTP_1_0, new HttpMethod(method), "/");
        }
    }

    @Test
    public void setMethodMustAcceptAllHttpMethods() {
        for (String method : validMethods()) {
            DefaultHttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/");

            request.setMethod(methodWithAsciiName(method));

            request.setMethod(new HttpMethod(method));
        }
    }

    @Test
    public void testHeaderRemoval() {
        HttpMessage m = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/");
        HttpHeaders h = m.headers();

        // Insert sample keys.
        for (int i = 0; i < 1000; i ++) {
            h.set(of(String.valueOf(i)), AsciiString.EMPTY_STRING);
        }

        // Remove in reversed order.
        for (int i = 999; i >= 0; i --) {
            h.remove(of(String.valueOf(i)));
        }

        // Check if random access returns nothing.
        for (int i = 0; i < 1000; i ++) {
            assertNull(h.get(of(String.valueOf(i))));
        }

        // Check if sequential access returns nothing.
        assertTrue(h.isEmpty());
    }
}
