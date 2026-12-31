# The code is open and stack traces should stay readable.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Apache POI, XMLBeans and the libraries under them look up classes by name, including names stored in their resource files.
-keep class org.apache.poi.** { *; }
-keep class org.apache.xmlbeans.** { *; }
-keep class org.openxmlformats.schemas.** { *; }
-keep class com.microsoft.schemas.** { *; }
-keep class org.apache.logging.log4j.** { *; }
-keep class org.apache.commons.compress.** { *; }

# The "lite" schemas that POI ships with leave out rarely used types on purpose.
-dontwarn org.openxmlformats.schemas.**
-dontwarn com.microsoft.schemas.**

# Desktop-only parts that POI refers to; they do not exist on Android and are never reached.
-dontwarn java.awt.**
-dontwarn javax.**
-dontwarn org.apache.**
-dontwarn org.osgi.**
-dontwarn org.w3c.dom.**
-dontwarn aQute.bnd.annotation.**
-dontwarn edu.umd.cs.findbugs.**
-dontwarn net.sf.saxon.**

# An optional JPEG 2000 decoder of PdfBox; only its text reading is used here.
-dontwarn com.gemalto.jp2.**
