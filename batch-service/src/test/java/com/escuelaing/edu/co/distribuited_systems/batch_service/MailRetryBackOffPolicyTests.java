package com.escuelaing.edu.co.distribuited_systems.batch_service;

import com.escuelaing.edu.co.distribuited_systems.batch_service.job.retry.MailRetryBackOffPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.retry.backoff.BackOffContext;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MailRetryBackOffPolicyTests {

    @Test
    void waitsHalfSecondThenDoublesUpToFiveSeconds() {
        List<Long> sleeps = new ArrayList<>();
        MailRetryBackOffPolicy policy = new MailRetryBackOffPolicy();
        policy.setSleeper(sleeps::add);

        BackOffContext context = policy.start(null);
        for (int i = 0; i < 6; i++) {
            policy.backOff(context);
        }

        assertThat(sleeps).containsExactly(500L, 1000L, 2000L, 4000L, 5000L, 5000L);
    }
}
