package com.company.invoiceagent.tools;

import com.company.invoiceagent.ai.AiClient;
import com.company.invoiceagent.ai.AiClient.AiRequest;
import com.company.invoiceagent.ai.JsonResponseUtils;
import com.company.invoiceagent.config.BusinessRulesProperties;
import com.company.invoiceagent.model.PipelineResult.CategoryAssessment;
import com.company.invoiceagent.model.Invoice;
import com.company.invoiceagent.persistence.VendorCategory;
import com.company.invoiceagent.persistence.VendorCategoryRepository;
import com.company.invoiceagent.service.PromptTemplateService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Determines an invoice's category and assesses whether it is anomalous for its vendor.
 * Category grounding is looked up from the vendor's approved category history via
 * {@link VendorCategoryRepository}, falling back to a configured default list when history
 * is new or thin. The AI is only used to classify the invoice into one of an explicit
 * allowed category list; anomaly determination itself is a threshold comparison against
 * {@code invoice.rules.anomaly-confidence-threshold}.
 */
@Component
public class CategoryAnomalyTool {
    private static final Logger logger = LoggerFactory.getLogger(CategoryAnomalyTool.class);
    private final AiClient ai;
    private final ObjectMapper mapper;
    private final VendorCategoryRepository history;
    private final BusinessRulesProperties rules;
    private final PromptTemplateService prompts;

    public CategoryAnomalyTool(
            AiClient ai,
            ObjectMapper mapper,
            VendorCategoryRepository history,
            BusinessRulesProperties rules,
            PromptTemplateService prompts) {
        this.ai = ai;
        this.mapper = mapper;
        this.history = history;
        this.rules = rules;
        this.prompts = prompts;
    }

    /**
     * Assesses the invoice's category against the vendor's allowed categories, classifying
     * via AI when no category is already present on the invoice or its line items.
     *
     * @param invoice the invoice to assess
     * @return the category assessment, including whether it is anomalous
     */
    public CategoryAssessment assess(Invoice invoice) {
        AllowedCategories allowed = determineAllowedCategories(invoice);

        CategoryGuess guess = resolveKnownCategory(invoice);
        if (guess == null) {
            try {
                guess = classifyViaAi(invoice, allowed.categories());
            } catch (Exception ex) {
                // AI classification failure is treated as an unknown category, which is always anomalous.
                logger.error("Category classification via AI failed for vendor '{}': {}",
                        invoice.getVendor(), ex.getMessage(), ex);
                return new CategoryAssessment(null, 0, true, allowed.categories(), allowed.basis() + "; AI unavailable");
            }
        }

        if (!isValidConfidence(guess.confidence())) {
            return new CategoryAssessment(guess.category(), 0, true, allowed.categories(), allowed.basis() + "; invalid confidence");
        }

        boolean isInAllowedList = allowed.categories().contains(guess.category());
        boolean anomalous = guess.confidence() < rules.getAnomalyConfidenceThreshold() || !isInAllowedList;
        return new CategoryAssessment(guess.category(), guess.confidence(), anomalous, allowed.categories(), allowed.basis());
    }

    /**
     * Resolves the allowed category list for a vendor: their approved category history
     * when it meets {@code invoice.rules.min-occurrences-for-confident-anomaly-check},
     * otherwise the configured fallback categories.
     */
    private AllowedCategories determineAllowedCategories(Invoice invoice) {
        List<VendorCategory> entries = invoice.getVendor() == null
                ? List.of()
                : history.findByVendorKeyOrderByApprovedCountDesc(normalizeVendor(invoice.getVendor()));
        long observations = entries.stream().mapToLong(VendorCategory::getApprovedCount).sum();
        boolean sufficientHistory = observations >= rules.getMinOccurrencesForConfidentAnomalyCheck();

        List<String> categories = normalizeCategories(sufficientHistory
                ? entries.stream().map(VendorCategory::getCategory).toList()
                : rules.getFallbackCategories());
        String basis = sufficientHistory
                ? "approved vendor history"
                : "configured fallback categories (vendor history is new or thin)";
        return new AllowedCategories(categories, basis);
    }

    /**
     * Returns the invoice's existing category (from the invoice itself, or from its line
     * items if they all agree), or {@code null} if no usable category is already present.
     */
    private CategoryGuess resolveKnownCategory(Invoice invoice) {
        String category = normalizeCategory(invoice.getCategory());
        if (category != null) {
            double confidence = invoice.getCategoryConfidence() == null ? 0 : invoice.getCategoryConfidence();
            return new CategoryGuess(category, confidence);
        }

        if (invoice.getLineItems() == null || invoice.getLineItems().isEmpty()) {
            return null;
        }
        List<String> distinctLineItemCategories = invoice.getLineItems().stream()
                .map(Invoice.LineItem::getCategory)
                .map(CategoryAnomalyTool::normalizeCategory)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        // A mix of categories across line items means the invoice-level category is not known.
        if (distinctLineItemCategories.size() != 1) {
            return null;
        }
        double averageConfidence = invoice.getLineItems().stream()
                .map(Invoice.LineItem::getConfidence)
                .filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0);
        return new CategoryGuess(distinctLineItemCategories.get(0), averageConfidence);
    }

    /** Asks the AI client to classify the invoice into exactly one category from the allowed list. */
    private CategoryGuess classifyViaAi(Invoice invoice, List<String> allowed) throws Exception {
        JsonNode schema = mapper.createObjectNode()
                .put("type", "object")
                .set("required", mapper.valueToTree(List.of("category", "confidence")));
        ((com.fasterxml.jackson.databind.node.ObjectNode) schema).set("properties", mapper.readTree("""
                {"category":{"type":"string","enum":%s},
                 "confidence":{"type":"number","minimum":0,"maximum":1}}
                """.formatted(mapper.writeValueAsString(allowed))));

        String prompt = prompts.load("category-classification-prompt.txt").formatted(allowed);
        String rawJson = JsonResponseUtils.stripMarkdownCodeFences(ai.complete(new AiRequest(
                prompt,
                mapper.writeValueAsString(invoice),
                "application/json",
                null,
                mapper.writeValueAsString(schema))).json());
        JsonNode node = mapper.readTree(rawJson);

        String category = normalizeCategory(node.path("category").asText());
        double confidence = node.path("confidence").asDouble(-1);
        return new CategoryGuess(category, confidence);
    }

    /** Checks that a confidence value is finite and within [0, 1]. */
    private boolean isValidConfidence(double confidence) {
        return Double.isFinite(confidence) && confidence >= 0 && confidence <= 1;
    }

    /** Normalizes and deduplicates a list of category names, dropping blanks. */
    private List<String> normalizeCategories(List<String> categories) {
        return List.copyOf(new LinkedHashSet<>(categories.stream()
                .map(CategoryAnomalyTool::normalizeCategory)
                .filter(Objects::nonNull)
                .toList()));
    }

    /** Normalizes a vendor name for use as a lookup key (trimmed, lowercase). */
    public static String normalizeVendor(String vendor) {
        return vendor.trim().toLowerCase(Locale.ROOT);
    }

    /** Normalizes a category name (trimmed, uppercase), or {@code null} if blank. */
    public static String normalizeCategory(String category) {
        if (category == null || category.isBlank()) {
            return null;
        }
        return category.trim().toUpperCase(Locale.ROOT);
    }

    /** The category list to compare against, and a note on where it came from. */
    private record AllowedCategories(List<String> categories, String basis) {
    }

    /** A candidate category and its confidence, from either the invoice or the AI. */
    private record CategoryGuess(String category, double confidence) {
    }
}
