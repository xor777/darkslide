# R8 rules of the release build, on top of proguard-android-optimize.txt and the rules the libraries bring.
# Nothing of the app is looked up by class, method or field name at run time (JSON is read and written with literal keys
# through maps, resources through R, assets by path), so nothing has to be kept.

# Crash traces stay readable with app/build/outputs/mapping/release/mapping.txt.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
