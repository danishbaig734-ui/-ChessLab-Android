# Add project specific ProGuard rules here.
# Keep source line numbers for readable release stack traces without revealing file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve DataStore Preferences protobuf messages accessed by generated serializers.
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite {
    <fields>;
}

# Preserve ChessLab enum entries used for DataStore string persistence (BoardPaletteId, UserPerspective).
-keepclassmembers enum com.example.chesslab.data.BoardPaletteId {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum com.example.chesslab.chess.model.UserPerspective {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Note: ChessLab's PGN parser, rules engine, and ViewModel use no runtime reflection.
# Compose, Coroutines, Moshi, and Firebase ship their own consumer ProGuard rules.
