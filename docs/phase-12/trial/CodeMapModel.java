package trial;
import com.jetbrains.rd.framework.*; import com.jetbrains.rd.framework.base.*; import com.jetbrains.rd.framework.impl.RdCall;
import kotlin.Pair;
/** The IDE side's twin of CodeMapModel in C#. */
public class CodeMapModel extends RdExtBase implements ISerializersOwner {
  public final RdCall<String, String> ask = new RdCall<>(FrameworkMarshallers.INSTANCE.getString(), FrameworkMarshallers.INSTANCE.getString());
  public CodeMapModel() { getBindableChildren().add(new Pair<>("ask", ask)); }
  @Override public ISerializersOwner getSerializersOwner() { return this; }
  @Override public void register(ISerializers s) {}
  @Override public void registerSerializersCore(ISerializers s) {}
  @Override public long getSerializationHash() { return 4711L; }
}
