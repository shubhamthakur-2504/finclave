# Add project specific ProGuard rules here.

# SQLCipher resolves its native bindings by class name.
-keep class net.zetetic.database.** { *; }

# jxl (legacy .xls reader) references log4j, which is deliberately not packaged.
-dontwarn org.apache.log4j.**
