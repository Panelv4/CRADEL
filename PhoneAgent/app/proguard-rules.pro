# Keep line numbers for readable crash reports; nothing else is needed yet
# because we don't enable R8 in this project. Serialization uses reflection-free
# generated serializers, so no keep rules are required for our DTOs.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
