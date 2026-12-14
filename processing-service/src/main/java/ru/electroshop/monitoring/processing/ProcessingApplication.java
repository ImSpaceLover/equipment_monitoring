package ru.electroshop.monitoring.processing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** processing-service: validity checks, minute aggregation, measurement storage, test result validation. */
@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
public class ProcessingApplication {
    public static void main(String[] args) {
        SpringApplication.run(ProcessingApplication.class, args);
    }
}
