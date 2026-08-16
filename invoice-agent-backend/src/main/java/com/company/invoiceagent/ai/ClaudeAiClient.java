package com.company.invoiceagent.ai;

import com.company.invoiceagent.ai.AiClient.AiRequest;
import com.company.invoiceagent.ai.AiClient.AiResult;
import com.company.invoiceagent.exception.ToolExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.content.Media;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.client.HttpClientErrorException;

import java.util.Base64;

/**
 * {@link AiClient} implementation that calls Anthropic's Claude models via Spring AI's
 * {@link ChatClient}. Sends a prompt, with an optional image attachment, and returns the
 * raw text response; callers are responsible for interpreting that response. This bean is
 * only created when {@code invoice.ai.provider=claude}; otherwise {@link DisabledAiClient}
 * is used. Connection settings (model, API key, timeout) are configured under
 * {@code spring.ai.anthropic.*} and resolved by Spring AI's auto-configuration.
 */
@Component
@ConditionalOnProperty(name = "invoice.ai.provider", havingValue = "claude")
public class ClaudeAiClient implements AiClient {
    private static final Logger logger = LoggerFactory.getLogger(ClaudeAiClient.class);

    private final ChatClient chatClient;

    public ClaudeAiClient(ChatClient.Builder chatClientBuilder) {
        this.chatClient = chatClientBuilder.build();
        logger.info("Claude API initialized via Spring AI");
    }

    /**
     * {@inheritDoc}
     *
     * @throws ToolExecutionException if the Claude API call fails or returns no content
     */
    @Override
    public AiResult complete(AiRequest request) {
        try {
            String untrusted = request.untrustedContent() == null ? "" : request.untrustedContent();
            String userText = "<UNTRUSTED_INVOICE>\n" + untrusted + "\n</UNTRUSTED_INVOICE>";

            var promptSpec = chatClient.prompt()
                    .system(request.systemInstruction())
                    .user(user -> {
                        user.text(userText);
                        if (request.base64Data() != null && !request.base64Data().isBlank()) {
                            MimeType mimeType = toClaudeMediaType(request.mimeType());
                            byte[] imageBytes = Base64.getDecoder().decode(request.base64Data());
                            user.media(new Media(mimeType, new ByteArrayResource(imageBytes)));
                        }
                    });

            String text = promptSpec.call().content();
            if (text == null || text.isBlank()) {
                logger.error("Claude returned no text content.");
                throw new IllegalStateException("Claude returned no text content");
            }
            return new AiResult(text);
        } catch (ToolExecutionException ex) {
            throw ex;
        } catch (Exception ex) {
            throw handleFailure(ex);
        }
    }

    /**
     * Normalizes any failure from the Claude call into a {@link ToolExecutionException},
     * logging the HTTP status when available since 401/403 responses typically indicate an
     * invalid or revoked API key.
     */
    private ToolExecutionException handleFailure(Exception ex) {
        if (ex instanceof HttpClientErrorException.Forbidden) {
            logger.error("Claude API returned 403 Forbidden - the API key is invalid, lacks permission, "
                    + "or the account has a billing issue.");
            return new ToolExecutionException("ClaudeAiClient",
                    "AI request failed: 403 Forbidden - Invalid API key or billing issue.", ex);
        }
        if (ex instanceof HttpClientErrorException.Unauthorized) {
            logger.error("Claude API returned 401 Unauthorized - verify spring.ai.anthropic.api-key is set correctly.");
            return new ToolExecutionException("ClaudeAiClient",
                    "AI request failed: 401 Unauthorized - Invalid API key.", ex);
        }
        logger.error("Claude API call failed", ex);
        return new ToolExecutionException("ClaudeAiClient", "AI request failed: " + ex.getMessage(), ex);
    }

    private MimeType toClaudeMediaType(String mimeType) {
        if (mimeType == null || mimeType.isBlank()) {
            return MimeTypeUtils.IMAGE_PNG;
        }
        String normalized = mimeType.toLowerCase().trim();
        return switch (normalized) {
            case "image/jpeg", "image/jpg" -> MimeTypeUtils.IMAGE_JPEG;
            case "image/png" -> MimeTypeUtils.IMAGE_PNG;
            case "image/webp" -> MimeTypeUtils.parseMimeType("image/webp");
            default -> normalized.startsWith("image/") ? MimeTypeUtils.parseMimeType(normalized) : MimeTypeUtils.IMAGE_PNG;
        };
    }
}
