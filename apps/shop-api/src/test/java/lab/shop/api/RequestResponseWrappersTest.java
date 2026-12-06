package lab.shop.api;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

class RequestResponseWrappersTest {

    @Test
    @DisplayName("Хеширует пустой GET-запрос вместе с исходным query string")
    void hashesEmptyGetRequestIncludingQueryString() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        request.setQueryString("q=lamp&limit=2");

        HashingHttpServletRequestWrapper wrapped = new HashingHttpServletRequestWrapper(request, 1024);

        assertThat(wrapped.rawPathWithQuery()).isEqualTo("/api/v1/products?q=lamp&limit=2");
        assertThat(wrapped.finishAndGetHash()).isEqualTo(sha256("GET\n/api/v1/products?q=lamp&limit=2\n"));
    }

    @Test
    @DisplayName("Хеширует тело при чтении через InputStream и идемпотентно возвращает результат")
    void hashesBodyReadThroughInputStreamAndIsIdempotent() throws Exception {
        byte[] body = "{\"login\":\"buyer\",\"password\":\"secret\"}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setContent(body);

        HashingHttpServletRequestWrapper wrapped = new HashingHttpServletRequestWrapper(request, 1024);
        byte[] read = wrapped.getInputStream().readAllBytes();

        assertThat(read).isEqualTo(body);
        String expected = sha256("POST\n/api/v1/auth/login\n{\"login\":\"buyer\",\"password\":\"secret\"}");
        assertThat(wrapped.finishAndGetHash()).isEqualTo(expected);
        assertThat(wrapped.finishAndGetHash()).isEqualTo(expected);
    }

    @Test
    @DisplayName("Хеширует UTF-8 тело при чтении через Reader")
    void hashesBodyReadThroughReaderWithUtf8() throws Exception {
        String text = "{\"name\":\"Тест\"}";
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/register");
        request.setCharacterEncoding("UTF-8");
        request.setContent(text.getBytes(StandardCharsets.UTF_8));

        HashingHttpServletRequestWrapper wrapped = new HashingHttpServletRequestWrapper(request, 1024);
        String read = wrapped.getReader().readLine();

        assertThat(read).isEqualTo(text);
        assertThat(wrapped.finishAndGetHash())
                .isEqualTo(sha256("POST\n/api/v1/auth/register\n" + text));
    }

    @Test
    @DisplayName("Дочитывает остаток тела при частичном или отсутствующем чтении контроллером")
    void drainsUnreadRemainderWhenBodyWasPartiallyOrNotRead() throws Exception {
        byte[] body = "abcdefghij".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest partialRequest = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        partialRequest.setContent(body);

        HashingHttpServletRequestWrapper partialWrapped = new HashingHttpServletRequestWrapper(partialRequest, 1024);
        assertThat(partialWrapped.getInputStream().read()).isEqualTo('a');
        String expected = sha256("POST\n/api/v1/auth/login\nabcdefghij");
        assertThat(partialWrapped.finishAndGetHash()).isEqualTo(expected);

        MockHttpServletRequest unreadRequest = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        unreadRequest.setContent(body);
        HashingHttpServletRequestWrapper unreadWrapped = new HashingHttpServletRequestWrapper(unreadRequest, 1024);
        assertThat(unreadWrapped.finishAndGetHash()).isEqualTo(expected);
    }

    @Test
    @DisplayName("Возвращает null вместо req_hash при превышении лимита тела")
    void returnsNullHashWhenBodyExceedsLimitByContentLengthOrStream() throws Exception {
        MockHttpServletRequest oversizedByHeader = new MockHttpServletRequest("POST", "/api/v1/auth/login") {
            @Override
            public long getContentLengthLong() {
                return 17;
            }
        };
        HashingHttpServletRequestWrapper wrappedHeader = new HashingHttpServletRequestWrapper(oversizedByHeader, 16);
        assertThat(wrappedHeader.finishAndGetHash()).isNull();

        MockHttpServletRequest oversizedByStream = new MockHttpServletRequest("POST", "/api/v1/auth/login") {
            @Override
            public long getContentLengthLong() {
                return -1;
            }
        };
        oversizedByStream.setContent("0123456789abcdefX".getBytes(StandardCharsets.UTF_8));
        HashingHttpServletRequestWrapper wrappedStream = new HashingHttpServletRequestWrapper(oversizedByStream, 16);
        wrappedStream.getInputStream().readAllBytes();
        assertThat(wrappedStream.finishAndGetHash()).isNull();
    }

    @Test
    @DisplayName("Возвращает null вместо req_hash при ошибке чтения потока")
    void returnsNullHashOnIoFailure() {
        MockHttpServletRequest failingRequest = new MockHttpServletRequest("POST", "/api/v1/auth/login") {
            @Override
            public @NonNull ServletInputStream getInputStream() {
                return new ServletInputStream() {
                    @Override
                    public boolean isFinished() {
                        return false;
                    }

                    @Override
                    public boolean isReady() {
                        return true;
                    }

                    @Override
                    public void setReadListener(ReadListener readListener) {
                    }

                    @Override
                    public int read() throws IOException {
                        throw new IOException("connection reset");
                    }
                };
            }
        };

        HashingHttpServletRequestWrapper wrapped = new HashingHttpServletRequestWrapper(failingRequest, 1024);
        assertThat(wrapped.finishAndGetHash()).isNull();
    }

    @Test
    @DisplayName("Считает байты OutputStream/Writer и сбрасывает состояние при resetBuffer/reset")
    void countsOutputStreamAndWriterBytesAndHandlesResetSwitch() throws Exception {
        MockHttpServletResponse streamResponse = new MockHttpServletResponse();
        CountingHttpServletResponseWrapper streamWrapper = new CountingHttpServletResponseWrapper(streamResponse);
        streamWrapper.getOutputStream().write("hello".getBytes(StandardCharsets.UTF_8));
        streamWrapper.getOutputStream().write('!');
        assertThat(streamWrapper.bytesWritten()).isEqualTo(6);

        streamWrapper.resetBuffer();
        assertThat(streamWrapper.bytesWritten()).isZero();
        streamWrapper.getOutputStream().write("ok".getBytes(StandardCharsets.UTF_8));
        assertThat(streamWrapper.bytesWritten()).isEqualTo(2);

        // Имитация обработки 500: reset() после getOutputStream(), затем ProblemResponseWriter вызывает getWriter().
        streamWrapper.reset();
        streamWrapper.setCharacterEncoding("UTF-8");
        PrintWriter writer = streamWrapper.getWriter();
        writer.write("старый текст до сброса");
        streamWrapper.resetBuffer();
        assertThat(streamWrapper.bytesWritten()).isZero();

        String utf8Body = "{\"title\":\"Ошибка\"}";
        writer.write(utf8Body);
        assertThat(streamWrapper.bytesWritten()).isEqualTo(utf8Body.getBytes(StandardCharsets.UTF_8).length);
        assertThat(streamResponse.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(utf8Body);

        // После reset() закрытие старого PrintWriter не бросает NPE и не искажает счётчик нового ответа.
        streamWrapper.reset();
        writer.flush();
        writer.close();
        assertThat(streamWrapper.bytesWritten()).isZero();
    }

    private static String sha256(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
