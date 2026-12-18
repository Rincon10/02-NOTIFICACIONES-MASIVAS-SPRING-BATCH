package com.escuelaing.edu.co.distribuited_systems.batch_service.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * Genera clientes sinteticos para las pruebas de carga (mismos volumenes que el benchmark:
 * 500, 2.000, 5.000, 20.000...). Los correos usan un dominio de prueba que Mailpit captura.
 */
@Service
public class ClientSeedService {

    private static final int INSERT_BATCH = 1_000;

    private final JdbcTemplate jdbcTemplate;

    public ClientSeedService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public long seed(int count, String domain, boolean reset) {
        if (reset) {
            jdbcTemplate.execute("TRUNCATE TABLE client RESTART IDENTITY");
        }
        List<Object[]> rows = new ArrayList<>(INSERT_BATCH);
        for (int i = 1; i <= count; i++) {
            rows.add(new Object[]{"Cliente " + i, "cliente" + i + "@" + domain});
            if (rows.size() == INSERT_BATCH) {
                insert(rows);
            }
        }
        insert(rows);
        return count();
    }

    public long count() {
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM client", Long.class);
        return total == null ? 0 : total;
    }

    /** Devuelve {min, max} de los ids, o null si la tabla esta vacia. */
    public long[] idRange() {
        return jdbcTemplate.query("SELECT MIN(id), MAX(id) FROM client", rs -> {
            rs.next();
            long min = rs.getLong(1);
            return rs.wasNull() ? null : new long[]{min, rs.getLong(2)};
        });
    }

    private void insert(List<Object[]> rows) {
        if (!rows.isEmpty()) {
            jdbcTemplate.batchUpdate("INSERT INTO client (name, email) VALUES (?, ?)", rows);
            rows.clear();
        }
    }
}
