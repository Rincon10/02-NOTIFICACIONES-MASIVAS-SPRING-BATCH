package com.escuelaing.edu.co.distribuited_systems.batch_service.job;

import org.springframework.batch.core.partition.support.Partitioner;
import org.springframework.batch.item.ExecutionContext;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Divide el rango de ids [minId, maxId] en {@code gridSize} sub-rangos contiguos.
 * Cada sub-rango es una particion que procesa un hilo (o, en particionado remoto, otro nodo).
 * El gridSize se toma de los parametros del job, no del argumento del framework, para poder
 * variarlo por ejecucion durante el benchmark.
 */
public class ClientIdRangePartitioner implements Partitioner {

    public static final String MIN_ID = "minId";
    public static final String MAX_ID = "maxId";

    private final long minId;
    private final long maxId;
    private final int gridSize;

    public ClientIdRangePartitioner(long minId, long maxId, int gridSize) {
        if (maxId < minId) {
            throw new IllegalArgumentException("maxId (" + maxId + ") < minId (" + minId + ")");
        }
        this.minId = minId;
        this.maxId = maxId;
        this.gridSize = Math.max(1, gridSize);
    }

    @Override
    public Map<String, ExecutionContext> partition(int ignored) {
        long total = maxId - minId + 1;
        long size = (total + gridSize - 1) / gridSize;
        Map<String, ExecutionContext> partitions = new LinkedHashMap<>();
        long start = minId;
        for (int i = 0; start <= maxId; i++) {
            long end = Math.min(start + size - 1, maxId);
            ExecutionContext context = new ExecutionContext();
            context.putLong(MIN_ID, start);
            context.putLong(MAX_ID, end);
            partitions.put("partition" + i, context);
            start = end + 1;
        }
        return partitions;
    }
}
