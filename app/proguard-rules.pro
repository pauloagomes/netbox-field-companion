# Add rules here when the NetBox API client (e.g. Retrofit + kotlinx.serialization) is added.

# SQLCipher (RoomLocalStore): classes are called from native code.
-keep class net.zetetic.database.** { *; }
-keep interface net.zetetic.database.** { *; }
