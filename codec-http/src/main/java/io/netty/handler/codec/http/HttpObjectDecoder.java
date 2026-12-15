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

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.DecoderResult;
import io.netty.handler.codec.PrematureChannelClosureException;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.util.ByteProcessor;
import io.netty.util.internal.AppendableCharSequence;
import io.netty.util.internal.StringUtil;
import io.netty.util.internal.SystemPropertyUtil;
import io.netty.util.internal.ThrowableUtil;

import java.util.List;

/**
 * Decodes {@link ByteBuf}s into {@link HttpMessage}s and
 * {@link HttpContent}s.
 *
 * <h3>Parameters that prevents excessive memory consumption</h3>
 * <table border="1">
 * <tr>
 * <th>Name</th><th>Meaning</th>
 * </tr>
 * <tr>
 * <td>{@code maxInitialLineLength}</td>
 * <td>The maximum length of the initial line
 *     (e.g. {@code "GET / HTTP/1.0"} or {@code "HTTP/1.0 200 OK"})
 *     If the length of the initial line exceeds this value, a
 *     {@link TooLongFrameException} will be raised.</td>
 * </tr>
 * <tr>
 * <td>{@code maxHeaderSize}</td>
 * <td>The maximum length of all headers.  If the sum of the length of each
 *     header exceeds this value, a {@link TooLongFrameException} will be raised.</td>
 * </tr>
 * <tr>
 * <td>{@code maxChunkSize}</td>
 * <td>The maximum length of the content or each chunk.  If the content length
 *     (or the length of each chunk) exceeds this value, the content or chunk
 *     will be split into multiple {@link HttpContent}s whose length is
 *     {@code maxChunkSize} at maximum.</td>
 * </tr>
 * </table>
 *
 * <h3>Chunked Content</h3>
 *
 * If the content of an HTTP message is greater than {@code maxChunkSize} or
 * the transfer encoding of the HTTP message is 'chunked', this decoder
 * generates one {@link HttpMessage} instance and its following
 * {@link HttpContent}s per single HTTP message to avoid excessive memory
 * consumption. For example, the following HTTP message:
 * <pre>
 * GET / HTTP/1.1
 * Transfer-Encoding: chunked
 *
 * 1a
 * abcdefghijklmnopqrstuvwxyz
 * 10
 * 1234567890abcdef
 * 0
 * Content-MD5: ...
 * <i>[blank line]</i>
 * </pre>
 * triggers {@link HttpRequestDecoder} to generate 3 objects:
 * <ol>
 * <li>An {@link HttpRequest},</li>
 * <li>The first {@link HttpContent} whose content is {@code 'abcdefghijklmnopqrstuvwxyz'},</li>
 * <li>The second {@link LastHttpContent} whose content is {@code '1234567890abcdef'}, which marks
 * the end of the content.</li>
 * </ol>
 *
 * If you prefer not to handle {@link HttpContent}s by yourself for your
 * convenience, insert {@link HttpObjectAggregator} after this decoder in the
 * {@link ChannelPipeline}.  However, please note that your server might not
 * be as memory efficient as without the aggregator.
 *
 * <h3>Extensibility</h3>
 *
 * Please note that this decoder is designed to be extended to implement
 * a protocol derived from HTTP, such as
 * <a href="http://en.wikipedia.org/wiki/Real_Time_Streaming_Protocol">RTSP</a> and
 * <a href="http://en.wikipedia.org/wiki/Internet_Content_Adaptation_Protocol">ICAP</a>.
 * To implement the decoder of such a derived protocol, extend this class and
 * implement all abstract methods properly.
 */
public abstract class HttpObjectDecoder extends ByteToMessageDecoder {
    public static final String PROP_RFC9112_TRANSFER_ENCODING = "io.netty.handler.codec.http.rfc9112TransferEncoding";
    public static final boolean RFC9112_TRANSFER_ENCODING =
            SystemPropertyUtil.getBoolean(PROP_RFC9112_TRANSFER_ENCODING, true);
    public static final String PROP_DEFAULT_STRICT_LINE_PARSING =
            "io.netty.handler.codec.http.defaultStrictLineParsing";
    public static final boolean DEFAULT_STRICT_LINE_PARSING =
            SystemPropertyUtil.getBoolean(PROP_DEFAULT_STRICT_LINE_PARSING, true);

    private static final Runnable THROW_INVALID_CHUNK_EXTENSION = new Runnable() {
        @Override
        public void run() {
            throw new InvalidChunkExtensionException();
        }
    };

    private static final Runnable THROW_INVALID_LINE_SEPARATOR = new Runnable() {
        @Override
        public void run() {
            throw new InvalidLineSeparatorException();
        }
    };

    private static final String EMPTY_VALUE = "";
    private static final TransferEncodingNotAllowedException TRANSFER_ENCODING_NOT_ALLOWED =
            ThrowableUtil.unknownStackTrace(
                    new TransferEncodingNotAllowedException(
                            "The Transfer-Encoding header is only allowed in HTTP/1.1 or newer"),
                    HttpObjectDecoder.class,
                    "readHeaders(ByteBuf)");

    private final int maxChunkSize;
    private final boolean chunkedSupported;
    protected final boolean validateHeaders;
    private final boolean useRfc9112TransferEncoding;
    private final Runnable defaultStrictCRLFCheck;
    private final HeaderParser headerParser;
    private final LineParser lineParser;

    private HttpMessage message;
    private long chunkSize;
    private long contentLength = Long.MIN_VALUE;
    // Whether any part of the body of the current message has been consumed from the input.
    private boolean contentConsumed;
    private volatile boolean resetRequested;

    // These will be updated by splitHeader(...)
    private CharSequence name;
    private CharSequence value;

    private LastHttpContent trailer;

    /**
     * The internal state of {@link HttpObjectDecoder}.
     * <em>Internal use only</em>.
     */
    private enum State {
        SKIP_CONTROL_CHARS,
        READ_INITIAL,
        READ_HEADER,
        READ_VARIABLE_LENGTH_CONTENT,
        READ_FIXED_LENGTH_CONTENT,
        READ_CHUNK_SIZE,
        READ_CHUNKED_CONTENT,
        READ_CHUNK_DELIMITER,
        READ_CHUNK_FOOTER,
        BAD_MESSAGE,
        UPGRADED
    }

    private State currentState = State.SKIP_CONTROL_CHARS;

    /**
     * Creates a new instance with the default
     * {@code maxInitialLineLength (4096}}, {@code maxHeaderSize (8192)}, and
     * {@code maxChunkSize (8192)}.
     */
    protected HttpObjectDecoder() {
        this(4096, 8192, 8192, true);
    }

    /**
     * Creates a new instance with the specified parameters.
     */
    protected HttpObjectDecoder(
            int maxInitialLineLength, int maxHeaderSize, int maxChunkSize, boolean chunkedSupported) {
        this(maxInitialLineLength, maxHeaderSize, maxChunkSize, chunkedSupported, true);
    }

    /**
     * Creates a new instance with the specified parameters.
     */
    protected HttpObjectDecoder(
            int maxInitialLineLength, int maxHeaderSize, int maxChunkSize,
            boolean chunkedSupported, boolean validateHeaders) {
        this(maxInitialLineLength, maxHeaderSize, maxChunkSize, chunkedSupported, validateHeaders, 128);
    }

    protected HttpObjectDecoder(
            int maxInitialLineLength, int maxHeaderSize, int maxChunkSize,
            boolean chunkedSupported, boolean validateHeaders, int initialBufferSize) {
        this(RFC9112_TRANSFER_ENCODING, maxInitialLineLength, maxHeaderSize, maxChunkSize, chunkedSupported,
                validateHeaders, initialBufferSize);
    }

    /**
     * Creates a new instance with the specified parameters, overriding the process-wide
     * {@value PROP_RFC9112_TRANSFER_ENCODING} setting for this decoder.
     */
    HttpObjectDecoder(
            boolean useRfc9112TransferEncoding, int maxInitialLineLength, int maxHeaderSize, int maxChunkSize,
            boolean chunkedSupported, boolean validateHeaders, int initialBufferSize) {
        this(useRfc9112TransferEncoding, DEFAULT_STRICT_LINE_PARSING, maxInitialLineLength, maxHeaderSize,
                maxChunkSize, chunkedSupported, validateHeaders, initialBufferSize);
    }

    /**
     * Creates a new instance with the specified parameters, overriding the process-wide
     * {@value PROP_RFC9112_TRANSFER_ENCODING} and {@value PROP_DEFAULT_STRICT_LINE_PARSING} settings
     * for this decoder.
     */
    HttpObjectDecoder(
            boolean useRfc9112TransferEncoding, boolean strictLineParsing, int maxInitialLineLength,
            int maxHeaderSize, int maxChunkSize, boolean chunkedSupported, boolean validateHeaders,
            int initialBufferSize) {
        if (maxInitialLineLength <= 0) {
            throw new IllegalArgumentException(
                    "maxInitialLineLength must be a positive integer: " +
                     maxInitialLineLength);
        }
        if (maxHeaderSize <= 0) {
            throw new IllegalArgumentException(
                    "maxHeaderSize must be a positive integer: " +
                    maxHeaderSize);
        }
        if (maxChunkSize <= 0) {
            throw new IllegalArgumentException(
                    "maxChunkSize must be a positive integer: " +
                    maxChunkSize);
        }

        defaultStrictCRLFCheck = strictLineParsing ? THROW_INVALID_LINE_SEPARATOR : null;
        AppendableCharSequence seq = new AppendableCharSequence(initialBufferSize);
        lineParser = new LineParser(seq, maxInitialLineLength);
        headerParser = new HeaderParser(seq, maxHeaderSize);
        this.maxChunkSize = maxChunkSize;
        this.chunkedSupported = chunkedSupported;
        this.validateHeaders = validateHeaders;
        this.useRfc9112TransferEncoding = useRfc9112TransferEncoding;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf buffer, List<Object> out) throws Exception {
        if (resetRequested) {
            resetNow();
        }

        switch (currentState) {
        case SKIP_CONTROL_CHARS: try {
            if (!skipControlCharacters(buffer, defaultStrictCRLFCheck)) {
                return;
            }
            currentState = State.READ_INITIAL;
            // fall-through
        } catch (Exception e) {
            out.add(invalidMessage(buffer, e));
            return;
        }
        case READ_INITIAL: try {
            AppendableCharSequence line = lineParser.parse(buffer, defaultStrictCRLFCheck);
            if (line == null) {
                return;
            }
            String[] initialLine = splitInitialLine(line);
            if (initialLine.length < 3) {
                // Invalid initial line - ignore.
                currentState = State.SKIP_CONTROL_CHARS;
                return;
            }

            message = createMessage(initialLine);
            currentState = State.READ_HEADER;
            // fall-through
        } catch (Exception e) {
            out.add(invalidMessage(buffer, e));
            return;
        }
        case READ_HEADER: try {
            State nextState = readHeaders(buffer);
            if (nextState == null) {
                return;
            }
            currentState = nextState;
            switch (nextState) {
            case SKIP_CONTROL_CHARS:
                // fast-path
                // No content is expected.
                out.add(message);
                out.add(LastHttpContent.EMPTY_LAST_CONTENT);
                resetNow();
                return;
            case READ_CHUNK_SIZE:
                if (!chunkedSupported) {
                    throw new IllegalArgumentException("Chunked messages not supported");
                }
                // Chunked encoding - generate HttpMessage first.  HttpChunks will follow.
                out.add(message);
                return;
            default:
                /**
                 * <a href="https://tools.ietf.org/html/rfc7230#section-3.3.3">RFC 7230, 3.3.3</a> states that if a
                 * request does not have either a transfer-encoding or a content-length header then the message body
                 * length is 0. However for a response the body length is the number of octets received prior to the
                 * server closing the connection. So we treat this as variable length chunked encoding.
                 */
                long contentLength = contentLength();
                if (contentLength == 0 || contentLength == -1 && isDecodingRequest()) {
                    out.add(message);
                    out.add(LastHttpContent.EMPTY_LAST_CONTENT);
                    resetNow();
                    return;
                }

                assert nextState == State.READ_FIXED_LENGTH_CONTENT ||
                        nextState == State.READ_VARIABLE_LENGTH_CONTENT;

                out.add(message);

                if (nextState == State.READ_FIXED_LENGTH_CONTENT) {
                    // chunkSize will be decreased as the READ_FIXED_LENGTH_CONTENT state reads data chunk by chunk.
                    chunkSize = contentLength;
                }

                // We return here, this forces decode to be called again where we will decode the content
                return;
            }
        } catch (Exception e) {
            out.add(invalidMessage(buffer, e));
            return;
        }
        case READ_VARIABLE_LENGTH_CONTENT: {
            // Keep reading data as a chunk until the end of connection is reached.
            int toRead = Math.min(buffer.readableBytes(), maxChunkSize);
            if (toRead > 0) {
                ByteBuf content = buffer.readRetainedSlice(toRead);
                out.add(new DefaultHttpContent(content));
            }
            return;
        }
        case READ_FIXED_LENGTH_CONTENT: {
            int readLimit = buffer.readableBytes();

            // Check if the buffer is readable first as we use the readable byte count
            // to create the HttpChunk. This is needed as otherwise we may end up with
            // create a HttpChunk instance that contains an empty buffer and so is
            // handled like it is the last HttpChunk.
            //
            // See https://github.com/netty/netty/issues/433
            if (readLimit == 0) {
                return;
            }

            int toRead = Math.min(readLimit, maxChunkSize);
            if (toRead > chunkSize) {
                toRead = (int) chunkSize;
            }
            ByteBuf content = buffer.readRetainedSlice(toRead);
            chunkSize -= toRead;
            contentConsumed = true;

            if (chunkSize == 0) {
                // Read all content.
                out.add(new DefaultLastHttpContent(content, validateHeaders));
                resetNow();
            } else {
                out.add(new DefaultHttpContent(content));
            }
            return;
        }
        /**
         * Everything else after this point takes care of reading chunked content. Basically, read chunk size,
         * read chunk, read and ignore the CRLF and repeat until 0
         */
        case READ_CHUNK_SIZE: try {
            AppendableCharSequence line = lineParser.parse(buffer, THROW_INVALID_CHUNK_EXTENSION);
            if (line == null) {
                return;
            }
            contentConsumed = true;
            checkChunkExtensions(line);
            int chunkSize = getChunkSize(line.toString());
            this.chunkSize = chunkSize;
            if (chunkSize == 0) {
                currentState = State.READ_CHUNK_FOOTER;
                return;
            }
            currentState = State.READ_CHUNKED_CONTENT;
            // fall-through
        } catch (Exception e) {
            out.add(invalidChunk(buffer, e));
            return;
        }
        case READ_CHUNKED_CONTENT: {
            assert chunkSize <= Integer.MAX_VALUE;
            int toRead = Math.min((int) chunkSize, maxChunkSize);
            toRead = Math.min(toRead, buffer.readableBytes());
            if (toRead == 0) {
                return;
            }
            HttpContent chunk = new DefaultHttpContent(buffer.readRetainedSlice(toRead));
            chunkSize -= toRead;

            out.add(chunk);

            if (chunkSize != 0) {
                return;
            }
            currentState = State.READ_CHUNK_DELIMITER;
            // fall-through
        }
        case READ_CHUNK_DELIMITER: {
            if (buffer.readableBytes() >= 2) {
                int rIdx = buffer.readerIndex();
                if (buffer.getByte(rIdx) == HttpConstants.CR &&
                        buffer.getByte(rIdx + 1) == HttpConstants.LF) {
                    buffer.skipBytes(2);
                    currentState = State.READ_CHUNK_SIZE;
                } else {
                    out.add(invalidChunk(buffer, new InvalidChunkTerminationException()));
                }
            }
            return;
        }
        case READ_CHUNK_FOOTER: try {
            LastHttpContent trailer = readTrailingHeaders(buffer);
            if (trailer == null) {
                return;
            }
            out.add(trailer);
            resetNow();
            return;
        } catch (Exception e) {
            out.add(invalidChunk(buffer, e));
            return;
        }
        case BAD_MESSAGE: {
            // Keep discarding until disconnection.
            buffer.skipBytes(buffer.readableBytes());
            break;
        }
        case UPGRADED: {
            int readableBytes = buffer.readableBytes();
            if (readableBytes > 0) {
                // Keep on consuming as otherwise we may trigger an DecoderException,
                // other handler will replace this codec with the upgraded protocol codec to
                // take the traffic over at some point then.
                // See https://github.com/netty/netty/issues/2173
                out.add(buffer.readBytes(readableBytes));
            }
            break;
        }
        }
    }

    @Override
    protected void decodeLast(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {
        super.decodeLast(ctx, in, out);

        if (resetRequested) {
            // If a reset was requested by decodeLast() we need to do it now otherwise we may produce a
            // LastHttpContent while there was already one.
            resetNow();
        }
        // Handle the last unfinished message.
        if (message != null) {
            boolean chunked = isTransferEncodingChunked(message.headers());
            if (currentState == State.READ_VARIABLE_LENGTH_CONTENT && !in.isReadable() && !chunked) {
                // End of connection.
                out.add(LastHttpContent.EMPTY_LAST_CONTENT);
                resetNow();
                return;
            }

            if (currentState == State.READ_HEADER) {
                // If we are still in the state of reading headers we need to create a new invalid message that
                // signals that the connection was closed before we received the headers.
                out.add(invalidMessage(Unpooled.EMPTY_BUFFER,
                        new PrematureChannelClosureException("Connection closed before received headers")));
                resetNow();
                return;
            }

            // Check if the closure of the connection signifies the end of the content.
            boolean prematureClosure;
            if (isDecodingRequest() || chunked) {
                // The last request did not wait for a response.
                prematureClosure = true;
            } else {
                // Compare the length of the received content and the 'Content-Length' header.
                // If the 'Content-Length' header is absent, the length of the content is determined by the end of the
                // connection, so it is perfectly fine.
                prematureClosure = contentLength() > 0;
            }

            if (!prematureClosure) {
                out.add(LastHttpContent.EMPTY_LAST_CONTENT);
            }
            resetNow();
        }
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt instanceof HttpExpectationFailedEvent) {
            switch (currentState) {
            case READ_FIXED_LENGTH_CONTENT:
            case READ_CHUNK_SIZE:
                // If body bytes were already received (either still buffered, or already consumed by the decoder in
                // case the event arrives late, e.g. from a handler running on another executor) then the client did
                // not wait for the expectation to be answered and the body is on its way. Resetting here would cause
                // the rest of the body to be parsed as the start of a new request (request smuggling), so we keep
                // decoding and let the aggregator discard the content. The decoder resets itself once the end of the
                // body is reached.
                //
                // If nothing was received yet the client is most likely waiting for a response before sending the
                // body, so we reset in order to be able to decode the next request.
                if (!contentConsumed && !internalBuffer().isReadable()) {
                    reset();
                }
                break;
            case READ_VARIABLE_LENGTH_CONTENT:
                reset();
                break;
            default:
                break;
            }
        }
        super.userEventTriggered(ctx, evt);
    }

    protected boolean isContentAlwaysEmpty(HttpMessage msg) {
        if (msg instanceof HttpResponse) {
            HttpResponse res = (HttpResponse) msg;
            int code = res.status().code();

            // Correctly handle return codes of 1xx.
            //
            // See:
            //     - http://www.w3.org/Protocols/rfc2616/rfc2616-sec4.html Section 4.4
            //     - https://github.com/netty/netty/issues/222
            if (code >= 100 && code < 200) {
                // One exception: Hixie 76 websocket handshake response
                return !(code == 101 && !res.headers().contains(HttpHeaderNames.SEC_WEBSOCKET_ACCEPT)
                         && res.headers().contains(HttpHeaderNames.UPGRADE, HttpHeaderValues.WEBSOCKET, true));
            }

            switch (code) {
            case 204: case 304:
                return true;
            }
        }
        return false;
    }

    /**
     * Returns true if the server switched to a different protocol than HTTP/1.0 or HTTP/1.1, e.g. HTTP/2 or Websocket.
     * Returns false if the upgrade happened in a different layer, e.g. upgrade from HTTP/1.1 to HTTP/1.1 over TLS.
     */
    protected boolean isSwitchingToNonHttp1Protocol(HttpResponse msg) {
        if (msg.status().code() != HttpResponseStatus.SWITCHING_PROTOCOLS.code()) {
            return false;
        }
        String newProtocol = msg.headers().get(HttpHeaderNames.UPGRADE);
        return newProtocol == null ||
                !newProtocol.contains(HttpVersion.HTTP_1_0.text()) &&
                !newProtocol.contains(HttpVersion.HTTP_1_1.text());
    }

    /**
     * Resets the state of the decoder so that it is ready to decode a new message.
     * This method is useful for handling a rejected request with {@code Expect: 100-continue} header.
     */
    public void reset() {
        resetRequested = true;
    }

    private void resetNow() {
        HttpMessage message = this.message;
        this.message = null;
        name = null;
        value = null;
        clearContentLength();
        contentConsumed = false;
        lineParser.reset();
        headerParser.reset();
        trailer = null;
        if (!isDecodingRequest()) {
            HttpResponse res = (HttpResponse) message;
            if (res != null && isSwitchingToNonHttp1Protocol(res)) {
                currentState = State.UPGRADED;
                return;
            }
        }

        resetRequested = false;
        currentState = State.SKIP_CONTROL_CHARS;
    }

    private HttpMessage invalidMessage(ByteBuf in, Exception cause) {
        currentState = State.BAD_MESSAGE;

        // Advance the readerIndex so that ByteToMessageDecoder does not complain
        // when we produced an invalid message without consuming anything.
        in.skipBytes(in.readableBytes());

        if (message == null) {
            message = createInvalidMessage();
        }
        message.setDecoderResult(DecoderResult.failure(cause));

        HttpMessage ret = message;
        message = null;
        return ret;
    }

    private static void checkChunkExtensions(AppendableCharSequence line) {
        final int length = line.length();
        int extensionsStart = -1;
        for (int i = 0; i < length; i++) {
            if (line.charAtUnsafe(i) == ';') {
                extensionsStart = i;
                break;
            }
        }
        if (extensionsStart == -1) {
            return;
        }
        HttpChunkLineValidatingByteProcessor processor = new HttpChunkLineValidatingByteProcessor();
        for (int i = 0; i < length; i++) {
            // The line parser stores every octet as (char) (byte & 0xFF), so this cast restores the original octet.
            processor.process((byte) line.charAtUnsafe(i));
        }
        processor.finish();
    }

    private HttpContent invalidChunk(ByteBuf in, Exception cause) {
        currentState = State.BAD_MESSAGE;

        // Advance the readerIndex so that ByteToMessageDecoder does not complain
        // when we produced an invalid message without consuming anything.
        in.skipBytes(in.readableBytes());

        HttpContent chunk = new DefaultLastHttpContent(Unpooled.EMPTY_BUFFER);
        chunk.setDecoderResult(DecoderResult.failure(cause));
        message = null;
        trailer = null;
        return chunk;
    }

    /**
     * Skips the characters preceding the initial line.
     * <p>
     * When <em>strict line parsing</em> is enabled ({@code strictCRLFCheck != null}), only CR LF characters may
     * precede the initial line, and any other ISO control character found before it is rejected.
     * When <em>strict line parsing</em> is disabled, any ISO control and whitespace characters are ignored.
     * <p>
     * See <a href="https://datatracker.ietf.org/doc/html/rfc9112#section-2.2-6">RFC 9112 Section 2.2</a>.
     */
    private static boolean skipControlCharacters(ByteBuf buffer, Runnable strictCRLFCheck) {
        boolean skiped = false;
        final int wIdx = buffer.writerIndex();
        int rIdx = buffer.readerIndex();
        while (wIdx > rIdx) {
            int c = buffer.getUnsignedByte(rIdx++);
            if (strictCRLFCheck != null ? c != HttpConstants.CR && c != HttpConstants.LF
                    : !Character.isISOControl(c) && !Character.isWhitespace(c)) {
                rIdx--;
                skiped = true;
                break;
            }
        }
        buffer.readerIndex(rIdx);
        if (skiped && strictCRLFCheck != null && Character.isISOControl(buffer.getUnsignedByte(rIdx))) {
            // A non CR LF control character preceding the initial line.
            strictCRLFCheck.run();
        }
        return skiped;
    }

    private State readHeaders(ByteBuf buffer) {
        final HttpMessage message = this.message;
        final HttpHeaders headers = message.headers();

        AppendableCharSequence line = headerParser.parse(buffer, defaultStrictCRLFCheck);
        if (line == null) {
            return null;
        }
        if (line.length() > 0) {
            do {
                char firstChar = line.charAt(0);
                if (name != null && (firstChar == ' ' || firstChar == '\t')) {
                    //please do not make one line from below code
                    //as it breaks +XX:OptimizeStringConcat optimization
                    String trimmedLine = line.toString().trim();
                    String valueStr = String.valueOf(value);
                    value = valueStr + ' ' + trimmedLine;
                } else {
                    if (name != null) {
                        headers.add(name, value);
                    }
                    splitHeader(line);
                }

                line = headerParser.parse(buffer, defaultStrictCRLFCheck);
                if (line == null) {
                    return null;
                }
            } while (line.length() > 0);
        }

        // Add the last header.
        if (name != null) {
            headers.add(name, value);
        }
        // reset name and value fields
        name = null;
        value = null;

        List<String> values = headers.getAll(HttpHeaderNames.CONTENT_LENGTH);
        int contentLengthValuesCount = values.size();

        if (contentLengthValuesCount > 0) {
            // Guard against multiple Content-Length headers as stated in
            // https://tools.ietf.org/html/rfc7230#section-3.3.2:
            //
            // If a message is received that has multiple Content-Length header
            //   fields with field-values consisting of the same decimal value, or a
            //   single Content-Length header field with a field value containing a
            //   list of identical decimal values (e.g., "Content-Length: 42, 42"),
            //   indicating that duplicate Content-Length header fields have been
            //   generated or combined by an upstream message processor, then the
            //   recipient MUST either reject the message as invalid or replace the
            //   duplicated field-values with a single valid Content-Length field
            //   containing that decimal value prior to determining the message body
            //   length or forwarding the message.
            if (contentLengthValuesCount > 1 && message.protocolVersion() == HttpVersion.HTTP_1_1) {
                throw new IllegalArgumentException("Multiple Content-Length headers found");
            }
            contentLength = Long.parseLong(values.get(0));
        }

        if (isContentAlwaysEmpty(message)) {
            HttpUtil.setTransferEncodingChunked(message, false);
            return State.SKIP_CONTROL_CHARS;
        }
        boolean hasTransferEncoding = headers.contains(HttpHeaderNames.TRANSFER_ENCODING);
        if (hasTransferEncoding &&
                message.protocolVersion() != HttpVersion.HTTP_1_1 &&
                useRfc9112TransferEncoding) {
            // The Transfer-Encoding header is not permitted at all with HTTP protocols older than 1.1,
            // and such requests must be rejected.
            throw TRANSFER_ENCODING_NOT_ALLOWED;
        }
        boolean isTransferEncodingChunked = isTransferEncodingChunked(headers);
        // Unlike responses, requests without a final chunked coding cannot use connection close for framing.
        // See https://datatracker.ietf.org/doc/html/rfc9112#section-6.3-4
        if (hasTransferEncoding && !isTransferEncodingChunked && isDecodingRequest()) {
            throw new IllegalArgumentException("The final transfer coding must be chunked for HTTP requests");
        }
        if (isTransferEncodingChunked) {
            // Validate that chunked is the last encoding.
            // See https://datatracker.ietf.org/doc/html/rfc9112#name-message-body-length
            //
            // The "chunked must be the last encoding" rule (RFC 9112 6.1) is not specific to HTTP/1.1: whenever a
            // message is framed by chunked transfer coding, chunked must be the final coding. It must therefore not
            // be gated on protocolVersion(), as non-HTTP/1.1 messages carrying Transfer-Encoding may reach this point
            // when the PROP_RFC9112_TRANSFER_ENCODING system property is set to false.
            //
            // getAll(...) returns the values in the order in which the header lines were received.
            if (!isLastTransferEncodingChunked(headers.getAll(HttpHeaderNames.TRANSFER_ENCODING))) {
                throw new IllegalArgumentException(
                        "chunked must be the last encoding present in the Transfer-Encoding header");
            }
            if (message.protocolVersion() == HttpVersion.HTTP_1_1) {
                // See https://www.rfc-editor.org/rfc/rfc9112.html#section-6.1-15
                if (contentLengthValuesCount > 0) {
                    handleTransferEncodingChunkedWithContentLength(message);
                }
            }
            return State.READ_CHUNK_SIZE;
        }
        if (contentLength() >= 0) {
            return State.READ_FIXED_LENGTH_CONTENT;
        }
        return State.READ_VARIABLE_LENGTH_CONTENT;
    }

    /**
     * Returns {@code true} if {@code chunked} is one of the transfer codings listed in the
     * {@code Transfer-Encoding} header(s), which may hold a comma separated list of codings.
     */
    private static boolean isTransferEncodingChunked(HttpHeaders headers) {
        return headers.containsValue(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED, true);
    }

    /**
     * Returns {@code true} if {@code chunked} is the final transfer coding across all the given
     * {@code Transfer-Encoding} header field values (in the order in which they were received), and {@code false}
     * otherwise. Empty list elements are ignored.
     *
     * @throws IllegalArgumentException if the {@code chunked} transfer coding is applied more than once.
     */
    private static boolean isLastTransferEncodingChunked(List<String> transferEncodingFields) {
        boolean chunkedSeen = false;
        boolean lastChunked = false;
        int chunkedLength = HttpHeaderValues.CHUNKED.length();
        for (int i = 0; i < transferEncodingFields.size(); ++i) {
            String value = transferEncodingFields.get(i);
            int start = 0;
            while (start <= value.length()) {
                int comma = value.indexOf(',', start);
                int end = comma == -1 ? value.length() : comma;
                while (start < end && (value.charAt(start) == ' ' || value.charAt(start) == '\t')) {
                    ++start;
                }
                while (end > start && (value.charAt(end - 1) == ' ' || value.charAt(end - 1) == '\t')) {
                    --end;
                }
                if (start < end) {
                    lastChunked = end - start == chunkedLength &&
                            HttpHeaderValues.CHUNKED.regionMatches(true, 0, value, start, chunkedLength);
                    if (lastChunked) {
                        if (chunkedSeen) {
                            throw new IllegalArgumentException(
                                    "chunked transfer coding must not be applied more than once");
                        }
                        chunkedSeen = true;
                    }
                }
                if (comma == -1) {
                    break;
                }
                start = comma + 1;
            }
        }
        return lastChunked;
    }

    /**
     * Invoked when a message with both a "Transfer-Encoding: chunked" and a "Content-Length" header field is detected.
     * The default behavior is to throw a {@link ContentLengthNotAllowedException} exception, but this method could
     * be overridden to change the behavior (to, e.g., remove the {@code Content-Length} header value.
     * <p>
     * See: <a href="https://www.rfc-editor.org/rfc/rfc9112.html#section-6.1-15">RFC 9112, Section 6.1-15</a>.
     * <pre>
     *     A server MAY reject a request that contains both Content-Length and Transfer-Encoding
     *     or process such a request in accordance with the Transfer-Encoding alone.
     *     Regardless, the server MUST close the connection after responding to such a request
     *     to avoid the potential attacks.
     * </pre>
     * Since Netty itself cannot track the request/response pairing, it cannot guarantee that the connection is closed
     * immediately after the response is sent. As such, it is safer to immediately reject the request.
     * <p>
     * <strong>Note:</strong> RFC 7230 (the previous HTTP/1.1 RFC) allowed the {@code Content-Length} header to simply
     * be ignored, in the presence of a {@code Transfer-Encoding} header, but this practice is now obsolete
     * and considered unsafe.
     * The RFC 7230 behavior can be restored in the following ways:
     * <ul>
     *     <li>
     *         Process-wide, by setting the {@value PROP_RFC9112_TRANSFER_ENCODING} system property to {@code false}.
     *     </li>
     *     <li>
     *         Hard-coded for a specific decoder, by overriding this method with an implementation like the following:
     *         <pre>{@code
     * @Override
     * protected void handleTransferEncodingChunkedWithContentLength(HttpMessage message) {
     *     clearContentLength();
     *     message.headers().remove(HttpHeaderNames.CONTENT_LENGTH);
     * }
     *         }</pre>
     *     </li>
     * </ul>
     * <p>
     * <strong>Note:</strong> This method is only called for {@code HTTP/1.1} requests. Under the default
     * configuration, earlier HTTP protocol versions carrying a {@code Transfer-Encoding} header are rejected before
     * reaching this point. However, if the {@value PROP_RFC9112_TRANSFER_ENCODING} system property is set to
     * {@code false} (see above), that rejection does not happen - a non-{@code HTTP/1.1} message can then legitimately
     * carry {@code Transfer-Encoding} without being rejected for it, though this method specifically remains
     * {@code HTTP/1.1}-only and is not invoked for such messages.
     */
    @SuppressWarnings("unused")
    protected void handleTransferEncodingChunkedWithContentLength(HttpMessage message) {
        clearContentLength();
        if (useRfc9112TransferEncoding) {
            throw new ContentLengthNotAllowedException(
                    "Content-Length are not allowed in HTTP/1.1 messages that contains a Transfer-Encoding header.");
        } else {
            message.headers().remove(HttpHeaderNames.CONTENT_LENGTH);
            if (isDecodingRequest()) {
                HttpUtil.setKeepAlive(message, false);
            }
        }
    }

    protected final void clearContentLength() {
        contentLength = Long.MIN_VALUE;
    }

    private long contentLength() {
        if (contentLength == Long.MIN_VALUE) {
            contentLength = HttpUtil.getContentLength(message, -1L);
        }
        return contentLength;
    }

    private LastHttpContent readTrailingHeaders(ByteBuf buffer) {
        AppendableCharSequence line = headerParser.parse(buffer, defaultStrictCRLFCheck);
        if (line == null) {
            return null;
        }
        CharSequence lastHeader = null;
        if (line.length() > 0) {
            LastHttpContent trailer = this.trailer;
            if (trailer == null) {
                trailer = this.trailer = new DefaultLastHttpContent(Unpooled.EMPTY_BUFFER, validateHeaders);
            }
            do {
                char firstChar = line.charAt(0);
                if (lastHeader != null && (firstChar == ' ' || firstChar == '\t')) {
                    List<String> current = trailer.trailingHeaders().getAll(lastHeader);
                    if (!current.isEmpty()) {
                        int lastPos = current.size() - 1;
                        //please do not make one line from below code
                        //as it breaks +XX:OptimizeStringConcat optimization
                        String lineTrimmed = line.toString().trim();
                        String currentLastPos = current.get(lastPos);
                        current.set(lastPos, currentLastPos + lineTrimmed);
                    }
                } else {
                    splitHeader(line);
                    CharSequence headerName = name;
                    if (!HttpHeaderNames.CONTENT_LENGTH.contentEqualsIgnoreCase(headerName) &&
                        !HttpHeaderNames.TRANSFER_ENCODING.contentEqualsIgnoreCase(headerName) &&
                        !HttpHeaderNames.TRAILER.contentEqualsIgnoreCase(headerName)) {
                        trailer.trailingHeaders().add(headerName, value);
                    }
                    lastHeader = name;
                    // reset name and value fields
                    name = null;
                    value = null;
                }

                line = headerParser.parse(buffer, defaultStrictCRLFCheck);
                if (line == null) {
                    return null;
                }
            } while (line.length() > 0);

            this.trailer = null;
            return trailer;
        }

        return LastHttpContent.EMPTY_LAST_CONTENT;
    }

    protected abstract boolean isDecodingRequest();
    protected abstract HttpMessage createMessage(String[] initialLine) throws Exception;
    protected abstract HttpMessage createInvalidMessage();

    private static int getChunkSize(String hex) {
        final int length = hex.length();
        if (length == 0) { // Empty case - not allowed
            throw new NumberFormatException("Empty chunk size");
        }
        long result = 0;
        for (int i = 0; i < length; i++) {
            final int digit = StringUtil.decodeHexNibble(hex.charAt(i));
            if (digit == -1) {
                // Uncommon path:
                // We must either hit the chunk header line (implicit CRLF from the header line parser),
                // or a ';' character for chunk-extensions, or the "bad whitespace" allowed to precede ';'.
                char c = hex.charAt(i);
                int j = 0;
                while (c == HttpConstants.SP || c == HttpConstants.HT) { // Skip BWS
                    int index = i + (++j);
                    if (index >= length) {
                        throw new NumberFormatException("Invalid chunk size; expected extensions");
                    }
                    c = hex.charAt(index);
                }
                if (c == ';') {
                    if (i == 0) { // Empty case - not allowed
                        throw new NumberFormatException("Empty chunk size");
                    }
                    return (int) result;
                }
                // non-hex char fail-fast path
                throw new NumberFormatException("Invalid character in chunk size");
            }
            result *= 16;
            result += digit;
            if (result > Integer.MAX_VALUE) {
                throw new NumberFormatException("Chunk size overflow: " + result);
            }
        }
        return (int) result;
    }

    private String[] splitInitialLine(AppendableCharSequence sb) {
        int aStart;
        int aEnd;
        int bStart;
        int bEnd;
        int cStart;
        int cEnd;

        if (sb.length() > 0) {
            char lastChar = sb.charAtUnsafe(sb.length() - 1);
            if (isControlOrWhitespaceAsciiChar(lastChar)) {
                if (isDecodingRequest() || !isOWS(lastChar)) {
                    // There should no extra control or whitespace char in case of a request.
                    // In case of a response there might be a SP if there is no reason-phrase given.
                    // See
                    //  - https://datatracker.ietf.org/doc/html/rfc2616#section-5.1
                    //  - https://datatracker.ietf.org/doc/html/rfc9112#name-status-line
                    throw new IllegalArgumentException(
                            "Illegal character in request line: 0x" + Integer.toHexString(lastChar));
                }
            }
        }

        aStart = findNonSPLenient(sb, 0);
        aEnd = findSPLenient(sb, aStart);

        bStart = findNonSPLenient(sb, aEnd);
        bEnd = findSPLenient(sb, bStart);

        cStart = findNonSPLenient(sb, bEnd);
        cEnd = findEndOfString(sb);

        return new String[] {
                sb.subStringUnsafe(aStart, aEnd),
                sb.subStringUnsafe(bStart, bEnd),
                cStart < cEnd? sb.subStringUnsafe(cStart, cEnd) : "" };
    }

    private void splitHeader(AppendableCharSequence sb) {
        final int length = sb.length();
        int nameStart;
        int nameEnd;
        int colonEnd;
        int valueStart;
        int valueEnd;

        nameStart = findNonWhitespace(sb, 0, true);
        for (nameEnd = nameStart; nameEnd < length; nameEnd ++) {
            char ch = sb.charAt(nameEnd);
            // https://tools.ietf.org/html/rfc7230#section-3.2.4
            //
            // No whitespace is allowed between the header field-name and colon. In
            // the past, differences in the handling of such whitespace have led to
            // security vulnerabilities in request routing and response handling. A
            // server MUST reject any received request message that contains
            // whitespace between a header field-name and colon with a response code
            // of 400 (Bad Request). A proxy MUST remove any such whitespace from a
            // response message before forwarding the message downstream.
            if (ch == ':' ||
                    // In case of decoding a request we will just continue processing and header validation
                    // is done in the DefaultHttpHeaders implementation.
                    //
                    // In the case of decoding a response we will "skip" the whitespace.
                    (!isDecodingRequest() && isOWS(ch))) {
                break;
            }
        }

        if (nameEnd == length) {
            // There was no colon present at all.
            throw new IllegalArgumentException("No colon found");
        }

        for (colonEnd = nameEnd; colonEnd < length; colonEnd ++) {
            if (sb.charAt(colonEnd) == ':') {
                colonEnd ++;
                break;
            }
        }

        name = sb.subStringUnsafe(nameStart, nameEnd);
        valueStart = findNonWhitespace(sb, colonEnd, true);
        if (valueStart == length) {
            value = EMPTY_VALUE;
        } else {
            valueEnd = findEndOfString(sb);
            value = sb.subStringUnsafe(valueStart, valueEnd);
        }
    }

    private static int findNonWhitespace(AppendableCharSequence sb, int offset, boolean validateOWS) {
        for (int result = offset; result < sb.length(); ++result) {
            char c = sb.charAtUnsafe(result);
            if (!Character.isWhitespace(c)) {
                return result;
            } else if (validateOWS && !isOWS(c)) {
                // Only OWS is supported for whitespace
                throw new IllegalArgumentException("Invalid separator, only a single space or horizontal tab allowed," +
                        " but received a '" + c + "' (0x" + Integer.toHexString(c) + ")");
            }
        }
        return sb.length();
    }

    private static boolean isControlOrWhitespaceAsciiChar(char c) {
        return c < 0x80 && (Character.isISOControl(c) || Character.isWhitespace(c));
    }

    private static boolean isOWS(char ch) {
        return ch == ' ' || ch == (char) 0x09;
    }

    private static int findNonSPLenient(AppendableCharSequence sb, int offset) {
        for (int result = offset; result < sb.length(); ++result) {
            char c = sb.charAtUnsafe(result);
            // See https://tools.ietf.org/html/rfc7230#section-3.5
            if (isSPLenient(c)) {
                continue;
            }
            if (Character.isWhitespace(c)) {
                // Any other whitespace delimiter is invalid
                throw new IllegalArgumentException("Invalid separator");
            }
            return result;
        }
        return sb.length();
    }

    private static int findSPLenient(AppendableCharSequence sb, int offset) {
        for (int result = offset; result < sb.length(); ++result) {
            if (isSPLenient(sb.charAtUnsafe(result))) {
                return result;
            }
        }
        return sb.length();
    }

    private static boolean isSPLenient(char c) {
        // See https://tools.ietf.org/html/rfc7230#section-3.5
        return c == ' ' || c == (char) 0x09 || c == (char) 0x0B || c == (char) 0x0C || c == (char) 0x0D;
    }

    private static int findEndOfString(AppendableCharSequence sb) {
        for (int result = sb.length() - 1; result > 0; --result) {
            if (!Character.isWhitespace(sb.charAtUnsafe(result))) {
                return result + 1;
            }
        }
        return 0;
    }

    private static class HeaderParser implements ByteProcessor {
        private final AppendableCharSequence seq;
        private final int maxLength;
        private int size;
        private Runnable strictCRLFCheck;
        private boolean previousByteWasCR;

        HeaderParser(AppendableCharSequence seq, int maxLength) {
            this.seq = seq;
            this.maxLength = maxLength;
        }

        public AppendableCharSequence parse(ByteBuf buffer) {
            return parse(buffer, null);
        }

        public AppendableCharSequence parse(ByteBuf buffer, Runnable strictCRLFCheck) {
            final int oldSize = size;
            seq.reset();
            // The line is always scanned from the current readerIndex, so the CR tracking starts over as well.
            this.strictCRLFCheck = strictCRLFCheck;
            previousByteWasCR = false;
            int i = buffer.forEachByte(this);
            if (i == -1) {
                size = oldSize;
                return null;
            }
            buffer.readerIndex(i + 1);
            return seq;
        }

        public void reset() {
            size = 0;
        }

        @Override
        public boolean process(byte value) throws Exception {
            char nextByte = (char) (value & 0xFF);
            if (nextByte == HttpConstants.LF) {
                if (!previousByteWasCR && strictCRLFCheck != null) {
                    // A Line Feed that is not preceded by a Carriage Return.
                    strictCRLFCheck.run();
                }
                return false;
            }
            if (previousByteWasCR && strictCRLFCheck != null) {
                // A Carriage Return that is not immediately followed by a Line Feed.
                strictCRLFCheck.run();
            }
            previousByteWasCR = nextByte == HttpConstants.CR;
            if (previousByteWasCR) {
                return true;
            }

            if (++ size > maxLength) {
                // TODO: Respond with Bad Request and discard the traffic
                //    or close the connection.
                //       No need to notify the upstream handlers - just log.
                //       If decoding a response, just throw an exception.
                throw newException(maxLength);
            }

            seq.append(nextByte);
            return true;
        }

        protected TooLongFrameException newException(int maxLength) {
            return new TooLongFrameException("HTTP header is larger than " + maxLength + " bytes.");
        }
    }

    private static final class LineParser extends HeaderParser {

        LineParser(AppendableCharSequence seq, int maxLength) {
            super(seq, maxLength);
        }

        @Override
        public AppendableCharSequence parse(ByteBuf buffer, Runnable strictCRLFCheck) {
            reset();
            return super.parse(buffer, strictCRLFCheck);
        }

        @Override
        protected TooLongFrameException newException(int maxLength) {
            return new TooLongFrameException("An HTTP line is larger than " + maxLength + " bytes.");
        }
    }
}
