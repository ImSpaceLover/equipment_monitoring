package ru.electroshop.monitoring.processing.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of processing (prefix "processing").
 *
 * @param testServiceUrl         base URL of test-service (env TEST_SERVICE_URL)
 * @param batchSize              measurement batch size
 * @param flushMs                measurement flush period
 * @param maxBuffer              bounded buffer of measurements kept while the database is unavailable
 * @param storageErrorIntervalS  STORAGE_ERROR is published at most once per this interval
 * @param bucketIdleS            a minute bucket is flushed after this many wall seconds without new values
 * @param referenceReloadMs      reload period of validity rules and channel references
 * @param testServiceRetries     attempts of the validation callback to test-service
 */
@ConfigurationProperties("processing")
public record ProcessingProperties(@DefaultValue("http://test-service:8082") String testServiceUrl,
                                   @DefaultValue("500") int batchSize,
                                   @DefaultValue("1000") long flushMs,
                                   @DefaultValue("100000") int maxBuffer,
                                   @DefaultValue("30") long storageErrorIntervalS,
                                   @DefaultValue("5") long bucketIdleS,
                                   @DefaultValue("60000") long referenceReloadMs,
                                   @DefaultValue("5") int testServiceRetries) {
}
