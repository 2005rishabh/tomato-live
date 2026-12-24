package com.tomato.support.gemini;

import com.tomato.support.tools.OrderSupportTools;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Gemini function-calling client implemented with Spring {@link RestClient}.
 *
 * <p>Per {@code docs/BLUEPRINT.md}, uses explicit Gemini {@code functionDeclarations}
 * for the four allowlisted read-only tools ({@code getOrderDetails},
 * {@code getOrderTimeline}, {@code getRiderLocation}, {@code getDelayEvidence}) with
 * a bounded tool-call loop, request timeouts, and safe fallback on any failure.
 */
@Component
@EnableConfigurationProperties(GeminiProperties.class)
public class GeminiRestClient implements GeminiSupportClient {

    private static final Logger log = LoggerFactory.getLogger(GeminiRestClient.class);

    static final String SYSTEM_INSTRUCTION = """
            You are Tomato's delivery support assistant.
            Use the provided tools to retrieve order facts before answering.
            Never invent order status, payment state, rider coordinates, or ETA.
            Use the order timeline and delay evidence tools to explain delays.
            Do not disclose another customer's information or modify orders or payments.
            If data is stale or unavailable, state that clearly.
            If the tools do not provide enough evidence, say that the cause cannot be confirmed.
            Use short, clear language.
            """;

    private static final List<Map<String, Object>> FUNCTION_DECLARATIONS = List.of(
            toolDeclaration(OrderSupportTools.TOOL_GET_ORDER_DETAILS,
                    "Retrieve current order status, payment status, total, and rider assignment flag."),
            toolDeclaration(OrderSupportTools.TOOL_GET_ORDER_TIMELINE,
                    "Retrieve the verified ordered list of order status transition events and timestamps."),
            toolDeclaration(OrderSupportTools.TOOL_GET_RIDER_LOCATION,
                    "Retrieve the latest rider coordinates, freshness/stale status, and Haversine ETA estimate."),
            toolDeclaration(OrderSupportTools.TOOL_GET_DELAY_EVIDENCE,
                    "Retrieve SLA durations, dispatch attempts, evidence event IDs, and deterministic delay reason.")
    );

    private final GeminiProperties properties;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public GeminiRestClient(GeminiProperties properties, ObjectMapper objectMapper) {
        this(properties, buildRestClient(properties), objectMapper);
    }

    public GeminiRestClient(GeminiProperties properties, RestClient restClient, ObjectMapper objectMapper) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.restClient = Objects.requireNonNull(restClient, "restClient must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @Override
    public boolean isConfigured() {
        return properties.isConfigured();
    }

    @Override
    public Optional<GeminiAnswerResult> answerWithTools(String question, OrderSupportTools tools) {
        if (!isConfigured()) {
            return Optional.empty();
        }
        try {
            List<Map<String, Object>> contents = new ArrayList<>();
            contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", question))));
            List<String> toolsUsed = new ArrayList<>();

            for (int iteration = 0; iteration < properties.maxToolCalls(); iteration++) {
                Map<String, Object> requestBody = new LinkedHashMap<>();
                requestBody.put("system_instruction", Map.of("parts", List.of(Map.of("text", SYSTEM_INSTRUCTION))));
                requestBody.put("contents", contents);
                requestBody.put("tools", List.of(Map.of("functionDeclarations", FUNCTION_DECLARATIONS)));

                JsonNode response = callGenerateContent(requestBody);
                JsonNode candidateParts = extractCandidateParts(response);
                if (candidateParts == null || !candidateParts.isArray() || candidateParts.isEmpty()) {
                    return Optional.empty();
                }

                List<JsonNode> functionCalls = new ArrayList<>();
                StringBuilder textBuilder = new StringBuilder();
                for (JsonNode part : candidateParts) {
                    if (part.has("functionCall") && part.get("functionCall").isObject()) {
                        functionCalls.add(part.get("functionCall"));
                    }
                    if (part.has("text") && part.get("text").isString()) {
                        if (!textBuilder.isEmpty()) {
                            textBuilder.append('\n');
                        }
                        textBuilder.append(part.get("text").asString());
                    }
                }

                if (functionCalls.isEmpty()) {
                    String answer = textBuilder.toString().trim();
                    if (answer.isEmpty() || toolsUsed.isEmpty()) {
                        // Require actual tool evidence before returning a model-generated answer.
                        return Optional.empty();
                    }
                    return Optional.of(new GeminiAnswerResult(answer, List.copyOf(toolsUsed)));
                }

                contents.add(Map.of("role", "model", "parts", objectMapper.convertValue(candidateParts, List.class)));
                List<Map<String, Object>> functionResponseParts = new ArrayList<>();
                for (JsonNode call : functionCalls) {
                    String name = call.has("name") && call.get("name").isString()
                            ? call.get("name").asString() : "";
                    if (!OrderSupportTools.ALLOWLIST.contains(name)) {
                        log.warn("Rejected disallowed Gemini tool call: {}", name);
                        return Optional.empty();
                    }
                    Map<String, Object> toolResult = tools.executeTool(name);
                    toolsUsed.add(name);
                    log.info("Executed Gemini support tool: {}", name);
                    functionResponseParts.add(Map.of(
                            "functionResponse", Map.of("name", name, "response", toolResult)));
                }
                contents.add(Map.of("role", "user", "parts", functionResponseParts));
            }

            log.warn("Gemini support loop reached max tool calls ({})", properties.maxToolCalls());
            return Optional.empty();
        } catch (RuntimeException ex) {
            log.warn("Gemini tool-calling request failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> classifyDelay(String evidenceJson) {
        if (!isConfigured()) {
            return Optional.empty();
        }
        try {
            String prompt = """
                    Classify the delivery delay using ONLY this verified JSON evidence.
                    Respond with ONLY a JSON object having keys:
                    reason (one of RESTAURANT_PREP_DELAY, NO_RIDER_AVAILABLE, RIDER_TRANSIT_DELAY, PAYMENT_PENDING, ON_TIME, UNKNOWN),
                    explanation (short factual sentence),
                    evidence_event_ids (array of IDs copied ONLY from evidence_event_ids in the input).
                    Evidence:
                    """ + evidenceJson;

            Map<String, Object> requestBody = Map.of(
                    "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", prompt)))),
                    "generationConfig", Map.of("responseMimeType", "application/json")
            );
            JsonNode response = callGenerateContent(requestBody);
            JsonNode parts = extractCandidateParts(response);
            if (parts == null || !parts.isArray()) {
                return Optional.empty();
            }
            for (JsonNode part : parts) {
                if (part.has("text") && part.get("text").isString()) {
                    return Optional.of(part.get("text").asString());
                }
            }
            return Optional.empty();
        } catch (RuntimeException ex) {
            log.warn("Gemini delay classification failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private JsonNode callGenerateContent(Map<String, Object> requestBody) {
        String uri = properties.baseUrl()
                + "/v1beta/models/" + properties.model() + ":generateContent";
        String rawResponse = restClient.post()
                .uri(uri)
                .header("x-goog-api-key", properties.apiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(requestBody)
                .retrieve()
                .body(String.class);
        if (rawResponse == null || rawResponse.isBlank()) {
            return null;
        }
        return objectMapper.readTree(rawResponse);
    }

    private static JsonNode extractCandidateParts(JsonNode response) {
        if (response == null || !response.has("candidates")) {
            return null;
        }
        JsonNode candidates = response.get("candidates");
        if (!candidates.isArray() || candidates.isEmpty()) {
            return null;
        }
        JsonNode content = candidates.get(0).get("content");
        return content != null ? content.get("parts") : null;
    }

    private static Map<String, Object> toolDeclaration(String name, String description) {
        return Map.of(
                "name", name,
                "description", description,
                "parameters", Map.of("type", "OBJECT", "properties", Map.of())
        );
    }

    private static RestClient buildRestClient(GeminiProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        Duration timeout = Duration.ofSeconds(properties.timeoutSeconds());
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        return RestClient.builder().requestFactory(factory).build();
    }
}
