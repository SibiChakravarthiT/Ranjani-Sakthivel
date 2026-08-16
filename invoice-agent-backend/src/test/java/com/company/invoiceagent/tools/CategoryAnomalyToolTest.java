package com.company.invoiceagent.tools;

import com.company.invoiceagent.ai.AiClient;
import com.company.invoiceagent.ai.AiClient.AiRequest;
import com.company.invoiceagent.ai.AiClient.AiResult;
import com.company.invoiceagent.config.BusinessRulesProperties;
import com.company.invoiceagent.config.PromptProperties;
import com.company.invoiceagent.model.PipelineResult.CategoryAssessment;
import com.company.invoiceagent.model.Invoice;
import com.company.invoiceagent.persistence.VendorCategory;
import com.company.invoiceagent.persistence.VendorCategoryRepository;
import com.company.invoiceagent.service.PromptTemplateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CategoryAnomalyToolTest {
    @Mock
    private AiClient ai;
    @Mock
    private VendorCategoryRepository history;

    private BusinessRulesProperties rules;
    private CategoryAnomalyTool tool;

    @BeforeEach
    void setUp() {
        rules = new BusinessRulesProperties();
        rules.setMinOccurrencesForConfidentAnomalyCheck(3);
        rules.setAnomalyConfidenceThreshold(0.75);
        rules.setFallbackCategories(List.of("OFFICE_SUPPLIES", "SOFTWARE"));
        tool = new CategoryAnomalyTool(ai, new ObjectMapper(), history, rules,
                new PromptTemplateService(new PromptProperties()));
    }

    private Invoice invoiceFor(String vendor) {
        Invoice invoice = new Invoice();
        invoice.setVendor(vendor);
        return invoice;
    }

    @Test
    void categoryAlreadyOnInvoiceIsAcceptedWithoutCallingAi() {
        when(history.findByVendorKeyOrderByApprovedCountDesc("acme corp")).thenReturn(List.of());
        Invoice invoice = invoiceFor("Acme Corp");
        invoice.setCategory("software");
        invoice.setCategoryConfidence(0.99);

        CategoryAssessment result = tool.assess(invoice);

        assertThat(result.proposedCategory()).isEqualTo("SOFTWARE");
        assertThat(result.anomalous()).isFalse();
    }

    @Test
    void sufficientVendorHistoryIsUsedAsAllowedCategories() {
        VendorCategory category = new VendorCategory();
        category.setVendorKey("acme corp");
        category.setCategory("TRAVEL");
        category.setApprovedCount(5);
        when(history.findByVendorKeyOrderByApprovedCountDesc("acme corp")).thenReturn(List.of(category));
        Invoice invoice = invoiceFor("Acme Corp");
        invoice.setCategory("TRAVEL");
        invoice.setCategoryConfidence(0.9);

        CategoryAssessment result = tool.assess(invoice);

        assertThat(result.basis()).contains("approved vendor history");
        assertThat(result.anomalous()).isFalse();
    }

    @Test
    void thinVendorHistoryFallsBackToConfiguredCategories() {
        VendorCategory category = new VendorCategory();
        category.setVendorKey("acme corp");
        category.setCategory("TRAVEL");
        category.setApprovedCount(1);
        when(history.findByVendorKeyOrderByApprovedCountDesc("acme corp")).thenReturn(List.of(category));
        Invoice invoice = invoiceFor("Acme Corp");
        invoice.setCategory("TRAVEL");
        invoice.setCategoryConfidence(0.9);

        CategoryAssessment result = tool.assess(invoice);

        assertThat(result.basis()).contains("fallback categories");
        assertThat(result.allowedCategories()).containsExactlyInAnyOrder("OFFICE_SUPPLIES", "SOFTWARE");
        // TRAVEL isn't in the fallback list, so this should be flagged as anomalous.
        assertThat(result.anomalous()).isTrue();
    }

    @Test
    void categoryOutsideAllowedListIsAnomalous() {
        when(history.findByVendorKeyOrderByApprovedCountDesc("acme corp")).thenReturn(List.of());
        Invoice invoice = invoiceFor("Acme Corp");
        invoice.setCategory("ALCOHOL");
        invoice.setCategoryConfidence(0.95);

        CategoryAssessment result = tool.assess(invoice);

        assertThat(result.anomalous()).isTrue();
    }

    @Test
    void missingCategoryAsksAiToClassify() {
        when(history.findByVendorKeyOrderByApprovedCountDesc("acme corp")).thenReturn(List.of());
        when(ai.complete(any(AiRequest.class)))
                .thenReturn(new AiResult("{\"category\":\"SOFTWARE\",\"confidence\":0.88}"));
        Invoice invoice = invoiceFor("Acme Corp");

        CategoryAssessment result = tool.assess(invoice);

        assertThat(result.proposedCategory()).isEqualTo("SOFTWARE");
        assertThat(result.confidence()).isEqualTo(0.88);
        assertThat(result.anomalous()).isFalse();
    }

    @Test
    void aiFailureIsTreatedAsAnomalousRatherThanPropagating() {
        when(history.findByVendorKeyOrderByApprovedCountDesc("acme corp")).thenReturn(List.of());
        when(ai.complete(any(AiRequest.class))).thenThrow(new RuntimeException("Claude timeout"));
        Invoice invoice = invoiceFor("Acme Corp");

        CategoryAssessment result = tool.assess(invoice);

        assertThat(result.anomalous()).isTrue();
        assertThat(result.basis()).contains("AI unavailable");
    }

    @Test
    void invalidAiConfidenceIsTreatedAsAnomalous() {
        when(history.findByVendorKeyOrderByApprovedCountDesc("acme corp")).thenReturn(List.of());
        when(ai.complete(any(AiRequest.class)))
                .thenReturn(new AiResult("{\"category\":\"SOFTWARE\",\"confidence\":1.5}"));
        Invoice invoice = invoiceFor("Acme Corp");

        CategoryAssessment result = tool.assess(invoice);

        assertThat(result.anomalous()).isTrue();
        assertThat(result.basis()).contains("invalid confidence");
    }
}
