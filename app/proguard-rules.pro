# Keep JNI methods on PtyBridge
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
