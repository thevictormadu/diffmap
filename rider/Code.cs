using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using JetBrains.ProjectModel;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.Caches;
using JetBrains.ReSharper.Psi.CSharp;
using JetBrains.ReSharper.Psi.CSharp.Tree;
using JetBrains.ReSharper.Psi.ExtensionsAPI.Tree;
using JetBrains.ReSharper.Psi.Files;
using JetBrains.ReSharper.Psi.Modules;
using JetBrains.ReSharper.Psi.Tree;
using JetBrains.ReSharper.Psi.Util;
using JetBrains.Text;
using JetBrains.Util;

namespace CodeMap.CSharp;

/// <summary>One C# file in one version. The working version comes from a project, an old one only from its text.</summary>
public class CodeFile(string path, ICSharpFile tree, IPsiSourceFile? source)
{
  /// <summary>Those of xUnit, NUnit and MSTest, and their usual variants, such as `StaFact`.</summary>
  private static readonly Regex TestAttribute = new("^(\\w*Fact|\\w*Theory|Test|TestCase|TestCaseSource|TestFixture|SetUpFixture|\\w*TestMethod|TestClass)$");

  private List<CodeClass>? _classes;
  private int[]? _lines;

  public string Path => path;
  public IPsiSourceFile? Source => source;
  public ICSharpFile Tree => tree;
  public string Module { get; } = source?.GetProject()?.Name ?? "";
  public string Namespace { get; } = tree.Descendants<ICSharpNamespaceDeclaration>().ToEnumerable().FirstOrDefault()?.QualifiedName ?? "";

  /// <summary>Only what the file itself says. A wrong "no" would claim that nothing tests a method.</summary>
  public bool IsTest { get; } = tree.Descendants<IAttribute>().ToEnumerable()
    .Any(it => TestAttribute.IsMatch(Web.NameOf(it)));

  /// <summary>The layer that ASP.NET names. Anything else is not guessed.</summary>
  public string? LayerIn(Code code) => Classes(code).Any(Web.IsController) ? "Controller" : null;

  /// <summary>Most files have no routes, and then nobody has to look for them.</summary>
  public bool MayHaveRoutes { get; } = tree.GetText().Contains(".Map");

  /// <summary>With nested classes, outer ones first. The code of a file outside any class is a class of its own.</summary>
  public List<CodeClass> Classes(Code code) => _classes ??= Find(code);

  private List<CodeClass> Find(Code code)
  {
    var found = new List<CodeClass>();
    if (tree.TopLevelCode is { } top) found.Add(new CodeClass(code, this, top));
    foreach (var type in tree.Descendants<ICSharpTypeDeclaration>().ToEnumerable())
      if (type is not IExtensionDeclaration) found.Add(new CodeClass(code, this, type));
    return found;
  }

  /// <summary>The one class in a file of the same name, when there is nothing else in it.</summary>
  public string? OnlyClass(Code code) =>
    Classes(code) is [{ Type: { } type } only] && tree.Sections.Count == 0 && type.DeclaredName == System.IO.Path.GetFileNameWithoutExtension(path) ? only.Id : null;

  /// <summary>Every class in the file by its id. Two parts of one class in the same file count once.</summary>
  public Dictionary<string, string> ClassNames(Code code) =>
    Classes(code).Where(it => it.Type != null).GroupBy(it => it.Id).ToDictionary(it => it.Key, it => it.First().NameInFile);

  public int LineOf(ITreeNode node)
  {
    _lines ??= tree.GetText().Select((c, i) => (c, i)).Where(it => it.c == '\n').Select(it => it.i).ToArray();
    var at = Array.BinarySearch(_lines, node.GetTreeStartOffset().Offset);
    return (at < 0 ? ~at : at) + 1;
  }

  /// <summary>As the developer wrote it, on one line. An old version cannot always say what a type is.</summary>
  public static string Written(ITreeNode? node) => node == null ? "" : Regex.Replace(node.GetText(), @"\s+", " ").Trim();
}

/// <summary>A class, record, interface, enum or delegate in one file, or the code of a file outside any class.</summary>
public class CodeClass
{
  private readonly Code _code;
  private List<CodeMember>? _members;

  public CodeFile File { get; }
  public ICSharpTypeDeclaration? Type { get; }
  private readonly ITopLevelCode? _top;

  public CodeClass(Code code, CodeFile file, ICSharpTypeDeclaration type) : this(code, file)
  {
    Type = type;
    Id = code.IdOf(type, file.Path);
  }

  public CodeClass(Code code, CodeFile file, ITopLevelCode top) : this(code, file)
  {
    _top = top;
    Id = "file:" + code.Relative(file.Path);
  }

  private CodeClass(Code code, CodeFile file)
  {
    _code = code;
    File = file;
    Id = "";
  }

  public string Id { get; }

  public CodeClass? Parent => Type == null ? null : Code.TypeAround(Type.Parent) is { } around ? _code.ClassOf(File, around) : null;
  public string Name => Type == null ? Path.GetFileName(File.Path) : Type.DeclaredName + CodeFile.Written(Type.TypeParameterList);

  /// <summary>The same in every version of the file. A namespace only counts where one file has several.</summary>
  public string NameInFile
  {
    get
    {
      if (Type == null) return Name;
      var name = Parent is { } parent ? parent.NameInFile + "." + Name : Name;
      var several = Parent == null && File.Tree.Descendants<ICSharpNamespaceDeclaration>().ToEnumerable().Skip(1).Any();
      return several ? name + "@" + Code.NamespaceOf(Type) : name;
    }
  }

  public string Kind => Type switch
  {
    null => "file",
    IInterfaceDeclaration => "interface",
    IRecordDeclaration => "record",
    IEnumDeclaration => "enum",
    _ => "class",
  };

  private HashSet<string>? _parents;

  /// <summary>The names of everything it extends and implements, as far as can be known.</summary>
  public HashSet<string> Parents => _parents ??= (Type?.Children().OfType<IExtendsList>().SelectMany(it => it.ExtendedTypes)
      .Select(it => Regex.Replace(CodeFile.Written(it.TypeUsage), "<.*", "").Split('.', ':')[^1]) ?? [])
    .Concat(Type?.DeclaredElement?.GetAllSuperTypes().Select(it => it.GetClrName().ShortName.Split('`')[0]) ?? []).ToHashSet();

  /// <summary>The classes in the project that it extends, the closest first.</summary>
  public IEnumerable<CodeClass> ProjectParents =>
    (Type?.DeclaredElement as IClass)?.GetAllSuperClasses().Select(it => it.GetTypeElement()).Where(it => it != null).Select(it => _code.ClassOf(it!)).OfType<CodeClass>() ?? [];

  public bool IsAbstract => Type != null && Has(Type, "abstract");

  /// <summary>What is written before the opening brace, apart from constructor parameters, which are members.</summary>
  public IEnumerable<string> Header => Type == null
    ? []
    : Type.Children().Where(it => it is not (IPrimaryConstructorDeclaration or IClassBody or IEnumBody)).SelectMany(it => Tokens(it, inner => inner is IArgumentList));

  public List<CodeMember> Members => _members ??= Find();

  private List<CodeMember> Find()
  {
    var found = new List<CodeMember>();
    if (_top != null) found.Add(new CodeMember(this, _top, "method", "top-level code"));
    if (Type != null) Collect(Type, found);
    if (File.MayHaveRoutes) found.AddRange(found.ToList().SelectMany(it => it.Routes));
    // The two halves of a partial method can be in one class. A record can also write out the property of a parameter itself.
    return found.GroupBy(it => it.Id).Select(same => same.FirstOrDefault(it => it.BodyTokens.Count > 0) ?? same.Last()).ToList();
  }

  private void Collect(ITreeNode node, List<CodeMember> found)
  {
    foreach (var child in node.Children())
    {
      if (child is IPrimaryConstructorDeclaration primary)
      {
        if (primary.Params is not { ParameterDeclarations.Count: > 0 }) continue;
        found.Add(CodeMember.Of(this, primary));
        if (Type is IRecordDeclaration) found.AddRange(primary.Params.ParameterDeclarations.Select(it => CodeMember.Positional(this, it)));
      }
      else if (child is ICSharpTypeDeclaration and not IExtensionDeclaration) continue;
      else if (child is ICSharpTypeMemberDeclaration and not IExtensionDeclaration) found.Add(CodeMember.Of(this, (ICSharpDeclaration)child));
      else Collect(child, found);
    }
  }

  public static bool Has(ITreeNode declaration, string modifier) =>
    (declaration as ICSharpModifiersOwnerDeclaration)?.ModifiersList is { } list && Tokens(list).Contains(modifier) ||
    declaration.Parent is IMultipleFieldDeclaration { ModifiersList: { } shared } && Tokens(shared).Contains(modifier);

  /// <summary>Without spaces and comments, so that they never count as a change.</summary>
  public static IEnumerable<string> Tokens(ITreeNode node, Func<ITreeNode, bool>? leaveOut = null)
  {
    if (leaveOut?.Invoke(node) == true || node.IsFiltered()) yield break;
    if (node is ITokenNode)
    {
      if (node.GetText() is { Length: > 0 } text) yield return text;
      yield break;
    }
    foreach (var child in node.Children())
      foreach (var token in Tokens(child, leaveOut)) yield return token;
  }
}

/// <summary>A method, constructor, property, field or event, as the map shows it.</summary>
public class CodeMember(CodeClass owner, ITreeNode node, string kind, string key, string? signature = null, string? returns = null)
{
  public CodeClass Owner => owner;
  public ITreeNode Node => node;
  public string Kind => kind;
  public string Signature => signature ?? key;
  public string? Returns => returns;
  public string Id { get; } = owner.Id + "#" + key;

  /// <summary>`int a, b;` is two fields with one type.</summary>
  public ITreeNode Whole => node.Parent is IMultipleDeclaration all ? all : node;

  private IReadOnlyList<string>? _tokens;
  public IReadOnlyList<string> Tokens => _tokens ??= CodeClass.Tokens(Whole, it => it != node && it is IMultipleDeclarationMember && it.Parent == Whole || LeavesOut(it)).ToList();

  private IReadOnlyList<string>? _body;
  public IReadOnlyList<string> BodyTokens => _body ??= Bodies(node).SelectMany(it => CodeClass.Tokens(it, LeavesOut)).ToList();

  /// <summary>Set when this is a route that is written as a call.</summary>
  public Route? Route { get; init; }

  public string Name => Route != null ? Signature : Signature.Split('(')[0].TrimEnd();

  /// <summary>A route is a row of its own, so it is not part of the method it is written in.</summary>
  public bool LeavesOut(ITreeNode it) => it != node && owner.File.MayHaveRoutes && CodeMap.CSharp.Route.IsRow(it);

  /// <summary>Everything in it, in the order it is written.</summary>
  public IEnumerable<ITreeNode> Inside => CodeMap.CSharp.Code.Within(Whole, LeavesOut);

  /// <summary>The routes written in it, as rows.</summary>
  public IEnumerable<CodeMember> Routes => CodeMap.CSharp.Code.Within(node).Where(it => it != node)
    .Select(it => CodeMap.CSharp.Route.Of(it) is { } route ? new CodeMember(owner, it, "method", route.Label) { Route = route } : null).OfType<CodeMember>();

  public string Code => Whole.GetText().Trim();
  public string Hash => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(string.Join('\0', Tokens))), 0, 8).ToLowerInvariant();

  /// <summary>What to search for. Only in the working version.</summary>
  public IDeclaredElement? Element => node is ICSharpParameterDeclaration positional
    ? owner.Type?.DeclaredElement?.Properties.FirstOrDefault(it => it.ShortName == positional.DeclaredName)
    : (node as IDeclaration)?.DeclaredElement;

  public bool IsInExtension => node.GetContainingNode<ICSharpTypeDeclaration>() is IExtensionDeclaration;

  /// <summary>Where a class passes arguments on to the constructor of its parent, that is part of its own constructor.</summary>
  public IEnumerable<ITreeNode> Parts => node is IPrimaryConstructorDeclaration
    ? new[] { node }.Concat(owner.Type!.Children().OfType<IExtendsList>().SelectMany(it => it.ExtendedTypes).Where(it => it.ArgumentList != null))
    : [node];

  public int NameOffset => ((node as ICSharpTypeMemberDeclaration)?.GetNameRange() is { Length: > 0 } name ? name.StartOffset : node.GetTreeStartOffset()).Offset;

  private static IEnumerable<ITreeNode> Bodies(ITreeNode node)
  {
    if (node is IAccessorOwnerDeclaration accessors)
      foreach (var accessor in accessors.AccessorDeclarations)
        foreach (var body in Bodies(accessor)) yield return body;
    if (node is ICSharpFunctionDeclaration { Body: { } block }) yield return block;
    if (node is IExpressionBodyOwnerDeclaration { ArrowClause: { } arrow }) yield return arrow;
    if (node is ITopLevelCode or IInvocationExpression) yield return node;
  }

  public static CodeMember Of(CodeClass owner, ICSharpDeclaration node)
  {
    var name = From(node) + node.DeclaredName;
    CodeMember Method(string key, ITypeUsage? returned) => new(owner, node, "method", key, null, CodeFile.Written(returned) is { Length: > 0 } type and not "void" ? type : null);
    CodeMember Field(ITypeUsage? type, string before = "") => new(owner, node, "field", name, $"{name}: {before}{CodeFile.Written(type)}");
    CodeMember Property(string key, ITypeUsage? type) =>
      Bodies(node).Any() ? Method(key, type)
      : IsPrivate(node) ? new(owner, node, "field", key, $"{key}: {CodeFile.Written(type)}")
      : new(owner, node, "property", key, $"{key} ({string.Join(", ", ((IAccessorOwnerDeclaration)node).AccessorDeclarations.Where(it => !CodeClass.Has(it, "private")).Select(Accessor))})");
    var constructor = $"{owner.Type?.DeclaredName}(";
    return node switch
    {
      IPrimaryConstructorDeclaration it => new(owner, node, "constructor", constructor + Types(it.Params) + ")"),
      IConstructorDeclaration when CodeClass.Has(node, "static") => new(owner, node, "constructor", "static constructor"),
      IConstructorDeclaration it => new(owner, node, "constructor", constructor + Types(it.Params) + ")"),
      IDestructorDeclaration => new(owner, node, "method", "~", $"~{owner.Type?.DeclaredName}()"),
      IConversionOperatorDeclaration it => Method($"{it.Modifier?.GetText()} operator {CodeFile.Written(it.TypeUsage)}({Types(it.Params)})", it.TypeUsage),
      ISignOperatorDeclaration it => Method($"operator {(it.IsChecked ? "checked " : "")}{it.OperatorSign?.GetText()}({Types(it.Params)})", it.TypeUsage),
      IMethodDeclaration it => Method($"{name}{CodeFile.Written(it.TypeParameterList)}({Types(it.Params)})", it.TypeUsage),
      IIndexerDeclaration it => Property($"{From(node)}this[{Types(it.Params)}]", it.TypeUsage),
      IPropertyDeclaration it => Property(name, it.TypeUsage),
      IEventDeclaration it => Bodies(node).Any() ? Method(name, null) : Field(it.DelegateTypeUsage ?? (node.Parent as IMultipleDeclaration)?.TypeUsage, "event "),
      IFieldDeclaration it => Field(it.TypeUsage ?? (node.Parent as IMultipleDeclaration)?.TypeUsage),
      IConstantDeclaration it => Field(it.TypeUsage ?? (node.Parent as IMultipleDeclaration)?.TypeUsage),
      IEnumMemberDeclaration => new(owner, node, "field", name),
      _ => Method(name, null),
    };
  }

  /// <summary>`record Line(string Name)` has a property for each parameter.</summary>
  public static CodeMember Positional(CodeClass owner, ICSharpParameterDeclaration node)
  {
    var set = owner.Type is IRecordDeclaration { IsStruct: true } && !CodeClass.Has(owner.Type, "readonly");
    return new(owner, node, "property", node.DeclaredName, $"{node.DeclaredName} (get, {(set ? "set" : "init")})");
  }

  private static string Accessor(IAccessorDeclaration it) => it.Kind == AccessorKind.GETTER ? "get" : it.IsInitOnly ? "init" : "set";

  private static bool IsPrivate(ICSharpDeclaration node) =>
    node.GetContainingNode<ICSharpTypeDeclaration>() is not IInterfaceDeclaration && (node as IInterfaceQualificationOwner)?.InterfaceQualification == null &&
    !new[] { "public", "internal", "protected" }.Any(it => CodeClass.Has(node, it));

  /// <summary>The interface a member is written for, or the type that an extension block extends.</summary>
  private static string From(ICSharpDeclaration node)
  {
    if ((node as IInterfaceQualificationOwner)?.InterfaceQualification is { } explicitly) return CodeFile.Written(explicitly).TrimEnd('.') + ".";
    return node.GetContainingNode<ICSharpTypeDeclaration>() is IExtensionDeclaration { ParameterList: { } receiver } ? Types(receiver) + "." : "";
  }

  private static string Types(IFormalParameterList? list) => list == null ? "" : string.Join(", ", list.ParameterDeclarations.Select(it =>
    it.TypeUsage == null ? CodeFile.Written(it) : string.Join(" ", it.Children().TakeWhile(part => part != it.TypeUsage)
      .Where(part => part is not IAttributeSectionList).SelectMany(part => CodeClass.Tokens(part)).Append(CodeFile.Written(it.TypeUsage)))));
}

/// <summary>Finds files, classes and members. Made anew for each question, because code changes in between.</summary>
public class Code(ISolution solution)
{
  private readonly Dictionary<IPsiSourceFile, CodeFile?> _files = new();
  private readonly Dictionary<string, List<string>> _places = new();
  private readonly ISymbolScope _types = solution.GetPsiServices().Symbols.GetSymbolScope(LibrarySymbolScope.NONE, true);
  private readonly string _root = solution.SolutionDirectory.FullPath;

  public ISolution Solution => solution;

  /// <summary>The same on every computer. A folder can be called C#, and the # ends the class in the id of a member.</summary>
  public string Relative(string path) => Path.GetRelativePath(_root, path).Replace('\\', '/').Replace("%", "%25").Replace("#", "%23");
  private string Absolute(string relative) => Slashes(Path.GetFullPath(Path.Combine(_root, relative.Replace("%23", "#").Replace("%25", "%"))));
  private static string Slashes(string path) => path.Replace('\\', '/');

  // Files

  public CodeFile? Working(string path) => SourceAt(path) is { } source ? FileOf(source) : null;

  /// <summary>For a version from Git, or a file that no project has. Nothing in it can be followed.</summary>
  public CodeFile? Read(string path, string text)
  {
    var module = (SourceAt(path) ?? AnySource())?.PsiModule ?? throw new InvalidOperationException("No project of this solution has C# code.");
    var service = CSharpLanguage.Instance!.LanguageService()!;
    var lexer = service.GetPrimaryLexerFactory().CreateLexer(new StringBuffer(text.Replace("\r\n", "\n")));
    if (service.CreateParser(lexer, module, null).ParseFile() is not ICSharpFile tree) return null;
    SandBox.CreateSandBoxFor(tree, module, CSharpLanguage.Instance);
    return new CodeFile(path, tree, SourceAt(path));
  }

  private IPsiSourceFile? SourceAt(string path) => solution.FindProjectItemsByLocation(VirtualFileSystemPath.Parse(path, InteractionContext.SolutionContext))
    .OfType<IProjectFile>().Select(it => it.ToSourceFile()).FirstOrDefault(it => it != null && it.PrimaryPsiLanguage.Is<CSharpLanguage>());

  private IPsiSourceFile? AnySource() => solution.GetAllProjects().SelectMany(it => it.GetAllProjectFiles()).Select(it => it.ToSourceFile())
    .FirstOrDefault(it => it != null && it.PrimaryPsiLanguage.Is<CSharpLanguage>());

  private CodeFile? FileOf(IPsiSourceFile source)
  {
    if (_files.TryGetValue(source, out var known)) return known;
    return _files[source] = IsOurs(source) && source.GetDominantPsiFile<CSharpLanguage>() is ICSharpFile tree ? new CodeFile(Slashes(source.GetLocation().FullPath), tree, source) : null;
  }

  /// <summary>Code that a build writes is not the developer's, and neither is the C# inside a page.</summary>
  private static bool IsOurs(IPsiSourceFile source) =>
    source.ToProjectFile() != null && source.PrimaryPsiLanguage.Is<CSharpLanguage>() && !Slashes(source.GetLocation().FullPath).Contains("/obj/");

  // Classes

  /// <summary>As .NET names it, and with its file where the same name is in several: a partial class, or two projects.</summary>
  public string IdOf(ICSharpTypeDeclaration type, string path)
  {
    var name = NameOf(type);
    if (!_places.TryGetValue(name, out var places))
      _places[name] = places = _types.GetTypeElementsByCLRName(name).SelectMany(it => it.GetDeclarations()).Select(it => it.GetSourceFile())
        .Where(it => it != null && IsOurs(it)).Select(it => Slashes(it!.GetLocation().FullPath)).Distinct().ToList();
    return places.All(it => it == path) ? name : name + "@" + Relative(path);
  }

  private static string NameOf(ICSharpTypeDeclaration type)
  {
    var name = type.DeclaredName + (type.TypeParameters.Count is > 0 and var count ? "`" + count : "");
    if (TypeAround(type.Parent) is { } outer) return NameOf(outer) + "+" + name;
    return NamespaceOf(type) is { Length: > 0 } space ? space + "." + name : name;
  }

  public static string NamespaceOf(ITreeNode node) => node.GetContainingNode<ICSharpNamespaceDeclaration>()?.QualifiedName ?? "";

  /// <summary>The methods in an extension block belong to the class around it.</summary>
  public static ICSharpTypeDeclaration? TypeAround(ITreeNode? node)
  {
    for (; node != null; node = node.Parent)
      if (node is ICSharpTypeDeclaration type and not IExtensionDeclaration) return type;
    return null;
  }

  public CodeClass? ClassOf(CodeFile file, ICSharpTypeDeclaration type) => file.Classes(this).FirstOrDefault(it => it.Type == type);

  public CodeClass? ClassOf(ITypeElement type) => type.GetDeclarations().OfType<ICSharpTypeDeclaration>().Where(it => it is not IExtensionDeclaration)
    .Select(it => it.GetSourceFile() is { } source && FileOf(source) is { } file ? ClassOf(file, it) : null).FirstOrDefault(it => it != null);

  public CodeClass? Class(string id)
  {
    if (id.StartsWith("file:")) return Working(Absolute(id[5..]))?.Classes(this).FirstOrDefault(it => it.Id == id);
    return _types.GetTypeElementsByCLRName(id.Split('@')[0]).SelectMany(it => it.GetDeclarations()).OfType<ICSharpTypeDeclaration>()
      .Select(it => it.GetSourceFile() is { } source && FileOf(source) is { } file ? ClassOf(file, it) : null).FirstOrDefault(it => it?.Id == id);
  }

  /// <summary>A node and everything in it, without what <paramref name="leaveOut"/> names.</summary>
  public static IEnumerable<ITreeNode> Within(ITreeNode node, Func<ITreeNode, bool>? leaveOut = null)
  {
    if (leaveOut?.Invoke(node) == true) yield break;
    yield return node;
    foreach (var child in node.Children())
      foreach (var inner in Within(child, leaveOut)) yield return inner;
  }

  // Members

  public CodeMember? Member(string id) => id.LastIndexOf('#') is > 0 and var at ? Class(id[..at])?.Members.FirstOrDefault(it => it.Id == id) : null;

  /// <summary>The member that <paramref name="node"/> is written in. Lambdas and local functions belong to what is around them.</summary>
  public CodeMember? MemberAround(ITreeNode? node)
  {
    for (var it = node; it != null; it = it.Parent)
    {
      if (it is ICSharpTypeDeclaration and not IExtensionDeclaration) return null;
      if (Route.IsRow(it)) return MemberOf(it);
      if (it is IExtendedType { ArgumentList: not null } && TypeAround(it) is IClassLikeDeclaration { PrimaryConstructorDeclaration: { } primary }) return MemberOf(primary);
      if (it is ICSharpTypeMemberDeclaration and not IExtensionDeclaration or IPrimaryConstructorDeclaration or ITopLevelCode) return MemberOf(it);
    }
    return null;
  }

  private CodeMember? MemberOf(ITreeNode declaration)
  {
    if (declaration.GetSourceFile() is not { } source || FileOf(source) is not { } file) return null;
    var owner = TypeAround(declaration) is { } type ? ClassOf(file, type) : file.Classes(this).FirstOrDefault(it => it.Type == null);
    return owner?.Members.FirstOrDefault(it => it.Node == declaration);
  }

  /// <summary>Of the two halves of a partial method, the one with the code.</summary>
  public CodeMember? MemberOf(IDeclaredElement element) => element.GetDeclarations().Select(MemberOf).Where(it => it != null)
    .OrderByDescending(it => it!.BodyTokens.Count > 0).FirstOrDefault() ?? (element is IProperty { ContainingType: IRecord record } ? PositionalIn(record, element.ShortName) : null);

  /// <summary>Rider does not say where the property of a record's parameter comes from.</summary>
  private CodeMember? PositionalIn(IRecord record, string name) => record.GetDeclarations().OfType<IRecordDeclaration>()
    .Where(it => it.PrimaryConstructorDeclaration != null).Select(it => it.GetSourceFile() is { } source && FileOf(source) is { } file ? ClassOf(file, it) : null)
    .SelectMany(it => it?.Members ?? []).FirstOrDefault(it => it.Node is ICSharpParameterDeclaration && it.Signature.StartsWith(name + " "));

  public static bool IsInProject(IDeclaredElement element) =>
    element.GetDeclarations().Count > 0 || element is IClrDeclaredElement { Module: IProjectPsiModule };
}
