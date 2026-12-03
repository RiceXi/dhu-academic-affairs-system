package com.dhu.courseselection.campus;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class CampusCoreApplication {

    public static void main(String[] args) {
        SpringApplication.run(CampusCoreApplication.class, args);
    }
}
