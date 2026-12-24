package com.faultlens.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.resilience.annotation.EnableResilientMethods;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableAsync
@EnableKafka
@EnableResilientMethods
@EnableScheduling
@SpringBootApplication(scanBasePackages = "com.faultlens")
@EntityScan(basePackages = {
        "com.faultlens.collector.model",
        "com.faultlens.processor.model",
        "com.faultlens.analyzer.model",
        "com.faultlens.api.model",
        "com.faultlens.api.oauth",
        "com.faultlens.api.workspace"
})
@EnableJpaRepositories(basePackages = {
        "com.faultlens.collector.repository",
        "com.faultlens.processor.repository",
        "com.faultlens.analyzer.repository",
        "com.faultlens.api.repository",
        "com.faultlens.api.oauth",
        "com.faultlens.api.workspace"
})
public class FaultLensApiApplication {
    /**
     * Starts the faultlens API application.
     */
    public static void main(String[] args) {
        SpringApplication.run(FaultLensApiApplication.class, args);
    }
}
