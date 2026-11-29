package com.backoffice.backend.tenancy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The tenant scope must never outlive its block, leak to other threads, or bleed between concurrent work. */
class TenantContextTest {

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @AfterEach
    void clear() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void scopeIsRemovedEvenWhenWorkThrows() {
        assertThatThrownBy(() -> TenantContext.runAs(a, () -> {
            throw new IllegalStateException("boom");
        })).hasMessage("boom");
        assertThat(TenantContext.current()).isEqualTo(TenantContext.NO_TENANT);
    }

    @Test
    void nestedScopesRestoreTheOuterOne() {
        TenantContext.runAs(a, () -> {
            TenantContext.runAs(b, () -> assertThat(TenantContext.current()).isEqualTo(b));
            assertThat(TenantContext.current()).isEqualTo(a);
        });
        assertThat(TenantContext.current()).isEqualTo(TenantContext.NO_TENANT);
    }

    @Test
    void childThreadsDoNotInheritTheScope() throws Exception {
        List<UUID> seen = new CopyOnWriteArrayList<>();
        TenantContext.runAs(a, () -> {
            Thread t = new Thread(() -> seen.add(TenantContext.current()));
            t.start();
            try {
                t.join();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        assertThat(seen).containsExactly(TenantContext.NO_TENANT);
    }

    @Test
    void pooledThreadDoesNotKeepAPreviousTasksScope() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.submit(() -> TenantContext.runAs(a, () -> { })).get();
            UUID seenByNextTask = pool.submit(TenantContext::current).get();
            assertThat(seenByNextTask).isEqualTo(TenantContext.NO_TENANT);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentScopesDoNotInterfere() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<String> errors = new CopyOnWriteArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                UUID mine = UUID.randomUUID();
                pool.submit(() -> {
                    start.await();
                    for (int n = 0; n < 2_000; n++) {
                        TenantContext.runAs(mine, () -> {
                            if (!mine.equals(TenantContext.current())) {
                                errors.add("saw a foreign tenant");
                            }
                        });
                    }
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }
        assertThat(errors).isEmpty();
    }
}
