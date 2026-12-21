package lab.gateway.runtime;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import lab.gateway.http.ProblemResponseWriter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
@EnableConfigurationProperties(GatewayRuntimeProperties.class)
class RuntimeExceptionHandler {
    @ExceptionHandler(RunNotFoundException.class)
    void notFound(HttpServletRequest request, HttpServletResponse response) throws IOException {
        write(request, response, 404, "NOT_FOUND", "Run not found");
    }

    @ExceptionHandler(NoResourceFoundException.class)
    void noRoute(HttpServletRequest request, HttpServletResponse response) throws IOException {
        write(request, response, 404, "NOT_FOUND", "Route not found");
    }

    @ExceptionHandler(RuntimeConflictException.class)
    void conflict(RuntimeConflictException conflict, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        write(request, response, 409, "CONFLICT", conflict.getMessage());
    }

    @ExceptionHandler({ConstraintViolationException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class, MethodArgumentNotValidException.class,
            HandlerMethodValidationException.class})
    void invalid(HttpServletRequest request, HttpServletResponse response) throws IOException {
        write(request, response, 400, "INVALID_REQUEST", "Request does not match the contract");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    void method(HttpServletRequest request, HttpServletResponse response) throws IOException {
        write(request, response, 405, "INVALID_REQUEST", "Method is not supported");
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    void notAcceptable(HttpServletRequest request, HttpServletResponse response) throws IOException {
        write(request, response, 406, "INVALID_REQUEST", "Only application/json is produced");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    void unsupported(HttpServletRequest request, HttpServletResponse response) throws IOException {
        write(request, response, 415, "INVALID_REQUEST", "Only application/json is accepted");
    }

    private static void write(HttpServletRequest request, HttpServletResponse response, int status, String code,
                              String title) throws IOException {
        Object requestId = request.getAttribute(RuntimeAccessFilter.REQUEST_ID);
        response.reset();
        response.setHeader("Cache-Control", "no-store");
        ProblemResponseWriter.write(response, requestId instanceof String id ? id : UUID.randomUUID().toString(),
                status, code, title);
    }
}
