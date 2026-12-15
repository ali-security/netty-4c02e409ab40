/*
 * Copyright 2019 The Netty Project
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

import io.netty.buffer.ByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.compression.DecompressionException;
import io.netty.handler.codec.compression.JZlibDecoder;
import io.netty.handler.codec.compression.ZlibWrapper;
import io.netty.util.ReferenceCountUtil;
import org.junit.Assert;
import org.junit.Test;

public class HttpContentDecompressorTest {

    @Test
    public void testZipBombGzip() {
        testZipBomb("gzip", new HttpContentDecompressor());
    }

    @Test
    public void testZipBombDeflate() {
        testZipBomb("deflate", new HttpContentDecompressor());
    }

    @Test
    public void testZipBombGzipJZlib() {
        testZipBomb("gzip", new JZlibContentDecompressor());
    }

    @Test
    public void testZipBombDeflateJZlib() {
        testZipBomb("deflate", new JZlibContentDecompressor());
    }

    private static void testZipBomb(String encoding, HttpContentDecoder decompressor) {
        int chunkSize = 1024 * 1024;
        int numberOfChunks = 256;
        int memoryLimit = chunkSize * 128;

        EmbeddedChannel compressionChannel = new EmbeddedChannel(new HttpContentCompressor());
        DefaultFullHttpRequest req = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/");
        req.headers().set(HttpHeaderNames.ACCEPT_ENCODING, encoding);
        compressionChannel.writeInbound(req);

        DefaultHttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
        response.headers().set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);
        compressionChannel.writeOutbound(response);

        for (int i = 0; i < numberOfChunks; i++) {
            ByteBuf buffer = compressionChannel.alloc().buffer(chunkSize);
            buffer.writeZero(chunkSize);
            compressionChannel.writeOutbound(new DefaultHttpContent(buffer));
        }
        compressionChannel.writeOutbound(LastHttpContent.EMPTY_LAST_CONTENT);
        compressionChannel.finish();
        compressionChannel.releaseInbound();

        ByteBuf compressed = compressionChannel.alloc().buffer();
        HttpMessage message = null;
        while (true) {
            HttpObject obj = compressionChannel.readOutbound();
            if (obj == null) {
                break;
            }
            if (obj instanceof HttpMessage) {
                message = (HttpMessage) obj;
            }
            if (obj instanceof HttpContent) {
                HttpContent content = (HttpContent) obj;
                compressed.writeBytes(content.content());
                content.release();
            }
        }

        PooledByteBufAllocator allocator = new PooledByteBufAllocator(false);

        ZipBombIncomingHandler incomingHandler = new ZipBombIncomingHandler(memoryLimit);
        EmbeddedChannel decompressChannel = new EmbeddedChannel(decompressor, incomingHandler);
        decompressChannel.config().setAllocator(allocator);
        decompressChannel.writeInbound(message);
        decompressChannel.writeInbound(new DefaultLastHttpContent(compressed));

        Assert.assertEquals((long) chunkSize * numberOfChunks, incomingHandler.total);
    }

    private static final int MAX_ALLOCATION = 64 * 1024;

    @Test
    public void testNegativeMaxAllocationIsRejected() {
        try {
            new HttpContentDecompressor(-1);
            Assert.fail("Expected an IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        try {
            new HttpContentDecompressor(true, -1);
            Assert.fail("Expected an IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    @Test
    public void testMaxAllocationAllowsContentWithinLimitGzip() {
        testMaxAllocationAllowsContentWithinLimit("gzip");
    }

    @Test
    public void testMaxAllocationAllowsContentWithinLimitXGzip() {
        testMaxAllocationAllowsContentWithinLimit("x-gzip");
    }

    @Test
    public void testMaxAllocationAllowsContentWithinLimitDeflate() {
        testMaxAllocationAllowsContentWithinLimit("deflate");
    }

    @Test
    public void testMaxAllocationAllowsContentWithinLimitXDeflate() {
        testMaxAllocationAllowsContentWithinLimit("x-deflate");
    }

    @Test
    public void testMaxAllocationRejectsDecompressionBombGzip() {
        testMaxAllocationRejectsDecompressionBomb("gzip", new HttpContentDecompressor(false, MAX_ALLOCATION));
    }

    @Test
    public void testMaxAllocationRejectsDecompressionBombXGzip() {
        testMaxAllocationRejectsDecompressionBomb("x-gzip", new HttpContentDecompressor(false, MAX_ALLOCATION));
    }

    @Test
    public void testMaxAllocationRejectsDecompressionBombDeflate() {
        testMaxAllocationRejectsDecompressionBomb("deflate", new HttpContentDecompressor(false, MAX_ALLOCATION));
    }

    @Test
    public void testMaxAllocationRejectsDecompressionBombXDeflate() {
        testMaxAllocationRejectsDecompressionBomb("x-deflate", new HttpContentDecompressor(false, MAX_ALLOCATION));
    }

    @Test
    public void testMaxAllocationRejectsDecompressionBombGzipJZlib() {
        testMaxAllocationRejectsDecompressionBomb("gzip", new JZlibContentDecompressor(MAX_ALLOCATION));
    }

    @Test
    public void testMaxAllocationRejectsDecompressionBombDeflateJZlib() {
        testMaxAllocationRejectsDecompressionBomb("deflate", new JZlibContentDecompressor(MAX_ALLOCATION));
    }

    @Test
    public void testMaxAllocationIsCumulativeAcrossContentChunksGzip() {
        testMaxAllocationIsCumulativeAcrossContentChunks("gzip");
    }

    @Test
    public void testMaxAllocationIsCumulativeAcrossContentChunksXGzip() {
        testMaxAllocationIsCumulativeAcrossContentChunks("x-gzip");
    }

    @Test
    public void testMaxAllocationIsCumulativeAcrossContentChunksDeflate() {
        testMaxAllocationIsCumulativeAcrossContentChunks("deflate");
    }

    @Test
    public void testMaxAllocationIsCumulativeAcrossContentChunksXDeflate() {
        testMaxAllocationIsCumulativeAcrossContentChunks("x-deflate");
    }

    @Test
    public void testMaxAllocationAppliesPerMessageGzip() {
        testMaxAllocationAppliesPerMessage("gzip");
    }

    @Test
    public void testMaxAllocationAppliesPerMessageXGzip() {
        testMaxAllocationAppliesPerMessage("x-gzip");
    }

    @Test
    public void testMaxAllocationAppliesPerMessageDeflate() {
        testMaxAllocationAppliesPerMessage("deflate");
    }

    @Test
    public void testMaxAllocationAppliesPerMessageXDeflate() {
        testMaxAllocationAppliesPerMessage("x-deflate");
    }

    private static void testMaxAllocationAllowsContentWithinLimit(String encoding) {
        final int contentLength = MAX_ALLOCATION / 2;
        HttpMessage message = compressedMessage(encoding);
        ByteBuf compressed = compress(encoding, message, contentLength, 1);

        ContentCountingHandler handler = new ContentCountingHandler();
        EmbeddedChannel channel = new EmbeddedChannel(new HttpContentDecompressor(MAX_ALLOCATION), handler);
        channel.writeInbound(message);
        channel.writeInbound(new DefaultLastHttpContent(compressed));

        Assert.assertEquals(contentLength, handler.total);
        Assert.assertTrue(handler.lastContentReceived);
        Assert.assertFalse(channel.finishAndReleaseAll());
    }

    private static void testMaxAllocationRejectsDecompressionBomb(String encoding,
                                                                  HttpContentDecompressor decompressor) {
        // 8 MiB of zeros compress to a small body that expands far beyond the configured limit.
        HttpMessage message = compressedMessage(encoding);
        ByteBuf compressed = compress(encoding, message, 1024 * 1024, 8);

        ContentCountingHandler handler = new ContentCountingHandler();
        EmbeddedChannel channel = new EmbeddedChannel(decompressor, handler);
        channel.writeInbound(message);
        try {
            channel.writeInbound(new DefaultLastHttpContent(compressed));
            Assert.fail("Expected a DecoderException");
        } catch (DecoderException e) {
            assertMaximumSizeExceeded(e);
        }
        Assert.assertTrue("forwarded " + handler.total + " bytes", handler.total <= MAX_ALLOCATION);
        channel.finishAndReleaseAll();
        Assert.assertTrue("forwarded " + handler.total + " bytes", handler.total <= MAX_ALLOCATION);
    }

    private static void testMaxAllocationIsCumulativeAcrossContentChunks(String encoding) {
        // Feed the compressed body in tiny slices so that no single slice decompresses past the limit,
        // while the message as a whole does.
        HttpMessage message = compressedMessage(encoding);
        ByteBuf compressed = compress(encoding, message, 64 * 1024, 16);

        ContentCountingHandler handler = new ContentCountingHandler();
        EmbeddedChannel channel = new EmbeddedChannel(new HttpContentDecompressor(MAX_ALLOCATION), handler);
        channel.writeInbound(message);

        int failures = 0;
        while (compressed.isReadable()) {
            ByteBuf slice = compressed.readRetainedSlice(Math.min(16, compressed.readableBytes()));
            try {
                channel.writeInbound(new DefaultHttpContent(slice));
            } catch (DecoderException e) {
                assertMaximumSizeExceeded(e);
                failures++;
            }
            Assert.assertTrue("forwarded " + handler.total + " bytes", handler.total <= MAX_ALLOCATION);
        }
        compressed.release();
        channel.writeInbound(LastHttpContent.EMPTY_LAST_CONTENT);

        // The limit is reported exactly once, the rest of the message is discarded.
        Assert.assertEquals(1, failures);
        Assert.assertTrue("forwarded " + handler.total + " bytes", handler.total <= MAX_ALLOCATION);
        Assert.assertFalse(channel.finishAndReleaseAll());
    }

    private static void testMaxAllocationAppliesPerMessage(String encoding) {
        final int contentLength = MAX_ALLOCATION * 3 / 4;
        ContentCountingHandler handler = new ContentCountingHandler();
        EmbeddedChannel channel = new EmbeddedChannel(new HttpContentDecompressor(MAX_ALLOCATION), handler);
        for (int i = 0; i < 3; i++) {
            HttpMessage message = compressedMessage(encoding);
            ByteBuf compressed = compress(encoding, message, contentLength, 1);
            channel.writeInbound(message);
            channel.writeInbound(new DefaultLastHttpContent(compressed));
        }
        Assert.assertEquals(3L * contentLength, handler.total);
        Assert.assertFalse(channel.finishAndReleaseAll());
    }

    private static HttpMessage compressedMessage(String encoding) {
        DefaultHttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
        response.headers().set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);
        response.headers().set(HttpHeaderNames.CONTENT_ENCODING, encoding);
        return response;
    }

    /**
     * Compresses {@code numberOfChunks * chunkSize} zero bytes with {@link HttpContentCompressor} and returns the
     * compressed body, after checking that the requested content encoding was really applied.
     */
    private static ByteBuf compress(String encoding, HttpMessage message, int chunkSize, int numberOfChunks) {
        String compressorEncoding = encoding.startsWith("x-") ? encoding.substring(2) : encoding;
        EmbeddedChannel compressionChannel = new EmbeddedChannel(new HttpContentCompressor());
        DefaultFullHttpRequest req = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/");
        req.headers().set(HttpHeaderNames.ACCEPT_ENCODING, compressorEncoding);
        compressionChannel.writeInbound(req);

        DefaultHttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
        response.headers().set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED);
        compressionChannel.writeOutbound(response);

        for (int i = 0; i < numberOfChunks; i++) {
            ByteBuf buffer = compressionChannel.alloc().buffer(chunkSize);
            buffer.writeZero(chunkSize);
            compressionChannel.writeOutbound(new DefaultHttpContent(buffer));
        }
        compressionChannel.writeOutbound(LastHttpContent.EMPTY_LAST_CONTENT);
        compressionChannel.finish();
        compressionChannel.releaseInbound();

        ByteBuf compressed = Unpooled.buffer();
        String appliedEncoding = null;
        while (true) {
            HttpObject obj = compressionChannel.readOutbound();
            if (obj == null) {
                break;
            }
            if (obj instanceof HttpMessage) {
                appliedEncoding = ((HttpMessage) obj).headers().get(HttpHeaderNames.CONTENT_ENCODING);
            }
            if (obj instanceof HttpContent) {
                HttpContent content = (HttpContent) obj;
                compressed.writeBytes(content.content());
                content.release();
            }
        }
        Assert.assertEquals(compressorEncoding, appliedEncoding);
        Assert.assertEquals(encoding, message.headers().get(HttpHeaderNames.CONTENT_ENCODING));
        return compressed;
    }

    private static void assertMaximumSizeExceeded(Throwable cause) {
        Throwable t = cause;
        while (t != null && !(t instanceof DecompressionException)) {
            t = t.getCause();
        }
        if (t == null) {
            Assert.fail("Expected a DecompressionException but got: " + cause);
        }
        Assert.assertNotNull(t.getMessage());
        Assert.assertTrue(t.getMessage(), t.getMessage().contains("maximum size"));
    }

    private static final class ContentCountingHandler extends ChannelInboundHandlerAdapter {
        long total;
        boolean lastContentReceived;

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof HttpContent) {
                HttpContent content = (HttpContent) msg;
                total += content.content().readableBytes();
                if (content instanceof LastHttpContent) {
                    lastContentReceived = true;
                }
            }
            ReferenceCountUtil.release(msg);
        }
    }

    private static final class ZipBombIncomingHandler extends ChannelInboundHandlerAdapter {
        final int memoryLimit;
        long total;

        ZipBombIncomingHandler(int memoryLimit) {
            this.memoryLimit = memoryLimit;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            PooledByteBufAllocator allocator = (PooledByteBufAllocator) ctx.alloc();
            Assert.assertTrue(allocator.metric().usedHeapMemory() < memoryLimit);
            Assert.assertTrue(allocator.metric().usedDirectMemory() < memoryLimit);

            if (msg instanceof HttpContent) {
                HttpContent buf = (HttpContent) msg;
                total += buf.content().readableBytes();
                buf.release();
            }
        }
    }

    private static final class JZlibContentDecompressor extends HttpContentDecompressor {
        private final int maxAllocation;

        JZlibContentDecompressor() {
            this(0);
        }

        JZlibContentDecompressor(int maxAllocation) {
            super(maxAllocation);
            this.maxAllocation = maxAllocation;
        }

        @Override
        protected EmbeddedChannel newContentDecoder(String contentEncoding) throws Exception {
            final ZlibWrapper wrapper;
            if (HttpHeaderValues.GZIP.contentEqualsIgnoreCase(contentEncoding)) {
                wrapper = ZlibWrapper.GZIP;
            } else if (HttpHeaderValues.DEFLATE.contentEqualsIgnoreCase(contentEncoding)) {
                wrapper = ZlibWrapper.ZLIB_OR_NONE;
            } else {
                return super.newContentDecoder(contentEncoding);
            }
            return new EmbeddedChannel(ctx.channel().id(), ctx.channel().metadata().hasDisconnect(),
                    ctx.channel().config(), new JZlibDecoder(wrapper),
                    new HttpDecompressionAllocationGuard(maxAllocation));
        }
    }
}
