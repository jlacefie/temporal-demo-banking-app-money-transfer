package banking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** Calls the bank's withdraw and deposit API. In this demo, the app's server plays the bank. */
public class BankClient {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The bank refused the call. A 5xx is worth retrying; a 4xx will fail again. */
    public static class BankException extends RuntimeException {
        private final int status;

        BankException(int status, String message) {
            super(message);
            this.status = status;
        }

        public boolean isRetryable() {
            return status >= 500;
        }
    }

    private final String baseUrl;
    // HTTP/1.1 because the default tries an HTTP/2 upgrade, and the API's server doesn't accept one.
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public BankClient(String baseUrl) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/$", "");
    }

    /** Takes the amount out of the sending account. */
    public void withdraw(String transferId, double amount, String idempotencyKey, int attempt) {
        call("withdraw", transferId, amount, idempotencyKey, attempt);
    }

    /** Puts the amount in the receiving account and returns the bank's confirmation ID. */
    public String deposit(String transferId, double amount, String idempotencyKey, int attempt) {
        return call("deposit", transferId, amount, idempotencyKey, attempt).path("confirmation_id").asText();
    }

    private JsonNode call(String operation, String transferId, double amount, String idempotencyKey, int attempt) {
        if (baseUrl.isEmpty()) {
            throw new BankException(503, "BANKING_BACKEND_URL isn't set, so the bank can't be reached");
        }
        try {
            String body = JSON.writeValueAsString(Map.of(
                    "amount", amount, "attempt", attempt, "idempotency_key", idempotencyKey));
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/internal/bank/" + operation + "/" + transferId))
                    .timeout(Duration.ofSeconds(4))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode reply = parse(response.body());
            if (response.statusCode() >= 400) {
                throw new BankException(response.statusCode(), reply.path("detail").asText("The bank refused the " + operation));
            }
            return reply;
        } catch (IOException e) {
            throw new BankException(503, "The bank can't be reached: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BankException(503, "Interrupted while calling the bank");
        }
    }

    /** The reply's JSON, or an empty object if it isn't JSON, such as a proxy's error page. */
    private static JsonNode parse(String body) {
        try {
            JsonNode node = JSON.readTree(body);
            return node == null ? JSON.createObjectNode() : node;
        } catch (IOException e) {
            return JSON.createObjectNode();
        }
    }
}
