package shop.payment;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

class PaymentClient {
    void send(String type, long cents) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://pay.example/" + type + "/" + cents)).build();
        try {
            HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            throw new IllegalStateException("Payment failed", e);
        }
    }
}
