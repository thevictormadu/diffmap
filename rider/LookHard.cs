using System.Collections.Generic;
using System.Linq;
using System.Text.RegularExpressions;
using JetBrains.ReSharper.Psi;
using JetBrains.ReSharper.Psi.CSharp.Tree;
using JetBrains.ReSharper.Psi.Tree;
using JetBrains.ReSharper.Psi.Util;

namespace DiffMap.CSharp;

/// <summary>Reasons to look hard at the code of one member alone. The words are those of `Reasons.kt`, which puts them in order.</summary>
public class LookHard
{
  private const string Writes = "Writes to database";
  private const string EmptyCatch = "Empty catch block";
  private const string Swallowed = "Exception swallowed";
  private const string ToNull = "Error turned into null";
  private const string Http = "Calls over HTTP";
  private const string Message = "Sends a message";
  private const string Files = "Uses files";
  private const string Process = "Starts a process";

  private record Rule(string Reason, Regex Type, Regex Method);

  private static Rule On(string reason, string type, string method = ".*") => new(reason, new Regex($"^({type})$"), new Regex($"^({method})(Async)?$"));

  private static readonly Rule[] Rules =
  [
    On(Writes, @"Microsoft\.EntityFrameworkCore\.DbContext|System\.Data\.Entity\.DbContext", "SaveChanges|Add|AddRange|Update|UpdateRange|Remove|RemoveRange"),
    On(Writes, @"Microsoft\.EntityFrameworkCore\.DbSet`1|System\.Data\.Entity\.I?DbSet`1", "Add|AddRange|Update|UpdateRange|Remove|RemoveRange"),
    On(Writes, @"Microsoft\.EntityFrameworkCore\..*Extensions|System\.Data\.Entity\.Database", "Execute(Update|Delete|Sql.*)"),
    On(Writes, @"System\.Data\.(IDbCommand|Common\.Db(Command|Batch))", "ExecuteNonQuery"),
    On(Writes, @"Dapper\.SqlMapper", "Execute"),
    On(Writes, @"Dapper\.Contrib\.Extensions\.SqlMapperExtensions", "Insert|Update|Delete|DeleteAll"),
    On(Writes, @"MongoDB\.Driver\.IMongoCollection(Extensions|`1)", "(Insert|Update|Replace|Delete|FindOneAnd).*|BulkWrite"),
    On(Http, @"System\.Net\.Http\.(HttpClient|HttpMessageInvoker)", "(Get|Post|Put|Patch|Delete|Send).*"),
    On(Http, @"System\.Net\.Http\.Json\.HttpClientJsonExtensions"),
    On(Http, @"System\.Net\.WebClient", "(Download|Upload|Open).*"),
    On(Http, @"System\.Net\.WebRequest", "GetResponse|GetRequestStream"),
    On(Http, @"RestSharp\.I?RestClient(Extensions)?", "(Execute|Get|Post|Put|Patch|Delete|Head|Options|Download).*"),
    On(Http, @"Flurl\.Http\..*", "(Get|Post|Put|Patch|Delete|Head|Send|Download).*"),
    On(Message, @"MassTransit\.(IPublishEndpoint|ISendEndpoint)|MassTransit\..*Extensions", "Publish|Send|PublishBatch|SendBatch"),
    On(Message, @"RabbitMQ\.Client\.I(Model|Channel)\w*", "BasicPublish"),
    On(Message, @"Confluent\.Kafka\.IProducer`2", "Produce"),
    On(Message, @"Azure\.Messaging\.ServiceBus\.ServiceBusSender", "SendMessages?|ScheduleMessages?"),
    On(Message, @"Amazon\.(SQS|SimpleNotificationService)\.I?Amazon\w+", "SendMessage(Batch)?|Publish(Batch)?"),
    On(Message, @"System\.Net\.Mail\.SmtpClient|MailKit\.(IMailTransport|MailTransport)", "Send|SendMail"),
    On(Message, @"Microsoft\.AspNetCore\.SignalR\.(ClientProxyExtensions|I(Single)?ClientProxy)", "Send|SendCore"),
    On(Files, @"System\.IO\.(File|Directory)"),
    On(Files, @"System\.IO\.(FileSystemInfo|FileInfo|DirectoryInfo)", "Open.*|Create.*|Delete|MoveTo|CopyTo|Replace|AppendText|(Get|Enumerate)(Files|Directories|FileSystemInfos)"),
    On(Process, @"System\.Diagnostics\.Process", "Start"),
  ];

  private static readonly Regex WritingSql = new(
    @"^\s*(insert\s+into|update\s+\S+(\s+(as\s+)?\w+)?\s+set|delete\s+from|merge\s+into|replace\s+into|truncate\s+table|(create|alter|drop)\s+(table|index|view))\b",
    RegexOptions.IgnoreCase);

  private readonly Dictionary<ITypeElement, List<string>> _names = new();

  public List<string> ReasonsIn(CodeMember member)
  {
    var reasons = new HashSet<string>();
    using var context = member.Owner.File.Source is { } source ? CompilationContextCookie.OverrideOrCreate(source.ResolveContext) : CompilationContextCookie.GetExplicitUniversalContextIfNotSet();
    foreach (var node in member.Inside)
      switch (node)
      {
        case ICatchClause it: if (HiddenFailure(it) is { } hidden) reasons.Add(hidden); break;
        case IInvocationExpression it: if (Outside(it) is { } outside) reasons.Add(outside); break;
        case IObjectCreationExpression it: if (OpensFile(it)) reasons.Add(Files); break;
        case ICSharpExpression it: if (TextIn(it) is { } text && WritingSql.IsMatch(text)) reasons.Add(Writes); break;
      }
    return reasons.ToList();
  }

  private string? Outside(IInvocationExpression call)
  {
    if ((call.InvokedExpression as IReferenceExpression)?.NameIdentifier?.Name is not { } name) return null;
    var possible = Rules.Where(it => it.Method.IsMatch(name)).ToList();
    if (possible.Count == 0 || call.Reference?.Resolve().DeclaredElement is not IMethod { ContainingType: { } type }) return null;
    return possible.FirstOrDefault(rule => NamesOf(type).Any(it => rule.Type.IsMatch(it)))?.Reason;
  }

  /// <summary>A type and everything it extends, because a project often has its own `DbContext`.</summary>
  private List<string> NamesOf(ITypeElement type) =>
    _names.TryGetValue(type, out var known) ? known : _names[type] = [type.GetClrName().FullName, .. type.GetAllSuperTypes().Select(it => it.GetClrName().FullName)];

  /// <summary>A reader can also be made for something that is open already.</summary>
  private static bool OpensFile(IObjectCreationExpression creation) =>
    creation.ConstructorReference?.Resolve().DeclaredElement is IConstructor { ContainingType: { } type } made &&
    type.GetClrName().FullName is "System.IO.FileStream" or "System.IO.StreamReader" or "System.IO.StreamWriter" &&
    made.Parameters.FirstOrDefault()?.Type.IsString() == true;

  /// <summary>The start of a text, also when it is put together from parts.</summary>
  private static string? TextIn(ICSharpExpression it) => it switch
  {
    ICSharpLiteralExpression when it.Parent is not IAdditiveExpression => Route.TextOf(it),
    IInterpolatedStringExpression => it.GetText().TrimStart('$', '@', '"'),
    IAdditiveExpression when it.Parent is not IAdditiveExpression => string.Concat(Code.Within(it).OfType<ICSharpLiteralExpression>().Select(Route.TextOf)),
    _ => null,
  };

  private static string? HiddenFailure(ICatchClause clause)
  {
    if (clause.Body is not { } body) return null;
    if (body.Statements.Count == 0) return EmptyCatch;
    // What an inner function returns or throws is not what the block does.
    var own = Code.Within(body, it => it is IAnonymousFunctionExpression or ILocalFunctionDeclaration).ToList();
    if (own.OfType<IReturnStatement>().Any(it => it.Value is ICSharpLiteralExpression && it.Value.GetText() is "null" or "default")) return ToNull;
    if (own.Any(it => it is IThrowStatement or IThrowExpression)) return null;
    var caught = (clause as ISpecificCatchClause)?.ExceptionDeclaration?.DeclaredName;
    var used = caught != null && Code.Within(clause).OfType<IReferenceExpression>().Any(it => it.QualifierExpression == null && it.NameIdentifier?.Name == caught);
    return used ? null : Swallowed;
  }
}
