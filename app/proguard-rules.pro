# Release (R8) rules for llmchat.
#
# Room, Hilt, OkHttp, Compose and kotlinx-serialization all ship their own
# consumer rules, so this file only covers what is reflective in this app:

# kotlinx.serialization: the @Serializable classes (content parts, wire
# DTOs, search/news responses) are resolved reflectively — e.g. the reified
# serializer() calls in ChatMappers — so the classes and their generated
# serialisers must survive shrinking and obfuscation.
-keep,includedescriptorclasses @kotlinx.serialization.Serializable class * { *; }
