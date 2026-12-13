package org.example.projectCom;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class ProjectComApplication {

    public static void main(String[] args) {
        SpringApplication.run(ProjectComApplication.class, args);
    }

}
