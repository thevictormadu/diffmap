using System.Collections.Generic;
using System.Linq;
using System.Text.RegularExpressions;
using JetBrains.ReSharper.Psi.CSharp.Tree;
using JetBrains.ReSharper.Psi.Tree;

namespace DiffMap.CSharp;

/// <summary>
/// What the rules that compare two versions need to know about each. They only go by what is written, because nothing in an
/// old version can be followed. The names are those of `RemoteFacts` in `RemoteLanguage.kt`.
/// </summary>
public static class Facts
{
  private static readonly Regex Access = new("^(\\w*Authorize\\w*|AllowAnonymous|\\w*Anti[Ff]orgery\\w*|RequiredScope\\w*)$");
  private static readonly Regex AccessCall = new("^(RequireAuthorization|AllowAnonymous|DisableAntiforgery|UseAuthentication|UseAuthorization|AddAuthentication|AddAuthorization|AddPolicy|UseAntiforgery)$");
  private static readonly HashSet<string> Transactions = ["BeginTransaction", "BeginTransactionAsync", "UseTransaction", "UseTransactionAsync"];
  private static readonly HashSet<string> Validation =
    ["Required", "Range", "StringLength", "MaxLength", "MinLength", "Length", "RegularExpression", "EmailAddress", "Url", "Phone", "CreditCard", "Compare", "AllowedValues", "DeniedValues", "BindRequired", "ValidateNever", "CustomValidation"];

  public static object Of(CodeClass cls)
  {
    var (verb, paths) = Web.MappingOf(cls, null);
    return new { verb, paths = paths?.Select(it => Route.Join("", it)), access = cls.Type == null ? [] : Attributes(cls.Type) };
  }

  public static object Of(CodeMember member)
  {
    var (verb, paths) = Web.MappingOf(member.Owner, member);
    if (Web.IsAction(member)) paths ??= [""];
    var (access, transactions) = (Attributes(member.Whole), new List<string>());
    var (validations, conditions) = (0, 0);
    // The attributes on a record's parameters belong to its properties.
    var ofRecord = member.Node is IPrimaryConstructorDeclaration && member.Owner.Type is IRecordDeclaration;
    foreach (var node in member.Inside)
      switch (node)
      {
        case IAttribute it when !ofRecord && Validation.Contains(Web.NameOf(it)): validations++; break;
        case IInvocationExpression { InvokedExpression: IReferenceExpression { NameIdentifier.Name: { } name } to } call:
          if (AccessCall.IsMatch(name)) access.Add(name + string.Concat(call.ArgumentList == null ? [] : CodeClass.Tokens(call.ArgumentList)));
          if (Transactions.Contains(name)) transactions.Add(name);
          if (name.StartsWith("ThrowIf") || (to.QualifierExpression as IReferenceExpression)?.NameIdentifier?.Name is "Guard" or "Debug" or "Contract") validations++;
          break;
        case IObjectCreationExpression it when CodeFile.Written(it.TypeName).Split('.')[^1] == "TransactionScope": transactions.Add("TransactionScope"); break;
        case IIfStatement it when Throws(it.Then): validations += Parts(it.Condition); break;
        case IIfStatement it: conditions += Parts(it.Condition); break;
        case INullCoalescingExpression { RightOperand: IThrowExpression }: validations++; break;
        case IConditionalTernaryExpression it when it.ThenResult is IThrowExpression || it.ElseResult is IThrowExpression: validations += Parts(it.ConditionOperand); break;
        case IConditionalTernaryExpression it: conditions += Parts(it.ConditionOperand); break;
        case ILoopWithConditionStatement it: conditions += Parts(it.Condition); break;
      }
    return new
    {
      verb, paths = member.Route != null ? paths : paths?.Select(it => it == "" ? "" : Route.Join("", it.TrimStart('~'))),
      access, transactions, validations, conditions, contract = ContractOf(member),
    };
  }

  private static List<string> Attributes(ITreeNode declaration) =>
    Web.AttributesOf(declaration).Where(it => Access.IsMatch(Web.NameOf(it))).Select(it => string.Concat(CodeClass.Tokens(it))).OrderBy(it => it).ToList();

  private static bool Throws(ITreeNode? then) => then != null && Code.Within(then).Any(it => it is IThrowStatement or IThrowExpression);

  /// <summary>Each side of `&amp;&amp;` and `||` counts, so dropping one is noticed.</summary>
  private static int Parts(ICSharpExpression? condition) => condition switch
  {
    null => 0,
    IParenthesizedExpression it => Parts(it.Expression),
    IConditionalAndExpression it => Parts(it.LeftOperand) + Parts(it.RightOperand),
    IConditionalOrExpression it => Parts(it.LeftOperand) + Parts(it.RightOperand),
    _ => 1,
  };

  /// <summary>What code elsewhere counts on, or null when only this project's own code can use it.</summary>
  private static string? ContractOf(CodeMember member)
  {
    if (member.Kind == "field" || member.Route != null || member.Node is ITopLevelCode) return null;
    for (var cls = member.Owner; cls != null; cls = cls.Parent)
      if (cls.Type == null || !CodeClass.Has(cls.Type, "public")) return null;
    if (member.Node is ICSharpParameterDeclaration positional) return $"{member.Signature} {CodeFile.Written(positional.TypeUsage)}";
    if (member.Node is not IPrimaryConstructorDeclaration && !CodeClass.Has(member.Node, "public") && member.Owner.Type is not IInterfaceDeclaration) return null;
    var accessors = member.Node is IAccessorOwnerDeclaration owner
      ? string.Join(" ", owner.AccessorDeclarations.Select(it => string.Join(" ", new[] { "private", "protected", "internal" }.Where(word => CodeClass.Has(it, word)).Append(it.Kind.ToString()))))
      : "";
    return $"{(CodeClass.Has(member.Node, "static") ? "static " : "")}{CodeFile.Written(member.Node.Children().OfType<ITypeUsage>().FirstOrDefault())} {member.Name} {(member.Kind == "property" ? "" : member.Signature)} {accessors}";
  }
}
