using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using JetBrains.Application.BuildScript.Application.Zones;
using JetBrains.Application.Parts;
using JetBrains.DataFlow;
using JetBrains.Diagnostics;
using JetBrains.Lifetimes;
using JetBrains.ProjectModel;
using JetBrains.ProjectModel.Tasks;
using JetBrains.Rd;
using JetBrains.Rd.Base;
using JetBrains.Rd.Impl;
using JetBrains.Rd.Tasks;
using JetBrains.ReSharper.Feature.Services.Protocol;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.Caches;
using JetBrains.Serialization;

namespace CodeMap.CSharp;

[ZoneMarker]
public class ZoneMarker : IRequire<JetBrains.ReSharper.Psi.CSharp.ILanguageCSharpZone>;

/// <summary>
/// One question from the IDE half and its answer, both as JSON. Its twin is CodeMapModel.kt, and the hash must be the same in both.
/// Raise it when the questions change, so that two halves that do not belong together never connect.
/// </summary>
public class CodeMapModel : RdExtBase
{
  public readonly RdCall<string, string> Ask = new(ReadText, Serializers.WriteString, ReadText, Serializers.WriteString);

  private static string ReadText(SerializationCtx context, UnsafeReader reader) => Serializers.ReadString(context, reader) ?? "";

  public CodeMapModel() => BindableChildren.Add(new KeyValuePair<string, object>("ask", Ask));

  protected override long SerializationHash => 1;
  protected override Action<ISerializers> Register => _ => { };
}

[SolutionComponent(Instantiation.ContainerAsyncPrimaryThread)]
public class Connection
{
  private static readonly ILog Logger = Log.GetLog<Connection>();

  public Connection(Lifetime lifetime, ISolution solution, ISolutionLoadTasksScheduler loading, IPsiServices services, IPsiCachesState caches)
  {
    if (!solution.HasProtocolSolution()) return;
    var model = solution.GetProtocolSolution().GetOrCreateExtension("codeMapModel", () => new CodeMapModel());
    var answers = new Answers(solution);
    model.Ask.SetAsync(async (life, question) =>
    {
      try
      {
        // Until then answers are wrong or incomplete, without any error.
        await loading.AwaitKindAsync(life, SolutionLoadTaskKinds.AfterDone);
        while (true)
        {
          await Idle(life, caches);
          // Rider stops a read when something has to change, and this starts it again.
          var answer = await services.Files.CommitWithRetryBackgroundRead(life, () => caches.IsIdle.Value ? answers.To(question) : null);
          if (answer != null) return answer;
        }
      }
      catch (Exception e) when (!IsCancelled(e))
      {
        Logger.Warn(e, "Code Map could not answer");
        return Answers.Failed(e);
      }
    });
  }

  private static async Task Idle(Lifetime lifetime, IPsiCachesState caches)
  {
    var idle = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
    using var waiting = lifetime.CreateNested();
    waiting.Lifetime.OnTermination(() => idle.TrySetCanceled());
    caches.IsIdle.WhenTrue(waiting.Lifetime, _ => idle.TrySetResult(true));
    await idle.Task;
  }

  private static bool IsCancelled(Exception e) => e is OperationCanceledException || e is AggregateException all && all.InnerExceptions.All(IsCancelled);
}
