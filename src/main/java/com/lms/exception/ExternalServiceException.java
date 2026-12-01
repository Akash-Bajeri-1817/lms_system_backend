package com.lms.exception;

import org.springframework.http.HttpStatus;

/**
 * Thrown when an external integration (S3, Elasticsearch, Payment Gateway) fails.
 */
public class ExternalServiceException extends LmsException {

    public ExternalServiceException(String message, Throwable cause) {
        super(HttpStatus.BAD_GATEWAY, message, cause);
    }

    public ExternalServiceException(String message) {
        super(HttpStatus.BAD_GATEWAY, message);
    }
}
