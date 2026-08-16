package com.company.invoiceagent;

import com.company.invoiceagent.config.AiProperties;
import com.company.invoiceagent.config.ApprovalApiProperties;
import com.company.invoiceagent.config.BusinessRulesProperties;
import com.company.invoiceagent.config.FileStorageProperties;
import com.company.invoiceagent.config.ParserProperties;
import com.company.invoiceagent.config.PromptProperties;
import com.company.invoiceagent.config.SecurityProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Entry point for the Invoice Processing Agent Spring Boot application.
 */
@SpringBootApplication
@EnableConfigurationProperties({BusinessRulesProperties.class, AiProperties.class, ApprovalApiProperties.class,
        ParserProperties.class, FileStorageProperties.class, SecurityProperties.class, PromptProperties.class})
public class InvoiceAgentApplication {

    /**
     * Bootstraps and starts the Spring application context.
     *
     * @param args command-line arguments
     */
    public static void main(String[] args) {
        SpringApplication.run(InvoiceAgentApplication.class, args);
    }
}
