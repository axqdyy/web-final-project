package com.adx.ecommerce;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@EnableScheduling
@SpringBootApplication
public class EcommerceApplication {
    public static void main(String[] args) throws IOException {
        Files.createDirectories(Path.of("data", "ecommerce"));
        SpringApplication.run(EcommerceApplication.class, args);
    }
}
