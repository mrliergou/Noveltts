# 首轮 R8 收缩保留原始类名与清晰堆栈，体积与混淆版几乎一致，便于排查运行时与序列化问题。
-dontobfuscate

# RuleWire 通过 ObjectInputStream.resolveClass 强校验 app.noveltts.domain.* 类名，
# 必须完整保留领域模型、:rules 子进程 IPC 类及其序列化成员。
-keep class app.noveltts.domain.** { *; }
-keep class app.noveltts.rules.** { *; }

# 微软 Embedded Speech SDK 依赖 JNI 反射与 Java 回调（如 PushAudioOutputStreamCallback），
# 必须完整保留 SDK 类与成员以免运行期 UnsatisfiedLinkError / NoSuchMethodError。
-keep class com.microsoft.cognitiveservices.speech.** { *; }
