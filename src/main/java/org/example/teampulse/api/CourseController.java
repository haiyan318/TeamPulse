package org.example.teampulse.api;

import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.collaboration.ProjectService;
import org.example.teampulse.application.collaboration.ProjectService.*;
import org.example.teampulse.domain.Course;
import org.example.teampulse.domain.Project;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
public class CourseController {
    private final ProjectService service;

    public CourseController(ProjectService service) {
        this.service = service;
    }

    @GetMapping("/courses")
    public ApiResponse<Page<Course>> courses(@AuthenticationPrincipal AccountProfile user,
            @RequestParam(defaultValue = "1") int pageNum, @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.of("OK", "课程列表", service.courses(user, pageNum, pageSize));
    }

    @PostMapping("/courses")
    public ApiResponse<Course> createCourse(@AuthenticationPrincipal AccountProfile user, @RequestBody CourseInput input) {
        return ApiResponse.of("OK", "课程已创建", service.saveCourse(user, null, input));
    }

    @PutMapping("/courses/{id}")
    public ApiResponse<Course> updateCourse(@AuthenticationPrincipal AccountProfile user,
            @PathVariable long id, @RequestBody CourseInput input) {
        return ApiResponse.of("OK", "课程已更新", service.saveCourse(user, id, input));
    }

    @GetMapping("/courses/{courseId}/projects")
    public ApiResponse<Page<Project>> projects(@AuthenticationPrincipal AccountProfile user,
            @PathVariable long courseId, @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.of("OK", "项目列表", service.projects(user, courseId, pageNum, pageSize));
    }

    @PostMapping("/courses/{courseId}/projects")
    public ApiResponse<Project> create(@AuthenticationPrincipal AccountProfile user,
            @PathVariable long courseId, @RequestBody ProjectInput input) {
        return ApiResponse.of("OK", "项目已创建", service.create(user, courseId, input));
    }

    @GetMapping("/projects/{id}")
    public ApiResponse<Project> detail(@AuthenticationPrincipal AccountProfile user, @PathVariable long id) {
        return ApiResponse.of("OK", "项目详情", service.detail(user, id));
    }

    @PutMapping("/projects/{id}")
    public ApiResponse<Project> update(@AuthenticationPrincipal AccountProfile user,
            @PathVariable long id, @RequestBody ProjectInput input) {
        return ApiResponse.of("OK", "项目已更新", service.update(user, id, input));
    }

    public record Version(long version) {}

    @PostMapping("/projects/{id}/close")
    public ApiResponse<Project> close(@AuthenticationPrincipal AccountProfile user,
            @PathVariable long id, @RequestBody Version input) {
        return ApiResponse.of("OK", "项目已关闭", service.close(user, id, input.version()));
    }
}
