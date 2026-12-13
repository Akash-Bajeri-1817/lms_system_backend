package com.lms.course.entity;

/**
 * Tracks lifecycle status of uploaded lesson media (videos and document attachments).
 */
public enum MediaStatus {
    NONE,
    PROCESSING,
    READY,
    FAILED
}
