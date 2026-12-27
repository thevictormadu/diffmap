using System;
using System.Linq;
using System.Text.Json;
using System.Text.Json.Nodes;
using JetBrains.ProjectModel;
using JetBrains.ReSharper.Psi.CSharp;
using JetBrains.ReSharper.Psi;

namespace CodeMap.CSharp;

/// <summary>Answers one question. It always runs in a read action, which may start again from the beginning.</summary>
public class Answers(ISolution solution)
{
  public string To(string question)
  {
    var asked = JsonNode.Parse(question)!;
    var kind = (string?)asked["ask"];
    object answer = kind switch
    {
      "status" => Status(),
      _ => throw new ArgumentException($"There is no question called {kind}."),
    };
    return JsonSerializer.Serialize(new { answer });
  }

  /// <summary>For the message in the map window.</summary>
  public static string Failed(Exception e) => JsonSerializer.Serialize(new { error = $"{e.GetType().Name}: {e.Message}" });

  private object Status()
  {
    var files = solution.GetAllProjects().SelectMany(project => project.GetAllProjectFiles()).Select(file => file.ToSourceFile())
      .Where(file => file != null && file.PrimaryPsiLanguage.Is<CSharpLanguage>()).ToList();
    return new { files = files.Count, projects = files.Select(file => file!.GetProject()).Distinct().Count() };
  }
}
