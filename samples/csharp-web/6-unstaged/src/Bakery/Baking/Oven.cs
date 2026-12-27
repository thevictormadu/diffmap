namespace Bakery.Baking;

public class Oven(HttpClient http) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stop)
    {
        while (!stop.IsCancellationRequested) await Heat();
    }

    private async Task Heat()
    {
        try
        {
            await http.PostAsync("https://oven.example/heat", null);
        }
        catch (HttpRequestException)
        {
        }
    }
}
