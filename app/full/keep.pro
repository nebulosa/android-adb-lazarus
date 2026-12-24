# The SSH library finds these by the names in its own table (JSch.config), which R8 cannot follow. They are the
# algorithms Tunnel.java offers and the ones a pinned host key may need; the library's others (old ciphers and
# hashes, passwords, Kerberos, compression, Ed25519, which Android does not give it) stay out of the APK.
-keep class com.jcraft.jsch.DHEC256 { *; }
-keep class com.jcraft.jsch.DHEC384 { *; }
-keep class com.jcraft.jsch.DHEC521 { *; }
-keep class com.jcraft.jsch.DHG14256 { *; }
-keep class com.jcraft.jsch.DHG16 { *; }
-keep class com.jcraft.jsch.jce.ECDHN { *; }
-keep class com.jcraft.jsch.jce.DH { *; }
-keep class com.jcraft.jsch.jce.SHA256 { *; }
-keep class com.jcraft.jsch.jce.SHA384 { *; }
-keep class com.jcraft.jsch.jce.SHA512 { *; }
-keep class com.jcraft.jsch.jce.AES128GCM { *; }
-keep class com.jcraft.jsch.jce.AES256GCM { *; }
-keep class com.jcraft.jsch.jce.AES128CTR { *; }
-keep class com.jcraft.jsch.jce.AES256CTR { *; }
-keep class com.jcraft.jsch.jce.HMACSHA256 { *; }
-keep class com.jcraft.jsch.jce.HMACSHA512 { *; }
-keep class com.jcraft.jsch.jce.HMACSHA256ETM { *; }
-keep class com.jcraft.jsch.jce.HMACSHA512ETM { *; }
-keep class com.jcraft.jsch.jce.SignatureECDSA256 { *; }
-keep class com.jcraft.jsch.jce.SignatureECDSA384 { *; }
-keep class com.jcraft.jsch.jce.SignatureECDSA521 { *; }
-keep class com.jcraft.jsch.jce.SignatureRSASHA256 { *; }
-keep class com.jcraft.jsch.jce.SignatureRSASHA512 { *; }
-keep class com.jcraft.jsch.jce.Random { *; }
-keep class com.jcraft.jsch.CipherNone { *; }
-keep class com.jcraft.jsch.UserAuthNone { *; }
-keep class com.jcraft.jsch.UserAuthPublicKey { *; }
# The library makes one for each connection that comes through the relay, by the name Tunnel.java gives it.
-keep class io.nebulosa.adblazarus.tunnel.AdbChannel { *; }
# Optional parts of the library, for platforms that are not Android.
-dontwarn org.bouncycastle.**
-dontwarn com.sun.jna.**
-dontwarn org.newsclub.**
-dontwarn org.ietf.jgss.**
-dontwarn org.slf4j.**
-dontwarn org.apache.logging.**
-dontwarn javax.**
-dontwarn java.lang.management.**
-dontwarn java.net.UnixDomainSocketAddress
-dontwarn java.net.StandardProtocolFamily
# EnumMap asks an enum for its values by the name of the method.
-keepclassmembers enum * { public static **[] values(); }
