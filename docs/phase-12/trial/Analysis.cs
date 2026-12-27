using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Text;
using JetBrains.Application.BuildScript.Application.Zones;
using JetBrains.Application.Parts;
using JetBrains.Application.Progress;
using JetBrains.Lifetimes;
using JetBrains.ProjectModel;
using JetBrains.Rd.Tasks;
using JetBrains.ReSharper.Feature.Services.Protocol;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.CSharp;
using JetBrains.ReSharper.Psi.CSharp.Tree;
using JetBrains.ReSharper.Psi.Modules;
using JetBrains.ReSharper.Psi.Search;
using JetBrains.ReSharper.Psi.Tree;
using JetBrains.ReSharper.Psi.Files;
using JetBrains.ReSharper.Psi.Resolve;
using JetBrains.ReSharper.Resources.Shell;
using JetBrains.Text;
using JetBrains.Util;
using JetBrains.ReSharper.Psi.CSharp.DeclaredElements;

namespace CodeMap.CSharp
{
  [ZoneMarker]
  public class ZoneMarker : IRequire<JetBrains.ReSharper.Psi.CSharp.ILanguageCSharpZone> { }

  [SolutionComponent(Instantiation.ContainerAsyncPrimaryThread)]
  public class Host
  {
    public static int Attempts;
    private static bool IsCancelled(Exception e) => e is OperationCanceledException || e is AggregateException a && a.InnerExceptions.All(IsCancelled);
    public Host(Lifetime lifetime, ISolution solution)
    {
      if (!solution.HasProtocolSolution()) return;
      var model = solution.GetProtocolSolution().GetOrCreateExtension("codeMapModel", () => new CodeMapModel());
      model.Ask.SetAsync((life, request) => solution.GetPsiServices().Files.CommitWithRetryBackgroundRead(life, () =>
      {
        Attempts++;
        try { return new Reader(solution).Answer(request); }
        catch (Exception e) when (!IsCancelled(e)) { return "ERROR " + e; }
      }));
    }
  }

  public class Reader(ISolution solution)
  {
    private readonly StringBuilder _out = new();
    private string Root => solution.SolutionDirectory.FullPath;

    public string Answer(string request)
    {
      var parts = request.Split('\n', 3);
      var watch = Stopwatch.StartNew();
      {
        var project = solution.GetAllProjects().SelectMany(p => p.GetAllProjectFiles()).Where(f => f.Location.FullPath.Replace('\\', '/').EndsWith("/" + parts[1])).ToList();
        if (project.Count == 0) { _out.AppendLine("NOT FOUND " + parts[1] + " files=" + solution.GetAllProjects().Sum(p => p.GetAllProjectFiles().Count())); return _out.ToString(); }
        var source = project[0].ToSourceFile();
        if (parts[0] == "info") { foreach (var f in project[0].GetProject().GetAllProjectFiles()) _out.AppendLine("  FILE " + f.Location); foreach (var m in project[0].GetProject().GetPsiModules()) { _out.AppendLine("  MODULE " + m.DisplayName + " files " + m.SourceFiles.Count()); foreach (var s in m.SourceFiles) _out.AppendLine("   SRC " + s.Name); _out.AppendLine("   REFS " + m.GetReferences(null).Count()); } }
        else if (parts[0] == "text") OldText(source, parts[2]);
        else if (parts[0] == "map") return Map(source);
        else if (parts[0] == "together")
        {
          var all = ((ICSharpFile)source.GetDominantPsiFile<CSharpLanguage>()).Descendants<IMethodDeclaration>().ToEnumerable().Select(d => (IDeclaredElement)d.DeclaredElement).ToList();
          var found = source.GetPsiServices().Finder.FindReferences(all, SearchDomainFactory.Instance.CreateSearchDomain(solution, false), NullProgressIndicator.Create(), false);
          foreach (var by in found) _out.AppendLine($"  CALLER {Id(by.Resolve().DeclaredElement)} <- {Around(by.GetTreeNode())}");
        }
        else Resolved(source, parts[0] == "callers");
      }
      return _out + $"TIME {watch.ElapsedMilliseconds} ms, attempts so far {Host.Attempts}\n";
    }

    private void Resolved(IPsiSourceFile source, bool callers)
    {
      var file = source.GetDominantPsiFile<CSharpLanguage>() as ICSharpFile;
      if (file == null) { _out.AppendLine("NO TREE"); return; }
      Declarations(file);
      foreach (var node in file.Descendants())
      {
        foreach (var reference in node.GetFirstClassReferences())
        {
          var resolved = reference.Resolve();
          var candidates = resolved.DeclaredElement != null ? new[] { resolved.DeclaredElement } : resolved.Result.Candidates.ToArray();
          if (candidates.Length == 0 && resolved.ResolveErrorType == ResolveErrorType.IGNORABLE) continue;
          if (candidates.Length == 0) { _out.AppendLine($"  UNRESOLVED {reference.GetName()} line {Line(node)} [{resolved.ResolveErrorType}]"); continue; }
          foreach (var to in candidates)
            if (Wanted(to)) _out.AppendLine($"  CALL {Around(node)} -> {Id(to)} [{(candidates.Length == 1 ? "exact" : "possible")}] {(InProject(to) ? "project" : "library")} {reference.GetType().Name} line {Line(node)}");
        }
      }
      if (!callers) return;
      foreach (var member in file.Descendants<ICSharpDeclaration>().ToEnumerable().Select(d => d.DeclaredElement).OfType<ITypeMember>().Where(m => m is not ITypeElement).Distinct())
      {
        foreach (var by in member.GetPsiServices().Finder.FindAllReferences(member)) _out.AppendLine($"  CALLER {Id(member)} <- {Around(by.GetTreeNode())} in {by.GetTreeNode().GetSourceFile()?.Name}");
        if (member is IOverridableMember over)
          foreach (var super in over.GetImmediateSuperMembers()) _out.AppendLine($"  IMPLEMENTS {Id(member)} : {Id(super.Member)}");
      }
    }

    // One file as our own map model: its members, what they call, and what calls them.
    private readonly SortedDictionary<string, object> _files = new(), _classes = new(), _members = new(), _edges = new();
    private string Map(IPsiSourceFile source)
    {
      var file = (ICSharpFile)source.GetDominantPsiFile<CSharpLanguage>();
      foreach (var d in file.Descendants<ICSharpDeclaration>().ToEnumerable())
        if (d is ICSharpTypeMemberDeclaration and not ICSharpTypeDeclaration or IPrimaryConstructorDeclaration && Box(d, "changed") is { } from)
          foreach (var by in from.GetPsiServices().Finder.FindAllReferences(from)) Edge(Owner(by.GetTreeNode()), from, by.GetTreeNode());
      foreach (var node in file.Descendants())
        foreach (var reference in node.GetFirstClassReferences())
          if (reference.Resolve().DeclaredElement is { } to && Wanted(to) && to.GetDeclarations().Count > 0) Edge(Owner(node), to, node);
      foreach (var m in file.Descendants<IMethodDeclaration>().ToEnumerable().Select(d => d.DeclaredElement).Where(m => m != null))
        foreach (var super in m.GetImmediateSuperMembers()) if (Owner(super.Member.GetDeclarations().FirstOrDefault()) is { } o) Edge(o, m, null, "possible");
      return System.Text.Json.JsonSerializer.Serialize(new { files = _files.Values, classes = _classes.Values, members = _members.Values, edges = _edges.Values, languages = new[] { "C#" } });
    }

    private static void Put(SortedDictionary<string, object> to, string id, object value) { if (!to.ContainsKey(id)) to[id] = value; }

    private static ITreeNode Owner(ITreeNode node)
    {
      for (var n = node; n != null; n = n.Parent) if (n is ICSharpTypeMemberDeclaration and not ICSharpTypeDeclaration or IPrimaryConstructorDeclaration or ITopLevelCode) return n;
      return null;
    }

    private IDeclaredElement Box(ITreeNode node, string status = "existing")
    {
      if (node == null) return null;
      var path = node.GetSourceFile().GetLocation().FullPath.Replace('\\', '/').Substring(Root.Length + 1);
      var type = node.GetContainingNode<ICSharpTypeDeclaration>();
      var element = (node as IDeclaration)?.DeclaredElement;
      // A partial class has a box in each of its files.
      var classId = type == null ? "file:" + path : Id(type.DeclaredElement) + "@" + path;
      Put(_files, path, new { id = path, path, status = "changed", packageName = type?.OwnerNamespaceDeclaration?.QualifiedName ?? "" });
      Put(_classes, classId, new { id = classId, fileId = path, name = type?.DeclaredName ?? path.Split('/')[^1], kind = type switch { null => "file", IInterfaceDeclaration => "interface", IRecordDeclaration => "record", _ => "class" }, status = "existing" });
      var id = MemberId(node);
      var signature = element is IParametersOwner o and not IProperty ? $"{(element is IConstructor ? type?.DeclaredName : element.ShortName)}({string.Join(", ", o.Parameters.Select(p => p.Type.GetPresentableName(CSharpLanguage.Instance)))})" : element?.ShortName ?? "top-level code";
      var kind = element switch { IConstructor => "constructor", IField => "field", IProperty => "property", _ => "method" };
      if (status == "changed") _members[id] = new { id, classId, kind, signature, status, contentHash = Hash(node) }; else Put(_members, id, new { id, classId, kind, signature, status, contentHash = "" });
      return element;
    }

    private static string MemberId(ITreeNode node) => node is IDeclaration { DeclaredElement: { } e } ? Id(e) : "top-level:" + node.GetSourceFile()?.Name;

    private void Edge(ITreeNode from, IDeclaredElement to, ITreeNode at, string certainty = "exact")
    {
      if (from == null || Owner(to.GetDeclarations().FirstOrDefault()) is not { } target || MemberId(from) == MemberId(target)) return;
      Box(from); Box(target);
      Put(_edges, MemberId(from) + ">" + MemberId(target), new { from = MemberId(from), to = MemberId(target), kind = to is IConstructor ? "creates" : to is IField or IProperty ? "reads" : "calls", certainty, order = _edges.Count, callSites = at == null ? [] : new[] { new { line = Line(at) } } });
    }

    private void Declarations(ICSharpFile file)
    {
      if (file.TopLevelCode != null) _out.AppendLine("  MEMBER top-level code");
      foreach (var d in file.Descendants<ICSharpDeclaration>().ToEnumerable())
      {
        if (d is ICSharpTypeDeclaration type) _out.AppendLine($"  CLASS {Id(type.DeclaredElement)} {type.TypeDeclarationKeyword?.GetText()} parts={type.DeclaredElement?.GetDeclarations().Count} abstract={(type.DeclaredElement as IModifiersOwner)?.IsAbstract}");
        else if (d is ICSharpTypeMemberDeclaration or IPrimaryConstructorDeclaration) _out.AppendLine($"  MEMBER {(d.DeclaredElement == null ? d.DeclaredName : Id(d.DeclaredElement))} {d.GetType().Name} hash={Hash(d)}");
      }
    }

    /// <summary>A version from Git, which no project contains.</summary>
    private void OldText(IPsiSourceFile like, string text)
    {
      var service = CSharpLanguage.Instance.LanguageService();
      var lexer = service.GetPrimaryLexerFactory().CreateLexer(new StringBuffer(text));
      if (service.CreateParser(lexer, like.PsiModule, null).ParseFile() is not ICSharpFile file) { _out.AppendLine("NO TREE"); return; }
      JetBrains.ReSharper.Psi.ExtensionsAPI.Tree.SandBox.CreateSandBoxFor(file, like.PsiModule, CSharpLanguage.Instance);
      if (file.TopLevelCode != null) _out.AppendLine("  MEMBER top-level code");
      foreach (var d in file.Descendants<ICSharpDeclaration>().ToEnumerable())
        if (d is ICSharpTypeDeclaration or ICSharpTypeMemberDeclaration or IPrimaryConstructorDeclaration)
          _out.AppendLine($"  OLD {d.GetType().Name} {d.DeclaredName} ({string.Join(", ", d is ICSharpParametersOwnerDeclaration o ? o.ParameterDeclarations.Select(p => p.GetText()) : [])}) hash={Hash(d)}");
    }

    private static string Hash(ITreeNode node) =>
      string.Join(" ", node.Descendants<ITokenNode>().ToEnumerable().Where(t => !t.IsFiltered()).Select(t => t.GetText())).GetPlatformIndependentHashCode().ToString("x");

    private static bool Wanted(IDeclaredElement e) => e is IFunction and not ILocalFunction or IProperty or IEvent or IField;
    private static bool InProject(IDeclaredElement e) => e.GetDeclarations().Count > 0 || (e as IClrDeclaredElement)?.Module is IProjectPsiModule;
    private static string Id(IDeclaredElement e) => (e as IXmlDocIdOwner)?.XMLDocId ?? e?.ShortName ?? "?";
    private static int Line(ITreeNode n) => n.GetContainingFile() is { } f ? f.GetText().Take(n.GetTreeStartOffset().Offset).Count(c => c == '\n') + 1 : 0;

    private static string Around(ITreeNode node)
    {
      for (var n = node; n != null; n = n.Parent)
      {
        if (n is ICSharpTypeMemberDeclaration { DeclaredElement: { } member } and not ICSharpTypeDeclaration) return Id(member);
        if (n is ITopLevelCode) return "top-level code";
        if (n is ICSharpTypeDeclaration type) return Id(type.DeclaredElement) + " (class)";
      }
      return "(file)";
    }
  }
}
