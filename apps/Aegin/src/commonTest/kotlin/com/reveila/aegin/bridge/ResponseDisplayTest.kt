package com.reveila.aegin.bridge

import kotlin.test.Test
import kotlin.test.assertEquals

class ResponseDisplayTest {
    @Test
    fun removesStandaloneConfidenceLine() {
        assertEquals("Tokyo is the capital.", stripModelConfidenceForDisplay("Tokyo is the capital.\nConfidence: 0.98."))
        assertEquals("Tokyo is the capital.", stripModelConfidenceForDisplay("Tokyo is the capital.\n\n**Confidence score:** 95%"))
        assertEquals("A\nB", stripModelConfidenceForDisplay("A\nConfidence: 0.9\nB"))
    }

    @Test
    fun removesTrailingInlineConfidence() {
        assertEquals("It is 72 degrees tonight.", stripModelConfidenceForDisplay("It is 72 degrees tonight. Confidence: 0.99."))
        assertEquals("Sunny.", stripModelConfidenceForDisplay("Sunny. (Confidence: 97%)"))
    }

    @Test
    fun leavesOrdinaryTextAlone() {
        val s = "I have high confidence in this plan, and confidence intervals are 95% wide."
        assertEquals(s, stripModelConfidenceForDisplay(s))
        assertEquals("No scores here.", stripModelConfidenceForDisplay("No scores here."))
    }
}
