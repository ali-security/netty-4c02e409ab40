/*
 * Copyright 2016 The Netty Project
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
package io.netty.handler.codec.http.multipart;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderResult;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpConstants;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.CharsetUtil;
import io.netty.util.internal.PlatformDependent;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

public class DiskFileUploadTest {

    @Test
    public final void testDiskFileUploadEquals() {
        DiskFileUpload f2 =
                new DiskFileUpload("d1", "d1", "application/json", null, null, 100);
        assertEquals(f2, f2);
        f2.delete();
    }

     @Test
     public void testEmptyBufferSetMultipleTimes() throws IOException {
         DiskFileUpload f =
                 new DiskFileUpload("d1", "d1", "application/json", null, null, 100);

         f.setContent(Unpooled.EMPTY_BUFFER);

         assertTrue(f.getFile().exists());
         assertEquals(0, f.getFile().length());
         f.setContent(Unpooled.EMPTY_BUFFER);
         assertTrue(f.getFile().exists());
         assertEquals(0, f.getFile().length());
         f.delete();
     }

    @Test
    public void testEmptyBufferSetAfterNonEmptyBuffer() throws IOException {
        DiskFileUpload f =
                new DiskFileUpload("d1", "d1", "application/json", null, null, 100);

        f.setContent(Unpooled.wrappedBuffer(new byte[] { 1, 2, 3, 4 }));

        assertTrue(f.getFile().exists());
        assertEquals(4, f.getFile().length());
        f.setContent(Unpooled.EMPTY_BUFFER);
        assertTrue(f.getFile().exists());
        assertEquals(0, f.getFile().length());
        f.delete();
    }

    @Test
    public void testNonEmptyBufferSetMultipleTimes() throws IOException {
        DiskFileUpload f =
                new DiskFileUpload("d1", "d1", "application/json", null, null, 100);

        f.setContent(Unpooled.wrappedBuffer(new byte[] { 1, 2, 3, 4 }));

        assertTrue(f.getFile().exists());
        assertEquals(4, f.getFile().length());
        f.setContent(Unpooled.wrappedBuffer(new byte[] { 1, 2}));
        assertTrue(f.getFile().exists());
        assertEquals(2, f.getFile().length());
        f.delete();
    }

    @Test
    public void testTempFileIsOnlyAccessibleByOwner() throws IOException {
        DiskFileUpload f =
                new DiskFileUpload("d1", "d1", "application/json", null, null, 100);
        try {
            f.addContent(Unpooled.wrappedBuffer(new byte[] { 1, 2, 3, 4 }), false);
            f.addContent(Unpooled.wrappedBuffer(new byte[] { 5, 6, 7, 8 }), true);
            assertEquals(8, f.getFile().length());
            assertOnlyOwnerCanAccess(f.getFile());
        } finally {
            f.delete();
        }
    }

    @Test
    public void testTempFileInBaseDirectoryIsOnlyAccessibleByOwner() throws IOException {
        String oldBaseDirectory = DiskFileUpload.baseDirectory;
        DiskFileUpload.baseDirectory = System.getProperty("java.io.tmpdir");
        DiskFileUpload f =
                new DiskFileUpload("d1", "d1", "application/json", null, null, 100);
        try {
            f.setContent(Unpooled.wrappedBuffer(new byte[] { 1, 2, 3, 4 }));
            assertEquals(new File(DiskFileUpload.baseDirectory).getCanonicalFile(),
                    f.getFile().getParentFile().getCanonicalFile());
            assertOnlyOwnerCanAccess(f.getFile());
        } finally {
            f.delete();
            DiskFileUpload.baseDirectory = oldBaseDirectory;
        }
    }

    @Test
    public void testDiskAttributeTempFileIsOnlyAccessibleByOwner() throws IOException {
        DiskAttribute attribute = new DiskAttribute("d1");
        try {
            attribute.setValue("secret");
            assertOnlyOwnerCanAccess(attribute.getFile());
        } finally {
            attribute.delete();
        }
    }

    @Test
    public void testDecodedMultipartUploadIsOnlyAccessibleByOwner() throws IOException {
        final String boundary = "dLV9Wyq26L_-JQxk6ferf-RT153LhOO";
        final DefaultHttpRequest req = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST,
                "http://localhost");
        req.setDecoderResult(DecoderResult.SUCCESS);
        req.headers().add(HttpHeaderNames.CONTENT_TYPE, "multipart/form-data; boundary=" + boundary);
        req.headers().add(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);

        // Force to store all uploaded data on disk.
        final DefaultHttpDataFactory diskFactory = new DefaultHttpDataFactory(true);
        final String body =
                "--" + boundary + "\r\n" +
                "Content-Disposition: form-data; name=\"field\"\r\n" +
                "\r\n" +
                "secret-attribute\r\n" +
                "--" + boundary + "\r\n" +
                "Content-Disposition: form-data; name=\"file\"; filename=\"secret.txt\"\r\n" +
                "Content-Type: text/plain\r\n" +
                "\r\n" +
                "secret-upload\r\n" +
                "--" + boundary + "--\r\n";

        final HttpPostRequestDecoder decoder = new HttpPostRequestDecoder(diskFactory, req);
        try {
            decoder.offer(new DefaultLastHttpContent(Unpooled.copiedBuffer(body, CharsetUtil.UTF_8)));

            // Pull the parts via next() so destroy() does not release them a second time on this version.
            assertTrue(decoder.hasNext());
            InterfaceHttpData attribute = decoder.next();
            assertEquals("field", attribute.getName());
            assertTrue(attribute instanceof DiskAttribute);
            assertOnlyOwnerCanAccess(((DiskAttribute) attribute).getFile());

            assertTrue(decoder.hasNext());
            InterfaceHttpData upload = decoder.next();
            assertEquals("file", upload.getName());
            assertTrue(upload instanceof DiskFileUpload);
            assertEquals("secret-upload", ((DiskFileUpload) upload).getString(CharsetUtil.UTF_8));
            assertOnlyOwnerCanAccess(((DiskFileUpload) upload).getFile());
        } finally {
            decoder.destroy();
        }
    }

    private static void assertOnlyOwnerCanAccess(File file) throws IOException {
        assertTrue(file.exists());
        // POSIX permissions can only be inspected via java.nio.file which needs Java 7+.
        assumeTrue(PlatformDependent.javaVersion() >= 7);
        Path path = file.toPath();
        assumeTrue(Files.getFileStore(path).supportsFileAttributeView(PosixFileAttributeView.class));
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
        String message = file + " has permissions " + PosixFilePermissions.toString(permissions);
        assertTrue(message, permissions.contains(PosixFilePermission.OWNER_READ));
        assertTrue(message, permissions.contains(PosixFilePermission.OWNER_WRITE));
        assertFalse(message, permissions.contains(PosixFilePermission.GROUP_READ));
        assertFalse(message, permissions.contains(PosixFilePermission.GROUP_WRITE));
        assertFalse(message, permissions.contains(PosixFilePermission.GROUP_EXECUTE));
        assertFalse(message, permissions.contains(PosixFilePermission.OTHERS_READ));
        assertFalse(message, permissions.contains(PosixFilePermission.OTHERS_WRITE));
        assertFalse(message, permissions.contains(PosixFilePermission.OTHERS_EXECUTE));
    }

    @Test
    public void filenameCannotContainIllegalCharacters() {
        byte[] illegalChars = {
                0x00,
                HttpConstants.CR,
                HttpConstants.LF,
                0x19,
                HttpConstants.DEL,
                HttpConstants.DOUBLE_QUOTE,
                HttpConstants.BACKSLASH
        };
        for (byte illegal : illegalChars) {
            assertIllegalFilename(((char) illegal) + "f");
            assertIllegalFilename("f" + ((char) illegal) + "f");
            assertIllegalFilename("f" + ((char) illegal));
        }
    }

    private static void assertIllegalFilename(String filename) {
        try {
            new DiskFileUpload("f", filename, "plain/text", null, null, 0);
            fail("Expected IllegalArgumentException for filename: " + filename);
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("Illegal filename character"));
        }
    }

    @Test
    public void contentTypeCannotContainIllegalCharacters() {
        for (byte illegal : new byte[] { 0x00, HttpConstants.CR, HttpConstants.LF, 0x19, HttpConstants.DEL }) {
            assertIllegalContentType(((char) illegal) + "text/plain");
            assertIllegalContentType("text/plain" + ((char) illegal) + " charset=\"us-ascii\"");
            assertIllegalContentType("text/plain" + ((char) illegal));
        }
    }

    @Test
    public void contentTypeCannotStartWithSpaceOrTabCharacter() {
        assertIllegalContentType(" text/plain");
        assertIllegalContentType("\ttext/plain");
    }

    private static void assertIllegalContentType(final String contentType) {
        try {
            new DiskFileUpload("f", "f.txt", contentType, null, null, 0);
            fail("IllegalArgumentException expected");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Illegal Content-Type character"));
        }
    }

    @Test
    public void contentTypeCannotHaveMalformedGrammar() {
        for (String contentType : new String[] { "", "text", "text;plain", "text;plain/octet-stream", "text; charset=\"utf/8\"; charset=us-ascii", "text/", "text/;", "/plain" }) {
            assertMalformedContentType(contentType);
        }
    }

    private static void assertMalformedContentType(final String contentType) {
        try {
            new DiskFileUpload("f", "f.txt", contentType, null, null, 0);
            fail("IllegalArgumentException expected");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Malformed content type value"));
        }
    }

    @Test
    public void contentTypeAllowsWhitespaceQuotesAndObsText() {
        assertValidContentType("text/plain; charset=\"us-ascii\"");
        assertValidContentType("text/plain;\tcharset=us-ascii");
        assertValidContentType("text/plain; name=\"\u00e9\"");
        assertValidContentType("t/p;");
        assertValidContentType("t/p; ");
        assertValidContentType("t/p");
    }

    private static void assertValidContentType(String contentType) {
        assertEquals(contentType, new DiskFileUpload("f", "f.txt", contentType, null, null, 0).getContentType());
    }
}
