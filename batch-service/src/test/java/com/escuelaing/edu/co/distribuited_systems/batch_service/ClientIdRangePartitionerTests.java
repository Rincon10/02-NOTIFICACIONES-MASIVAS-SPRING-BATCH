package com.escuelaing.edu.co.distribuited_systems.batch_service;

import com.escuelaing.edu.co.distribuited_systems.batch_service.job.partition.ClientIdRangePartitioner;
import org.junit.jupiter.api.Test;
import org.springframework.batch.item.ExecutionContext;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIdRangePartitionerTests {

    @Test
    void coversWholeRangeWithoutGapsOrOverlap() {
        Map<String, ExecutionContext> partitions = new ClientIdRangePartitioner(1, 105, 4).partition(0);

        assertThat(partitions).hasSize(4);
        long expectedStart = 1;
        for (ExecutionContext context : partitions.values()) {
            assertThat(context.getLong(ClientIdRangePartitioner.MIN_ID)).isEqualTo(expectedStart);
            expectedStart = context.getLong(ClientIdRangePartitioner.MAX_ID) + 1;
        }
        assertThat(expectedStart).isEqualTo(106);
    }

    @Test
    void neverCreatesEmptyPartitions() {
        assertThat(new ClientIdRangePartitioner(1, 3, 8).partition(0)).hasSize(3);
    }
}
