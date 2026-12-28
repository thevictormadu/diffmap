using System.Collections.Generic;
using System.Linq;
using System.Text.RegularExpressions;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.CSharp.Tree;
using JetBrains.ReSharper.Psi.Tree;

namespace DiffMap.CSharp;

/// <summary>What ASP.NET runs, by the attributes and parent types it goes by itself.</summary>
public static class Web
{
  private static readonly Dictionary<string, string> Verbs = new()
  {
    ["HttpGet"] = "GET", ["HttpPost"] = "POST", ["HttpPut"] = "PUT", ["HttpDelete"] = "DELETE", ["HttpPatch"] = "PATCH", ["HttpHead"] = "HEAD", ["HttpOptions"] = "OPTIONS",
  };

  private static readonly Regex PageHandler = new("^On(Get|Post|Put|Delete|Patch|Head)");

  public static string NameOf(IAttribute it) => Regex.Replace(CodeFile.Written(it.Name).Split('.', ':')[^1], "Attribute$", "");

  /// <summary>Those of a declaration itself, not of its parameters or accessors.</summary>
  public static IEnumerable<IAttribute> AttributesOf(ITreeNode declaration) =>
    declaration.Children().OfType<IAttributeSectionList>().SelectMany(it => it.Descendants<IAttribute>().ToEnumerable());

  /// <summary>
  /// The verb and the paths written on a method or class, or no paths when it has none. <paramref name="extending"/> is the
  /// controller that a request reaches, when <paramref name="cls"/> is only its parent.
  /// </summary>
  public static (string? Verb, List<string>? Paths) MappingOf(CodeClass cls, CodeMember? member, CodeClass? extending = null)
  {
    if (member?.Route is { } route) return (route.Verb, [route.Path]);
    var on = member == null ? cls.Type : member.Node as IMethodDeclaration as ITreeNode;
    if (on == null || AttributesOf(on).Any(it => NameOf(it) == "NonAction")) return (null, null);
    var (verbs, paths, found) = (new List<string>(), new List<string>(), false);
    foreach (var attribute in AttributesOf(on))
    {
      var name = NameOf(attribute);
      var given = attribute.ConstructorArgumentExpressions.ToList();
      if (name == "AcceptVerbs") verbs.AddRange(given.Select(Route.TextOf).Where(it => it != null)!);
      else if (Verbs.TryGetValue(name, out var verb)) verbs.Add(verb);
      else if (name != "Route") continue;
      found = true;
      if (name == "AcceptVerbs" || given.Count == 0) continue;
      var path = Route.TextOf(given[0]) ?? "{" + CodeFile.Written(given[0]) + "}";
      paths.Add(path.Replace("[controller]", Without((extending ?? cls).Type!.DeclaredName, "Controller")).Replace("[action]", Without(member?.Name ?? "[action]", "Async")));
    }
    return found ? (verbs.Count > 0 ? string.Join("/", verbs.Distinct()) : null, paths.Count > 0 ? paths.Distinct().ToList() : [""]) : (null, null);
  }

  private static string Without(string name, string end) => name.Length > end.Length && name.EndsWith(end) ? name[..^end.Length] : name;

  /// <summary>What a flow that starts here is called. Null when nothing outside the code starts it.</summary>
  public static string? EntryLabel(CodeMember member)
  {
    var cls = member.Owner;
    if (member.Route != null) return member.Route.Label;
    if (member.Node is ITopLevelCode) return $"main: {cls.Name}";
    if (member.Node is not IMethodDeclaration method || cls.Type is not (IClassLikeDeclaration and not IInterfaceDeclaration)) return null;
    var place = $"{cls.Name}.{member.Name}()";
    if (CodeClass.Has(method, "static")) return member.Name == "Main" ? $"main: {cls.Name}" : null;
    if (CodeClass.Has(method, "override") && member.Name == "ExecuteAsync" && cls.Parents.Contains("BackgroundService")) return "Background: " + place;
    if (!CodeClass.Has(method, "public")) return null;
    if (member.Name == "StartAsync" && cls.Parents.Overlaps(["IHostedService", "IHostedLifecycleService"])) return "Background: " + place;
    if (cls.Parents.Contains("Hub")) return CodeClass.Has(method, "override") ? null : "Message: " + place;
    if (PageHandler.IsMatch(member.Name) && cls.Parents.Contains("PageModel")) return "Page: " + place;
    if (!IsAction(member)) return null;
    var (verb, paths) = MappingOf(cls, member);
    var around = Around(cls);
    // Where the path comes from a pattern in the start-up code, only the action is known.
    if (around == null && paths?.Any(it => it != "") != true) return "Action: " + place;
    var full = (around ?? [""]).SelectMany(a => (paths ?? [""]).Select(b => b.StartsWith('/') || b.StartsWith("~/") ? Route.Join("", b.TrimStart('~')) : Route.Join(a, b))).Distinct();
    return $"{verb ?? "Any method"} {string.Join(", ", full)}";
  }

  /// <summary>Without any attribute, a public method of a controller still answers requests.</summary>
  public static bool IsAction(CodeMember member) => member.Node is IMethodDeclaration method && CodeClass.Has(method, "public") && !CodeClass.Has(method, "static") &&
    !CodeClass.Has(method, "override") && IsController(member.Owner) && !AttributesOf(method).Any(it => NameOf(it) == "NonAction");

  /// <summary>The paths of a controller, or else of the one it extends.</summary>
  private static List<string>? Around(CodeClass cls) => MappingOf(cls, null).Paths
    ?? cls.ProjectParents.Select(it => MappingOf(it, null, cls).Paths).FirstOrDefault(it => it != null);

  public static bool IsController(CodeClass cls) => cls.Type is IClassLikeDeclaration and not IInterfaceDeclaration && !AttributesOf(cls.Type).Any(it => NameOf(it) == "NonController") &&
    (AttributesOf(cls.Type).Any(it => NameOf(it) is "ApiController" or "Controller") || cls.Type.DeclaredName.EndsWith("Controller") || cls.Parents.Overlaps(["ControllerBase", "Controller"]));
}
