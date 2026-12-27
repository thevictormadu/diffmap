using System.Collections.Generic;
using System.Linq;
using JetBrains.ReSharper.Psi.CSharp.Tree;
using JetBrains.ReSharper.Psi.Tree;

namespace CodeMap.CSharp;

/// <summary>
/// A route that is written as a call, such as `app.MapGet("/orders", (Orders all) => all.List())`. It is a row of its own,
/// because one method often holds many of them. It is found by how it is written, so that every version of a file has the same.
/// </summary>
public record Route(string? Verb, string Path, ITreeNode Handler)
{
  private const int MaxDepth = 5;

  private static readonly Dictionary<string, string?> Verbs = new()
  {
    ["MapGet"] = "GET", ["MapPost"] = "POST", ["MapPut"] = "PUT", ["MapDelete"] = "DELETE", ["MapPatch"] = "PATCH", ["MapMethods"] = null, ["Map"] = null,
  };

  public string Label => $"{Verb ?? "Any method"} {Path}";

  /// <summary><paramref name="node"/> is the whole chain, with what follows the route, such as `.RequireAuthorization()`.</summary>
  public static Route? Of(ITreeNode node)
  {
    if (node is not IInvocationExpression || node.Parent is IReferenceExpression) return null;
    for (var at = node as IInvocationExpression; at != null; at = On(at) as IInvocationExpression)
    {
      if (On(at) is not { } on || !Verbs.TryGetValue(NameOf(at)!, out var verb)) continue;
      var given = at.Arguments.Select(it => it.Value).ToList();
      var several = NameOf(at) == "MapMethods";
      if (given.Count != (several ? 3 : 2) || TextOf(given[0]) is not { } path) return null;
      if (several) verb = string.Join("/", given[1].Descendants<ICSharpLiteralExpression>().ToEnumerable().Select(TextOf).Where(it => it != null)) is { Length: > 0 } all ? all : null;
      return new Route(verb, Join(Prefix(on, 0), path), given[^1]);
    }
    return null;
  }

  /// <summary>A handler that has a name stays a call of that method from the row.</summary>
  public static bool IsRow(ITreeNode node) => Of(node) != null;

  /// <summary>`app.MapGroup("/orders")`, also when it was given a name first.</summary>
  private static string Prefix(ICSharpExpression on, int depth)
  {
    if (depth > MaxDepth) return "";
    if (on is IInvocationExpression call)
    {
      var before = On(call) is { } next ? Prefix(next, depth + 1) : "";
      return NameOf(call) == "MapGroup" && call.Arguments.Count == 1 && TextOf(call.Arguments[0].Value) is { } path ? Join(before, path) : before;
    }
    if (on is not IReferenceExpression { QualifierExpression: null } name) return "";
    ITreeNode around = name;
    while (around.Parent != null && around is not (ITopLevelCode or ICSharpTypeMemberDeclaration)) around = around.Parent;
    var made = around.Descendants<ILocalVariableDeclaration>().ToEnumerable().FirstOrDefault(it => it.DeclaredName == name.NameIdentifier?.Name);
    return (made?.Initial as IExpressionInitializer)?.Value is { } value ? Prefix(value, depth + 1) : "";
  }

  public static string Join(string before, string after) =>
    before.Trim('/') is { Length: > 0 } start ? "/" + start + (after.Trim('/') is { Length: > 0 } end ? "/" + end : "") : "/" + after.Trim('/');

  private static ICSharpExpression? On(IInvocationExpression call) => (call.InvokedExpression as IReferenceExpression)?.QualifierExpression;
  private static string? NameOf(IInvocationExpression call) => (call.InvokedExpression as IReferenceExpression)?.NameIdentifier?.Name;

  /// <summary>The value of a text, or null for anything else.</summary>
  public static string? TextOf(ICSharpExpression? it) => it is ICSharpLiteralExpression && it.ConstantValue.IsString() ? it.ConstantValue.StringValue : null;
}
