package com.faultlens.api.security;

import com.faultlens.api.dto.ErrorEnvelope;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;
import tools.jackson.databind.ObjectMapper;

/** The error envelope for answers given in the filter chain, where no exception handler runs. */
final class SecurityErrors {
    private SecurityErrors() {
    }

    static void write(HttpServletResponse response, ObjectMapper objectMapper, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), ErrorEnvelope.of(code, message));
    }
}
