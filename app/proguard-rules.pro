# AccessibilityService 由系统按 manifest 反射实例化，必须保留
-keep class com.example.burninmask.MaskAccessibilityService { *; }
-keep class com.example.burninmask.MainActivity { *; }
-keep class com.example.burninmask.AppListActivity { *; }

# 保留 Kotlin 数据类（布局序列化用）
-keep class com.example.burninmask.MaskBar { *; }

# 保留注解，避免 aapt 属性丢失
-keepattributes *Annotation*
