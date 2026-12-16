# The Anthropic SDK builds and parses its models with Jackson, which finds constructors,
# properties and annotations by reflection, and with Kotlin reflection for Kotlin classes.
# Renaming or removing any of it fails at run time, not at build time, so keep it whole.
-keep class com.anthropic.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keep class kotlin.Metadata { *; }
-keep class kotlin.reflect.jvm.internal.** { *; }
-keepclassmembers class kotlin.jvm.internal.DefaultConstructorMarker { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod,Exceptions,*Annotation*,AnnotationDefault,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,RuntimeVisibleTypeAnnotations

# Enums are looked up by name when settings are loaded.
-keepclassmembers enum dev.jetstream.** { *; }

# Referenced by library code paths this app never takes, and absent on Android: a compile-time
# annotation, the optional java.beans support in Jackson, and the SDK's structured-output
# schema generator, which JetStream does not use.
-dontwarn com.google.auto.value.AutoValue
-dontwarn java.beans.ConstructorProperties
-dontwarn java.beans.Transient
-dontwarn java.lang.reflect.AnnotatedParameterizedType
-dontwarn java.lang.reflect.AnnotatedType
