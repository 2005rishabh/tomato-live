package com.tomato.support.gemini;

import com.tomato.support.tools.OrderSupportTools;
import java.util.Optional;

public interface GeminiSupportClient {

    boolean isConfigured();

    Optional<GeminiAnswerResult> answerWithTools(String question, OrderSupportTools tools);

    Optional<String> classifyDelay(String evidenceJson);
}
