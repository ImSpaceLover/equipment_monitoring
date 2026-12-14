package ru.electroshop.monitoring.reports;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** report-service (A41, A42): diagnostic reports (JSON, PDF, DOCX) and work orders. */
@SpringBootApplication
public class ReportServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(ReportServiceApplication.class, args);
    }
}
