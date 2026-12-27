namespace Bakery.Baking;

public class Oven(HttpClient http) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stop)
    {
        while (!stop.IsCancellationRequested) await Heat();
    }

    private async Task Heat() => await Task.Delay(1000);
}
