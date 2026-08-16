package com.company.invoiceagent.tools.impl;

import com.company.invoiceagent.ai.AiClient;
import com.company.invoiceagent.ai.AiClient.AiRequest;
import com.company.invoiceagent.ai.JsonResponseUtils;
import com.company.invoiceagent.config.BusinessRulesProperties;
import com.company.invoiceagent.exception.ToolExecutionException;
import com.company.invoiceagent.model.Invoice;
import com.company.invoiceagent.model.PipelineResult.ExtractionResult;
import com.company.invoiceagent.service.PromptTemplateService;
import com.company.invoiceagent.service.RequiredFieldValidator;
import com.company.invoiceagent.tools.DocumentParserTool.DocumentInput;
import com.company.invoiceagent.tools.DocumentParserTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link DocumentParserTool} implementation for non-JSON input (images, PDFs, free text).
 * Delegates extraction to an {@link AiClient}, which returns a fixed JSON shape that is
 * then validated locally before being trusted. Selected by {@code DocumentParserRouter}
 * whenever the "llm" strategy applies.
 */
@Component
public class LlmDocumentParserTool implements DocumentParserTool {
    private static final Logger logger = LoggerFactory.getLogger(LlmDocumentParserTool.class);
    private static final String SCHEMA = """
        {"type":"object","required":["invoice","confidence","fieldConfidences"],"properties":{
          "invoice":{"type":"object","required":["lineItems"],"properties":{
            "vendor":{"type":["string","null"]},"amount":{"type":["number","null"]},
            "date":{"type":["string","null"],"format":"date"},"invoiceNumber":{"type":["string","null"]},
            "category":{"type":["string","null"]},"categoryConfidence":{"type":["number","null"]},
            "fieldBoundingBoxes":{"type":["object","null"],"additionalProperties":{"$ref":"#/$defs/box"}},
            "lineItems":{"type":"array","items":{"type":"object","properties":{
              "description":{"type":["string","null"]},"quantity":{"type":["integer","null"]},
              "unitPrice":{"type":["number","null"]},"lineTotal":{"type":["number","null"]},
              "category":{"type":["string","null"]},"confidence":{"type":["number","null"]},
              "boundingBox":{"anyOf":[{"$ref":"#/$defs/box"},{"type":"null"}]}}}}}},
          "confidence":{"type":"number"},"fieldConfidences":{"type":"object","additionalProperties":{"type":"number"}}},
          "$defs":{"box":{"type":"object","required":["page","x","y","width","height"],"properties":{
            "page":{"type":"integer"},"x":{"type":"number"},"y":{"type":"number"},
            "width":{"type":"number"},"height":{"type":"number"}}}}}
        """;

    private final AiClient ai;
    private final ObjectMapper mapper;
    private final BusinessRulesProperties rules;
    private final RequiredFieldValidator requiredFields;
    private final PromptTemplateService prompts;
    public LlmDocumentParserTool(
            AiClient ai,
            ObjectMapper mapper,
            BusinessRulesProperties rules,
            RequiredFieldValidator requiredFields,
            PromptTemplateService prompts) {
        this.ai = ai;
        this.mapper = mapper;
        this.rules = rules;
        this.requiredFields = requiredFields;
        this.prompts = prompts;
    }

    /**
     * Extracts invoice data by prompting the AI client to fill in the schema above,
     * then converts the response into an {@link ExtractionResult}.
     *
     * @throws ToolExecutionException if the AI call fails or its response fails local validation
     */
    @Override
    public ExtractionResult extract(DocumentInput input) {
        try {
            String prompt = buildPrompt(input);
            JsonNode root = callAiAndParseJson(input, prompt);
            return buildExtractionResult(root);
        } catch (ToolExecutionException ex) {
            throw ex;
        } catch (Exception ex) {
            logger.error("AI output failed local validation: {}", ex.getMessage(), ex);
            throw new ToolExecutionException(
                    "LlmDocumentParserTool", "AI output failed local invoice validation: " + ex.getMessage(), ex);
        }
    }

    /**
     * Builds the extraction prompt sent to the AI client, including the required JSON
     * schema and, when an image is present, instructions for estimating bounding boxes.
     */
    private String buildPrompt(DocumentInput input) {
        boolean hasImage = input.base64Data() != null && !input.base64Data().isBlank();
        String boundingBoxInstructions = hasImage
                ? """
                - You are given an image of the invoice. For EVERY line item and for every entry in \
                fieldBoundingBoxes, you MUST estimate a boundingBox from where the text visually \
                appears in the image - do not leave it null.
                - Bounding box coordinates are normalized to the image: x and y are the top-left \
                corner of the text, width and height are its size, all expressed as a fraction \
                (0 to 1) of the full image width/height. (0,0) is the top-left corner of the image, \
                (1,1) is the bottom-right corner.
                - Use page 1 for a single-page image.
                - Give your best visual estimate; an approximate box is required, not optional."""
                : """
                - No image was provided (text/JSON input has no visual layout), so omit boundingBox \
                and fieldBoundingBoxes (leave them null) since there are no coordinates to report.""";

        return prompts.load("extraction-system-prompt.txt")
                .formatted(SCHEMA, rules.getRequiredFields(), boundingBoxInstructions);
    }

    /** Calls the AI client, strips any markdown code fences from its answer, and parses it as JSON. */
    private JsonNode callAiAndParseJson(DocumentInput input, String prompt) throws Exception {
        var aiResult = ai.complete(new AiRequest(
                prompt, input.content(), input.mimeType(), input.base64Data(), SCHEMA));

        String rawJson = JsonResponseUtils.stripMarkdownCodeFences(aiResult.json());

        logger.info("Claude raw response (first 500 chars): {}",
                rawJson.length() > 500 ? rawJson.substring(0, 500) + "..." : rawJson);

        return mapper.readTree(rawJson);
    }

    /** Converts the parsed AI response into an {@link ExtractionResult}, validating it first. */
    private ExtractionResult buildExtractionResult(JsonNode root) throws Exception {
        Invoice invoice = mapper.treeToValue(root.path("invoice"), Invoice.class);
        double confidence = requiredConfidence(root.path("confidence"), "overall confidence");
        Map<String, Double> fieldConfidences = readFieldConfidences(root.path("fieldConfidences"));

        for (String requiredField : rules.getRequiredFields()) {
            if (!fieldConfidences.containsKey(requiredField)) {
                logger.warn("fieldConfidences missing required field '{}'. Available: {}",
                        requiredField, fieldConfidences.keySet());
                throw new IllegalArgumentException("fieldConfidences is missing " + requiredField);
            }
        }

        validateInvoiceEvidence(invoice);
        List<String> missing = requiredFields.missing(invoice);
        return new ExtractionResult(invoice, confidence, missing, strategyName(), Map.copyOf(fieldConfidences));
    }

    /** Reads and validates the {@code fieldConfidences} object into a name-to-confidence map. */
    private Map<String, Double> readFieldConfidences(JsonNode node) {
        if (!node.isObject()) {
            throw new IllegalArgumentException("fieldConfidences must be an object");
        }
        Map<String, Double> values = new LinkedHashMap<>();
        node.fields().forEachRemaining(entry ->
                values.put(entry.getKey(), requiredConfidence(entry.getValue(), entry.getKey())));
        return values;
    }

    /** Validates that a node is numeric and within [0, 1], returning its value. */
    private double requiredConfidence(JsonNode node, String name) {
        if (!node.isNumber()) {
            throw new IllegalArgumentException(name + " must be numeric");
        }
        double value = node.doubleValue();
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException(name + " must be between 0 and 1");
        }
        return value;
    }
    /** Validates confidence values and bounding boxes on the invoice and its line items. */
    private void validateInvoiceEvidence(Invoice invoice) {
        if (invoice == null) {
            throw new IllegalArgumentException("invoice is required");
        }
        if (invoice.getCategoryConfidence() != null) {
            validateConfidence(invoice.getCategoryConfidence(), "categoryConfidence");
        }
        if (invoice.getFieldBoundingBoxes() != null) {
            invoice.getFieldBoundingBoxes().forEach((name, box) -> validateBox(box, name));
        }
        if (invoice.getLineItems() != null) {
            for (int index = 0; index < invoice.getLineItems().size(); index++) {
                Invoice.LineItem item = invoice.getLineItems().get(index);
                if (item.getConfidence() != null) {
                    validateConfidence(item.getConfidence(), "lineItems[" + index + "].confidence");
                }
                if (item.getBoundingBox() != null) {
                    validateBox(item.getBoundingBox(), "lineItems[" + index + "].boundingBox");
                }
            }
        }
    }

    private void validateConfidence(double value, String name) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException(name + " must be between 0 and 1");
        }
    }

    /** Validates that a bounding box has all required fields and fits within the normalized page. */
    private void validateBox(Invoice.BoundingBox box, String name) {
        if (box == null || box.page() == null || box.page() < 1
                || box.x() == null || box.y() == null || box.width() == null || box.height() == null) {
            throw new IllegalArgumentException(name + " must contain page, x, y, width, and height");
        }
        validateNormalized(box.x(), name + ".x");
        validateNormalized(box.y(), name + ".y");
        validateNormalized(box.width(), name + ".width");
        validateNormalized(box.height(), name + ".height");
        if (box.x() + box.width() > 1 || box.y() + box.height() > 1) {
            throw new IllegalArgumentException(name + " must fit inside the normalized page");
        }
    }

    private void validateNormalized(double value, String name) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException(name + " must be between 0 and 1");
        }
    }

    /** {@inheritDoc} */
    @Override
    public String strategyName() {
        return "llm";
    }
}
