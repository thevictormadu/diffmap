using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text.Json;
using System.Text.Json.Nodes;
using JetBrains.ProjectModel;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.CSharp.Tree;
using JetBrains.ReSharper.Psi.Tree;

namespace DiffMap.CSharp;

/// <summary>
/// Answers one question. It always runs in a read action, which may start again from the beginning. The names in an answer
/// are those of `RemoteLanguage.kt`.
/// </summary>
public class Answers
{
  private readonly Code _code;
  private readonly Searches _searches;
  private readonly LookHard _lookHard = new();

  private Answers(ISolution solution) => _searches = new Searches(_code = new Code(solution));

  public static string To(ISolution solution, string question)
  {
    var asked = JsonNode.Parse(question)!;
    using var context = CompilationContextCookie.GetExplicitUniversalContextIfNotSet();
    return JsonSerializer.Serialize(new { answer = new Answers(solution).To(asked) });
  }

  /// <summary>For the message in the map window.</summary>
  public static string Failed(Exception e) => JsonSerializer.Serialize(new { error = $"{e.GetType().Name}: {e.Message}" });

  private object? To(JsonNode asked)
  {
    var limit = (int?)asked["limit"] ?? 0;
    return (string?)asked["ask"] switch
    {
      "read" => asked["versions"]!.AsArray().Select(it => Read((string)it!["path"]!, (string?)it["text"])).ToList(),
      "members" => Each(asked, Box),
      "calls" => Each(asked, CallsOf),
      "callers" => CallersOf(asked, limit),
      "implementations" => Each(asked, it => ImplementationsOf(it, limit)),
      "start" => StartAt((string)asked["path"]!, (int)asked["offset"]!) ?? new { },
      "locate" => Locate((string)asked["id"]!) ?? new { },
      var other => throw new ArgumentException($"There is no question called {other}."),
    };
  }

  private List<CodeMember?> Members(JsonNode asked) => asked["ids"]!.AsArray().Select(it => _code.Member((string)it!)).ToList();
  private List<object?> Each(JsonNode asked, Func<CodeMember, object> answer) => Members(asked).Select(it => it == null ? null : answer(it)).ToList();

  private object? Read(string path, string? text)
  {
    var file = text != null ? _code.Read(path, text) : _code.Working(path) ?? (File.Exists(path) ? _code.Read(path, File.ReadAllText(path)) : null);
    return file == null ? null : Place(file, file.Classes(_code).Select(it => Class(it, whole: true)).ToList());
  }

  private object Place(CodeFile file, List<object>? classes = null) => new
  {
    path = file.Path, packageName = file.Namespace, module = file.Module, test = file.IsTest, layer = file.LayerIn(_code), onlyClass = file.OnlyClass(_code), classNames = file.ClassNames(_code), classes = classes ?? [],
  };

  private object Class(CodeClass it, bool whole = false) => new
  {
    id = it.Id, parentId = it.Parent?.Id, name = it.Name, kind = it.Kind, nameInFile = it.NameInFile, isAbstract = it.IsAbstract,
    facts = whole ? Facts.Of(it) : null, header = whole ? it.Header.ToList() : [], members = whole ? it.Members.Select(member => Member(member, whole: true)).ToList() : [],
  };

  private object Member(CodeMember it, bool whole = false) => new
  {
    id = it.Id, classId = it.Owner.Id, kind = it.Kind, signature = it.Signature, hash = it.Hash, returns = it.Returns,
    reasons = it.Owner.File.IsTest ? [] : _lookHard.ReasonsIn(it), entryLabel = Web.EntryLabel(it), facts = whole ? Facts.Of(it) : null,
    tokens = whole ? it.Tokens : [], bodyTokens = whole ? it.BodyTokens : [], code = whole ? it.Code : "", hasBody = it.BodyTokens.Count > 0,
  };

  private object Box(CodeMember it) => Box(new Target(it.Owner, it));

  private object Box(Target it)
  {
    var classes = new List<object>();
    for (var cls = it.Class; cls != null; cls = cls.Parent) classes.Add(Class(cls));
    return new { file = Place(it.Class.File), classes, member = it.Member == null ? null : Member(it.Member) };
  }

  private object CallsOf(CodeMember member)
  {
    var calls = new Calls(_code, member);
    return new
    {
      edges = calls.Edges.Select((edge, i) => new
      {
        to = Box(edge.To), kind = edge.Kind, order = i + 1,
        // An arrow only carries a condition when none of its calls run without one.
        context = edge.Sites.Any(it => it.Context == null) ? null : edge.Sites[0].Context,
        callSites = edge.Sites.Select(it => new { line = it.Line, order = it.Order, context = it.Context }),
      }),
      unresolved = calls.Unresolved.Select(it => new { from = member.Id, text = it.Text, line = it.Line }),
      libraryCalls = calls.Library,
    };
  }

  private List<object?> CallersOf(JsonNode asked, int limit)
  {
    var members = Members(asked);
    var found = new Queue<Searches.Callers>(_searches.CallersOf(members.Where(it => it != null).Select(it => it!).ToList(), limit));
    return members.Select(it => it == null ? null : (object)Shown(found.Dequeue())).ToList();
    object Shown(Searches.Callers it) => new { callers = it.Found.Values.Select(Box).ToList(), viaParent = it.ViaParent, complete = it.Complete };
  }

  private object ImplementationsOf(CodeMember member, int limit)
  {
    var (count, members) = _searches.ImplementationsOf(member, limit);
    return new { count, members = members.Select(Box).ToList() };
  }

  private object? StartAt(string path, int offset)
  {
    if (_code.Working(path) is not { } file || file.Tree.FindTokenAt(new TreeOffset(offset)) is not { } at) return null;
    if (_code.MemberAround(at) is { Kind: not "field" } member) return new { member = member.Id };
    var cls = Code.TypeAround(at) is { } type ? _code.ClassOf(file, type) : null;
    var options = cls?.Members.Where(it => it.Kind != "field").Select(it => new { id = it.Id, signature = it.Signature, offset = it.NameOffset }).ToList();
    return options is { Count: > 0 } ? new { options } : null;
  }

  private object? Locate(string id)
  {
    if (_code.Member(id) is { } member) return new { path = member.Owner.File.Path, offset = member.NameOffset };
    if (_code.Class(id) is not { } cls) return null;
    return new { path = cls.File.Path, offset = cls.Type?.GetNameRange().StartOffset.Offset ?? 0 };
  }
}
