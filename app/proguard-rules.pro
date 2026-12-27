# R8 strips the reflectively-constructed Shizuku user service otherwise, and
# the failure is a runtime InstantiationException that will not show up in a
# debug build.
-keep class com.newrearui.launcher.rear.RearUserService { *; }
-keep interface com.newrearui.launcher.IRearService { *; }
-keep class com.newrearui.launcher.IRearService$Stub { *; }
-keep class ai.onnxruntime.** { *; }
