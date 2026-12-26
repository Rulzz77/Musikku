# AndroidJUnitRunner's TestDirCalculator calls kotlin.LazyKt. The ART test
# runs inside the minified benchmark target process, so keep the facade and
# its generated multifile implementation classes in this test-only variant.
-keep class kotlin.LazyKt* { *; }
