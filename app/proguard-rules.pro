-keep class com.N.toolbox.core.ShellUserService { *; }
-keep class com.N.toolbox.IShellService** { *; } 
# LSPosed / Xposed 入口与可扩展 Hook 模块防混淆
-dontwarn de.robv.android.xposed.**
-keep class com.N.toolbox.xposed.XposedEntry { *; }
-keep class com.N.toolbox.xposed.XposedStatus { public static boolean isModuleActive(); }
-keep class * implements com.N.toolbox.xposed.XposedHookModule { *; }
