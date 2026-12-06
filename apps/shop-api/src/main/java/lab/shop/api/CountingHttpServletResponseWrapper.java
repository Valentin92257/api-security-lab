package lab.shop.api;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Считает размер тела ответа в байтах без буферизации тела в памяти.
 */
public class CountingHttpServletResponseWrapper extends HttpServletResponseWrapper {

    private CountingServletOutputStream countingStream;
    private PrintWriter countingWriter;

    public CountingHttpServletResponseWrapper(HttpServletResponse response) {
        super(response);
    }

    @Override
    public ServletOutputStream getOutputStream() throws IOException {
        if (countingWriter != null) {
            throw new IllegalStateException("Для этого ответа уже был вызван getWriter()");
        }
        if (countingStream == null) {
            countingStream = new CountingServletOutputStream(super.getOutputStream());
        }
        return countingStream;
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        if (countingStream != null && countingWriter == null) {
            throw new IllegalStateException("Для этого ответа уже был вызван getOutputStream()");
        }
        if (countingWriter == null) {
            countingStream = new CountingServletOutputStream(super.getOutputStream());
            countingWriter = new PrintWriter(new DirectCountingWriter(countingStream, resolveCharset()));
        }
        return countingWriter;
    }

    @Override
    public void resetBuffer() {
        super.resetBuffer();
        if (countingStream != null) {
            countingStream.resetCount();
        }
    }

    @Override
    public void reset() {
        super.reset();
        countingStream = null;
        countingWriter = null;
    }

    public long bytesWritten() {
        return countingStream != null ? countingStream.bytesWritten() : 0L;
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

    @RequiredArgsConstructor
    private static final class CountingServletOutputStream extends ServletOutputStream {

        private final ServletOutputStream delegate;
        private long bytesWritten;

        long bytesWritten() {
            return bytesWritten;
        }

        void resetCount() {
            bytesWritten = 0L;
        }

        @Override
        public void write(int b) throws IOException {
            delegate.write(b);
            ++bytesWritten;
        }

        @Override
        public void write(byte @NonNull [] b, int off, int len) throws IOException {
            delegate.write(b, off, len);
            bytesWritten += len;
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            delegate.setWriteListener(writeListener);
        }
    }

    @RequiredArgsConstructor
    private static final class DirectCountingWriter extends Writer {

        private final CountingServletOutputStream out;
        private final Charset charset;

        @Override
        public void write(char @NonNull [] cbuf, int off, int len) throws IOException {
            if (len <= 0) {
                return;
            }
            byte[] encoded = new String(cbuf, off, len).getBytes(charset);
            out.write(encoded, 0, encoded.length);
        }

        @Override
        public void write(@NonNull String str, int off, int len) throws IOException {
            if (len <= 0) {
                return;
            }
            byte[] encoded = str.substring(off, off + len).getBytes(charset);
            out.write(encoded, 0, encoded.length);
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }
}
