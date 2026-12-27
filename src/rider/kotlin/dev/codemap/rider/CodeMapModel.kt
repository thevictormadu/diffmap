package dev.codemap.rider

import com.jetbrains.rd.framework.FrameworkMarshallers
import com.jetbrains.rd.framework.ISerializers
import com.jetbrains.rd.framework.base.ISerializersOwner
import com.jetbrains.rd.framework.base.RdExtBase
import com.jetbrains.rd.framework.impl.RdCall

/** One question to the C# half and its answer, both as JSON. Its twin is in `rider/Connection.cs`, and the hash must be the same in both. */
internal class CodeMapModel : RdExtBase(), ISerializersOwner {
    val ask = RdCall(FrameworkMarshallers.String, FrameworkMarshallers.String)

    init {
        bindableChildren.add("ask" to ask)
    }

    override val serializersOwner get() = this
    override val serializationHash get() = 1L
    override fun registerSerializersCore(serializers: ISerializers) = Unit
}
