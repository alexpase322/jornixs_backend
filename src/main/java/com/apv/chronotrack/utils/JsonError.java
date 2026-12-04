package com.apv.chronotrack.utils;

import com.apv.chronotrack.exception.ApiException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** The {message, code} body of an {@link ApiException}, for the filters, where no exception handler runs. */
public final class JsonError {

    private JsonError() {
    }

    /** The message and the code are fixed texts with nothing to escape. */
    public static void write(HttpServletResponse response, ApiException error) throws IOException {
        response.setStatus(error.getStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"message\":\"" + error.getMessage() + "\",\"code\":\"" + error.getCode() + "\"}");
    }
}
