package com.escuelaing.edu.co.distribuited_systems.batch_service.controller;

import com.escuelaing.edu.co.distribuited_systems.batch_service.service.ClientSeedService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/clients")
public class ClientController {

    private static final int MAX_SEED = 1_000_000;

    private final ClientSeedService clientSeedService;

    public ClientController(ClientSeedService clientSeedService) {
        this.clientSeedService = clientSeedService;
    }

    /** Ej.: POST /api/clients/seed?count=20000 (por defecto reemplaza los clientes existentes). */
    @PostMapping("/seed")
    public ResponseEntity<Map<String, Object>> seed(@RequestParam int count,
                                                    @RequestParam(defaultValue = "mailpit.test") String domain,
                                                    @RequestParam(defaultValue = "true") boolean reset) {
        if (count < 1 || count > MAX_SEED) {
            return ResponseEntity.badRequest().body(Map.of("error", "count debe estar entre 1 y " + MAX_SEED));
        }
        long total = clientSeedService.seed(count, domain, reset);
        return ResponseEntity.ok(Map.of("inserted", count, "total", total));
    }

    @GetMapping("/count")
    public Map<String, Long> count() {
        return Map.of("total", clientSeedService.count());
    }
}
