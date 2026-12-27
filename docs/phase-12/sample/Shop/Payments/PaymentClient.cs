namespace Shop.Payments;

public class PaymentClient
{
    private readonly HttpClient _http = new();

    public void Send(string id, decimal amount)
    {
        _http.PostAsync($"https://pay.example/{id}/{amount}", null).Wait();
    }
}
