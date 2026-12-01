package com.lms.exception;

import org.springframework.http.HttpStatus;

/**
 * Thrown when an authenticated user lacks ownership or permission for a resource.
 */
public class ForbiddenOperationException extends LmsException {

    public ForbiddenOperationException(String message) {
        super(HttpStatus.FORBIDDEN, message);
    }
}
