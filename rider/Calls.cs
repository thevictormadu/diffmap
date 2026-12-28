using System.Collections.Generic;
using System.Linq;
using JetBrains.Application;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.CSharp.DeclaredElements;
using JetBrains.ReSharper.Psi.CSharp.Tree;
using JetBrains.ReSharper.Psi.Resolve;
using JetBrains.ReSharper.Psi.Tree;

namespace DiffMap.CSharp;

/// <summary>Where an arrow leads: a member, or a class whose constructor nobody wrote.</summary>
public record Target(CodeClass Class, CodeMember? Member)
{
  public string Id => Member?.Id ?? Class.Id;
}

/// <summary>Everything one member calls, creates, reads and writes, in the order it runs.</summary>
public class Calls
{
  private static readonly HashSet<string> Reflection =
    ["System.Reflection.MethodBase.Invoke", "System.Reflection.MethodInfo.Invoke", "System.Reflection.ConstructorInfo.Invoke", "System.Activator.CreateInstance", "System.Delegate.DynamicInvoke"];

  private readonly Code _code;
  private readonly CodeMember _member;
  private readonly Dictionary<(string, string), Edge> _found = new();
  private readonly HashSet<string> _library = [];

  private int _order;

  /// <summary>The order counts all the calls of the member, where edges only count arrows.</summary>
  public record Edge(Target To, string Kind, List<(int Line, int Order, string? Context)> Sites);

  public List<Edge> Edges { get; } = [];
  public List<(string Text, int Line)> Unresolved { get; } = [];
  public List<string> Library { get; } = [];

  public Calls(Code code, CodeMember member)
  {
    (_code, _member) = (code, member);
    // With several target frameworks, the same name can mean different things.
    using var context = CompilationContextCookie.OverrideOrCreate(member.Owner.File.Source!.ResolveContext);
    foreach (var part in member.Parts) Visit(part);
  }

  /// <summary>Names in here are not calls or reads.</summary>
  public static bool IsOnlyNamed(ITreeNode node) =>
    node is IAttributeSectionList or IAttributeSection or ITypeUsage or IDocCommentBlock || node is IInvocationExpression call && call.IsNameofOperator();

  /// <summary>A call comes after its arguments, which is the order the code runs in.</summary>
  private void Visit(ITreeNode node)
  {
    if (IsOnlyNamed(node) || _member.LeavesOut(node)) return;
    Interruption.Current.CheckAndThrow();
    switch (node)
    {
      case IAssignmentExpression { Dest: IReferenceExpression or IElementAccessExpression } assignment:
        VisitChildren(assignment.Dest);
        if (assignment.Source != null) Visit(assignment.Source);
        Follow(assignment.Dest);
        Follow(assignment);
        break;
      case IObjectCreationExpression creation:
        VisitChildren(creation, creation.Initializer);
        Follow(creation);
        if (creation.Initializer != null) Visit(creation.Initializer);
        break;
      default:
        VisitChildren(node);
        Follow(node);
        break;
    }
  }

  private void VisitChildren(ITreeNode node, ITreeNode? without = null)
  {
    foreach (var child in node.Children())
      if (child != without) Visit(child);
  }

  private void Follow(ITreeNode node)
  {
    foreach (var reference in node.GetFirstClassReferences())
    {
      var resolved = reference.Resolve();
      var element = resolved.DeclaredElement ?? (resolved.Result.Candidates.Count == 1 ? resolved.Result.Candidates[0] : null);
      if (element is IAccessor accessor) element = accessor.OwnerMember;
      switch (element)
      {
        case ILocalFunction: break; // Its code is part of this member already.
        case IConstructor constructor: Create(constructor, node); break;
        // Adding two numbers is not worth mentioning.
        case IOperator: if (element.GetDeclarations().Count > 0) Add(element, "calls", node); break;
        case IMethod method: Call(method, node); break;
        // `total += 1` is followed from `total`.
        case IProperty or IEvent or IField: if (node is not IAssignmentExpression) Access((ITypeMember)element, node); break;
        // A value is called. What runs is decided elsewhere.
        default: if (node is IInvocationExpression || element == null && node is IObjectCreationExpression) NotFound(node); break;
      }
    }
  }

  private void Call(IMethod method, ITreeNode node)
  {
    var invoked = node is IReferenceExpression && node.Parent is IInvocationExpression around && around.InvokedExpression == node;
    if (invoked) return;
    var type = method.ContainingType;
    if (type is IDelegate || Reflection.Contains($"{type?.GetClrName().FullName}.{method.ShortName}")) NotFound(node);
    else if (Code.IsInProject(method)) Add(method, "calls", node, node is IReferenceExpression ? "method reference" : null);
    // What `foreach` or `await` calls was not written by anyone, so it is only worth mentioning in the project.
    else if (node is IInvocationExpression or IReferenceExpression) InLibrary($"{type?.ShortName}.{method.ShortName}");
  }

  private void Create(IConstructor constructor, ITreeNode node)
  {
    var type = constructor.ContainingType;
    var passedOn = node is IConstructorInitializer or IExtendedType;
    if (type == null || !passedOn && node is not IObjectCreationExpression) return;
    if (!Code.IsInProject(type)) InLibrary($"new {type.ShortName}");
    else if (_code.MemberOf(constructor) is { } member) Record(new Target(member.Owner, member), passedOn ? "calls" : "creates", node, null);
    else if (!passedOn && _code.ClassOf(type) is { } cls) Record(new Target(cls, null), "creates", node, null);
  }

  private void Access(ITypeMember element, ITreeNode node)
  {
    if (!Code.IsInProject(element) || _code.MemberOf(element) is not { } member || member.Id == _member.Id) return;
    if (member.Kind == "method") Record(new Target(member.Owner, member), "calls", node, null);
    else
    {
      var (reads, writes) = AccessOf(element, node);
      if (reads) Record(new Target(member.Owner, member), "reads", node, null);
      if (writes) Record(new Target(member.Owner, member), "writes", node, null);
    }
  }

  private static (bool Reads, bool Writes) AccessOf(ITypeMember element, ITreeNode node)
  {
    if (node is IMemberInitializer or IWithInitializerAssignment) return (false, true);
    // `Sold += handler` adds to the event and does not look at it.
    if (element is IEvent && node.Parent is IAssignmentExpression subscribe && subscribe.Dest == node) return (false, true);
    return (node as ICSharpExpression)?.GetAccessType() switch
    {
      ExpressionAccessType.Write => (false, true),
      ExpressionAccessType.ReadWrite => (true, true),
      _ => (true, false),
    };
  }

  private void Add(IDeclaredElement element, string kind, ITreeNode node, string? context = null)
  {
    if (_code.MemberOf(element) is { } member) Record(new Target(member.Owner, member), kind, node, context);
    // Members that a build writes, or that a record gets by itself, have no box of their own.
    else InLibrary($"{(element as ITypeMember)?.ContainingType?.ShortName}.{element.ShortName}");
  }

  private void Record(Target to, string kind, ITreeNode node, string? context)
  {
    if (!_found.TryGetValue((to.Id, kind), out var edge))
    {
      _found[(to.Id, kind)] = edge = new Edge(to, kind, []);
      Edges.Add(edge);
    }
    edge.Sites.Add((LineOf(node), ++_order, context ?? ContextOf(node)));
  }

  private void InLibrary(string name)
  {
    if (_library.Add(name)) Library.Add(name);
  }

  private void NotFound(ITreeNode node)
  {
    var text = CodeFile.Written(node);
    Unresolved.Add((text.Length > 120 ? text[..117] + "..." : text, LineOf(node)));
  }

  /// <summary>In a chain of calls over several lines, the line with the name.</summary>
  private int LineOf(ITreeNode node) =>
    _member.Owner.File.LineOf(((node as IInvocationExpression)?.InvokedExpression as IReferenceExpression ?? node as IReferenceExpression)?.NameIdentifier ?? node);

  /// <summary>The closest thing around <paramref name="node"/> that decides whether, or how often, it runs.</summary>
  private string? ContextOf(ITreeNode node)
  {
    if (OnlyIfNotNull(node)) return "if";
    for (var (child, parent) = (node, node.Parent); parent != null && child != _member.Node; (child, parent) = (parent, parent.Parent))
    {
      switch (parent)
      {
        // The handler of a route is what the row is about.
        case IAnonymousFunctionExpression when parent == _member.Route?.Handler: return null;
        case IAnonymousFunctionExpression: return "lambda";
        case ILocalFunctionDeclaration: return "local function";
        case ICatchClause: return "catch";
        case IIfStatement it when child != it.Condition: return "if";
        case IConditionalTernaryExpression it when child != it.ConditionOperand: return "if";
        case INullCoalescingExpression it when child == it.RightOperand: return "if";
        case ISwitchStatement it when child != it.GoverningExpression: return "switch";
        case ISwitchExpression it when child != it.GoverningExpression: return "switch";
        case IForeachStatement it when child == it.Collection: break;
        case IForStatement it when child == it.Initializer: break;
        case ILoopStatement: return "loop";
        case IQueryClause: return "lambda";
        case IInvocationExpression it when child == it.ArgumentList && OnlyIfNotNull(it): return "if";
      }
    }
    return null;
  }

  /// <summary>What comes after `?.` only runs for some values.</summary>
  private static bool OnlyIfNotNull(ITreeNode? node)
  {
    while (node is IConditionalAccessExpression it)
    {
      if (it.HasConditionalAccessSign) return true;
      node = it.ConditionalQualifier;
    }
    return false;
  }
}
