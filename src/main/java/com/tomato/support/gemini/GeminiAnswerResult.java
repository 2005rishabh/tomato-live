package com.tomato.support.gemini;

import java.util.List;

public record GeminiAnswerResult(String answer, List<String> toolsUsed) {
}
