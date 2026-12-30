# 保留 Room / Retrofit / kotlinx 序列化所需
-keepattributes *Annotation*
-keepclassmembers class ** { @kotlinx.serialization.Serializable <methods>; }
