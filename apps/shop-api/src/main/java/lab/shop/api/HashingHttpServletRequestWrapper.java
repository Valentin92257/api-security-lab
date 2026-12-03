package lab.shop.api;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Потоково пропускает байты тела запроса через SHA-256 без буферизации тела в памяти.
 * Вычисляет {@code req_hash = sha256(method + "\n" + rawPathWithQuery + "\n" + rawBody)}.
 */
public class HashingHttpServletRequestWrapper extends HttpServletRequestWrapper {

    private static final int DRAIN_BUFFER_SIZE = 4096;

    private final String rawPathWithQuery;
    private final int maxBodyBytes;
    private final MessageDigest digest;
    private long bodyBytesRead;
    private boolean bodyTooLarge;
    private boolean ioFailed;
    private boolean eofReached;
    private boolean finished;
    private String cachedHash;
    private HashingServletInputStream inputStream;
    private BufferedReader reader;

    public HashingHttpServletRequestWrapper(HttpServletRequest request, int maxBodyBytes) {
        super(request);
        if (maxBodyBytes < 0) {
            throw new IllegalArgumentException("maxBodyBytes не может быть отрицательным");
        }
        this.maxBodyBytes = maxBodyBytes;
        this.rawPathWithQuery = buildRawPathWithQuery(request);
        if (request.getContentLengthLong() > maxBodyBytes) {
            this.bodyTooLarge = true;
            this.digest = null;
        } else {
            this.digest = sha256();
            String method = request.getMethod() == null ? "" : request.getMethod().toUpperCase(Locale.ROOT);
            this.digest.update((method + "\n" + rawPathWithQuery + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    public String rawPathWithQuery() {
        return rawPathWithQuery;
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
        if (reader != null) {
            throw new IllegalStateException("Для этого запроса уже был вызван getReader()");
        }
        if (inputStream == null) {
            inputStream = new HashingServletInputStream(super.getInputStream());
        }
        return inputStream;
    }

    @Override
    public BufferedReader getReader() throws IOException {
        if (inputStream != null && reader == null) {
            throw new IllegalStateException("Для этого запроса уже был вызван getInputStream()");
        }
        if (reader == null) {
            inputStream = new HashingServletInputStream(super.getInputStream());
            reader = new BufferedReader(new InputStreamReader(inputStream, resolveCharset()));
        }
        return reader;
    }

    /**
     * Дочитывает непрочитанный остаток тела в пределах {@code maxBodyBytes} и возвращает SHA-256
     * в нижнем регистре hex, либо {@code null}, если тело превысило лимит или не удалось прочитать его полностью.
     */
    public String finishAndGetHash() {
        if (finished) {
            return cachedHash;
        }
        finished = true;
        if (bodyTooLarge || ioFailed || digest == null) {
            return null;
        }
        if (!eofReached) {
            drainRemainingBody();
        }
        if (bodyTooLarge || ioFailed) {
            return null;
        }
        cachedHash = HexFormat.of().formatHex(digest.digest());
        return cachedHash;
    }

    private void drainRemainingBody() {
        try {
            ServletInputStream stream = inputStream != null
                    ? inputStream
                    : (inputStream = new HashingServletInputStream(super.getInputStream()));
            byte[] buffer = new byte[DRAIN_BUFFER_SIZE];
            int read;
            do {
                read = stream.read(buffer);
            } while (read != -1 && !eofReached && !bodyTooLarge);
        } catch (IOException | RuntimeException _) {
            ioFailed = true;
        }
    }

    private void recordSingleByte(int b) {
        if (b == -1) {
            eofReached = true;
            return;
        }
        if (bodyTooLarge || digest == null) {
            return;
        }
        if (++bodyBytesRead > maxBodyBytes) {
            bodyTooLarge = true;
            return;
        }
        digest.update((byte) b);
    }

    private void recordBytes(byte[] buffer, int offset, int length) {
        if (length == -1) {
            eofReached = true;
            return;
        }
        if (length == 0 || bodyTooLarge || digest == null) {
            return;
        }
        bodyBytesRead += length;
        if (bodyBytesRead > maxBodyBytes) {
            bodyTooLarge = true;
            return;
        }
        digest.update(buffer, offset, length);
    }

    private Charset resolveCharset() {
        String encoding = getCharacterEncoding();
        if (encoding == null || encoding.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(encoding);
        } catch (IllegalArgumentException _) {
            return StandardCharsets.UTF_8;
        }
    }

    private static String buildRawPathWithQuery(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String path = (uri == null || uri.isEmpty()) ? "/" : uri;
        String query = request.getQueryString();
        return query == null ? path : path + "?" + query;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Алгоритм SHA-256 недоступен", e);
        }
    }

    @RequiredArgsConstructor
    private final class HashingServletInputStream extends ServletInputStream {

        private final ServletInputStream delegate;

        @Override
        public int read() throws IOException {
            try {
                int value = delegate.read();
                recordSingleByte(value);
                return value;
            } catch (IOException e) {
                ioFailed = true;
                throw e;
            }
        }

        @Override
        public int read(byte @NonNull [] b, int off, int len) throws IOException {
            try {
                int count = delegate.read(b, off, len);
                recordBytes(b, off, count);
                return count;
            } catch (IOException e) {
                ioFailed = true;
                throw e;
            }
        }

        @Override
        public boolean isFinished() {
            return eofReached || delegate.isFinished();
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            delegate.setReadListener(readListener);
        }
    }
}
