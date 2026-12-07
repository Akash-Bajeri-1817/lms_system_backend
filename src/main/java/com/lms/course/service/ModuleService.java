package com.lms.course.service;

import com.lms.course.dto.LessonRequest;
import com.lms.course.dto.LessonResponse;
import com.lms.course.dto.ModuleRequest;
import com.lms.course.dto.ModuleResponse;
import com.lms.course.dto.ReorderRequest;
import com.lms.course.entity.Course;
import com.lms.course.entity.Lesson;
import com.lms.course.entity.Module;
import com.lms.course.repository.CourseRepository;
import com.lms.course.repository.LessonRepository;
import com.lms.course.repository.ModuleRepository;
import com.lms.exception.BusinessValidationException;
import com.lms.exception.ResourceNotFoundException;
import com.lms.user.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Manages course modules and lessons with ownership enforcement and position ordering.
 */
@Service
@RequiredArgsConstructor
public class ModuleService {

    private final ModuleRepository moduleRepository;
    private final LessonRepository lessonRepository;
    private final CourseRepository courseRepository;
    private final CourseAccessHelper accessHelper;

    @Transactional
    public ModuleResponse createModule(Long courseId, ModuleRequest request) {
        User currentUser = accessHelper.getCurrentUser();
        Course course = findCourseOrThrow(courseId);
        accessHelper.assertCanManageCourse(course, currentUser);

        int position = (int) moduleRepository.countByCourseId(courseId);
        Module module = Module.builder()
                .course(course)
                .title(request.getTitle().trim())
                .description(trimOrNull(request.getDescription()))
                .position(position)
                .build();

        return accessHelper.toModuleResponse(moduleRepository.save(module), true);
    }

    @Transactional(readOnly = true)
    public List<ModuleResponse> getModulesByCourse(Long courseId) {
        Course course = findCourseOrThrow(courseId);
        boolean includeAllContentUrls = accessHelper.assertCanViewCourse(course);

        return moduleRepository.findByCourseIdOrderByPositionAsc(courseId)
                .stream()
                .map(module -> accessHelper.toModuleResponse(module, includeAllContentUrls))
                .toList();
    }

    @Transactional
    public ModuleResponse updateModule(Long moduleId, ModuleRequest request) {
        User currentUser = accessHelper.getCurrentUser();
        Module module = findModuleOrThrow(moduleId);
        accessHelper.assertCanManageCourse(module.getCourse(), currentUser);

        module.setTitle(request.getTitle().trim());
        module.setDescription(trimOrNull(request.getDescription()));

        return accessHelper.toModuleResponse(moduleRepository.save(module), true);
    }

    @Transactional
    public void deleteModule(Long moduleId) {
        User currentUser = accessHelper.getCurrentUser();
        Module module = findModuleOrThrow(moduleId);
        Course course = module.getCourse();
        accessHelper.assertCanManageCourse(course, currentUser);

        moduleRepository.delete(module);
        moduleRepository.flush();

        List<Module> remaining = moduleRepository.findByCourseIdOrderByPositionAsc(course.getId());
        for (int i = 0; i < remaining.size(); i++) {
            remaining.get(i).setPosition(i);
        }
        moduleRepository.saveAll(remaining);
    }

    @Transactional
    public List<ModuleResponse> reorderModules(Long courseId, ReorderRequest request) {
        User currentUser = accessHelper.getCurrentUser();
        Course course = findCourseOrThrow(courseId);
        accessHelper.assertCanManageCourse(course, currentUser);

        List<Module> modules = moduleRepository.findByCourseIdOrderByPositionAsc(courseId);
        Map<Long, Module> byId = modules.stream()
                .collect(Collectors.toMap(Module::getId, Function.identity()));

        validateExactIds(request.getOrderedIds(), byId.keySet(), "modules");

        for (int i = 0; i < request.getOrderedIds().size(); i++) {
            byId.get(request.getOrderedIds().get(i)).setPosition(i);
        }
        moduleRepository.saveAll(modules);

        return moduleRepository.findByCourseIdOrderByPositionAsc(courseId)
                .stream()
                .map(module -> accessHelper.toModuleResponse(module, true))
                .toList();
    }

    @Transactional
    public LessonResponse createLesson(Long moduleId, LessonRequest request) {
        User currentUser = accessHelper.getCurrentUser();
        Module module = findModuleOrThrow(moduleId);
        accessHelper.assertCanManageCourse(module.getCourse(), currentUser);

        int position = lessonRepository.findByModuleIdOrderByPositionAsc(moduleId).size();

        Lesson lesson = Lesson.builder()
                .module(module)
                .title(request.getTitle().trim())
                .description(trimOrNull(request.getDescription()))
                .contentUrl(trimOrNull(request.getContentUrl()))
                .type(request.getType())
                .duration(request.getDuration() != null ? request.getDuration() : 0)
                .position(position)
                .free(request.isFree())
                .build();

        return accessHelper.toLessonResponse(lessonRepository.save(lesson), true);
    }

    @Transactional
    public LessonResponse updateLesson(Long lessonId, LessonRequest request) {
        User currentUser = accessHelper.getCurrentUser();
        Lesson lesson = findLessonOrThrow(lessonId);
        accessHelper.assertCanManageCourse(lesson.getModule().getCourse(), currentUser);

        lesson.setTitle(request.getTitle().trim());
        lesson.setDescription(trimOrNull(request.getDescription()));
        lesson.setContentUrl(trimOrNull(request.getContentUrl()));
        lesson.setType(request.getType());
        lesson.setDuration(request.getDuration() != null ? request.getDuration() : 0);
        lesson.setFree(request.isFree());

        return accessHelper.toLessonResponse(lessonRepository.save(lesson), true);
    }

    @Transactional
    public void deleteLesson(Long lessonId) {
        User currentUser = accessHelper.getCurrentUser();
        Lesson lesson = findLessonOrThrow(lessonId);
        Module module = lesson.getModule();
        accessHelper.assertCanManageCourse(module.getCourse(), currentUser);

        lessonRepository.delete(lesson);
        lessonRepository.flush();

        List<Lesson> remaining = lessonRepository.findByModuleIdOrderByPositionAsc(module.getId());
        for (int i = 0; i < remaining.size(); i++) {
            remaining.get(i).setPosition(i);
        }
        lessonRepository.saveAll(remaining);
    }

    @Transactional
    public List<LessonResponse> reorderLessons(Long moduleId, ReorderRequest request) {
        User currentUser = accessHelper.getCurrentUser();
        Module module = findModuleOrThrow(moduleId);
        accessHelper.assertCanManageCourse(module.getCourse(), currentUser);

        List<Lesson> lessons = lessonRepository.findByModuleIdOrderByPositionAsc(moduleId);
        Map<Long, Lesson> byId = lessons.stream()
                .collect(Collectors.toMap(Lesson::getId, Function.identity()));

        validateExactIds(request.getOrderedIds(), byId.keySet(), "lessons");

        for (int i = 0; i < request.getOrderedIds().size(); i++) {
            byId.get(request.getOrderedIds().get(i)).setPosition(i);
        }
        lessonRepository.saveAll(lessons);

        return lessonRepository.findByModuleIdOrderByPositionAsc(moduleId)
                .stream()
                .map(lesson -> accessHelper.toLessonResponse(lesson, true))
                .toList();
    }

    private void validateExactIds(List<Long> orderedIds, java.util.Set<Long> expectedIds, String label) {
        if (orderedIds.size() != expectedIds.size()
                || new HashSet<>(orderedIds).size() != expectedIds.size()
                || !expectedIds.containsAll(orderedIds)) {
            throw new BusinessValidationException(
                    "Ordered IDs must exactly match all existing " + label
            );
        }
    }

    private Course findCourseOrThrow(Long courseId) {
        return courseRepository.findById(courseId)
                .orElseThrow(() -> new ResourceNotFoundException("Course not found"));
    }

    private Module findModuleOrThrow(Long moduleId) {
        return moduleRepository.findById(moduleId)
                .orElseThrow(() -> new ResourceNotFoundException("Module not found"));
    }

    private Lesson findLessonOrThrow(Long lessonId) {
        return lessonRepository.findById(lessonId)
                .orElseThrow(() -> new ResourceNotFoundException("Lesson not found"));
    }

    private String trimOrNull(String value) {
        return value == null ? null : value.trim();
    }
}
