using System;
using System.Collections.Generic;
using JetBrains.Rd.Base;
using JetBrains.Rd.Impl;
using JetBrains.Rd.Tasks;
using JetBrains.Serialization;
using JetBrains.Rd;

namespace CodeMap.CSharp;

/// <summary>One request from the IDE side: text in, text out. RdGen would normally write this class and its twin.</summary>
public class CodeMapModel : RdExtBase
{
  public readonly RdCall<string, string> Ask = new(JetBrains.Rd.Impl.Serializers.ReadString, JetBrains.Rd.Impl.Serializers.WriteString, JetBrains.Rd.Impl.Serializers.ReadString, JetBrains.Rd.Impl.Serializers.WriteString);
  public CodeMapModel() { BindableChildren.Add(new KeyValuePair<string, object>("ask", Ask)); }
  protected override long SerializationHash => 4711L;
  protected override Action<ISerializers> Register => _ => { };
}
