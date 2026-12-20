# Keep Android entry points & protocol data classes safe
-keep class com.bravia.remote.ui.** { *; }
-keep class com.bravia.remote.tile.** { *; }
-keep class com.bravia.remote.widget.** { *; }
-keep class com.bravia.remote.tv.SleepTimerReceiver { *; }
-keep class com.bravia.remote.tv.TvProfile { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
