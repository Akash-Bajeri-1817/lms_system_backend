package com.lms.exception;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerFallbackTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void untypedRuntimeException_isMappedTo500WithoutLeakingInternalMessage() {
        var response = handler.handleUnexpected(new RuntimeException("sensitive internal stack detail"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().getMessage()).isEqualTo("An unexpected internal error occurred");
    }

    @Test
    void usernameNotFound_isMappedTo401() {
        var response = handler.handleInvalidJwt(new UsernameNotFoundException("gone"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void dataIntegrityViolation_isMappedTo409() {
        var response = handler.handleDataIntegrity(new DataIntegrityViolationException("duplicate key"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }
}