package com.company.invoiceagent.service;

import com.company.invoiceagent.config.PromptProperties;
import com.company.invoiceagent.exception.ToolExecutionException;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Reads LLM prompt template files from the configured external directory, fresh from
 * disk on every call. Deploying an updated, reviewed template is then a matter of
 * syncing that directory and restarting the app, not rebuilding the jar.
 */
@Service
public class PromptTemplateService {
    private final Path promptsDirectory;

    public PromptTemplateService(PromptProperties properties) {
        this.promptsDirectory = Path.of(properties.getDirectory());
    }

    /** Reads a prompt template by file name, relative to the configured prompts directory. */
    public String load(String fileName) {
        Path file = promptsDirectory.resolve(fileName);
        try {
            return Files.readString(file);
        } catch (IOException ex) {
            throw new ToolExecutionException("PromptTemplateService",
                    "Could not read prompt template: " + file, ex);
        }
    }
}
