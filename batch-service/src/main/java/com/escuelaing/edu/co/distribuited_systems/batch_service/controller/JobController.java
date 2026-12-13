package com.escuelaing.edu.co.distribuited_systems.batch_service.controller;

import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.JobLaunchRequest;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.JobStatusResponse;
import com.escuelaing.edu.co.distribuited_systems.batch_service.service.NotificationJobService;
import com.escuelaing.edu.co.distribuited_systems.batch_service.service.NotificationJobService.JobExecutionNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * API del job. El lanzamiento es asincrono: 202 = job aceptado, no correos enviados.
 * La entrega se mide con GET /api/jobs/{id} (writeCount) y con el conteo de Mailpit.
 */
@RestController
@RequestMapping("/api/jobs")
public class JobController {

    private final NotificationJobService jobService;

    public JobController(NotificationJobService jobService) {
        this.jobService = jobService;
    }

    @PostMapping("/notifications")
    public ResponseEntity<JobStatusResponse> launch(@RequestBody(required = false) JobLaunchRequest request)
            throws Exception {
        JobStatusResponse status = jobService.launch(request == null ? JobLaunchRequest.empty() : request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(status);
    }

    @GetMapping("/{executionId}")
    public JobStatusResponse status(@PathVariable long executionId) {
        return jobService.status(executionId);
    }

    @PostMapping("/{executionId}/restart")
    public ResponseEntity<JobStatusResponse> restart(@PathVariable long executionId) throws Exception {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(jobService.restart(executionId));
    }

    @ExceptionHandler(JobExecutionNotFoundException.class)
    public ResponseEntity<Map<String, String>> notFound(JobExecutionNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public ResponseEntity<Map<String, String>> badRequest(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
    }
}
