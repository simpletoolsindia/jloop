package com.jloop;

import com.jloop.tool.FileTools;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;

import org.springframework.ai.chat.client.ChatClient;

@SpringBootApplication
public class JloopApplication {

    public static void main(String[] args) {
        SpringApplication.run(JloopApplication.class, args);
    }

    @Bean
    ChatClient chatClient(ChatClient.Builder builder, FileTools fileTools) {
        ChatClient client = builder
                .defaultTools(fileTools)
                .build();
        LoggerFactory.getLogger(JloopApplication.class)
                .info("ChatClient configured with default tools: {}", fileTools.getClass().getSimpleName());
        return client;
    }
}