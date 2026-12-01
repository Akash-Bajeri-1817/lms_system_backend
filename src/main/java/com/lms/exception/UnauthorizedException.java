package com.lms.exception;

import org.springframework.http.HttpStatus;

/**
 * Thrown when authentication fails or credentials/tokens are invalid.
 */
public class UnauthorizedException extends LmsException {

    public UnauthorizedException(String message) {
        super(HttpStatus.UNAUTHORIZED, message);
    }
}
