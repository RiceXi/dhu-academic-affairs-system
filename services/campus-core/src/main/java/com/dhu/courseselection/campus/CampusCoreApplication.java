package com.dhu.courseselection.campus;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class CampusCoreApplication {

    public static void main(String[] args) {
        SpringApplication.run(CampusCoreApplication.class, args);
    }
}
