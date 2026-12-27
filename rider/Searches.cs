using System.Collections.Generic;
using System.Linq;
using JetBrains.Application.Progress;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.CSharp.Tree;
using JetBrains.ReSharper.Psi.Search;
using JetBrains.ReSharper.Psi.Tree;

namespace CodeMap.CSharp;

/// <summary>What calls a member, and what implements it, from Rider's own search.</summary>
public class Searches(Code code)
{
  private readonly ISearchDomain _everywhere = SearchDomainFactory.Instance.CreateSearchDomain(code.Solution, false);
  private readonly IFinder _finder = code.Solution.GetPsiServices().Finder;

  public class Callers
  {
    public Dictionary<string, CodeMember> Found { get; } = new();
    public HashSet<string> ViaParent { get; } = [];
    public bool Complete { get; set; } = true;
    public int References { get; set; }
  }

  /// <summary>All in one search, because Rider then goes through a file that has several of the names once.</summary>
  public List<Callers> CallersOf(IReadOnlyList<CodeMember> members, int limit)
  {
    var results = members.Select(_ => new Callers()).ToList();
    var wanted = new Dictionary<IDeclaredElement, List<Callers>>();
    void Want(IDeclaredElement element, Callers result)
    {
      if (!wanted.TryGetValue(element, out var all)) wanted[element] = all = [];
      if (!all.Contains(result)) all.Add(result);
    }
    foreach (var (member, result) in members.Zip(results))
    {
      if (member.Element is not { } element) continue;
      Want(element, result);
      // A method in an extension block is compiled to a static method too, and that is what its callers lead to.
      if (member.IsInExtension)
        foreach (var related in _finder.GetRelatedElements(element)) Want(related.DeclaredElement, result);
      // The code that uses an implicit conversion does not name it, so the search cannot see it.
      if (member.Node is IConversionOperatorDeclaration { IsImplicit: true }) result.Complete = false;
      foreach (var parent in ParentsOf(element))
      {
        if (code.MemberOf(parent) is not { } above) continue;
        result.ViaParent.Add(above.Id);
        Want(parent, result);
      }
    }
    if (wanted.Count == 0) return results;
    List<Callers> WaitingFor(IDeclaredElement? found) => TargetOf(found) is { } target && wanted.TryGetValue(target, out var waiting) ? waiting : [];
    _finder.FindReferences(wanted.Keys.ToList(), _everywhere, new FindResultConsumer(found =>
    {
      if (found is not FindResultReference { Reference: { } reference }) return FindExecution.Continue;
      if (IsOnlyNamed(reference.GetTreeNode())) return FindExecution.Continue;
      foreach (var result in WaitingFor(reference.Resolve().DeclaredElement)) Add(result, reference.GetTreeNode(), limit);
      return results.All(it => it.References > limit) ? FindExecution.Stop : FindExecution.Continue;
    }), NullProgressIndicator.Create(), false);
    return results;
  }

  private void Add(Callers result, ITreeNode node, int limit)
  {
    if (++result.References > limit) result.Complete = false;
    else if (code.MemberAround(node) is { } caller) result.Found.TryAdd(caller.Id, caller);
    // Something calls it from a page or from generated code, which has no box.
    else if (node.GetSourceFile() is { } source && code.Working(source.GetLocation().FullPath) == null) result.Complete = false;
  }

  private static IDeclaredElement? TargetOf(IDeclaredElement? element) => element is IAccessor accessor ? accessor.OwnerMember : element;

  private static bool IsOnlyNamed(ITreeNode node)
  {
    for (var it = node; it != null; it = it.Parent)
      if (Calls.IsOnlyNamed(it)) return true;
    return false;
  }

  private static IEnumerable<IOverridableMember> ParentsOf(IDeclaredElement element) =>
    element is IOverridableMember member ? member.GetImmediateSuperMembers().Select(it => it.Member).Where(Code.IsInProject).Distinct() : [];

  public (int Count, List<CodeMember> Members) ImplementationsOf(CodeMember member, int limit)
  {
    if (member.Element is not IOverridableMember element || element.IsStatic && !element.IsAbstract || element is IConstructor) return (0, []);
    var found = new HashSet<IOverridableMember>();
    _finder.FindImplementingMembers(element, _everywhere, new FindResultConsumer(it =>
    {
      if (it is FindResultOverridableMember { OverridableMember: { } below } && !below.Equals(element)) found.Add(below);
      return found.Count < limit ? FindExecution.Continue : FindExecution.Stop;
    }), true, NullProgressIndicator.Create());
    var members = found.Select(code.MemberOf).Where(it => it != null).Select(it => it!).DistinctBy(it => it.Id).ToList();
    return (found.Count, members);
  }
}
