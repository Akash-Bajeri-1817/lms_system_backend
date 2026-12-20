package com.lms.media.service;

import com.lms.course.entity.Course;
import com.lms.course.entity.Lesson;
import com.lms.course.entity.MediaStatus;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.LessonRepository;
import com.lms.course.service.CourseAccessHelper;
import com.lms.exception.ResourceNotFoundException;
import com.lms.media.producer.VideoEventProducer;
import com.lms.user.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Executes short database transactions for media authorization and metadata persistence around S3 uploads.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaMetadataService {

    private final CourseRepository courseRepository;
    private final LessonRepository lessonRepository;
    private final CourseAccessHelper courseAccessHelper;
    private final VideoEventProducer videoEventProducer;

    @Transactional(readOnly = true)
    public void authorizeThumbnailUpload(Long courseId) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Course course = courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
        courseAccessHelper.assertCanManageCourse(course, currentUser);
    }

    @Transactional(readOnly = true)
    public void authorizeLessonMediaUpload(Long lessonId) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Lesson lesson = lessonRepository.findWithCourseById(lessonId)
                .orElseThrow(() -> new ResourceNotFoundException("Lesson not found"));
        courseAccessHelper.assertCanManageCourse(lesson.getModule().getCourse(), currentUser);
    }

    @Transactional
    public String saveThumbnailKey(Long courseId, String newKey) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Course course = courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
        courseAccessHelper.assertCanManageCourse(course, currentUser);

        String previousKey = course.getThumbnailUrl();
        course.setThumbnailUrl(newKey);
        courseRepository.save(course);
        return previousKey;
    }

    @Transactional
    public void markVideoProcessing(Long lessonId, String newKey, String originalFilename) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Lesson lesson = lessonRepository.findWithCourseById(lessonId)
                .orElseThrow(() -> new ResourceNotFoundException("Lesson not found"));
        courseAccessHelper.assertCanManageCourse(lesson.getModule().getCourse(), currentUser);

        lesson.setContentUrl(null);
        lesson.setMediaStatus(MediaStatus.PROCESSING);
        lessonRepository.save(lesson);

        schedulePostCommit(() -> {
            videoEventProducer.publishVideoUploaded(lessonId, newKey, originalFilename);
            log.info("Video uploaded and transcoding event published for lesson: {}", lessonId);
        });
    }

    @Transactional
    public String saveAttachmentKey(Long lessonId, String newKey) {
        User currentUser = courseAccessHelper.getCurrentUser();
        Lesson lesson = lessonRepository.findWithCourseById(lessonId)
                .orElseThrow(() -> new ResourceNotFoundException("Lesson not found"));
        courseAccessHelper.assertCanManageCourse(lesson.getModule().getCourse(), currentUser);

        String previousKey = lesson.getContentUrl();
        lesson.setContentUrl(newKey);
        lesson.setMediaStatus(MediaStatus.READY);
        lessonRepository.save(lesson);
        return previousKey;
    }

    private void schedulePostCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }
}
