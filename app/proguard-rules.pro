# kotlinx.serialization: keep generated serializers of the rule model
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class com.flowstate.app.domain.model.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.flowstate.app.domain.model.**$$serializer { *; }
