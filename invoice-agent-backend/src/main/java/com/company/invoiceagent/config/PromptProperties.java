package com.company.invoiceagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties bound to the {@code invoice.ai.prompts} prefix, pointing at the
 * directory holding the LLM prompt template files. These templates are version-controlled
 * in this repository (under {@code prompts/}, deployed alongside the jar rather than
 * packaged inside it) so wording changes go through the normal review/PR process, while
 * still being deployable without a full application rebuild.
 */
@Data
@ConfigurationProperties("invoice.ai.prompts")
public class PromptProperties {
    private String directory = "./prompts";
}
