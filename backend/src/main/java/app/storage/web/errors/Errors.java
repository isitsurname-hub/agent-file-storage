package app.storage.web.errors;

import app.storage.access.Failure;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public final class Errors {
    public static void send(HttpServletResponse response, Failure failure) throws IOException {
        if (response.isCommitted()) return;
        response.setStatus(failure.status);
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        response.getOutputStream().write(("{\"code\":\"" + failure.code + "\"}")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @ExceptionHandler(app.storage.operations.Moves.Changed.class)
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CONFLICT)
    Object changed(app.storage.operations.Moves.Changed ex) {
        return java.util.Map.of("code", ex.code, "preview", ex.preview);
    }

    @ExceptionHandler(Exception.class)
    void handle(Exception ex, HttpServletResponse response) throws IOException {
        Failure result = switch (ex) {
            case Failure f -> f;
            case org.springframework.web.method.annotation.MethodArgumentTypeMismatchException _ -> Failure.invalid();
            case org.springframework.http.converter.HttpMessageNotReadableException _ -> Failure.invalid();
            case ErrorResponse error when error.getStatusCode().value() == 415 -> new Failure(415, "MEDIA_TYPE");
            case ErrorResponse error when error.getStatusCode().is4xxClientError() -> Failure.invalid();
            default -> Failure.unavailable();
        };
        if (!response.isCommitted()) {
            response.resetBuffer();
            response.setContentLengthLong(-1);
            response.setHeader("Content-Disposition", null);
            response.setHeader("ETag", null);
            send(response, result);
        }
    }
}
