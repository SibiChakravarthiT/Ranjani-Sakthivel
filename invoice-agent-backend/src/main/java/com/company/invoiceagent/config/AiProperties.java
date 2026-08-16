package com.company.invoiceagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties bound to the {@code invoice.ai.*} prefix, controlling which
 * AI provider is used for document extraction. Provider-specific connection settings
 * (base URL, model, API key, timeout) are configured directly under {@code spring.ai.*}
 * and managed by Spring AI's auto-configuration.
 */
@Data
@ConfigurationProperties("invoice.ai")
public class AiProperties {
    private String provider = "claude";
}
