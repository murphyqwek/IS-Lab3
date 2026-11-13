package com.example.is.service;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ImportFaultInjector {
    private final int failAfterObjects;
    private final AtomicInteger remainingFailures;

    public ImportFaultInjector(@Value("${import.demo.fail-after-objects:-1}") int failAfterObjects,
                               @Value("${import.demo.failure-count:0}") int failureCount) {
        this.failAfterObjects = failAfterObjects;
        this.remainingFailures = new AtomicInteger(failureCount);
    }

    public void afterObject(int count) {
        if (failAfterObjects > 0 && count == failAfterObjects && remainingFailures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new IllegalStateException("Демонстрационный RuntimeException после вставки объектов");
        }
    }
}
